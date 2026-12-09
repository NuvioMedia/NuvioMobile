package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.player.AndroidLibmpvVideoOutput
import com.nuvio.app.features.player.AndroidAnime4kMode
import com.nuvio.app.features.player.AndroidAnime4kQuality
import com.nuvio.app.features.player.Anime4kExternalShaders
import com.nuvio.app.features.player.rememberAnime4kExternalShaderImporter
import com.nuvio.app.features.player.AndroidLibmpvDebanding
import com.nuvio.app.features.player.AndroidMpvProfile
import com.nuvio.app.features.player.AndroidPlaybackEngine
import com.nuvio.app.features.player.IosHardwareDecoderMode
import com.nuvio.app.features.player.isAnime4kRendererCompatible
import com.nuvio.app.features.player.localizedLabel
import com.nuvio.app.features.player.IosTargetPrimaries
import com.nuvio.app.features.player.IosTargetTransfer
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.isAndroidVulkanSupported
import com.nuvio.app.isIos
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import com.nuvio.app.features.player.PlayerSettingsUiState

@Composable
internal fun PlaybackVideoSettings(
    isTablet: Boolean,
    settings: PlayerSettingsUiState,
) {
    var showMpvProfileDialog by remember { mutableStateOf(false) }
    var showDebandingDialog by remember { mutableStateOf(false) }
    var showAnime4kModeDialog by remember { mutableStateOf(false) }
    var showAnime4kQualityDialog by remember { mutableStateOf(false) }
    var showAnime4kExternalShadersDialog by remember { mutableStateOf(false) }
    var anime4kExternalShaderError by remember { mutableStateOf<String?>(null) }
    var showAnime4kGpuNextWarning by remember { mutableStateOf(false) }
    var showMpvConfEditor by remember { mutableStateOf(false) }
    var mpvConfDraft by remember { mutableStateOf(settings.androidMpvConf) }
    var showDecoderPriorityDialog by remember { mutableStateOf(false) }
    var showIosHardwareDecoderDialog by remember { mutableStateOf(false) }
    var showIosTargetPrimariesDialog by remember { mutableStateOf(false) }
    var showIosTargetTransferDialog by remember { mutableStateOf(false) }
    val importAnime4kExternalShader = rememberAnime4kExternalShaderImporter { result ->
        result.fold(
            onSuccess = { shader ->
                runCatching { PlayerSettingsRepository.addAndroidAnime4kExternalShader(shader) }
                    .onSuccess { anime4kExternalShaderError = null }
                    .onFailure { error ->
                        val cleanupError = runCatching { Anime4kExternalShaders.remove(shader) }.exceptionOrNull()
                        anime4kExternalShaderError = listOfNotNull(
                            error.message ?: "Unable to save external shader.",
                            cleanupError?.message,
                        ).joinToString(" ")
                    }
            },
            onFailure = { error ->
                anime4kExternalShaderError = error.message ?: "Unable to import external shader."
            },
        )
    }
    val deviceSupportsVulkan = isAndroidVulkanSupported()
    LaunchedEffect(
        settings.androidAnime4kEnabled,
        settings.androidLibmpvVideoOutput,
        settings.androidLibmpvVulkanEnabled,
        deviceSupportsVulkan,
    ) {
        if (!isIos &&
            settings.androidAnime4kEnabled &&
            !isAnime4kRendererCompatible(
                videoOutput = settings.androidLibmpvVideoOutput,
                vulkanEnabled = settings.androidLibmpvVulkanEnabled,
                deviceSupportsVulkan = deviceSupportsVulkan,
            )
        ) {
            PlayerSettingsRepository.setAndroidAnime4kEnabledWithRendererCompatibility(
                enabled = true,
                deviceSupportsVulkan = deviceSupportsVulkan,
            )
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(if (isTablet) 18.dp else 12.dp)) {
        if (!isIos) {
            val decoderEnabled = !settings.externalPlayerEnabled
            val exoOptionsEnabled = decoderEnabled && settings.androidPlaybackEngine != AndroidPlaybackEngine.Libmpv
            val libmpvOptionsVisible = settings.androidPlaybackEngine != AndroidPlaybackEngine.ExoPlayer
            val libmpvOptionsEnabled = decoderEnabled && libmpvOptionsVisible
            SettingsSection(
                title = stringResource(Res.string.settings_playback_section_decoder),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    if (libmpvOptionsVisible) {
                        SettingsNavigationRow(
                            title = stringResource(Res.string.settings_playback_libmpv_profile),
                            description = settings.androidMpvProfile.label,
                            enabled = libmpvOptionsEnabled,
                            isTablet = isTablet,
                            onClick = { showMpvProfileDialog = true },
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_playback_libmpv_hardware_decoding),
                            description = stringResource(Res.string.settings_playback_libmpv_hardware_decoding_description),
                            checked = settings.androidLibmpvHardwareDecodingEnabled || settings.androidLibmpvMediaCodecEmbedEnabled,
                            enabled = libmpvOptionsEnabled && !settings.androidLibmpvMediaCodecEmbedEnabled,
                            isTablet = isTablet,
                            onCheckedChange = PlayerSettingsRepository::setAndroidLibmpvHardwareDecodingEnabled,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_playback_libmpv_mediacodec_embed),
                            description = stringResource(Res.string.settings_playback_libmpv_mediacodec_embed_description),
                            checked = settings.androidLibmpvMediaCodecEmbedEnabled,
                            enabled = libmpvOptionsEnabled,
                            isTablet = isTablet,
                            onCheckedChange = PlayerSettingsRepository::setAndroidLibmpvMediaCodecEmbedEnabled,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_playback_libmpv_gpu_next),
                            description = stringResource(Res.string.settings_playback_libmpv_gpu_next_description),
                            checked = settings.androidLibmpvVideoOutput == AndroidLibmpvVideoOutput.GpuNext &&
                                !settings.androidLibmpvMediaCodecEmbedEnabled,
                            enabled = libmpvOptionsEnabled && !settings.androidLibmpvMediaCodecEmbedEnabled,
                            isTablet = isTablet,
                            onCheckedChange = {
                                if (it &&
                                    settings.androidAnime4kEnabled &&
                                    !isAnime4kRendererCompatible(
                                        videoOutput = AndroidLibmpvVideoOutput.GpuNext,
                                        vulkanEnabled = settings.androidLibmpvVulkanEnabled,
                                        deviceSupportsVulkan = deviceSupportsVulkan,
                                    )
                                ) {
                                    showAnime4kGpuNextWarning = true
                                } else {
                                    PlayerSettingsRepository.setAndroidLibmpvVideoOutput(
                                        if (it) AndroidLibmpvVideoOutput.GpuNext else AndroidLibmpvVideoOutput.Gpu,
                                    )
                                }
                            },
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_playback_libmpv_vulkan),
                            description = stringResource(
                                if (deviceSupportsVulkan) {
                                    Res.string.settings_playback_libmpv_vulkan_description
                                } else {
                                    Res.string.settings_playback_libmpv_vulkan_requirement
                                },
                            ),
                            checked = settings.androidLibmpvVulkanEnabled &&
                                deviceSupportsVulkan &&
                                !settings.androidLibmpvMediaCodecEmbedEnabled,
                            enabled = libmpvOptionsEnabled &&
                                deviceSupportsVulkan &&
                                !settings.androidLibmpvMediaCodecEmbedEnabled,
                            isTablet = isTablet,
                            onCheckedChange = PlayerSettingsRepository::setAndroidLibmpvVulkanEnabled,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsNavigationRow(
                            title = stringResource(Res.string.settings_playback_libmpv_debanding),
                            description = settings.androidLibmpvDebanding.label,
                            enabled = libmpvOptionsEnabled && !settings.androidLibmpvMediaCodecEmbedEnabled,
                            isTablet = isTablet,
                            onClick = { showDebandingDialog = true },
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_playback_libmpv_yuv420p),
                            description = stringResource(Res.string.settings_playback_libmpv_yuv420p_description),
                            checked = settings.androidLibmpvYuv420pEnabled,
                            enabled = libmpvOptionsEnabled && !settings.androidLibmpvMediaCodecEmbedEnabled,
                            isTablet = isTablet,
                            onCheckedChange = PlayerSettingsRepository::setAndroidLibmpvYuv420pEnabled,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_playback_anime4k),
                            description = stringResource(Res.string.settings_playback_anime4k_description),
                            checked = settings.androidAnime4kEnabled,
                            enabled = libmpvOptionsEnabled && !settings.androidLibmpvMediaCodecEmbedEnabled,
                            isTablet = isTablet,
                            onCheckedChange = { enabled ->
                                PlayerSettingsRepository.setAndroidAnime4kEnabledWithRendererCompatibility(
                                    enabled = enabled,
                                    deviceSupportsVulkan = deviceSupportsVulkan,
                                )
                            },
                        )
                        if (settings.androidAnime4kEnabled) {
                            SettingsGroupDivider(isTablet = isTablet)
                            SettingsNavigationRow(
                                title = stringResource(Res.string.settings_playback_anime4k_mode),
                                description = settings.androidAnime4kMode.label,
                                enabled = libmpvOptionsEnabled && !settings.androidLibmpvMediaCodecEmbedEnabled,
                                isTablet = isTablet,
                                onClick = { showAnime4kModeDialog = true },
                            )
                            SettingsGroupDivider(isTablet = isTablet)
                            SettingsNavigationRow(
                                title = stringResource(Res.string.settings_playback_anime4k_quality),
                                description = settings.androidAnime4kQuality.label,
                                enabled = libmpvOptionsEnabled && !settings.androidLibmpvMediaCodecEmbedEnabled,
                                isTablet = isTablet,
                                onClick = { showAnime4kQualityDialog = true },
                            )
                            SettingsGroupDivider(isTablet = isTablet)
                            SettingsSwitchRow(
                                title = stringResource(Res.string.settings_playback_anime4k_in_4k),
                                description = stringResource(Res.string.settings_playback_anime4k_in_4k_description),
                                checked = settings.androidAnime4kIn4kEnabled,
                                enabled = libmpvOptionsEnabled && !settings.androidLibmpvMediaCodecEmbedEnabled,
                                isTablet = isTablet,
                                onCheckedChange = PlayerSettingsRepository::setAndroidAnime4kIn4kEnabled,
                            )
                            SettingsGroupDivider(isTablet = isTablet)
                            SettingsSwitchRow(
                                title = stringResource(Res.string.settings_playback_anime4k_darken),
                                checked = settings.androidAnime4kDarkenEnabled,
                                enabled = libmpvOptionsEnabled && !settings.androidLibmpvMediaCodecEmbedEnabled,
                                isTablet = isTablet,
                                onCheckedChange = PlayerSettingsRepository::setAndroidAnime4kDarkenEnabled,
                            )
                            SettingsGroupDivider(isTablet = isTablet)
                            SettingsSwitchRow(
                                title = stringResource(Res.string.settings_playback_anime4k_thin),
                                checked = settings.androidAnime4kThinEnabled,
                                enabled = libmpvOptionsEnabled && !settings.androidLibmpvMediaCodecEmbedEnabled,
                                isTablet = isTablet,
                                onCheckedChange = PlayerSettingsRepository::setAndroidAnime4kThinEnabled,
                            )
                            SettingsGroupDivider(isTablet = isTablet)
                            SettingsSwitchRow(
                                title = stringResource(Res.string.settings_playback_anime4k_deblur),
                                checked = settings.androidAnime4kDeblurEnabled,
                                enabled = libmpvOptionsEnabled && !settings.androidLibmpvMediaCodecEmbedEnabled,
                                isTablet = isTablet,
                                onCheckedChange = PlayerSettingsRepository::setAndroidAnime4kDeblurEnabled,
                            )
                        }
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsNavigationRow(
                            title = stringResource(Res.string.settings_playback_anime4k_external_shaders),
                            description = stringResource(
                                Res.string.settings_playback_anime4k_external_shaders_count,
                                settings.androidAnime4kExternalShaders.size,
                            ),
                            enabled = libmpvOptionsEnabled && !settings.androidLibmpvMediaCodecEmbedEnabled,
                            isTablet = isTablet,
                            onClick = { showAnime4kExternalShadersDialog = true },
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_playback_libmpv_debug_info),
                            description = stringResource(Res.string.settings_playback_libmpv_debug_info_description),
                            checked = settings.androidLibmpvDebugInfoEnabled,
                            enabled = libmpvOptionsEnabled,
                            isTablet = isTablet,
                            onCheckedChange = PlayerSettingsRepository::setAndroidLibmpvDebugInfoEnabled,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsNavigationRow(
                            title = stringResource(Res.string.settings_playback_mpv_conf),
                            description = stringResource(Res.string.settings_playback_mpv_conf_description),
                            enabled = libmpvOptionsEnabled,
                            isTablet = isTablet,
                            onClick = {
                                mpvConfDraft = settings.androidMpvConf
                                showMpvConfEditor = true
                            },
                        )
                    }
                    if (libmpvOptionsVisible) SettingsGroupDivider(isTablet = isTablet)
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_playback_decoder_priority),
                        description = decoderPriorityLabel(settings.decoderPriority),
                        enabled = exoOptionsEnabled,
                        isTablet = isTablet,
                        onClick = { showDecoderPriorityDialog = true },
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_playback_map_dv7_to_hevc),
                        description = stringResource(Res.string.settings_playback_map_dv7_to_hevc_description),
                        checked = settings.mapDV7ToHevc,
                        enabled = exoOptionsEnabled,
                        isTablet = isTablet,
                        onCheckedChange = PlayerSettingsRepository::setMapDV7ToHevc,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_playback_tunneled_playback),
                        description = stringResource(Res.string.settings_playback_tunneled_playback_description),
                        checked = settings.tunnelingEnabled,
                        enabled = exoOptionsEnabled,
                        isTablet = isTablet,
                        onCheckedChange = PlayerSettingsRepository::setTunnelingEnabled,
                    )
                }
            }
        } else {
            SettingsSection(
                title = stringResource(Res.string.settings_playback_ios_video_output),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_playback_ios_hardware_decoder),
                        description = settings.iosHardwareDecoderMode.localizedLabel(),
                        isTablet = isTablet,
                        onClick = { showIosHardwareDecoderDialog = true },
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_playback_ios_extended_dynamic_range),
                        description = stringResource(Res.string.settings_playback_ios_extended_dynamic_range_desc),
                        checked = settings.iosExtendedDynamicRangeEnabled,
                        isTablet = isTablet,
                        onCheckedChange = PlayerSettingsRepository::setIosExtendedDynamicRangeEnabled,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_playback_ios_display_color_hint),
                        description = stringResource(Res.string.settings_playback_ios_display_color_hint_desc),
                        checked = settings.iosTargetColorspaceHintEnabled,
                        isTablet = isTablet,
                        onCheckedChange = PlayerSettingsRepository::setIosTargetColorspaceHintEnabled,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_playback_ios_target_primaries),
                        description = settings.iosTargetPrimaries.label,
                        isTablet = isTablet,
                        onClick = { showIosTargetPrimariesDialog = true },
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_playback_ios_target_transfer),
                        description = settings.iosTargetTransfer.label,
                        isTablet = isTablet,
                        onClick = { showIosTargetTransferDialog = true },
                    )
                }
            }
        }
    }

    if (showDecoderPriorityDialog) {
        DecoderPriorityDialog(
            selectedPriority = settings.decoderPriority,
            onPrioritySelected = { priority ->
                PlayerSettingsRepository.setDecoderPriority(priority)
                showDecoderPriorityDialog = false
            },
            onDismiss = { showDecoderPriorityDialog = false },
        )
    }

    if (showMpvProfileDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.settings_playback_libmpv_profile),
            options = AndroidMpvProfile.entries,
            selected = settings.androidMpvProfile,
            label = { it.label },
            onSelect = {
                PlayerSettingsRepository.setAndroidMpvProfile(it)
                showMpvProfileDialog = false
            },
            onDismiss = { showMpvProfileDialog = false },
        )
    }

    if (showDebandingDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.settings_playback_libmpv_debanding),
            options = AndroidLibmpvDebanding.entries,
            selected = settings.androidLibmpvDebanding,
            label = { it.label },
            onSelect = {
                PlayerSettingsRepository.setAndroidLibmpvDebanding(it)
                showDebandingDialog = false
            },
            onDismiss = { showDebandingDialog = false },
        )
    }

    if (showAnime4kGpuNextWarning) {
        DialogSurface(
            onDismissRequest = { showAnime4kGpuNextWarning = false },
            title = stringResource(Res.string.settings_playback_anime4k_incompatibility),
        ) {
            Text(stringResource(Res.string.settings_playback_anime4k_gpu_next_error))
            DialogButtons {
                DialogButton(
                    text = stringResource(Res.string.action_cancel),
                    onClick = { showAnime4kGpuNextWarning = false },
                )
                DialogButton(
                    text = stringResource(Res.string.settings_playback_gpu_next_enable_anyway),
                    onClick = {
                        PlayerSettingsRepository.setAndroidAnime4kEnabled(false)
                        PlayerSettingsRepository.setAndroidLibmpvVideoOutput(AndroidLibmpvVideoOutput.GpuNext)
                        showAnime4kGpuNextWarning = false
                    },
                )
            }
        }
    }

    if (showAnime4kQualityDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.settings_playback_anime4k_quality),
            options = AndroidAnime4kQuality.entries,
            selected = settings.androidAnime4kQuality,
            label = { it.label },
            onSelect = {
                PlayerSettingsRepository.setAndroidAnime4kQuality(it)
                showAnime4kQualityDialog = false
            },
            onDismiss = { showAnime4kQualityDialog = false },
        )
    }

    if (showAnime4kModeDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.settings_playback_anime4k_mode),
            options = AndroidAnime4kMode.entries,
            selected = settings.androidAnime4kMode,
            label = { it.label },
            onSelect = {
                PlayerSettingsRepository.setAndroidAnime4kMode(it)
                showAnime4kModeDialog = false
            },
            onDismiss = { showAnime4kModeDialog = false },
        )
    }

    if (showAnime4kExternalShadersDialog) {
        Anime4kExternalShadersDialog(
            shaders = settings.androidAnime4kExternalShaders,
            error = anime4kExternalShaderError,
            onAdd = {
                anime4kExternalShaderError = null
                importAnime4kExternalShader()
            },
            onRemove = { shader ->
                runCatching { PlayerSettingsRepository.removeAndroidAnime4kExternalShader(shader.id) }
                    .onSuccess { anime4kExternalShaderError = null }
                    .onFailure { error ->
                        anime4kExternalShaderError = error.message ?: "Unable to remove external shader."
                    }
            },
            onDismiss = { showAnime4kExternalShadersDialog = false },
        )
    }

    if (showMpvConfEditor) {
        DialogSurface(
            onDismissRequest = { showMpvConfEditor = false },
            title = stringResource(Res.string.settings_playback_mpv_conf),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(Res.string.settings_playback_mpv_conf_description))
                OutlinedTextField(
                    value = mpvConfDraft,
                    onValueChange = { mpvConfDraft = it.take(16_384) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 8,
                    maxLines = 14,
                    label = { Text("mpv.conf") },
                )
            }
            DialogButtons {
                DialogButton(
                    text = stringResource(Res.string.settings_playback_mpv_conf_reset),
                    onClick = { mpvConfDraft = "" },
                )
                DialogButton(
                    text = stringResource(Res.string.action_done),
                    onClick = {
                        PlayerSettingsRepository.setAndroidMpvConf(mpvConfDraft)
                        showMpvConfEditor = false
                    },
                )
            }
        }
    }

    if (showIosHardwareDecoderDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.settings_playback_ios_hw_decoder_dialog),
            options = IosHardwareDecoderMode.entries,
            selected = settings.iosHardwareDecoderMode,
            label = { it.label },
            onSelect = {
                PlayerSettingsRepository.setIosHardwareDecoderMode(it)
                showIosHardwareDecoderDialog = false
            },
            onDismiss = { showIosHardwareDecoderDialog = false },
        )
    }

    if (showIosTargetPrimariesDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.settings_playback_ios_target_primaries_dialog),
            options = IosTargetPrimaries.entries,
            selected = settings.iosTargetPrimaries,
            label = { it.label },
            onSelect = {
                PlayerSettingsRepository.setIosTargetPrimaries(it)
                showIosTargetPrimariesDialog = false
            },
            onDismiss = { showIosTargetPrimariesDialog = false },
        )
    }

    if (showIosTargetTransferDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.settings_playback_ios_target_transfer_dialog),
            options = IosTargetTransfer.entries,
            selected = settings.iosTargetTransfer,
            label = { it.label },
            onSelect = {
                PlayerSettingsRepository.setIosTargetTransfer(it)
                showIosTargetTransferDialog = false
            },
            onDismiss = { showIosTargetTransferDialog = false },
        )
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun DecoderPriorityDialog(
    selectedPriority: Int,
    onPrioritySelected: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val options = listOf(
        0 to Res.string.settings_playback_decoder_device_only,
        1 to Res.string.settings_playback_decoder_prefer_device,
        2 to Res.string.settings_playback_decoder_prefer_app,
    )

    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.settings_playback_decoder_priority),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (priority, labelRes) ->
                val isSelected = priority == selectedPriority
                DialogOption(
                    text = stringResource(labelRes),
                    selected = isSelected,
                    onClick = { onPrioritySelected(priority) },
                )
            }
        }

        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.action_done),
                onClick = onDismiss,
            )
        }
    }
}

private fun decoderPriorityRes(priority: Int): StringResource = when (priority) {
    0 -> Res.string.settings_playback_decoder_device_only
    1 -> Res.string.settings_playback_decoder_prefer_device
    2 -> Res.string.settings_playback_decoder_prefer_app
    else -> Res.string.settings_playback_decoder_prefer_device
}

@Composable
private fun decoderPriorityLabel(priority: Int): String = stringResource(decoderPriorityRes(priority))
