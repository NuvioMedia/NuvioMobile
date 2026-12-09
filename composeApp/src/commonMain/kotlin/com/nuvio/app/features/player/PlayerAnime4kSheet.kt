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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_playback_anime4k
import nuvio.composeapp.generated.resources.settings_playback_anime4k_darken
import nuvio.composeapp.generated.resources.settings_playback_anime4k_deblur
import nuvio.composeapp.generated.resources.settings_playback_anime4k_in_4k
import nuvio.composeapp.generated.resources.settings_playback_anime4k_mode
import nuvio.composeapp.generated.resources.settings_playback_anime4k_quality
import nuvio.composeapp.generated.resources.settings_playback_anime4k_thin
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerAnime4kSheet(
    visible: Boolean,
    settings: PlayerSettingsUiState,
    onEnabledChanged: (Boolean) -> Unit,
    onModeChanged: (AndroidAnime4kMode) -> Unit,
    onQualityChanged: (AndroidAnime4kQuality) -> Unit,
    onIn4kChanged: (Boolean) -> Unit,
    onDarkenChanged: (Boolean) -> Unit,
    onThinChanged: (Boolean) -> Unit,
    onDeblurChanged: (Boolean) -> Unit,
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
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    stringResource(Res.string.settings_playback_anime4k),
                    style = MaterialTheme.typography.titleLarge,
                )
                Anime4kSwitchRow(
                    label = stringResource(Res.string.settings_playback_anime4k),
                    checked = settings.androidAnime4kEnabled,
                    enabled = true,
                    onCheckedChange = onEnabledChanged,
                )
                Text(stringResource(Res.string.settings_playback_anime4k_mode), style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AndroidAnime4kMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.androidAnime4kMode == mode,
                            onClick = { onModeChanged(mode) },
                            label = { Text(mode.label) },
                            enabled = settings.androidAnime4kEnabled,
                        )
                    }
                }
                Text(stringResource(Res.string.settings_playback_anime4k_quality), style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AndroidAnime4kQuality.entries.forEach { quality ->
                        FilterChip(
                            selected = settings.androidAnime4kQuality == quality,
                            onClick = { onQualityChanged(quality) },
                            label = { Text(quality.label) },
                            enabled = settings.androidAnime4kEnabled,
                        )
                    }
                }
                Anime4kSwitchRow(
                    label = stringResource(Res.string.settings_playback_anime4k_in_4k),
                    checked = settings.androidAnime4kIn4kEnabled,
                    enabled = settings.androidAnime4kEnabled,
                    onCheckedChange = onIn4kChanged,
                )
                Anime4kSwitchRow(
                    label = stringResource(Res.string.settings_playback_anime4k_darken),
                    checked = settings.androidAnime4kDarkenEnabled,
                    enabled = settings.androidAnime4kEnabled,
                    onCheckedChange = onDarkenChanged,
                )
                Anime4kSwitchRow(
                    label = stringResource(Res.string.settings_playback_anime4k_thin),
                    checked = settings.androidAnime4kThinEnabled,
                    enabled = settings.androidAnime4kEnabled,
                    onCheckedChange = onThinChanged,
                )
                Anime4kSwitchRow(
                    label = stringResource(Res.string.settings_playback_anime4k_deblur),
                    checked = settings.androidAnime4kDeblurEnabled,
                    enabled = settings.androidAnime4kEnabled,
                    onCheckedChange = onDeblurChanged,
                )
            }
        }
    }
}

@Composable
private fun Anime4kSwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    }
}
