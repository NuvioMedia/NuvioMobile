package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

/**
 * Restores the audio delay saved for the output media plays on, when the player remembers it per
 * device, and keeps the engine on the current delay. Without that setting the delay lasts until
 * the player closes. The current stream's own delay hint is added on top and never saved.
 */
@Composable
internal fun PlayerScreenRuntime.BindAudioDelayEffects() {
    val outputKey = rememberAudioOutputKey(enabled = playerSettingsUiState.rememberAudioDelayPerDevice)

    LaunchedEffect(outputKey) {
        audioOutputKey = outputKey
        if (outputKey != null) {
            audioDelayParts = audioDelayParts.copy(
                deviceMs = PlayerTrackPreferenceStorage.loadAudioDelayMs(outputKey) ?: 0,
            )
        }
    }

    LaunchedEffect(activeStream) {
        val hints = activeStream?.behaviorHints
        audioDelayParts = audioDelayParts.withStream(hints?.audioDelayMs, hints?.audioDelayLanguage)
    }

    val selectedAudio = audioTracks.firstOrNull { it.index == selectedAudioIndex }
    val embeddedSubtitle = subtitleTracks
        .takeIf { selectedAddonSubtitleId == null && !useCustomSubtitles }
        ?.firstOrNull { it.index == selectedSubtitleIndex }
    LaunchedEffect(audioDelayParts, selectedAudio?.language, embeddedSubtitle?.language, embeddedSubtitle == null) {
        audioDelayParts = audioDelayParts.withSelectedAudio(selectedAudio)
        streamSubtitleOffsetMs = audioDelayParts.subtitleOffsetMs(embeddedSubtitle)
    }

    LaunchedEffect(playerController, audioDelayMs) {
        playerController?.setAudioDelayMs(audioDelayMs)
    }
}

internal fun PlayerScreenRuntime.setAudioDelay(delayMs: Int) {
    audioDelayParts = audioDelayParts.withManualTotal(delayMs)
    audioDelayParts.persistableDeviceMs?.let { deviceMs ->
        audioOutputKey?.let { PlayerTrackPreferenceStorage.saveAudioDelayMs(it, deviceMs) }
    }
    playerController?.setAudioDelayMs(audioDelayMs)
}
