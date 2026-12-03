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

package org.lineageos.device.DeviceSettings.ui.main

import android.app.Application
import android.content.Intent
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lineageos.device.DeviceSettings.DeviceKeys
import org.lineageos.device.DeviceSettings.DeviceNodes
import org.lineageos.device.DeviceSettings.DisplayAutomationService
import org.lineageos.device.DeviceSettings.R
import org.lineageos.device.DeviceSettings.Utils
import org.lineageos.device.DeviceSettings.defaultPrefs
import org.lineageos.device.DeviceSettings.dock.SmartDockService
import org.lineageos.device.DeviceSettings.network.DualWifiService
import org.lineageos.device.DeviceSettings.network.DualWifiState
import org.lineageos.device.DeviceSettings.powertools.PowerProfileUtil

data class SwitchUi(val checked: Boolean = false, val enabled: Boolean = false)

data class MainUiState(
    val mode: Int = PowerProfileUtil.MODE_BALANCE,
    /** Profile being applied right now (shows a loader on that button). */
    val pendingMode: Int? = null,
    val dockEnabled: Boolean = false,
    val edge: SwitchUi = SwitchUi(),
    val game: SwitchUi = SwitchUi(),
    val usb2: SwitchUi = SwitchUi(),
    val hbmMode: String = DisplayAutomationService.MODE_OFF,
    val hbmHardwareOn: Boolean = false,
    val hbmSupported: Boolean = false,
    val hbmAutoSupported: Boolean = false,
    val dualWifiSupported: Boolean = false,
    val dualWifiEnabled: Boolean = false,
    val dualWifiState: DualWifiState = DualWifiState(),
    val stripLinkTracking: Boolean = true,
)

/**
 * State + actions behind the main screen. Same rules as the old preference fragment:
 * game mode is forced by the profile.
 */
class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx = app
    private val prefs = ctx.defaultPrefs()
    private val profiles = PowerProfileUtil(ctx)

    private val _state = MutableStateFlow(MainUiState())
    val state: StateFlow<MainUiState> = _state.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    init {
        refresh()
        viewModelScope.launch {
            DualWifiService.state.collect { live ->
                _state.update { it.copy(dualWifiState = live) }
            }
        }
        viewModelScope.launch {
            DisplayAutomationService.hbmStatus.collect { status ->
                _state.update {
                    it.copy(hbmMode = status.mode, hbmHardwareOn = status.hardwareOn)
                }
            }
        }
    }

    // ---------------------------------------------------------------- lifecycle

    fun onResume() {
        refresh()
    }

    fun onPause() {
    }

    /** Re-reads every control from the hardware / prefs and enforces the profile policies. */
    fun refresh() {
        viewModelScope.launch {
            val snapshot = withContext(Dispatchers.IO) { readControls() }
            _state.update {
                it.copy(
                    mode = snapshot.mode,
                    dockEnabled = snapshot.dock,
                    edge = snapshot.edge,
                    game = snapshot.game,
                    usb2 = snapshot.usb2,
                    hbmMode = snapshot.hbmMode,
                    hbmHardwareOn = snapshot.hbmHardwareOn,
                    hbmSupported = snapshot.hbmSupported,
                    hbmAutoSupported = snapshot.hbmAutoSupported,
                    dualWifiSupported = snapshot.dualWifiSupported,
                    dualWifiEnabled = snapshot.dualWifiEnabled,
                    stripLinkTracking = snapshot.stripLinkTracking,
                )
            }
        }
    }

    private class Controls(
        val mode: Int, val dock: Boolean, val edge: SwitchUi, val game: SwitchUi, val usb2: SwitchUi,
        val hbmMode: String, val hbmHardwareOn: Boolean, val hbmSupported: Boolean, val hbmAutoSupported: Boolean,
        val dualWifiSupported: Boolean, val dualWifiEnabled: Boolean,
        val stripLinkTracking: Boolean,
    )

    private fun readControls(): Controls {
        val mode = profiles.currentMode
        val saver = mode == PowerProfileUtil.MODE_BATTERY_SAVER

        // touch panel policy
        val edge = when (mode) {
            PowerProfileUtil.MODE_PERFORMANCE -> SwitchUi(true, false)
            PowerProfileUtil.MODE_BATTERY_SAVER -> SwitchUi(false, false)
            else -> SwitchUi(
                prefs.getBoolean(DeviceKeys.EDGE_TOUCH, false),
                mode == PowerProfileUtil.MODE_BALANCE && Utils.fileWritable(DeviceNodes.EDGE),
            )
        }
        val game = when (mode) {
            PowerProfileUtil.MODE_PERFORMANCE -> SwitchUi(true, false)
            PowerProfileUtil.MODE_BATTERY_SAVER -> SwitchUi(false, false)
            else -> SwitchUi(
                prefs.getBoolean(DeviceKeys.GAME_MODE, false),
                mode == PowerProfileUtil.MODE_BALANCE && Utils.fileWritable(DeviceNodes.GAME),
            )
        }

        val usb2 = if (Utils.fileWritable(DeviceNodes.FAST_CHARGE)) {
            SwitchUi(
                prefs.getBoolean(DeviceKeys.USB2_FAST_CHARGE, Utils.getFileValueAsBoolean(DeviceNodes.FAST_CHARGE, false)),
                true,
            )
        } else SwitchUi(false, false)

        val hbmSupported = Utils.fileWritable(DeviceNodes.HBM)
        val hbmAutoSupported = hbmSupported && DisplayAutomationService.hasLightSensor(ctx)
        val hbmMode = if (hbmSupported) {
            DisplayAutomationService.currentHbmMode(ctx)
        } else DisplayAutomationService.MODE_OFF
        val hbmHardwareOn = if (hbmSupported) {
            DisplayAutomationService.hbmStatus.value.hardwareOn
        } else false

        val stripLinkTracking = try {
            Settings.Secure.getInt(ctx.contentResolver, DeviceKeys.STRIP_LINK_TRACKING, 1) != 0
        } catch (_: Throwable) {
            true
        }

        return Controls(
            mode = mode,
            dock = prefs.getBoolean(DeviceKeys.DOCK_ENABLE, false),
            edge = edge, game = game, usb2 = usb2,
            hbmMode = hbmMode, hbmHardwareOn = hbmHardwareOn,
            hbmSupported = hbmSupported, hbmAutoSupported = hbmAutoSupported,
            dualWifiSupported = DualWifiService.isSupported(ctx),
            dualWifiEnabled = DualWifiService.isEnabled(ctx),
            stripLinkTracking = stripLinkTracking,
        )
    }

    // ---------------------------------------------------------------- actions

    fun setProfile(mode: Int) {
        if (_state.value.pendingMode != null) return
        if (PowerProfileUtil.profileCooldownRemaining() > 0) {
            say(ctx.getString(R.string.profile_cooldown))
            return
        }
        _state.update { it.copy(pendingMode = mode) }
        viewModelScope.launch {
            val ok = profiles.setMode(mode)
            _state.update { it.copy(pendingMode = null) }
            refresh()
            if (!ok) say(ctx.getString(R.string.powertools_apply_failed))
        }
    }

    fun setEdgeTouch(enabled: Boolean) = setTouch(DeviceKeys.EDGE_TOUCH, enabled)

    fun setGameMode(enabled: Boolean) = setTouch(DeviceKeys.GAME_MODE, enabled)

    private fun setTouch(key: String, enabled: Boolean) {
        _state.update {
            if (key == DeviceKeys.EDGE_TOUCH) it.copy(edge = it.edge.copy(checked = enabled))
            else it.copy(game = it.game.copy(checked = enabled))
        }
        viewModelScope.launch {
            val ok = profiles.setTouchValue(key, enabled)
            refresh()
            if (!ok) say(ctx.getString(R.string.powertools_apply_failed))
        }
    }

    fun setUsb2FastCharge(enabled: Boolean) {
        prefs.edit().putBoolean(DeviceKeys.USB2_FAST_CHARGE, enabled).apply()
        _state.update { it.copy(usb2 = it.usb2.copy(checked = enabled)) }
        viewModelScope.launch(Dispatchers.IO) {
            Utils.writeValue(DeviceNodes.FAST_CHARGE, if (enabled) "1" else "0")
        }
    }

    fun setHbmMode(mode: String) {
        viewModelScope.launch(Dispatchers.IO) {
            DisplayAutomationService.setMode(ctx, mode)
        }
    }

    fun setDockEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(DeviceKeys.DOCK_ENABLE, enabled).apply()
        _state.update { it.copy(dockEnabled = enabled) }
        val intent = Intent(ctx, SmartDockService::class.java).putExtra("enable", enabled)
        if (enabled) ctx.startService(intent) else ctx.stopService(intent)
    }

    fun setDualWifi(enabled: Boolean) {
        prefs.edit().putBoolean(DeviceKeys.DUAL_WIFI, enabled).apply()
        _state.update { it.copy(dualWifiEnabled = enabled) }
        viewModelScope.launch(Dispatchers.IO) {
            val ok = DualWifiService.apply(ctx, user = true)
            if (!ok) {
                prefs.edit().putBoolean(DeviceKeys.DUAL_WIFI, !enabled).apply()
                refresh()
                say(ctx.getString(R.string.dual_wifi_apply_failed))
            }
        }
    }

    fun setStripLinkTracking(enabled: Boolean) {
        _state.update { it.copy(stripLinkTracking = enabled) }
        viewModelScope.launch(Dispatchers.IO) {
            val ok = try {
                Settings.Secure.putInt(
                    ctx.contentResolver,
                    DeviceKeys.STRIP_LINK_TRACKING,
                    if (enabled) 1 else 0,
                )
            } catch (_: Throwable) {
                false
            }
            if (!ok) refresh()
        }
    }

    private fun say(text: String) {
        _messages.trySend(text)
    }
}
