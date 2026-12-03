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

package org.lineageos.device.DeviceSettings.network

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import java.util.concurrent.Executors
import org.lineageos.device.DeviceSettings.DeviceKeys
import org.lineageos.device.DeviceSettings.R
import org.lineageos.device.DeviceSettings.defaultPrefs

/**
 * Dual Wi-Fi Quick Settings tile: tap toggles Dual Wi-Fi, long-press opens [DualWifiActivity]
 * (via `ACTION_QS_TILE_PREFERENCES`). Subtitle tracks live backup connection state.
 */
class DualWifiTileService : TileService() {

    override fun onStartListening() {
        update()
    }

    override fun onClick() {
        if (!DualWifiService.isSupported(this)) {
            update()
            return
        }
        val next = !DualWifiService.isEnabled(this)
        defaultPrefs().edit().putBoolean(DeviceKeys.DUAL_WIFI, next).apply()
        update()
        val appCtx = applicationContext
        toggleExecutor.execute { DualWifiService.apply(appCtx, user = true) }
    }

    private fun update() {
        val tile = qsTile ?: return
        if (!DualWifiService.isSupported(this)) {
            tile.state = Tile.STATE_UNAVAILABLE
            tile.subtitle = getString(R.string.dual_wifi_tile_off)
            tile.updateTile()
            return
        }
        val on = DualWifiService.isEnabled(this)
        val s = DualWifiService.state.value
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = when {
            !on -> getString(R.string.dual_wifi_tile_off)
            s.onBackup -> getString(R.string.dual_wifi_tile_using_backup)
            s.paused -> getString(R.string.dual_wifi_tile_paused)
            s.backup != null -> getString(R.string.dual_wifi_tile_backup_ready)
            else -> getString(R.string.dual_wifi_tile_no_backup)
        }
        tile.updateTile()
    }

    private companion object {
        val toggleExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "DualWifiTileToggle").apply { isDaemon = true }
        }
    }
}

