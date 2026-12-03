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

package org.lineageos.device.DeviceSettings.ui.network

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.lineageos.device.DeviceSettings.R
import org.lineageos.device.DeviceSettings.network.DualWifiViewModel
import org.lineageos.device.DeviceSettings.ui.components.GroupCard
import org.lineageos.device.DeviceSettings.ui.components.GroupPosition
import org.lineageos.device.DeviceSettings.ui.components.NoteRow
import org.lineageos.device.DeviceSettings.ui.components.SettingsGroup
import org.lineageos.device.DeviceSettings.ui.components.SettingsScreen
import org.lineageos.device.DeviceSettings.ui.components.StaggerIn
import org.lineageos.device.DeviceSettings.ui.components.SwitchRow
import org.lineageos.device.DeviceSettings.ui.components.SymbolBadge
import org.lineageos.device.DeviceSettings.ui.components.ValuePill
import org.lineageos.device.DeviceSettings.ui.symbols.Symbol

@Composable
fun DualWifiScreen(
    vm: DualWifiViewModel,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s by vm.state.collectAsState()
    val live = s.live

    SettingsScreen(
        title = stringResource(R.string.dual_wifi_title),
        onBack = onBack,
        snackbarHostState = snackbarHostState,
        modifier = modifier,
    ) {
        item(key = "master") {
            StaggerIn(0) {
                SettingsGroup(title = null) {
                    item("use_dual_wifi") { p ->
                        SwitchRow(
                            position = p,
                            symbol = Symbol.WIFI,
                            title = stringResource(R.string.dual_wifi_use),
                            summary = stringResource(R.string.dual_wifi_summary),
                            checked = s.enabled,
                            onCheckedChange = vm::setEnabled,
                            enabled = s.supported,
                        )
                    }
                }
            }
        }

        item(key = "connections") {
            StaggerIn(1) {
                SettingsGroup(
                    stringResource(R.string.dual_wifi_connections),
                    Modifier.animateContentSize(),
                ) {
                    item("main_wifi") { p ->
                        val active = live.main != null && !live.onBackup
                        val badge = when {
                            live.main == null -> null
                            live.onBackup -> stringResource(R.string.dual_wifi_state_standby)
                            else -> stringResource(R.string.dual_wifi_state_in_use)
                        }
                        ConnectionRow(
                            position = p,
                            symbol = Symbol.WIFI,
                            active = active,
                            label = stringResource(R.string.dual_wifi_main),
                            networkName = live.main ?: stringResource(R.string.dual_wifi_not_connected),
                            detail = live.mainDetail,
                            pillText = badge,
                        )
                    }
                    item("backup_wifi") { p ->
                        val backupHint = when {
                            !s.enabled -> stringResource(R.string.dual_wifi_hint_off)
                            live.paused -> stringResource(R.string.dual_wifi_hint_paused)
                            live.backup == null -> stringResource(R.string.dual_wifi_hint_searching)
                            else -> live.backupDetail
                        }
                        val badge = when {
                            live.backup == null -> null
                            live.onBackup -> stringResource(R.string.dual_wifi_state_in_use)
                            else -> stringResource(R.string.dual_wifi_state_ready)
                        }
                        ConnectionRow(
                            position = p,
                            symbol = Symbol.ROUTER,
                            active = live.backup != null,
                            label = stringResource(R.string.dual_wifi_backup),
                            networkName = live.backup ?: stringResource(R.string.dual_wifi_none),
                            detail = backupHint,
                            pillText = badge,
                        )
                    }
                }
            }
        }

        item(key = "backup_network") {
            StaggerIn(2) {
                SettingsGroup(
                    stringResource(R.string.dual_wifi_backup_network),
                    Modifier.animateContentSize(),
                ) {
                    item("backup_auto") { p ->
                        BackupChoiceRow(
                            position = p,
                            title = stringResource(R.string.dual_wifi_auto),
                            summary = stringResource(R.string.dual_wifi_auto_summary),
                            selected = s.chosenBackup.isEmpty(),
                            enabled = true,
                            onClick = { vm.selectBackup("") },
                        )
                    }
                    for (choice in s.choices) {
                        val isSelected = s.chosenBackup == choice.ssid
                        val canPick = choice.unavailable == null || isSelected
                        item("choice_${choice.ssid}") { p ->
                            BackupChoiceRow(
                                position = p,
                                title = choice.ssid,
                                summary = choice.unavailable,
                                selected = isSelected,
                                enabled = canPick,
                                onClick = { vm.selectBackup(choice.ssid) },
                            )
                        }
                    }
                    item("backup_hint") { p ->
                        NoteRow(p, stringResource(R.string.dual_wifi_backup_hint))
                    }
                }
            }
        }

        item(key = "options") {
            StaggerIn(3) {
                SettingsGroup(stringResource(R.string.dual_wifi_options)) {
                    item("fast_switch") { p ->
                        SwitchRow(
                            position = p,
                            symbol = Symbol.BOLT,
                            title = stringResource(R.string.dual_wifi_fast_title),
                            summary = stringResource(R.string.dual_wifi_fast_summary),
                            checked = s.fastSwitch,
                            onCheckedChange = vm::setFastSwitch,
                        )
                    }
                    item("save_locked") { p ->
                        SwitchRow(
                            position = p,
                            symbol = Symbol.BATTERY_SAVER,
                            title = stringResource(R.string.dual_wifi_save_title),
                            summary = stringResource(R.string.dual_wifi_save_summary),
                            checked = s.saveLocked,
                            onCheckedChange = vm::setSaveLocked,
                        )
                    }
                }
            }
        }

        item(key = "activity") {
            StaggerIn(4) {
                SettingsGroup(
                    stringResource(R.string.dual_wifi_activity),
                    Modifier.animateContentSize(),
                ) {
                    if (s.activityLog.isEmpty()) {
                        item("activity_empty") { p ->
                            NoteRow(p, stringResource(R.string.dual_wifi_activity_empty))
                        }
                    } else {
                        s.activityLog.forEachIndexed { idx, entry ->
                            item("log_$idx") { p ->
                                GroupCard(p, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                                    Text(
                                        text = entry,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 10.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionRow(
    position: GroupPosition,
    symbol: String,
    active: Boolean,
    label: String,
    networkName: String,
    detail: String?,
    pillText: String?,
) {
    GroupCard(position) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SymbolBadge(symbol, active = active)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = networkName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!detail.isNullOrEmpty()) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (!pillText.isNullOrEmpty()) {
                ValuePill(pillText)
            }
        }
    }
}

@Composable
private fun BackupChoiceRow(
    position: GroupPosition,
    title: String,
    summary: String?,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    GroupCard(
        position = position,
        onClick = onClick,
        enabled = enabled,
        role = Role.RadioButton,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RadioButton(
                selected = selected,
                onClick = null,
                enabled = enabled,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!summary.isNullOrEmpty()) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (enabled) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        },
                    )
                }
            }
        }
    }
}

