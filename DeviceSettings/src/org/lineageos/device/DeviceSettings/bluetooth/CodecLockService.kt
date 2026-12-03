/*
 * SPDX-FileCopyrightText: 2026 The AxionOS Project
 * SPDX-FileCopyrightText: 2026 LunarisOS
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.DeviceSettings.bluetooth

import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothCodecConfig
import android.bluetooth.BluetoothCodecStatus
import android.bluetooth.BluetoothCodecType
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.oplus.bluetooth.OplusA2dpSharingManager
import org.lineageos.device.DeviceSettings.DeviceKeys
import org.lineageos.device.DeviceSettings.defaultPrefs

/**
 * Remembers the A2DP codec parameters (codec, sample rate, bits per sample, channel mode,
 * LDAC quality / codec-specific fields) selected in Developer Options per Bluetooth device
 * and reapplies them when that device becomes the active A2DP output.
 *
 * Codec broadcasts during the settle window after activation (stack default pick) and the
 * echo of our own restore are ignored so saved preferences are not overwritten.
 */
class CodecLockService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var adapter: BluetoothAdapter? = null
    private var a2dp: BluetoothA2dp? = null
    private var ignoreUntil = 0L
    private var pendingRestore: Runnable? = null

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile == BluetoothProfile.A2DP) {
                a2dp = proxy as? BluetoothA2dp
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.A2DP) {
                a2dp = null
            }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = intent.getParcelableExtra(
                BluetoothDevice.EXTRA_DEVICE,
                BluetoothDevice::class.java,
            ) ?: return

            when (intent.action) {
                BluetoothA2dp.ACTION_ACTIVE_DEVICE_CHANGED -> {
                    ignoreUntil = SystemClock.elapsedRealtime() + SETTLE_MS
                    pendingRestore?.let { handler.removeCallbacks(it) }
                    val task = Runnable {
                        pendingRestore = null
                        restore(device)
                    }
                    pendingRestore = task
                    handler.postDelayed(task, SETTLE_MS)
                }
                BluetoothA2dp.ACTION_CODEC_CONFIG_CHANGED -> {
                    if (SystemClock.elapsedRealtime() > ignoreUntil && !isAudioSharingActive()) {
                        val status = intent.getParcelableExtra(
                            BluetoothCodecStatus.EXTRA_CODEC_STATUS,
                            BluetoothCodecStatus::class.java,
                        )
                        status?.codecConfig?.let { save(device, it) }
                    }
                }
            }
        }
    }

    private fun isAudioSharingActive(): Boolean =
        runCatching { OplusA2dpSharingManager.getInstance()?.inSharingMode() == true }
            .getOrDefault(false)

    override fun onCreate() {
        super.onCreate()
        runCatching { OplusA2dpSharingManager.init(this) }
        adapter = getSystemService(BluetoothManager::class.java)?.adapter
        adapter?.getProfileProxy(this, profileListener, BluetoothProfile.A2DP)
        val filter = IntentFilter().apply {
            addAction(BluetoothA2dp.ACTION_ACTIVE_DEVICE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CODEC_CONFIG_CHANGED)
        }
        registerReceiver(receiver, filter, null, handler, RECEIVER_EXPORTED)
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(receiver) }
        pendingRestore = null
        handler.removeCallbacksAndMessages(null)
        val proxy = a2dp
        if (proxy != null) {
            adapter?.closeProfileProxy(BluetoothProfile.A2DP, proxy)
            a2dp = null
        }
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    private fun save(device: BluetoothDevice, config: BluetoothCodecConfig) {
        val type = config.extendedCodecType ?: return
        val encoded = CodecRecord(
            codecId = type.codecId,
            sampleRate = config.sampleRate,
            bitsPerSample = config.bitsPerSample,
            channelMode = config.channelMode,
            specific1 = config.codecSpecific1,
            specific2 = config.codecSpecific2,
            specific3 = config.codecSpecific3,
            specific4 = config.codecSpecific4,
        ).encode()
        defaultPrefs().edit().putString(PREFIX + device.address, encoded).apply()
        Log.i(TAG, "saved ${device.address} ${type.codecName} $encoded")
    }

    private fun restore(device: BluetoothDevice) {
        if (isAudioSharingActive()) return
        runCatching {
            val saved = defaultPrefs().getString(PREFIX + device.address, null) ?: return
            val proxy = a2dp ?: return
            val bt = adapter ?: return
            if (!bt.getActiveDevices(BluetoothProfile.A2DP).contains(device)) return

            val record = CodecRecord.decode(saved) ?: return
            val type: BluetoothCodecType = proxy.supportedCodecTypes.firstOrNull {
                it.codecId == record.codecId
            } ?: return

            val config = BluetoothCodecConfig.Builder()
                .setExtendedCodecType(type)
                .setCodecPriority(BluetoothCodecConfig.CODEC_PRIORITY_HIGHEST)
                .setSampleRate(record.sampleRate)
                .setBitsPerSample(record.bitsPerSample)
                .setChannelMode(record.channelMode)
                .setCodecSpecific1(record.specific1)
                .setCodecSpecific2(record.specific2)
                .setCodecSpecific3(record.specific3)
                .setCodecSpecific4(record.specific4)
                .build()

            // Ignore the codec-config broadcast echoed by our own restore call.
            ignoreUntil = SystemClock.elapsedRealtime() + SETTLE_MS
            proxy.setCodecConfigPreference(device, config)
            Log.i(TAG, "restored ${device.address} ${type.codecName}")
        }.onFailure {
            Log.w(TAG, "Failed to restore codec for ${device.address}", it)
        }
    }

    companion object {
        private const val TAG = "CodecLock"
        private const val PREFIX = "bt_codec_lock_"
        private const val SETTLE_MS = 5_000L

        fun isEnabled(context: Context): Boolean =
            context.defaultPrefs().getBoolean(DeviceKeys.BT_CODEC_LOCK, false)

        fun sync(context: Context) {
            val intent = Intent(context, CodecLockService::class.java)
            if (isEnabled(context)) {
                context.startService(intent)
            } else {
                context.stopService(intent)
            }
        }
    }
}

internal data class CodecRecord(
    val codecId: Long,
    val sampleRate: Int,
    val bitsPerSample: Int,
    val channelMode: Int,
    val specific1: Long,
    val specific2: Long,
    val specific3: Long,
    val specific4: Long,
) {
    fun encode(): String =
        "$codecId,$sampleRate,$bitsPerSample,$channelMode,$specific1,$specific2,$specific3,$specific4"

    companion object {
        fun decode(raw: String): CodecRecord? {
            val parts = raw.split(',')
            if (parts.size != 8) return null
            return CodecRecord(
                codecId = parts[0].toLongOrNull() ?: return null,
                sampleRate = parts[1].toIntOrNull() ?: return null,
                bitsPerSample = parts[2].toIntOrNull() ?: return null,
                channelMode = parts[3].toIntOrNull() ?: return null,
                specific1 = parts[4].toLongOrNull() ?: return null,
                specific2 = parts[5].toLongOrNull() ?: return null,
                specific3 = parts[6].toLongOrNull() ?: return null,
                specific4 = parts[7].toLongOrNull() ?: return null,
            )
        }
    }
}

