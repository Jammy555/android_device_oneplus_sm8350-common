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

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.util.Log
import java.util.concurrent.Executors
import org.lineageos.device.DeviceSettings.audioshare.SeparateAppSoundManager
import org.lineageos.device.DeviceSettings.bluetooth.CodecLockService
import org.lineageos.device.DeviceSettings.dock.SmartDockService
import org.lineageos.device.DeviceSettings.network.DualWifiService
import org.lineageos.device.DeviceSettings.network.NetworkBandsRestore

/** Persistent process entry point: re-arms hardware & automation on process restart after a crash. */
class DeviceSettingsApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Startup.restoreAll(this, async = true)
    }
}

class Startup : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != Intent.ACTION_BOOT_COMPLETED &&
            action != ACTION_INITIALIZE
        ) return

        Log.i(TAG, "Startup broadcast received: $action")
        val pending = goAsync()
        executor.execute {
            try {
                restoreNow(context)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to restore hardware settings during startup", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "DeviceSettingsStartup"
        private const val ACTION_INITIALIZE = "lineageos.intent.action.INITIALIZE_LINEAGE_HARDWARE"
        private val executor = Executors.newSingleThreadExecutor()

        @JvmStatic
        fun restoreAll(context: Context, async: Boolean) {
            val appCtx = context.applicationContext
            if (!async) {
                restoreNow(appCtx)
                return
            }
            executor.execute {
                try {
                    restoreNow(appCtx)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to restore hardware settings in process init", e)
                }
            }
        }

        private fun restoreNow(context: Context) {
            DeviceRestore.restoreFastCharge(context)
            NetworkBandsRestore.restoreNrModeSettings(context)

            val userManager = context.getSystemService(UserManager::class.java)
            if (userManager == null || userManager.isUserUnlocked) {
                DisplayAutomationService.init(context)
                SmartDockService.restoreState(context)
                if (SeparateAppSoundManager.isEnabled(context)) {
                    SeparateAppSoundManager.getInstance(context).updateRouting()
                }
                DualWifiService.apply(context)
                CodecLockService.sync(context)
            }
        }
    }
}
