package com.nuvio.app.features.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/** Deliberately explicit apply: no stream of JNI writes while moving a slider. */
@Composable
internal fun MpvPictureSettingsModal(
    visible: Boolean,
    controller: PlayerEngineController?,
    onDismiss: () -> Unit,
) {
    if (!visible || controller?.playbackEngine != AndroidPlaybackEngine.Libmpv) return
    var state by remember(controller) { mutableStateOf<MpvPictureState?>(null) }
    var draft by remember(controller) { mutableStateOf(MpvPictureTuning()) }
    var busy by remember(controller) { mutableStateOf(true) }
    var failed by remember(controller) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(controller) {
        try {
            state = controller.readMpvPictureState()
            draft = state?.tuning?.bounded() ?: MpvPictureTuning()
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            failed = true
        } finally {
            busy = false
        }
    }
    fun apply(value: MpvPictureTuning) {
        val snapshot = state ?: return
        if (busy) return
        busy = true
        scope.launch {
            try {
                val result = controller.applyMpvPictureTuning(snapshot.generation, value)
                failed = result == null
                if (result != null) {
                    state = result
                    draft = result.tuning.bounded()
                } else {
                    state = controller.readMpvPictureState()
                    draft = state?.tuning?.bounded() ?: MpvPictureTuning()
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                failed = true
                state = null
            } finally {
                busy = false
            }
        }
    }
    PlayerSidePanel(visible = true, onDismiss = onDismiss) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            PlayerPanelHeader(title = stringResource(Res.string.player_video_settings_title)) {
                PlayerDialogButton(label = stringResource(Res.string.action_close), onClick = onDismiss)
            }
            Text(stringResource(Res.string.plus_mpv_picture_description), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (state == null) {
                if (!busy) Text(stringResource(Res.string.plus_mpv_picture_unavailable))
            } else {
                MpvPictureSlider(stringResource(Res.string.player_video_settings_brightness), draft.brightness, !busy) {
                    draft = draft.copy(brightness = it)
                }
                MpvPictureSlider(stringResource(Res.string.player_video_settings_contrast), draft.contrast, !busy) {
                    draft = draft.copy(contrast = it)
                }
                MpvPictureSlider(stringResource(Res.string.player_video_settings_gamma), draft.gamma, !busy) {
                    draft = draft.copy(gamma = it)
                }
                if (state?.shadowBoostAvailable == true) {
                    val labels = listOf(
                        Res.string.plus_shadow_off, Res.string.plus_shadow_low,
                        Res.string.plus_shadow_medium, Res.string.plus_shadow_high,
                    )
                    MpvPictureSlider(
                        stringResource(Res.string.plus_shadow_title) + ": " +
                            stringResource(labels[draft.shadowBoost.ordinal]),
                        draft.shadowBoost.ordinal, !busy, 0..3, showNumber = false,
                    ) { draft = draft.copy(shadowBoost = MpvShadowBoost.entries[it]) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { apply(draft) }, enabled = !busy && draft != state?.tuning) {
                        Text(stringResource(Res.string.plus_mpv_picture_apply))
                    }
                    Button(onClick = { apply(MpvPictureTuning()) }, enabled = !busy) {
                        Text(stringResource(Res.string.player_video_settings_reset_tuning))
                    }
                }
            }
            if (failed) Text(stringResource(Res.string.plus_mpv_picture_failed), color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun MpvPictureSlider(
    title: String, value: Int, enabled: Boolean, range: IntRange = -50..50,
    showNumber: Boolean = true, onChange: (Int) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(if (showNumber) "$title: $value" else title)
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt().coerceIn(range)) },
            enabled = enabled,
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = range.last - range.first - 1,
        )
    }
}
