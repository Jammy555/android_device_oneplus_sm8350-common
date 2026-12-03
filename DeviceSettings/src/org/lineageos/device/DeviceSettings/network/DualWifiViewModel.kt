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

import android.app.Application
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
import org.lineageos.device.DeviceSettings.R
import org.lineageos.device.DeviceSettings.defaultPrefs

data class DualWifiUiState(
    val supported: Boolean = false,
    val enabled: Boolean = false,
    val chosenBackup: String = "",
    val fastSwitch: Boolean = true,
    val saveLocked: Boolean = false,
    val live: DualWifiState = DualWifiState(),
    val choices: List<DualWifiChoice> = emptyList(),
    val activityLog: List<String> = emptyList(),
)

class DualWifiViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx = app
    private val prefs = ctx.defaultPrefs()

    private val _state = MutableStateFlow(DualWifiUiState())
    val state: StateFlow<DualWifiUiState> = _state.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    init {
        refresh()
        viewModelScope.launch {
            DualWifiService.state.collect { live ->
                val effective = if (live.running) {
                    live
                } else {
                    withContext(Dispatchers.IO) { DualWifiService.snapshotState(ctx) }
                }
                _state.update { it.copy(live = effective) }
                refreshChoices()
            }
        }
        viewModelScope.launch {
            DualWifiService.activityLog.collect { entries ->
                _state.update { it.copy(activityLog = entries) }
            }
        }
    }

    fun onResume() {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val supported = withContext(Dispatchers.IO) { DualWifiService.isSupported(ctx) }
            val live = withContext(Dispatchers.IO) { DualWifiService.snapshotState(ctx) }
            val choices = withContext(Dispatchers.IO) { DualWifiService.choices(ctx) }
            _state.update {
                it.copy(
                    supported = supported,
                    enabled = prefs.getBoolean(DeviceKeys.DUAL_WIFI, false),
                    chosenBackup = prefs.getString(DeviceKeys.DUAL_WIFI_BACKUP, "").orEmpty(),
                    fastSwitch = prefs.getBoolean(DeviceKeys.DUAL_WIFI_FAST, true),
                    saveLocked = prefs.getBoolean(DeviceKeys.DUAL_WIFI_SAVE_LOCKED, false),
                    live = live,
                    choices = choices,
                    activityLog = DualWifiService.activityLog.value,
                )
            }
        }
    }

    private fun refreshChoices() {
        viewModelScope.launch {
            val choices = withContext(Dispatchers.IO) { DualWifiService.choices(ctx) }
            _state.update { it.copy(choices = choices) }
        }
    }

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(DeviceKeys.DUAL_WIFI, enabled).apply()
        _state.update { it.copy(enabled = enabled) }
        viewModelScope.launch(Dispatchers.IO) {
            val ok = DualWifiService.apply(ctx, user = true)
            if (!ok && enabled) {
                prefs.edit().putBoolean(DeviceKeys.DUAL_WIFI, false).apply()
                _state.update { it.copy(enabled = false) }
                _messages.trySend(ctx.getString(R.string.dual_wifi_apply_failed))
            }
        }
    }

    fun selectBackup(ssid: String) {
        if (ssid == _state.value.chosenBackup) return
        prefs.edit().putString(DeviceKeys.DUAL_WIFI_BACKUP, ssid).apply()
        _state.update { it.copy(chosenBackup = ssid) }
        if (_state.value.enabled) {
            viewModelScope.launch(Dispatchers.IO) {
                DualWifiService.apply(ctx, user = true)
            }
        }
    }

    fun setFastSwitch(enabled: Boolean) {
        prefs.edit().putBoolean(DeviceKeys.DUAL_WIFI_FAST, enabled).apply()
        _state.update { it.copy(fastSwitch = enabled) }
        if (_state.value.enabled) {
            viewModelScope.launch(Dispatchers.IO) {
                DualWifiService.apply(ctx, user = false)
            }
        }
    }

    fun setSaveLocked(enabled: Boolean) {
        prefs.edit().putBoolean(DeviceKeys.DUAL_WIFI_SAVE_LOCKED, enabled).apply()
        _state.update { it.copy(saveLocked = enabled) }
        if (_state.value.enabled) {
            viewModelScope.launch(Dispatchers.IO) {
                DualWifiService.apply(ctx, user = false)
            }
        }
    }
}

