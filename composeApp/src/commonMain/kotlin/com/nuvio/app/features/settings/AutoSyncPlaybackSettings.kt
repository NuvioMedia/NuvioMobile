package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import nuvio.composeapp.generated.resources.action_done
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.autosync.AutoSyncPreferencesRepository
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_playback_auto_sync_mode_aggressive
import nuvio.composeapp.generated.resources.settings_playback_auto_sync_mode_aggressive_description
import nuvio.composeapp.generated.resources.settings_playback_auto_sync_mode_passive
import nuvio.composeapp.generated.resources.settings_playback_auto_sync_mode_passive_description
import nuvio.composeapp.generated.resources.settings_playback_auto_sync_tolerance
import nuvio.composeapp.generated.resources.settings_playback_auto_sync_tolerance_description
import nuvio.composeapp.generated.resources.settings_playback_auto_sync_tolerance_off
import nuvio.composeapp.generated.resources.settings_playback_auto_sync_tolerance_value
import nuvio.composeapp.generated.resources.settings_playback_subtitle_auto_sync
import nuvio.composeapp.generated.resources.settings_playback_subtitle_auto_sync_description
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AutoSyncPlaybackSettingsRows(
    isTablet: Boolean,
    enabled: Boolean,
) {
    val preferredSubtitleAutoSyncOnStart by remember {
        AutoSyncPreferencesRepository.ensureLoaded()
        AutoSyncPreferencesRepository.preferredSubtitleAutoSyncOnStart
    }.collectAsStateWithLifecycle()
    val aggressiveMode by remember {
        AutoSyncPreferencesRepository.ensureLoaded()
        AutoSyncPreferencesRepository.aggressiveMode
    }.collectAsStateWithLifecycle()
    val syncToleranceMs by remember {
        AutoSyncPreferencesRepository.ensureLoaded()
        AutoSyncPreferencesRepository.syncToleranceMs
    }.collectAsStateWithLifecycle()

    SettingsSwitchRow(
        title = stringResource(Res.string.settings_playback_subtitle_auto_sync),
        description = stringResource(
            Res.string.settings_playback_subtitle_auto_sync_description,
        ),
        checked = preferredSubtitleAutoSyncOnStart,
        enabled = enabled,
        isTablet = isTablet,
        onCheckedChange = AutoSyncPreferencesRepository::setPreferredSubtitleAutoSyncOnStart,
    )
    if (!preferredSubtitleAutoSyncOnStart) return
    SettingsGroupDivider(isTablet = isTablet)
    SettingsSwitchRow(
        title = stringResource(
            if (aggressiveMode) {
                Res.string.settings_playback_auto_sync_mode_aggressive
            } else {
                Res.string.settings_playback_auto_sync_mode_passive
            },
        ),
        description = stringResource(
            if (aggressiveMode) {
                Res.string.settings_playback_auto_sync_mode_aggressive_description
            } else {
                Res.string.settings_playback_auto_sync_mode_passive_description
            },
        ),
        checked = aggressiveMode,
        enabled = enabled,
        isTablet = isTablet,
        onCheckedChange = AutoSyncPreferencesRepository::setAggressiveMode,
    )
    SettingsGroupDivider(isTablet = isTablet)
    var showToleranceDialog by remember { mutableStateOf(false) }
    val toleranceLabel = if (syncToleranceMs > 0) {
        stringResource(Res.string.settings_playback_auto_sync_tolerance_value, syncToleranceMs)
    } else {
        stringResource(Res.string.settings_playback_auto_sync_tolerance_off)
    }
    SettingsNavigationRow(
        title = stringResource(Res.string.settings_playback_auto_sync_tolerance, toleranceLabel),
        description = stringResource(Res.string.settings_playback_auto_sync_tolerance_description),
        enabled = enabled,
        isTablet = isTablet,
        onClick = { showToleranceDialog = true },
    )
    if (showToleranceDialog) {
        DialogSurface(
            onDismissRequest = { showToleranceDialog = false },
            title = stringResource(Res.string.settings_playback_auto_sync_tolerance, toleranceLabel),
            message = stringResource(Res.string.settings_playback_auto_sync_tolerance_description),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AutoSyncPreferencesRepository.syncToleranceOptionsMs.forEach { optionMs ->
                    val optionText = if (optionMs > 0) {
                        stringResource(Res.string.settings_playback_auto_sync_tolerance_value, optionMs)
                    } else {
                        stringResource(Res.string.settings_playback_auto_sync_tolerance_off)
                    }
                    DialogOption(
                        text = optionText,
                        selected = optionMs == syncToleranceMs,
                        onClick = {
                            AutoSyncPreferencesRepository.setSyncToleranceMs(optionMs)
                            showToleranceDialog = false
                        },
                    )
                }
            }
            DialogButtons {
                DialogButton(
                    text = stringResource(Res.string.action_done),
                    onClick = { showToleranceDialog = false },
                )
            }
        }
    }
}
