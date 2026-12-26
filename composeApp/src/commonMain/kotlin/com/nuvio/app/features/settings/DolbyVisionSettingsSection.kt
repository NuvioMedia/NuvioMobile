package com.nuvio.app.features.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.nuvio.app.features.player.DolbyVisionMode
import com.nuvio.app.features.player.DolbyVisionSettings
import com.nuvio.app.features.player.PlayerSettingsRepository
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

private val modeLabels = mapOf(
    DolbyVisionMode.AUTO to (Res.string.dv7_mode_auto to Res.string.dv7_mode_auto_desc),
    DolbyVisionMode.HDR10_BASE_LAYER to (Res.string.dv7_mode_hdr10_base_layer to Res.string.dv7_mode_hdr10_base_layer_desc),
    DolbyVisionMode.DV81_LIBDOVI to (Res.string.dv7_mode_dv81_libdovi to Res.string.dv7_mode_dv81_libdovi_desc),
    DolbyVisionMode.HDR10_PLUS to (Res.string.dv_mode_hdr10plus to Res.string.dv_mode_hdr10plus_desc),
    DolbyVisionMode.STRIP_DV to (Res.string.dv7_mode_strip_dv to Res.string.dv7_mode_strip_dv_desc),
    DolbyVisionMode.OFF to (Res.string.dv7_mode_off to Res.string.dv7_mode_off_desc),
)

// The bundled libdovi 3.3.2 C API uses 3 for static 8.4 and 4 for preserved mapping.
private val conversionLabels = mapOf(
    -1 to (Res.string.dv_conversion_default to Res.string.dv_conversion_default_desc),
    0 to (Res.string.dv_conversion_copy to Res.string.dv_conversion_copy_desc),
    1 to (Res.string.dv_conversion_mel to Res.string.dv_conversion_mel_desc),
    2 to (Res.string.dv_conversion_81 to Res.string.dv_conversion_81_desc),
    3 to (Res.string.dv_conversion_84 to Res.string.dv_conversion_84_desc),
    4 to (Res.string.dv_conversion_mapping to Res.string.dv_conversion_mapping_desc),
)

@Composable
internal fun DolbyVisionSettingsSection(isTablet: Boolean, dv: DolbyVisionSettings, enabled: Boolean) {
    var showMode by remember(enabled) { mutableStateOf(false) }
    val manual = dv.mode == DolbyVisionMode.DV81_LIBDOVI
    val mappingOverridden = manual && dv.conversionMode != -1
    val update = PlayerSettingsRepository::setDolbyVision
    SettingsSection(title = stringResource(Res.string.playback_dv_hdr_label), isTablet = isTablet) {
        SettingsGroup(isTablet = isTablet) {
            SettingsNavigationRow(
                title = stringResource(Res.string.dv7_handling_title),
                description = stringResource(modeLabels.getValue(dv.mode).first),
                enabled = enabled,
                isTablet = isTablet,
                onClick = { showMode = true },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsSwitchRow(
                title = stringResource(Res.string.dv_preserve_mapping),
                description = stringResource(
                    if (mappingOverridden) Res.string.dv_preserve_mapping_override_desc
                    else Res.string.dv_preserve_mapping_desc,
                ),
                checked = if (mappingOverridden) dv.conversionMode == 4 else manual && dv.preserveMapping,
                enabled = enabled && manual && !mappingOverridden,
                isTablet = isTablet,
                onCheckedChange = { update(dv.copy(preserveMapping = it)) },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsSwitchRow(
                title = stringResource(Res.string.dv5_conversion),
                description = stringResource(Res.string.dv5_conversion_desc),
                checked = manual && dv.convertProfile5,
                enabled = enabled && manual,
                isTablet = isTablet,
                onCheckedChange = { update(dv.copy(convertProfile5 = it)) },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsSwitchRow(
                title = stringResource(Res.string.dv_zero_l5),
                description = stringResource(Res.string.dv_zero_l5_desc),
                checked = dv.zeroLevel5,
                enabled = enabled,
                isTablet = isTablet,
                onCheckedChange = { update(dv.copy(zeroLevel5 = it)) },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsSwitchRow(
                title = stringResource(Res.string.dv_strip_hdr10plus),
                description = stringResource(Res.string.dv_strip_hdr10plus_desc),
                checked = dv.stripHdr10Plus && dv.mode != DolbyVisionMode.HDR10_PLUS,
                enabled = enabled && dv.mode != DolbyVisionMode.HDR10_PLUS,
                isTablet = isTablet,
                onCheckedChange = { update(dv.copy(stripHdr10Plus = it)) },
            )
        }
    }
    if (showMode) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.dv7_handling_title),
            message = stringResource(Res.string.dv7_handling_dialog_subtitle),
            options = DolbyVisionMode.entries,
            selected = dv.mode,
            label = { stringResource(modeLabels.getValue(it).first) },
            description = { stringResource(modeLabels.getValue(it).second) },
            onSelect = {
                update(dv.withMode(it))
                showMode = false
            },
            onDismiss = { showMode = false },
        )
    }
}

@Composable
internal fun DolbyVisionAdvancedSection(isTablet: Boolean, dv: DolbyVisionSettings, enabled: Boolean) {
    val manual = dv.mode == DolbyVisionMode.DV81_LIBDOVI
    val selected = if (manual) dv.conversionMode else -1
    var showConversion by remember(manual, enabled) { mutableStateOf(false) }
    SettingsSection(title = stringResource(Res.string.dv_diagnostics), isTablet = isTablet) {
        SettingsGroup(isTablet = isTablet) {
            SettingsNavigationRow(
                title = stringResource(Res.string.dv_conversion_override),
                description = stringResource(
                    if (manual) conversionLabels.getValue(selected).first else Res.string.dv_conversion_disabled,
                ),
                enabled = enabled && manual,
                isTablet = isTablet,
                onClick = { showConversion = true },
            )
        }
    }
    if (showConversion) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.dv_conversion_override),
            message = stringResource(Res.string.dv_conversion_override_desc),
            options = conversionLabels.keys.toList(),
            selected = selected,
            label = { stringResource(conversionLabels.getValue(it).first) },
            description = { stringResource(conversionLabels.getValue(it).second) },
            onSelect = {
                PlayerSettingsRepository.setDolbyVision(dv.copy(conversionMode = it))
                showConversion = false
            },
            onDismiss = { showConversion = false },
        )
    }
}
