/*
 * Copyright (C) 2026 LunarisOS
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

package org.lineageos.device.DeviceSettings.audioshare

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemProperties
import android.provider.Settings
import android.util.Log
import com.oplus.bluetooth.OplusA2dpSharingManager
import java.util.Locale
import org.lineageos.device.DeviceSettings.defaultPrefs

/**
 * Resets system-level single-headset L/R balance & mono overrides if the active headset disconnects,
 * switches to another A2DP output, or Bluetooth turns off after AudioShareScreen has been closed,
 * and re-applies a headset's persisted single-earbud mode when it becomes active again.
 */
class EarbudBalanceResetReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val prefs = context.defaultPrefs()

        when (action) {
            BluetoothAdapter.ACTION_STATE_CHANGED -> {
                if (!prefs.getBoolean(PREF_EARBUD_BALANCE_ACTIVE, false)) return
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                    Log.i(TAG, "Bluetooth turning off ($state); resetting earbud balance/mono override")
                    clearSystemAudioBalance(context, forceZeroBalance = true)
                }
            }
            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                if (!prefs.getBoolean(PREF_EARBUD_BALANCE_ACTIVE, false)) return
                val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)
                if (state != BluetoothProfile.STATE_DISCONNECTED) return
                val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                val activeAddr = prefs.getString(PREF_EARBUD_BALANCE_ADDR, null)
                if (activeAddr.isNullOrEmpty() || device?.address.equals(activeAddr, ignoreCase = true)) {
                    Log.i(TAG, "Active A2DP device disconnected (${device?.address}); resetting earbud balance/mono")
                    clearSystemAudioBalance(context, forceZeroBalance = true)
                }
            }
            BluetoothA2dp.ACTION_ACTIVE_DEVICE_CHANGED -> {
                val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                val inSharing = runCatching {
                    OplusA2dpSharingManager.init(context)
                    OplusA2dpSharingManager.getInstance()?.inSharingMode() == true
                }.getOrDefault(false)
                if (device == null || inSharing) {
                    if (prefs.getBoolean(PREF_EARBUD_BALANCE_ACTIVE, false)) {
                        Log.i(TAG, "Active A2DP cleared or sharing active; resetting earbud balance/mono")
                        clearSystemAudioBalance(context, forceZeroBalance = true)
                    }
                    return
                }
                val propKey = "persist.bluetooth.a2dp_sharing.ch." +
                    device.address.replace(":", "").uppercase(Locale.ROOT)
                val mode = SystemProperties.getInt(propKey, CHANNEL_MODE_STEREO)
                    .coerceIn(CHANNEL_MODE_STEREO, CHANNEL_MODE_RIGHT_ONLY)
                if (mode != CHANNEL_MODE_STEREO) {
                    applySingleHeadsetBalance(context, device.address, mode)
                } else if (prefs.getBoolean(PREF_EARBUD_BALANCE_ACTIVE, false)) {
                    Log.i(TAG, "Switched active A2DP to stereo device (${device.address}); resetting earbud balance/mono")
                    clearSystemAudioBalance(context, forceZeroBalance = true)
                }
            }
        }
    }

    companion object {
        private const val TAG = "EarbudBalanceReset"

        const val PREF_EARBUD_BALANCE_ACTIVE = "earbud_balance_active"
        const val PREF_EARBUD_BALANCE_ADDR = "earbud_balance_addr"
        const val PREF_MASTER_MONO_BACKUP = "audio_share_master_mono_backup"

        fun applySingleHeadsetBalance(context: Context, deviceAddress: String, mode: Int) {
            val prefs = context.defaultPrefs()
            val balance = if (mode == CHANNEL_MODE_LEFT_ONLY) -1f else 1f
            try {
                if (!prefs.contains(PREF_MASTER_MONO_BACKUP)) {
                    val prevMono = Settings.System.getInt(context.contentResolver, Settings.System.MASTER_MONO, 0)
                    if (!prefs.edit().putInt(PREF_MASTER_MONO_BACKUP, prevMono).commit()) {
                        Log.w(TAG, "Failed to persist MASTER_MONO backup")
                        return
                    }
                }
                prefs.edit()
                    .putBoolean(PREF_EARBUD_BALANCE_ACTIVE, true)
                    .putString(PREF_EARBUD_BALANCE_ADDR, deviceAddress.uppercase(Locale.ROOT))
                    .commit()
                Settings.System.putInt(context.contentResolver, Settings.System.MASTER_MONO, 1)
                Settings.System.putFloat(context.contentResolver, Settings.System.MASTER_BALANCE, balance)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to apply single-headset balance/mono", t)
            }
        }

        fun clearSystemAudioBalance(context: Context, forceZeroBalance: Boolean) {
            val prefs = context.defaultPrefs()
            val overrideActive = prefs.getBoolean(PREF_EARBUD_BALANCE_ACTIVE, false)
            val hasMonoBackup = prefs.contains(PREF_MASTER_MONO_BACKUP)
            if (!forceZeroBalance && !overrideActive && !hasMonoBackup) return
            try {
                if (forceZeroBalance || overrideActive) {
                    Settings.System.putFloat(context.contentResolver, Settings.System.MASTER_BALANCE, 0f)
                    prefs.edit()
                        .putBoolean(PREF_EARBUD_BALANCE_ACTIVE, false)
                        .remove(PREF_EARBUD_BALANCE_ADDR)
                        .apply()
                }
                if (hasMonoBackup) {
                    val backup = prefs.getInt(PREF_MASTER_MONO_BACKUP, 0)
                    if (Settings.System.putInt(context.contentResolver, Settings.System.MASTER_MONO, backup)) {
                        prefs.edit().remove(PREF_MASTER_MONO_BACKUP).apply()
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to restore system audio balance/mono", t)
            }
        }
    }
}
