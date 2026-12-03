/*
 * Copyright (C) 2018 The LineageOS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.lineageos.device.DeviceSettings

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemProperties
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.lineageos.device.DeviceSettings.powertools.PowerProfileUtil

/** Sysfs / procfs nodes driven by the main screen. */
object DeviceNodes {
    const val GAME = "/proc/touchpanel/game_switch_enable"
    const val EDGE = "/proc/touchpanel/oplus_tp_direction"
    const val FAST_CHARGE = "/sys/module/oplus_chg/parameters/force_fast_charge"
    const val HBM = "/sys/kernel/oplus_display/hbm"
    const val HBM_NORMAL_ON = "5"
}

/** SharedPreferences keys. Must stay identical to res/xml/main.xml (settings search) and old installs. */
object DeviceKeys {
    const val GAME_MODE = "game_mode"
    const val EDGE_TOUCH = "edge_touch"
    const val USB2_FAST_CHARGE = "usb2_fast_charge"
    const val HBM = "hbm"
    const val HBM_MODE_PREF = "hbm_mode"
    const val APTX_LOW_LATENCY = "aptx_adaptive_low_latency"
    const val DOCK_ENABLE = "dock_sidebar_enable"
    const val DUAL_WIFI = "dual_wifi"
    const val DUAL_WIFI_BACKUP = "dual_wifi_secondary"
    const val DUAL_WIFI_FAST = "dual_wifi_fast"
    const val DUAL_WIFI_SAVE_LOCKED = "dual_wifi_save_locked"
    const val BT_CODEC_LOCK = "bt_codec_lock"
    const val STRIP_LINK_TRACKING = "aox_strip_link_tracking"
}

/** Re-applies persisted values after boot. Called from [Startup]. */
object DeviceRestore {
    private const val TAG = "DeviceSettings"

    @JvmStatic
    fun restoreFastCharge(context: Context) {
        if (!Utils.fileWritable(DeviceNodes.FAST_CHARGE)) return
        val value = context.defaultPrefs().getBoolean(
            DeviceKeys.USB2_FAST_CHARGE, Utils.getFileValueAsBoolean(DeviceNodes.FAST_CHARGE, false))
        Utils.writeValue(DeviceNodes.FAST_CHARGE, if (value) "1" else "0")
    }
}

/**
 * Coordinates display automation in the persistent DeviceSettings process:
 *  - HBM mode (`off` / `auto` / `on`): in `auto`, samples ambient lux at 2 s intervals only while
 *    screen is on, entering HBM ("5") above 25,000 lux for 2 s and exiting below 12,000 lux for 4 s;
 *    in `on`, forces HBM ("5") while screen is on.
 */
object DisplayAutomationService {
    private const val TAG = "DisplayAutomation"
    const val MODE_OFF = "off"
    const val MODE_AUTO = "auto"
    const val MODE_ON = "on"

    data class HbmStatus(val mode: String = MODE_OFF, val hardwareOn: Boolean = false)

    private const val ENTER_LUX = 25_000f
    private const val EXIT_LUX = 12_000f
    private const val ENTER_DELAY_MS = 2_000L
    private const val EXIT_DELAY_MS = 4_000L
    private const val SCREEN_ON_SETTLE_MS = 250L
    private const val LIGHT_SAMPLE_US = 2_000_000

    private val lock = Any()
    private val handler = Handler(Looper.getMainLooper())
    private val _hbmStatus = MutableStateFlow(HbmStatus())
    val hbmStatus: StateFlow<HbmStatus> = _hbmStatus.asStateFlow()

    @Volatile private var appContext: Context? = null
    @Volatile private var initialized = false
    @Volatile private var sensorRegistered = false
    @Volatile private var currentMode = MODE_OFF
    @Volatile private var hardwareOn = false
    @Volatile private var lastLux = -1f

    private var sensorManager: SensorManager? = null
    private var lightSensor: Sensor? = null
    private var powerManager: PowerManager? = null

    private val enterRunnable = Runnable {
        synchronized(lock) {
            pendingEnter = false
            if (currentMode != MODE_AUTO || hardwareOn) return@Runnable
            if (powerManager?.isInteractive != true) return@Runnable
            if (writeHbmLocked(true)) {
                Log.i(TAG, "Auto-HBM enabled at %.0f lux".format(lastLux))
            }
        }
    }

    private val exitRunnable = Runnable {
        synchronized(lock) {
            pendingExit = false
            if (currentMode != MODE_AUTO || !hardwareOn) return@Runnable
            if (writeHbmLocked(false)) {
                Log.i(TAG, "Auto-HBM disabled at %.0f lux".format(lastLux))
            } else if (powerManager?.isInteractive != true) {
                hardwareOn = false
                publishLocked()
            }
        }
    }

    private val screenOnSyncRunnable = Runnable {
        synchronized(lock) {
            if (powerManager?.isInteractive != true) return@Runnable
            when (currentMode) {
                MODE_ON -> writeHbmLocked(true)
                MODE_OFF, MODE_AUTO -> {
                    if (Utils.getFileValueAsBoolean(DeviceNodes.HBM, false)) {
                        writeHbmLocked(false)
                    }
                }
            }
            updateSensorLocked()
        }
    }

    @Volatile private var pendingEnter = false
    @Volatile private var pendingExit = false

    private val lightListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val lux = event.values.firstOrNull() ?: return
            synchronized(lock) {
                lastLux = lux
                if (currentMode != MODE_AUTO || powerManager?.isInteractive != true) return
                when {
                    lux >= ENTER_LUX && !hardwareOn -> {
                        cancelExitLocked()
                        if (!pendingEnter) {
                            pendingEnter = true
                            handler.postDelayed(enterRunnable, ENTER_DELAY_MS)
                        }
                    }
                    lux <= EXIT_LUX && hardwareOn -> {
                        cancelEnterLocked()
                        if (!pendingExit) {
                            pendingExit = true
                            handler.postDelayed(exitRunnable, EXIT_DELAY_MS)
                        }
                    }
                    else -> {
                        if (lux < ENTER_LUX) cancelEnterLocked()
                        if (lux > EXIT_LUX) cancelExitLocked()
                    }
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> {
                    handler.removeCallbacks(screenOnSyncRunnable)
                    handler.postDelayed(screenOnSyncRunnable, SCREEN_ON_SETTLE_MS)
                }
                Intent.ACTION_SCREEN_OFF -> {
                    synchronized(lock) {
                        handler.removeCallbacks(screenOnSyncRunnable)
                        cancelTimersLocked()
                        unregisterSensorLocked()
                        if (hardwareOn) {
                            hardwareOn = false
                            publishLocked()
                        }
                    }
                }
            }
        }
    }

    @JvmStatic
    fun hasLightSensor(context: Context): Boolean {
        val sm = context.getSystemService(SensorManager::class.java) ?: return false
        return sm.getDefaultSensor(Sensor.TYPE_LIGHT) != null
    }

    @JvmStatic
    fun init(context: Context) {
        val ctx = context.applicationContext
        synchronized(lock) {
            val firstInit = !initialized
            if (firstInit) {
                appContext = ctx
                sensorManager = ctx.getSystemService(SensorManager::class.java)
                lightSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)
                powerManager = ctx.getSystemService(PowerManager::class.java)
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                }
                ctx.registerReceiver(powerReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                initialized = true
                val persisted = ctx.defaultPrefs().getString(DeviceKeys.HBM_MODE_PREF, MODE_OFF)
                currentMode = if (persisted == MODE_AUTO && hasLightSensor(ctx)) MODE_AUTO else MODE_OFF
            }
            hardwareOn = Utils.getFileValueAsBoolean(DeviceNodes.HBM, false)
            if (hardwareOn && currentMode == MODE_OFF) {
                currentMode = MODE_ON
            }
            publishLocked()
            updateSensorLocked()
        }
    }

    @JvmStatic
    fun currentHbmMode(context: Context): String {
        init(context)
        return currentMode
    }

    @JvmStatic
    fun setMode(context: Context, mode: String) {
        init(context)
        val normalized = when (mode) {
            MODE_AUTO -> if (hasLightSensor(context)) MODE_AUTO else MODE_OFF
            MODE_ON -> MODE_ON
            else -> MODE_OFF
        }
        if (normalized == MODE_OFF || normalized == MODE_AUTO) {
            context.defaultPrefs().edit().putString(DeviceKeys.HBM_MODE_PREF, normalized).apply()
        }
        synchronized(lock) {
            currentMode = normalized
            cancelTimersLocked()
            when (normalized) {
                MODE_ON -> {
                    if (powerManager?.isInteractive == true) writeHbmLocked(true)
                }
                MODE_OFF -> {
                    if (powerManager?.isInteractive == true) writeHbmLocked(false)
                    else {
                        hardwareOn = false
                        publishLocked()
                    }
                }
                MODE_AUTO -> {
                    // Turn off manual lock until lux crosses threshold.
                    if (powerManager?.isInteractive == true && Utils.getFileValueAsBoolean(DeviceNodes.HBM, false)) {
                        writeHbmLocked(false)
                    } else {
                        publishLocked()
                    }
                }
            }
            updateSensorLocked()
        }
    }

    private fun updateSensorLocked() {
        val interactive = powerManager?.isInteractive == true
        val wantSensor = initialized && currentMode == MODE_AUTO && interactive &&
            lightSensor != null && Utils.fileWritable(DeviceNodes.HBM)
        if (wantSensor && !sensorRegistered) {
            val sm = sensorManager ?: return
            val s = lightSensor ?: return
            sensorRegistered = sm.registerListener(lightListener, s, LIGHT_SAMPLE_US, 0)
        } else if (!wantSensor && sensorRegistered) {
            unregisterSensorLocked()
        }
    }

    private fun unregisterSensorLocked() {
        if (sensorRegistered) {
            sensorManager?.unregisterListener(lightListener)
            sensorRegistered = false
        }
    }

    private fun cancelEnterLocked() {
        if (pendingEnter) {
            handler.removeCallbacks(enterRunnable)
            pendingEnter = false
        }
    }

    private fun cancelExitLocked() {
        if (pendingExit) {
            handler.removeCallbacks(exitRunnable)
            pendingExit = false
        }
    }

    private fun cancelTimersLocked() {
        cancelEnterLocked()
        cancelExitLocked()
    }

    private fun publishLocked() {
        _hbmStatus.value = HbmStatus(currentMode, hardwareOn)
    }

    private fun writeHbmLocked(enabled: Boolean): Boolean {
        if (!Utils.fileWritable(DeviceNodes.HBM)) return false
        Utils.writeValue(DeviceNodes.HBM, if (enabled) DeviceNodes.HBM_NORMAL_ON else "0")
        val actual = Utils.getFileValueAsBoolean(DeviceNodes.HBM, enabled)
        hardwareOn = actual
        publishLocked()
        return actual == enabled
    }
}
