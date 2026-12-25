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

private val conversionLabels = mapOf(
    -1 to Res.string.dv_conversion_default,
    0 to Res.string.dv_conversion_copy,
    1 to Res.string.dv_conversion_mel,
    2 to Res.string.dv_conversion_81,
    3 to Res.string.dv_conversion_84,
    4 to Res.string.dv_conversion_mapping,
)

@Composable
internal fun DolbyVisionSettingsSection(isTablet: Boolean, dv: DolbyVisionSettings, enabled: Boolean) {
    var showMode by remember { mutableStateOf(false) }
    var showConversion by remember { mutableStateOf(false) }
    val update = PlayerSettingsRepository::setDolbyVision
    SettingsSection(title = stringResource(Res.string.dv7_handling_title), isTablet = isTablet) {
        SettingsGroup(isTablet = isTablet) {
            SettingsNavigationRow(
                title = stringResource(Res.string.dv_mode),
                description = stringResource(modeLabels.getValue(dv.mode).first),
                enabled = enabled,
                isTablet = isTablet,
                onClick = { showMode = true },
            )
            if (dv.mode == DolbyVisionMode.DV81_LIBDOVI) {
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.dv5_conversion),
                    description = stringResource(Res.string.dv5_conversion_desc),
                    checked = dv.convertProfile5,
                    enabled = enabled,
                    isTablet = isTablet,
                    onCheckedChange = { update(dv.copy(convertProfile5 = it)) },
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.dv_preserve_mapping),
                    description = stringResource(Res.string.dv_preserve_mapping_desc),
                    checked = dv.preserveMapping,
                    enabled = enabled && dv.conversionMode == -1,
                    isTablet = isTablet,
                    onCheckedChange = { update(dv.copy(preserveMapping = it)) },
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = stringResource(Res.string.dv_conversion_override),
                    description = stringResource(conversionLabels.getValue(dv.conversionMode)),
                    enabled = enabled,
                    isTablet = isTablet,
                    onClick = { showConversion = true },
                )
            }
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
            options = DolbyVisionMode.entries,
            selected = dv.mode,
            label = { stringResource(modeLabels.getValue(it).first) },
            description = { stringResource(modeLabels.getValue(it).second) },
            onSelect = {
                update(dv.copy(mode = it))
                showMode = false
            },
            onDismiss = { showMode = false },
        )
    }
    if (showConversion) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.dv_conversion_override),
            options = conversionLabels.keys.toList(),
            selected = dv.conversionMode,
            label = { stringResource(conversionLabels.getValue(it)) },
            onSelect = {
                update(dv.copy(conversionMode = it))
                showConversion = false
            },
            onDismiss = { showConversion = false },
        )
    }
}
