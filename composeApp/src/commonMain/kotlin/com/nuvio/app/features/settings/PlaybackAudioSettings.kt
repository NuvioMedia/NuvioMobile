package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.player.AndroidPlaybackEngine
import com.nuvio.app.features.player.AudioLanguageOption
import com.nuvio.app.features.player.AudioOutputChannels
import com.nuvio.app.features.player.AvailableLanguageOptions
import com.nuvio.app.features.player.DolbyDecoderFailurePolicy
import com.nuvio.app.features.player.IosAudioOutputMode
import com.nuvio.app.features.player.NightMode
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.SpatialAudioMode
import com.nuvio.app.features.player.effectiveDownmixEnabled
import com.nuvio.app.features.player.languageLabelForCode
import com.nuvio.app.isIos
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import com.nuvio.app.features.player.PlayerSettingsUiState

@Composable
internal fun PlaybackAudioSettings(
    isTablet: Boolean,
    settings: PlayerSettingsUiState,
) {
    var showPreferredAudioDialog by remember { mutableStateOf(false) }
    var showSecondaryAudioDialog by remember { mutableStateOf(false) }
    var showIosAudioOutputDialog by remember { mutableStateOf(false) }
    var showDownmixChannelsDialog by remember { mutableStateOf(false) }
    var showNightModeDialog by remember { mutableStateOf(false) }
    var showSpatialAudioDialog by remember { mutableStateOf(false) }
    var showDolbyFailurePolicyDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!isIos) {
            PlayerSettingsRepository.refreshSystemDolbyStatus()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(if (isTablet) 18.dp else 12.dp)) {
        SettingsSection(
            title = stringResource(Res.string.settings_playback_page_audio),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_playback_preferred_audio_language),
                    description = when (settings.preferredAudioLanguage) {
                        AudioLanguageOption.DEFAULT -> stringResource(Res.string.settings_playback_option_default)
                        AudioLanguageOption.DEVICE -> stringResource(Res.string.settings_playback_option_device_language)
                        AudioLanguageOption.ORIGINAL -> stringResource(Res.string.settings_playback_option_original)
                        else -> languageLabelForCode(settings.preferredAudioLanguage)
                    },
                    enabled = !settings.externalPlayerEnabled,
                    isTablet = isTablet,
                    onClick = { showPreferredAudioDialog = true },
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_playback_secondary_audio_language),
                    description = languageLabelForCode(settings.secondaryPreferredAudioLanguage),
                    enabled = !settings.externalPlayerEnabled,
                    isTablet = isTablet,
                    onClick = { showSecondaryAudioDialog = true },
                )
                if (!isIos) {
                    SettingsGroupDivider(isTablet = isTablet)
                    // The night mode processor sits in ExoPlayer's audio sink.
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_playback_night_mode),
                        description = stringResource(Res.string.settings_playback_night_mode_description),
                        enabled = !settings.externalPlayerEnabled &&
                            settings.androidPlaybackEngine != AndroidPlaybackEngine.Libmpv,
                        isTablet = isTablet,
                        trailingContent = {
                            Text(
                                text = nightModeLabel(settings.nightMode),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.nuvio.colors.textSecondary,
                            )
                        },
                        onClick = { showNightModeDialog = true },
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_playback_remember_audio_delay),
                        description = stringResource(Res.string.settings_playback_remember_audio_delay_description),
                        checked = settings.rememberAudioDelayPerDevice,
                        enabled = !settings.externalPlayerEnabled,
                        isTablet = isTablet,
                        onCheckedChange = PlayerSettingsRepository::setRememberAudioDelayPerDevice,
                    )
                }
            }
        }

        if (!isIos) {
            val exoAudioControlsEnabled = !settings.externalPlayerEnabled &&
                settings.androidPlaybackEngine != AndroidPlaybackEngine.Libmpv
            val dolbyStatus = settings.systemDolbyStatus

            SettingsSection(
                title = stringResource(Res.string.settings_playback_spatial_section),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    val spatialBaseDesc = stringResource(Res.string.settings_playback_spatial_audio_description)
                    val spatialStatusSuffix = if (dolbyStatus.isSpatializerSupported) {
                        stringResource(
                            if (dolbyStatus.isSpatializerActive) {
                                Res.string.settings_playback_spatial_audio_active_suffix
                            } else {
                                Res.string.settings_playback_spatial_audio_inactive_suffix
                            },
                        )
                    } else {
                        null
                    }
                    val spatialDesc = if (spatialStatusSuffix != null) {
                        "$spatialBaseDesc $spatialStatusSuffix"
                    } else {
                        spatialBaseDesc
                    }
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_playback_spatial_audio),
                        description = spatialDesc,
                        enabled = exoAudioControlsEnabled,
                        isTablet = isTablet,
                        trailingContent = {
                            Text(
                                text = spatialAudioModeLabel(settings.spatialAudioMode),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.nuvio.colors.textSecondary,
                            )
                        },
                        onClick = { showSpatialAudioDialog = true },
                    )

                    if (settings.spatialAudioMode != SpatialAudioMode.OFF) {
                        SettingsGroupDivider(isTablet = isTablet)
                        val dolbyUnsupportedText = stringResource(Res.string.settings_playback_use_system_dolby_unsupported)
                        val dolbyBaseDesc = stringResource(Res.string.settings_playback_use_system_dolby_description)
                        val dolbyProblematicNote = stringResource(Res.string.settings_playback_use_system_dolby_problematic_note)
                        val dolbyAutoDisabledNote = stringResource(Res.string.settings_playback_use_system_dolby_auto_disabled_note)
                        val dolbyDescription = if (!dolbyStatus.isSupported) {
                            dolbyUnsupportedText
                        } else {
                            buildList {
                                add(dolbyBaseDesc)
                                if (dolbyStatus.isKnownProblematicDevice) add(dolbyProblematicNote)
                                if (
                                    dolbyStatus.autoDisabledReason != null &&
                                    settings.dolbyDecoderFailurePolicy == DolbyDecoderFailurePolicy.FALLBACK_TO_FFMPEG
                                ) {
                                    add(dolbyAutoDisabledNote)
                                }
                            }.joinToString(" ")
                        }
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_playback_use_system_dolby),
                            description = dolbyDescription,
                            checked = dolbyStatus.isSupported && settings.useSystemDolbyDecoders,
                            enabled = exoAudioControlsEnabled && dolbyStatus.isSupported,
                            isTablet = isTablet,
                            onCheckedChange = PlayerSettingsRepository::setUseSystemDolbyDecoders,
                        )

                        if (dolbyStatus.isSupported && settings.useSystemDolbyDecoders) {
                            SettingsGroupDivider(isTablet = isTablet)
                            SettingsNavigationRow(
                                title = stringResource(Res.string.settings_playback_dolby_failure_policy),
                                description = stringResource(Res.string.settings_playback_dolby_failure_policy_description),
                                enabled = exoAudioControlsEnabled,
                                isTablet = isTablet,
                                trailingContent = {
                                    Text(
                                        text = dolbyFailurePolicyLabel(settings.dolbyDecoderFailurePolicy),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.nuvio.colors.textSecondary,
                                    )
                                },
                                onClick = { showDolbyFailurePolicyDialog = true },
                            )

                            val failReason = dolbyStatus.autoDisabledReason
                            if (failReason != null) {
                                SettingsGroupDivider(isTablet = isTablet)
                                SettingsNavigationRow(
                                    title = stringResource(Res.string.settings_playback_dolby_reset_status),
                                    description = stringResource(
                                        Res.string.settings_playback_dolby_reset_status_description,
                                        failReason,
                                    ),
                                    enabled = exoAudioControlsEnabled,
                                    isTablet = isTablet,
                                    onClick = PlayerSettingsRepository::resetDolbyDecoderFailure,
                                )
                            }
                        }
                    }
                }
            }

            // The downmix runs in the app's FFmpeg decoder, which ExoPlayer only prefers with that decoder priority.
            val downmixAvailable = exoAudioControlsEnabled && settings.decoderPriority == 2
            SettingsSection(
                title = stringResource(Res.string.settings_playback_downmix_section),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_playback_downmix),
                        description = stringResource(Res.string.settings_playback_downmix_description),
                        checked = settings.effectiveDownmixEnabled,
                        enabled = downmixAvailable,
                        isTablet = isTablet,
                        onCheckedChange = PlayerSettingsRepository::setDownmixEnabled,
                    )
                    if (settings.effectiveDownmixEnabled) {
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsNavigationRow(
                            title = stringResource(Res.string.settings_playback_downmix_channels),
                            description = settings.audioOutputChannels.settingValue,
                            enabled = downmixAvailable,
                            isTablet = isTablet,
                            onClick = { showDownmixChannelsDialog = true },
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_playback_downmix_maintain_volume),
                            description = stringResource(Res.string.settings_playback_downmix_maintain_volume_description),
                            checked = settings.maintainOriginalAudioOnDownmix,
                            enabled = downmixAvailable,
                            isTablet = isTablet,
                            onCheckedChange = PlayerSettingsRepository::setMaintainOriginalAudioOnDownmix,
                        )
                    }
                }
            }
        }

        if (isIos) {
            SettingsSection(
                title = stringResource(Res.string.settings_playback_ios_audio_output_section),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_playback_ios_audio_output),
                        description = settings.iosAudioOutputMode.label,
                        isTablet = isTablet,
                        onClick = { showIosAudioOutputDialog = true },
                    )
                }
            }
        }
    }

    if (showDownmixChannelsDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.settings_playback_downmix_channels),
            options = AudioOutputChannels.entries,
            selected = settings.audioOutputChannels,
            label = { it.settingValue },
            onSelect = {
                PlayerSettingsRepository.setAudioOutputChannels(it)
                showDownmixChannelsDialog = false
            },
            onDismiss = { showDownmixChannelsDialog = false },
        )
    }

    if (showNightModeDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.settings_playback_night_mode),
            options = NightMode.entries,
            selected = settings.nightMode,
            label = { nightModeLabel(it) },
            description = {
                when (it) {
                    NightMode.OFF -> null
                    NightMode.LIGHT -> stringResource(Res.string.settings_playback_night_mode_light_desc)
                    NightMode.MEDIUM -> stringResource(Res.string.settings_playback_night_mode_medium_desc)
                    NightMode.STRONG -> stringResource(Res.string.settings_playback_night_mode_strong_desc)
                }
            },
            onSelect = {
                PlayerSettingsRepository.setNightMode(it)
                showNightModeDialog = false
            },
            onDismiss = { showNightModeDialog = false },
        )
    }

    if (showPreferredAudioDialog) {
        val originalHint = stringResource(Res.string.settings_playback_option_original_hint)
        LanguageSelectionDialog(
            title = stringResource(Res.string.settings_playback_preferred_audio_language),
            options = listOf(
                LanguageSelectionOption(AudioLanguageOption.DEFAULT, stringResource(Res.string.settings_playback_option_default)),
                LanguageSelectionOption(AudioLanguageOption.DEVICE, stringResource(Res.string.settings_playback_option_device_language)),
                LanguageSelectionOption(AudioLanguageOption.ORIGINAL, stringResource(Res.string.settings_playback_option_original), description = originalHint),
            ) + AvailableLanguageOptions.map { option ->
                LanguageSelectionOption(option.code, stringResource(option.labelRes))
            },
            selectedValue = settings.preferredAudioLanguage,
            onSelect = { value ->
                PlayerSettingsRepository.setPreferredAudioLanguage(value ?: AudioLanguageOption.DEVICE)
                showPreferredAudioDialog = false
            },
            onDismiss = { showPreferredAudioDialog = false },
        )
    }

    if (showSecondaryAudioDialog) {
        val originalHint = stringResource(Res.string.settings_playback_option_original_hint)
        LanguageSelectionDialog(
            title = stringResource(Res.string.settings_playback_secondary_audio_language),
            options = listOf(
                LanguageSelectionOption(null, stringResource(Res.string.settings_playback_option_none)),
                LanguageSelectionOption(AudioLanguageOption.ORIGINAL, stringResource(Res.string.settings_playback_option_original), description = originalHint),
            ) + AvailableLanguageOptions.map { option ->
                LanguageSelectionOption(option.code, stringResource(option.labelRes))
            },
            selectedValue = settings.secondaryPreferredAudioLanguage,
            onSelect = { value ->
                PlayerSettingsRepository.setSecondaryPreferredAudioLanguage(value)
                showSecondaryAudioDialog = false
            },
            onDismiss = { showSecondaryAudioDialog = false },
        )
    }

    if (showSpatialAudioDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.settings_playback_spatial_audio),
            options = SpatialAudioMode.entries,
            selected = settings.spatialAudioMode,
            label = { spatialAudioModeLabel(it) },
            description = {
                when (it) {
                    SpatialAudioMode.AUTO -> stringResource(Res.string.settings_playback_spatial_mode_auto_desc)
                    SpatialAudioMode.ON -> stringResource(Res.string.settings_playback_spatial_mode_on_desc)
                    SpatialAudioMode.OFF -> stringResource(Res.string.settings_playback_spatial_mode_off_desc)
                }
            },
            onSelect = {
                PlayerSettingsRepository.setSpatialAudioMode(it)
                showSpatialAudioDialog = false
            },
            onDismiss = { showSpatialAudioDialog = false },
        )
    }

    if (showDolbyFailurePolicyDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.settings_playback_dolby_failure_policy),
            options = DolbyDecoderFailurePolicy.entries,
            selected = settings.dolbyDecoderFailurePolicy,
            label = { dolbyFailurePolicyLabel(it) },
            description = {
                when (it) {
                    DolbyDecoderFailurePolicy.FALLBACK_TO_FFMPEG ->
                        stringResource(Res.string.settings_playback_dolby_failure_fallback_desc)
                    DolbyDecoderFailurePolicy.KEEP_TRYING ->
                        stringResource(Res.string.settings_playback_dolby_failure_keep_trying_desc)
                }
            },
            onSelect = {
                PlayerSettingsRepository.setDolbyDecoderFailurePolicy(it)
                showDolbyFailurePolicyDialog = false
            },
            onDismiss = { showDolbyFailurePolicyDialog = false },
        )
    }

    if (showIosAudioOutputDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.settings_playback_ios_audio_output_dialog),
            options = IosAudioOutputMode.selectableEntries,
            selected = settings.iosAudioOutputMode,
            label = { it.label },
            description = {
                when (it) {
                    IosAudioOutputMode.Auto -> stringResource(Res.string.settings_playback_ios_audio_output_auto_desc)
                    IosAudioOutputMode.AvFoundation -> stringResource(Res.string.settings_playback_ios_audio_output_avfoundation_desc)
                    IosAudioOutputMode.AudioUnit -> stringResource(Res.string.settings_playback_ios_audio_output_audiounit_desc)
                }
            },
            onSelect = {
                PlayerSettingsRepository.setIosAudioOutputMode(it)
                showIosAudioOutputDialog = false
            },
            onDismiss = { showIosAudioOutputDialog = false },
        )
    }
}

@Composable
private fun spatialAudioModeLabel(mode: SpatialAudioMode): String = when (mode) {
    SpatialAudioMode.AUTO -> stringResource(Res.string.settings_playback_spatial_mode_auto)
    SpatialAudioMode.ON -> stringResource(Res.string.settings_playback_spatial_mode_on)
    SpatialAudioMode.OFF -> stringResource(Res.string.settings_playback_spatial_mode_off)
}

@Composable
private fun dolbyFailurePolicyLabel(policy: DolbyDecoderFailurePolicy): String = when (policy) {
    DolbyDecoderFailurePolicy.FALLBACK_TO_FFMPEG -> stringResource(Res.string.settings_playback_dolby_failure_fallback)
    DolbyDecoderFailurePolicy.KEEP_TRYING -> stringResource(Res.string.settings_playback_dolby_failure_keep_trying)
}

@Composable
private fun nightModeLabel(mode: NightMode): String = when (mode) {
    NightMode.OFF -> stringResource(Res.string.settings_playback_night_mode_off)
    NightMode.LIGHT -> stringResource(Res.string.settings_playback_night_mode_light)
    NightMode.MEDIUM -> stringResource(Res.string.settings_playback_night_mode_medium)
    NightMode.STRONG -> stringResource(Res.string.settings_playback_night_mode_strong)
}
