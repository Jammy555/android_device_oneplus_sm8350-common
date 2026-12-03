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
@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package org.lineageos.device.DeviceSettings.ui.audioshare

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.lineageos.device.DeviceSettings.DeviceKeys
import org.lineageos.device.DeviceSettings.R
import org.lineageos.device.DeviceSettings.audioshare.AudioShareUiState
import org.lineageos.device.DeviceSettings.audioshare.AudioShareViewModel
import org.lineageos.device.DeviceSettings.audioshare.CHANNEL_MODE_LEFT_ONLY
import org.lineageos.device.DeviceSettings.audioshare.CHANNEL_MODE_RIGHT_ONLY
import org.lineageos.device.DeviceSettings.audioshare.CHANNEL_MODE_STEREO
import org.lineageos.device.DeviceSettings.audioshare.EngineInfo
import org.lineageos.device.DeviceSettings.audioshare.HeadsetUi
import org.lineageos.device.DeviceSettings.ui.components.Choice
import org.lineageos.device.DeviceSettings.ui.components.ChoiceSheet
import org.lineageos.device.DeviceSettings.ui.components.CodecPill
import org.lineageos.device.DeviceSettings.ui.components.GroupCard
import org.lineageos.device.DeviceSettings.ui.components.GroupPosition
import org.lineageos.device.DeviceSettings.ui.components.MorphBadge
import org.lineageos.device.DeviceSettings.ui.components.NavRow
import org.lineageos.device.DeviceSettings.ui.components.NoteRow
import org.lineageos.device.DeviceSettings.ui.components.SettingsGroup
import org.lineageos.device.DeviceSettings.ui.components.SettingsScreen
import org.lineageos.device.DeviceSettings.ui.components.StaggerIn
import org.lineageos.device.DeviceSettings.ui.components.SwapRow
import org.lineageos.device.DeviceSettings.ui.components.SwitchRow
import org.lineageos.device.DeviceSettings.ui.components.ValueSliderRow
import org.lineageos.device.DeviceSettings.ui.symbols.AnimatedSymbol
import org.lineageos.device.DeviceSettings.ui.symbols.Symbol
import org.lineageos.device.DeviceSettings.ui.symbols.SymbolIcon
import org.lineageos.device.DeviceSettings.ui.theme.Motion

private enum class Pick { Primary, Secondary, Codec, LipsyncMode }

@Composable
fun AudioShareScreen(
    vm: AudioShareViewModel,
    snackbarHostState: SnackbarHostState,
    onOpenSeparateAppSound: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s by vm.state.collectAsState()
    var pick by remember { mutableStateOf<Pick?>(null) }
    var showLhdcInfo by remember { mutableStateOf(false) }

    val subtitle = stringResource(
        when {
            !s.btOn -> R.string.audio_share_subtitle_bt_off
            s.sharing -> R.string.audio_share_subtitle_active
            s.starting -> R.string.audio_share_status_starting_title
            s.masterOn -> R.string.audio_share_status_idle_title
            else -> R.string.audio_share_subtitle_off
        }
    )
    val master = s.masterOn
    val ready = s.sharingReady && !s.starting && !s.stopping
    val lipsyncReady = ready && s.connected.isNotEmpty()
    val bothHeadsets = s.primary != null && s.secondary != null

    SettingsScreen(
        title = stringResource(R.string.audio_share_title),
        subtitle = subtitle,
        onBack = onBack,
        snackbarHostState = snackbarHostState,
        modifier = modifier,
    ) {
        item(key = "hero") {
            StaggerIn(0) { SharingHero(s, ready && bothHeadsets, vm::toggleSharing) }
        }

        if (!s.btOn) {
            item(key = "bt-off") {
                SettingsGroup { item("bt-off-note") { p -> NoteRow(p, stringResource(R.string.audio_share_bt_off_hint)) } }
            }
        }

        item(key = "master") {
            StaggerIn(1) {
                SettingsGroup {
                    item("audio_share_master_switch") { p ->
                        SwitchRow(
                            p, Symbol.GRAPHIC_EQ, stringResource(R.string.audio_share_enable),
                            stringResource(R.string.audio_share_enable_summary),
                            master, vm::setMaster, enabled = s.btOn && !s.offloadSwitching,
                        )
                    }
                }
            }
        }

        item(key = "devices") {
            StaggerIn(2) {
                SettingsGroup(stringResource(R.string.audio_share_devices_category), Modifier.animateContentSize()) {
                    item("primary_device_info") { p ->
                        HeadsetControls(
                            position = p,
                            title = stringResource(R.string.audio_share_primary_device),
                            headset = s.primary,
                            fallback = stringResource(R.string.audio_share_no_primary_device),
                            percent = s.primaryPercent,
                            canSelect = ready,
                            canAdjust = ready && s.primary != null,
                            canAdjustBuds = s.btOn && s.primary != null && !s.starting && !s.stopping,
                            earbudHint = null,
                            resetKey = s.resetTick,
                            onVolume = vm::setPrimaryVolume,
                            onToggleEarbud = { left -> vm.toggleEarbud(main = true, leftBud = left) },
                            onResetStereo = { vm.setChannelMode(main = true, mode = CHANNEL_MODE_STEREO) },
                            onSelect = { if (vm.onPrimaryClicked()) pick = Pick.Primary },
                        )
                    }
                    item("secondary_device_select") { p ->
                        val secBudsReady = ready && s.sharing && s.secondary != null
                        HeadsetControls(
                            position = p,
                            title = stringResource(R.string.audio_share_secondary_device),
                            headset = s.secondary,
                            fallback = stringResource(R.string.audio_share_secondary_device_summary),
                            percent = s.secondaryPercent,
                            canSelect = ready && !s.sharing && s.candidates.isNotEmpty(),
                            canAdjust = ready && s.sharing,
                            canAdjustBuds = secBudsReady,
                            earbudHint = if (s.secondary != null && !secBudsReady) {
                                stringResource(R.string.audio_share_earbud_sharing_hint)
                            } else null,
                            resetKey = s.resetTick,
                            onVolume = vm::setSecondaryVolume,
                            onToggleEarbud = { left -> vm.toggleEarbud(main = false, leftBud = left) },
                            onResetStereo = { vm.setChannelMode(main = false, mode = CHANNEL_MODE_STEREO) },
                            onSelect = { pick = Pick.Secondary },
                        )
                    }
                    item("audio_share_swap_roles") { p ->
                        SwapRow(
                            p, stringResource(R.string.audio_share_swap_roles),
                            stringResource(R.string.audio_share_swap_roles_summary),
                            enabled = ready && bothHeadsets, onClick = vm::swapRoles,
                        )
                    }
                }
            }
        }

        item(key = "volume") {
            StaggerIn(3) {
                SettingsGroup(stringResource(R.string.audio_share_volume_category)) {
                    item("audio_share_sync_volumes") { p ->
                        SwitchRow(
                            p, Symbol.LINK, stringResource(R.string.audio_share_sync_volumes),
                            stringResource(R.string.audio_share_sync_volumes_summary),
                            s.syncVolumes, vm::setSyncVolumes, enabled = ready && s.sharing,
                        )
                    }
                }
            }
        }

        item(key = "lipsync") {
            StaggerIn(4) {
                SettingsGroup(stringResource(R.string.audio_share_lipsync_category), Modifier.animateContentSize()) {
                    item("audio_share_lipsync") { p ->
                        SwitchRow(
                            p, Symbol.SYNC, stringResource(R.string.audio_share_lipsync_title),
                            stringResource(R.string.audio_share_lipsync_summary),
                            s.lipsyncOn, vm::setLipsync, enabled = lipsyncReady,
                        )
                    }
                    item("audio_share_lipsync_mode") { p ->
                        NavRow(
                            p, Symbol.TUNE, stringResource(R.string.audio_share_lipsync_mode_title),
                            s.lipsyncModeLabel + "\n" + s.lipsyncDetail,
                            onClick = { pick = Pick.LipsyncMode }, enabled = lipsyncReady && s.lipsyncOn,
                        )
                    }
                    if (s.lipsyncOn && s.primary != null) {
                        item("audio_share_adj_main") { p ->
                            ValueSliderRow(
                                p, Symbol.TIMER,
                                stringResource(R.string.audio_share_adj_title, s.primary!!.name),
                                "${s.adjMain} ms", s.adjMain, 300,
                                enabled = lipsyncReady, onValueChange = { vm.setAdjust(true, it) },
                                resetKey = s.resetTick, hapticEvery = 50,
                            )
                        }
                    }
                    if (s.lipsyncOn && s.secondary != null) {
                        item("audio_share_adj_second") { p ->
                            ValueSliderRow(
                                p, Symbol.TIMER,
                                stringResource(R.string.audio_share_adj_title, s.secondary!!.name),
                                "${s.adjSecond} ms", s.adjSecond, 300,
                                enabled = lipsyncReady, onValueChange = { vm.setAdjust(false, it) },
                                resetKey = s.resetTick, hapticEvery = 50,
                            )
                        }
                    }
                }
            }
        }

        item(key = "sound") {
            StaggerIn(5) {
                SettingsGroup(stringResource(R.string.audio_share_sound_category)) {
                    item("audio_share_codec") { p ->
                        NavRow(
                            p, Symbol.MEMORY, stringResource(R.string.audio_share_codec_title),
                            listOfNotNull(s.codecChoiceLabel, s.codecResult).joinToString("\n"),
                            onClick = { pick = Pick.Codec }, enabled = master,
                        )
                    }
                    if (s.lhdcSoftwareActive) {
                        item("audio_share_lhdc_sw_info") { p ->
                            NavRow(
                                p, Symbol.INFO, stringResource(R.string.audio_share_lhdc_sw_banner_title),
                                stringResource(R.string.audio_share_lhdc_sw_banner_summary),
                                onClick = { showLhdcInfo = true },
                                highlighted = true,
                            )
                        }
                    }
                    item("separate_app_sound_pref") { p ->
                        NavRow(
                            p, Symbol.APPS, stringResource(R.string.separate_app_sound_title),
                            stringResource(R.string.separate_app_sound_summary),
                            onClick = onOpenSeparateAppSound, enabled = ready,
                        )
                    }
                    item(DeviceKeys.APTX_LOW_LATENCY) { p ->
                        SwitchRow(
                            p, Symbol.GRAPHIC_EQ, stringResource(R.string.aptx_adaptive_low_latency_title),
                            stringResource(R.string.aptx_adaptive_low_latency_summary),
                            s.aptxLowLatency, vm::setAptxLowLatency, enabled = s.aptxAvailable,
                        )
                    }
                    item(DeviceKeys.BT_CODEC_LOCK) { p ->
                        SwitchRow(
                            p, Symbol.BLUETOOTH_AUDIO, stringResource(R.string.bt_codec_lock_title),
                            stringResource(R.string.bt_codec_lock_summary),
                            s.btCodecLockEnabled, vm::setBtCodecLock,
                        )
                    }
                }
            }
        }

        item(key = "advanced") {
            StaggerIn(6) {
                SettingsGroup(stringResource(R.string.audio_share_hardware_category)) {
                    item("bluetooth_a2dp_hw_offload") { p ->
                        SwitchRow(
                            p, Symbol.DEVELOPER_BOARD, stringResource(R.string.bluetooth_a2dp_hw_offload_title),
                            stringResource(
                                if (s.offloadOn) R.string.bluetooth_a2dp_hw_offload_summary_on
                                else R.string.bluetooth_a2dp_hw_offload_summary_off
                            ),
                            s.offloadOn, vm::setHardwareOffload, enabled = s.btOn && !s.offloadSwitching,
                        )
                    }
                    item("hardware_engine_info") { p -> EngineCard(p, s.engine, s.offloadSwitching) }
                    item("audio_share_info") { p -> NoteRow(p, stringResource(R.string.audio_share_desc_info)) }
                }
            }
        }
    }

    when (pick) {
        Pick.Primary -> ChoiceSheet(
            title = stringResource(R.string.audio_share_primary_device),
            choices = s.connected.map { Choice(it.address, "${it.name} (${it.address})") },
            selected = s.primary?.address,
            onSelect = { pick = null; vm.selectPrimary(it) },
            onDismiss = { pick = null },
        )
        Pick.Secondary -> {
            val suffix = stringResource(R.string.audio_share_connected_suffix)
            ChoiceSheet(
                title = stringResource(R.string.audio_share_pick_secondary),
                choices = s.candidates.map { Choice(it.address, deviceLine(it) + " ($suffix)") },
                selected = s.secondary?.address,
                onSelect = { pick = null; vm.selectSecondary(it) },
                onDismiss = { pick = null },
            )
        }
        Pick.Codec -> {
            val entries = stringArrayResource(R.array.audio_share_codec_entries)
            val values = stringArrayResource(R.array.audio_share_codec_values)
            ChoiceSheet(
                title = stringResource(R.string.audio_share_pick_codec),
                choices = values.mapIndexed { i, v -> Choice(v, entries.getOrElse(i) { v }) },
                selected = s.codecChoice,
                onSelect = { pick = null; vm.setSharingCodec(it) },
                onDismiss = { pick = null },
            )
        }
        Pick.LipsyncMode -> {
            val entries = stringArrayResource(R.array.audio_share_lipsync_mode_entries)
            val values = stringArrayResource(R.array.audio_share_lipsync_mode_values)
            ChoiceSheet(
                title = stringResource(R.string.audio_share_pick_lipsync_mode),
                choices = values.mapIndexed { i, v -> Choice(v, entries.getOrElse(i) { v }) },
                selected = s.lipsyncMode,
                onSelect = { pick = null; vm.setLipsyncMode(it) },
                onDismiss = { pick = null },
            )
        }
        null -> Unit
    }

    if (showLhdcInfo) {
        AlertDialog(
            onDismissRequest = { showLhdcInfo = false },
            title = { Text(stringResource(R.string.audio_share_lhdc_sw_dialog_title)) },
            text = { Text(stringResource(R.string.audio_share_lhdc_sw_dialog_body)) },
            confirmButton = {
                TextButton(onClick = { showLhdcInfo = false }) {
                    Text(stringResource(android.R.string.ok))
                }
            },
        )
    }
}

/** Controls stay with their headset, and state comes from accepted volume feedback. */
@Composable
private fun HeadsetControls(
    position: GroupPosition,
    title: String,
    headset: HeadsetUi?,
    fallback: String,
    percent: Int,
    canSelect: Boolean,
    canAdjust: Boolean,
    canAdjustBuds: Boolean,
    earbudHint: String?,
    resetKey: Int,
    onVolume: (Int) -> Unit,
    onToggleEarbud: (Boolean) -> Unit,
    onResetStereo: () -> Unit,
    onSelect: () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var restoreVolume by rememberSaveable(headset?.address) { mutableIntStateOf(50) }
    Column(Modifier.animateContentSize()) {
        NavRow(
            position, Symbol.HEADPHONES, title, deviceSummary(headset, fallback),
            onClick = { expanded = !expanded }, expanded = expanded,
        )
        AnimatedVisibility(expanded) {
            Column(
                Modifier.padding(top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                GroupCard(GroupPosition.Middle) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        TextButton(onClick = onSelect, enabled = canSelect, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.audio_share_change_device))
                        }
                        FilledTonalIconToggleButton(
                            checked = percent == 0, enabled = canAdjust,
                            onCheckedChange = { mute ->
                                if (mute) { restoreVolume = percent; onVolume(0) }
                                else onVolume(restoreVolume.coerceIn(1, 100))
                            },
                        ) {
                            AnimatedSymbol(
                                if (percent == 0) Symbol.VOLUME_OFF else Symbol.VOLUME_UP,
                                active = percent == 0,
                                contentDescription = stringResource(
                                    if (percent == 0) R.string.audio_share_unmute else R.string.audio_share_mute),
                            )
                        }
                    }
                }
                ValueSliderRow(
                    if (headset != null) GroupPosition.Middle else GroupPosition.Last,
                    if (percent == 0) Symbol.VOLUME_OFF else Symbol.VOLUME_UP,
                    stringResource(R.string.audio_share_volume_category), "$percent%", percent, 100,
                    enabled = canAdjust, onValueChange = onVolume, resetKey = resetKey,
                )
                if (headset != null) {
                    EarbudBalanceSection(
                        position = GroupPosition.Last,
                        headset = headset,
                        enabled = canAdjustBuds,
                        inactiveHint = earbudHint,
                        onToggleLeft = { onToggleEarbud(true) },
                        onToggleRight = { onToggleEarbud(false) },
                        onResetStereo = onResetStereo,
                    )
                }
            }
        }
    }
}

/** M3E Left/Right earbud mute + mono downmix controls and per-bud BMS battery readout. */
@Composable
private fun EarbudBalanceSection(
    position: GroupPosition,
    headset: HeadsetUi,
    enabled: Boolean,
    inactiveHint: String?,
    onToggleLeft: () -> Unit,
    onToggleRight: () -> Unit,
    onResetStereo: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val mode = headset.channelMode
    val leftActive = mode != CHANNEL_MODE_RIGHT_ONLY
    val rightActive = mode != CHANNEL_MODE_LEFT_ONLY
    val isMono = mode != CHANNEL_MODE_STEREO

    GroupCard(position) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.audio_share_earbuds_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSurface,
                )
                headset.caseBattery?.let { casePct ->
                    CaseBatteryPill(percent = casePct, charging = headset.caseCharging)
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                EarbudCard(
                    isLeft = true,
                    active = leftActive,
                    solo = mode == CHANNEL_MODE_LEFT_ONLY,
                    battery = headset.leftBattery,
                    charging = headset.leftCharging,
                    enabled = enabled,
                    onClick = onToggleLeft,
                    modifier = Modifier.weight(1f),
                )
                EarbudCard(
                    isLeft = false,
                    active = rightActive,
                    solo = mode == CHANNEL_MODE_RIGHT_ONLY,
                    battery = headset.rightBattery,
                    charging = headset.rightCharging,
                    enabled = enabled,
                    onClick = onToggleRight,
                    modifier = Modifier.weight(1f),
                )
            }

            AnimatedVisibility(
                visible = isMono,
                enter = expandVertically(Motion.spatial()) + fadeIn(Motion.effects()),
                exit = shrinkVertically(Motion.spatial()) + fadeOut(Motion.effects()),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(scheme.secondaryContainer)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SymbolIcon(
                        Symbol.HEARING,
                        size = 18.dp,
                        tint = scheme.onSecondaryContainer,
                    )
                    Text(
                        text = stringResource(
                            if (mode == CHANNEL_MODE_LEFT_ONLY) R.string.audio_share_mono_on_left
                            else R.string.audio_share_mono_on_right
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        color = scheme.onSecondaryContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    val resetInteraction = remember { MutableInteractionSource() }
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(scheme.surfaceContainerLowest)
                            .clickable(
                                interactionSource = resetInteraction,
                                indication = LocalIndication.current,
                                enabled = enabled,
                                role = Role.Button,
                                onClick = onResetStereo,
                            )
                            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.audio_share_reset_stereo),
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.primary,
                            maxLines = 1,
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = !enabled && !inactiveHint.isNullOrEmpty(),
                enter = expandVertically(Motion.spatial()) + fadeIn(Motion.effects()),
                exit = shrinkVertically(Motion.spatial()) + fadeOut(Motion.effects()),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SymbolIcon(Symbol.INFO, size = 16.dp, tint = scheme.onSurfaceVariant)
                    Text(
                        text = inactiveHint.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun CaseBatteryPill(percent: Int, charging: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(scheme.surfaceContainerHighest)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (charging) {
            SymbolIcon(Symbol.BOLT, size = 14.dp, tint = scheme.tertiary)
        } else {
            SymbolIcon(
                Symbol.BATTERY_SAVER,
                size = 14.dp,
                tint = if (percent <= 20) scheme.error else scheme.onSurfaceVariant,
            )
        }
        Text(
            text = stringResource(R.string.audio_share_earbud_case, percent),
            style = MaterialTheme.typography.labelMedium,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun EarbudCard(
    isLeft: Boolean,
    active: Boolean,
    solo: Boolean,
    battery: Int?,
    charging: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    val corner by animateDpAsState(
        targetValue = when {
            pressed -> 14.dp
            active -> 26.dp
            else -> 16.dp
        },
        animationSpec = Motion.spatialFast(),
        label = "budCorner",
    )
    val container by animateColorAsState(
        targetValue = if (active) scheme.primaryContainer else scheme.surfaceContainerHighest,
        animationSpec = Motion.effects(),
        label = "budBg",
    )
    val content by animateColorAsState(
        targetValue = if (active) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
        animationSpec = Motion.effects(),
        label = "budFg",
    )
    val iconScale by animateFloatAsState(
        targetValue = if (active) 1f else 0.92f,
        animationSpec = Motion.spatial(),
        label = "budScale",
    )

    val title = stringResource(if (isLeft) R.string.audio_share_earbud_left else R.string.audio_share_earbud_right)
    val statusText = stringResource(
        when {
            !active -> R.string.audio_share_earbud_muted
            solo -> R.string.audio_share_earbud_mono
            else -> R.string.audio_share_earbud_active
        }
    )

    Column(
        modifier
            .clip(RoundedCornerShape(corner.coerceAtLeast(0.dp)))
            .background(container)
            .semantics(mergeDescendants = true) {
                stateDescription = if (battery != null) "$statusText, $battery%" else statusText
            }
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .graphicsLayer { alpha = if (enabled) 1f else 0.58f }
            .padding(horizontal = 12.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        EarbudArtwork(
            isLeft = isLeft,
            active = active,
            animateWaves = active && enabled,
            tint = content,
            accent = scheme.primary,
            slashColor = scheme.error,
            containerColor = container,
            modifier = Modifier
                .size(width = 56.dp, height = 44.dp)
                .graphicsLayer {
                    scaleX = iconScale
                    scaleY = iconScale
                },
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = content,
                maxLines = 1,
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelMedium,
                color = content.copy(alpha = if (active) 0.82f else 0.72f),
                maxLines = 1,
            )
        }
        if (battery != null) {
            EarbudBatteryMeter(
                percent = battery,
                charging = charging,
                active = active,
                contentColor = content,
            )
        }
    }
}

@Composable
private fun EarbudBatteryMeter(
    percent: Int,
    charging: Boolean,
    active: Boolean,
    contentColor: Color,
) {
    val scheme = MaterialTheme.colorScheme
    val clamped = percent.coerceIn(0, 100)
    val fillFraction by animateFloatAsState(
        targetValue = clamped / 100f,
        animationSpec = Motion.spatial(),
        label = "budBatteryFill",
    )
    val fillColor by animateColorAsState(
        targetValue = when {
            clamped <= 20 && !charging -> scheme.error
            charging -> scheme.tertiary
            active -> scheme.primary
            else -> scheme.onSurfaceVariant
        },
        animationSpec = Motion.effects(),
        label = "budBatteryColor",
    )
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (charging) {
                SymbolIcon(Symbol.BOLT, size = 14.dp, tint = scheme.tertiary)
            }
            Text(
                text = "$clamped%",
                style = MaterialTheme.typography.labelSmall,
                color = contentColor,
                maxLines = 1,
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(50))
                .background(contentColor.copy(alpha = 0.16f)),
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(fillFraction.coerceIn(0f, 1f))
                    .clip(RoundedCornerShape(50))
                    .background(fillColor),
            )
        }
    }
}

/** Mirrored Left/Right wireless stem earbud drawn on Canvas with acoustic waves or mute slash. */
@Composable
private fun EarbudArtwork(
    isLeft: Boolean,
    active: Boolean,
    animateWaves: Boolean,
    tint: Color,
    accent: Color,
    slashColor: Color,
    containerColor: Color,
    modifier: Modifier = Modifier,
) {
    val bodyAlpha by animateFloatAsState(
        targetValue = if (active) 1f else 0.48f,
        animationSpec = Motion.effects(),
        label = "earbudAlpha",
    )
    val waveAlpha by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = Motion.effects(),
        label = "earbudWaveAlpha",
    )
    val slashProgress by animateFloatAsState(
        targetValue = if (active) 0f else 1f,
        animationSpec = Motion.spatial(),
        label = "earbudSlash",
    )
    val wavePulse = if (animateWaves) {
        val loop = rememberInfiniteTransition(label = "earbudWaveLoop")
        val pulse by loop.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(1400, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "earbudWavePulse",
        )
        pulse
    } else 0.5f

    Canvas(modifier) {
        val w = size.width
        val h = size.height
        fun mx(frac: Float): Float = if (isLeft) w * frac else w * (1f - frac)

        val bodyColor = tint.copy(alpha = bodyAlpha)
        val tipColor = tint.copy(alpha = bodyAlpha * 0.85f)
        val detailColor = containerColor.copy(alpha = 0.55f)

        // Tapered wireless earbud stem
        val stemW = w * 0.15f
        val stemH = h * 0.52f
        val stemCx = mx(0.67f)
        drawRoundRect(
            color = bodyColor,
            topLeft = Offset(stemCx - stemW / 2f, h * 0.35f),
            size = Size(stemW, stemH),
            cornerRadius = CornerRadius(stemW / 2f, stemW / 2f),
        )
        // Subtle stem touch strip accent
        drawLine(
            color = detailColor,
            start = Offset(stemCx, h * 0.53f),
            end = Offset(stemCx, h * 0.75f),
            strokeWidth = stemW * 0.28f,
            cap = StrokeCap.Round,
        )

        // Rounded acoustic chamber head
        val headCenter = Offset(mx(0.55f), h * 0.34f)
        val headR = h * 0.22f
        drawCircle(color = bodyColor, radius = headR, center = headCenter)

        // Nozzle neck + angled silicone ear-tip
        drawLine(
            color = bodyColor,
            start = Offset(mx(0.46f), h * 0.34f),
            end = Offset(mx(0.36f), h * 0.33f),
            strokeWidth = h * 0.20f,
            cap = StrokeCap.Round,
        )
        val tipW = w * 0.11f
        val tipH = h * 0.28f
        val tipCx = mx(0.32f)
        drawOval(
            color = tipColor,
            topLeft = Offset(tipCx - tipW / 2f, h * 0.33f - tipH / 2f),
            size = Size(tipW, tipH),
        )

        // Acoustic vent dot
        drawCircle(
            color = detailColor,
            radius = h * 0.052f,
            center = Offset(mx(0.58f), h * 0.31f),
        )

        // Animated concentric acoustic wave arcs radiating from the ear-tip when active
        if (waveAlpha > 0.01f) {
            val waveOrigin = Offset(mx(0.30f), h * 0.33f)
            val startAngle = if (isLeft) 140f else -40f
            val sweepAngle = 80f
            val stroke = Stroke(width = h * 0.062f, cap = StrokeCap.Round)

            val r1 = h * (0.17f + 0.035f * wavePulse)
            drawArc(
                color = accent.copy(alpha = (waveAlpha * (0.55f + 0.38f * wavePulse)).coerceIn(0f, 1f)),
                startAngle = startAngle,
                sweepAngle = sweepAngle,
                useCenter = false,
                topLeft = Offset(waveOrigin.x - r1, waveOrigin.y - r1),
                size = Size(r1 * 2f, r1 * 2f),
                style = stroke,
            )

            val r2 = h * (0.29f + 0.045f * wavePulse)
            drawArc(
                color = accent.copy(alpha = (waveAlpha * (0.26f + 0.42f * (1f - wavePulse))).coerceIn(0f, 1f)),
                startAngle = startAngle,
                sweepAngle = sweepAngle,
                useCenter = false,
                topLeft = Offset(waveOrigin.x - r2, waveOrigin.y - r2),
                size = Size(r2 * 2f, r2 * 2f),
                style = stroke,
            )
        }

        // Animated diagonal mute slash when muted
        if (slashProgress > 0.01f) {
            val p = slashProgress.coerceIn(0f, 1f)
            val start = Offset(w * 0.22f, h * 0.14f)
            val target = Offset(w * 0.78f, h * 0.86f)
            val end = Offset(
                start.x + (target.x - start.x) * p,
                start.y + (target.y - start.y) * p,
            )
            drawLine(
                color = containerColor,
                start = start,
                end = end,
                strokeWidth = h * 0.155f,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = slashColor.copy(alpha = p),
                start = start,
                end = end,
                strokeWidth = h * 0.082f,
                cap = StrokeCap.Round,
            )
        }
    }
}

private fun deviceLine(h: HeadsetUi): String =
    if (h.battery != null) "${h.name} • ${h.battery}%" else h.name

/** Name • battery, then the live codec line; [fallback] when there is no headset. */
private fun deviceSummary(h: HeadsetUi?, fallback: String): String {
    if (h == null) return fallback
    val codec = h.codec?.let { if (it.detail.isEmpty()) it.name else it.name + " • " + it.detail }
    return listOfNotNull(deviceLine(h), codec).joinToString("\n")
}

/** Status hero: morphing badge, both headsets, the one big button. */
@Composable
private fun SharingHero(s: AudioShareUiState, canStart: Boolean, onToggle: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val primName = s.primary?.name
    val secName = s.secondary?.name
    val title = stringResource(
        when {
            s.stopping -> R.string.audio_share_stopping
            s.sharing -> R.string.audio_share_status_active_title
            s.starting -> R.string.audio_share_status_starting_title
            else -> R.string.audio_share_status_idle_title
        }
    )
    val summary = when {
        s.sharing -> stringResource(R.string.audio_share_status_active, primName ?: "?", secName ?: "?")
        s.starting -> stringResource(R.string.audio_share_status_starting)
        primName == null -> stringResource(R.string.audio_share_no_primary_device)
        secName == null -> stringResource(R.string.audio_share_pick_second)
        else -> stringResource(R.string.audio_share_ready, primName, secName)
    }
    val polygon = when {
        s.sharing -> MaterialShapes.SoftBurst
        s.starting -> MaterialShapes.Cookie9Sided
        else -> MaterialShapes.Circle
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(32.dp))
            .background(scheme.surfaceContainerHigh)
            .padding(16.dp)
            .animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            MorphBadge(polygon, Symbol.GRAPHIC_EQ, spinning = s.sharing || s.starting)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.headlineSmallEmphasized, color = scheme.onSurface)
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            }
        }
        if (s.primary != null && s.secondary != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HeadsetChip(s.primary, Modifier.weight(1f))
                HeadsetChip(s.secondary, Modifier.weight(1f))
            }
        }
        Button(
            onClick = onToggle,
            enabled = !s.stopping && if (s.sharing || s.starting) s.sharingReady else canStart,
            shapes = ButtonDefaults.shapes(),
            colors = if (s.sharing) {
                ButtonDefaults.buttonColors(containerColor = scheme.errorContainer, contentColor = scheme.onErrorContainer)
            } else ButtonDefaults.buttonColors(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (s.stopping) {
                LoadingIndicator(Modifier.size(24.dp))
                Text(stringResource(R.string.audio_share_stopping), Modifier.padding(start = 8.dp))
            } else {
                SymbolIcon(if (s.sharing || s.starting) Symbol.CLOSE else Symbol.PLAY_ARROW, size = 20.dp)
                Text(
                    stringResource(if (s.sharing || s.starting) R.string.audio_share_stop_action else R.string.audio_share_start_action),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun HeadsetChip(h: HeadsetUi, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.surfaceContainerHighest)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            h.name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            h.codec?.let { CodecPill(it.name) }
            if (h.channelMode != CHANNEL_MODE_STEREO) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(scheme.secondaryContainer)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (h.channelMode == CHANNEL_MODE_LEFT_ONLY) R.string.audio_share_chip_left_mono
                            else R.string.audio_share_chip_right_mono
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSecondaryContainer,
                        maxLines = 1,
                    )
                }
            } else {
                h.battery?.let {
                    SymbolIcon(Symbol.BATTERY_SAVER, size = 16.dp, tint = scheme.onSurfaceVariant)
                    Text("$it%", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** The old plain-text "hardware engine" blob as a small table. */
@Composable
private fun EngineCard(position: GroupPosition, e: EngineInfo, busy: Boolean) {
    val none = stringResource(R.string.common_none)
    val on = stringResource(R.string.common_on)
    val off = stringResource(R.string.common_off)
    GroupCard(position) {
        Column(Modifier.padding(16.dp).animateContentSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (busy) LoadingIndicator(Modifier.size(28.dp))
                else SymbolIcon(Symbol.INFO, tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.audio_share_engine_title), style = MaterialTheme.typography.titleMedium)
            }
            EngineLine(
                stringResource(R.string.audio_share_engine_label),
                stringResource(
                    when {
                        e.lhdcSoftwareActive -> R.string.audio_share_engine_sw_lhdc
                        e.offloadDisabled -> R.string.audio_share_engine_sw
                        else -> R.string.audio_share_engine_hw
                    }
                ),
            )
            EngineLine(stringResource(R.string.audio_share_engine_prop), e.offloadDisabled.toString())
            EngineLine(stringResource(R.string.audio_share_engine_sharing), if (e.sharingEnabled) on else off)
            EngineLine(stringResource(R.string.audio_share_engine_codec), e.sharingCodec)
            EngineLine(
                stringResource(R.string.audio_share_engine_state),
                stringResource(if (e.sharingActive) R.string.audio_share_engine_state_active else R.string.audio_share_status_standby),
            )
            EngineLine(stringResource(R.string.audio_share_engine_primary), e.primaryCodec ?: none)
            EngineLine(stringResource(R.string.audio_share_engine_secondary), e.secondaryCodec ?: none)
        }
    }
}

@Composable
private fun EngineLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.45f))
        Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(0.55f))
    }
}
