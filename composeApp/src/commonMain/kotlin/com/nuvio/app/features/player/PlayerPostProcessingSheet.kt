package com.nuvio.app.features.player

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_post_processing_brightness
import nuvio.composeapp.generated.resources.player_post_processing_contrast
import nuvio.composeapp.generated.resources.player_post_processing_effect_strength
import nuvio.composeapp.generated.resources.player_post_processing_gamma
import nuvio.composeapp.generated.resources.player_post_processing_hue
import nuvio.composeapp.generated.resources.player_post_processing_reset
import nuvio.composeapp.generated.resources.player_post_processing_reset_all
import nuvio.composeapp.generated.resources.player_post_processing_sharpness
import nuvio.composeapp.generated.resources.player_post_processing_title
import nuvio.composeapp.generated.resources.player_post_processing_saturation
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerPostProcessingSheet(
    visible: Boolean,
    settings: MpvVideoProcessingSettings,
    onSettingsChanged: (MpvVideoProcessingSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    NuvioModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = minOf(maxHeight * 0.9f, 720.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(stringResource(Res.string.player_post_processing_title), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { onSettingsChanged(MpvVideoProcessingSettings()) }) {
                        Text(stringResource(Res.string.player_post_processing_reset_all))
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MpvPostProcessingPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = settings.preset == preset,
                            onClick = { onSettingsChanged(preset.settings()) },
                            label = { Text(stringResource(preset.label)) },
                        )
                    }
                }
                val presetDefaults = settings.preset.settings()
                ProcessingSlider(Res.string.player_post_processing_brightness, settings.brightness, presetDefaults.brightness) {
                    onSettingsChanged(settings.copy(brightness = it))
                }
                ProcessingSlider(Res.string.player_post_processing_contrast, settings.contrast, presetDefaults.contrast) {
                    onSettingsChanged(settings.copy(contrast = it))
                }
                ProcessingSlider(Res.string.player_post_processing_saturation, settings.saturation, presetDefaults.saturation) {
                    onSettingsChanged(settings.copy(saturation = it))
                }
                ProcessingSlider(Res.string.player_post_processing_gamma, settings.gamma, presetDefaults.gamma) {
                    onSettingsChanged(settings.copy(gamma = it))
                }
                ProcessingSlider(Res.string.player_post_processing_hue, settings.hue, presetDefaults.hue) {
                    onSettingsChanged(settings.copy(hue = it))
                }
                ProcessingSlider(Res.string.player_post_processing_sharpness, settings.sharpness, presetDefaults.sharpness) {
                    onSettingsChanged(settings.copy(sharpness = it))
                }
                ProcessingSlider(Res.string.player_post_processing_effect_strength, settings.effectStrength, 100, 0..100) {
                    onSettingsChanged(settings.copy(effectStrength = it))
                }
            }
        }
    }
}

@Composable
private fun ProcessingSlider(
    label: org.jetbrains.compose.resources.StringResource,
    value: Int,
    resetValue: Int,
    range: IntRange = -100..100,
    onValueChanged: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("${stringResource(label)}: $value", style = MaterialTheme.typography.bodyMedium)
            TextButton(
                onClick = { onValueChanged(resetValue) },
                enabled = value != resetValue,
            ) {
                Text(stringResource(Res.string.player_post_processing_reset))
            }
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onValueChanged(it.roundToInt().coerceIn(range)) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
        )
    }
}
