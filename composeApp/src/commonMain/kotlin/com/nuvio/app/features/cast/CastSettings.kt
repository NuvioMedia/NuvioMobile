package com.nuvio.app.features.cast

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Cast preferences. Direct sources are always proxied over the LAN so the TV
 * can receive the same headers as the phone. Compatibility transcoding is
 * optional because it is slower and writes a bounded cache file.
 */
data class CastSettingsUiState(
    val castEnabled: Boolean = true,
    val transcodeEnabled: Boolean = true,
)

object CastSettingsRepository {
    private val _uiState = MutableStateFlow(CastSettingsUiState())
    val uiState: StateFlow<CastSettingsUiState> = _uiState.asStateFlow()
    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val transcodeMode = CastSettingsStorage.loadTranscodeMode()
        _uiState.value = _uiState.value.copy(
            transcodeEnabled = transcodeMode?.uppercase() != "OFF",
        )
    }

    fun setTranscodeEnabled(enabled: Boolean) {
        ensureLoaded()
        _uiState.value = _uiState.value.copy(transcodeEnabled = enabled)
        CastSettingsStorage.saveTranscodeMode(if (enabled) "AUTO" else "OFF")
    }

    fun onProfileChanged() {
        loaded = false
        ensureLoaded()
    }

    fun clearLocalState() {
        loaded = false
        _uiState.value = CastSettingsUiState()
    }
}

// Kept for binary compat - no longer used (proxy/transcode removed)
internal expect object CastSettingsStorage {
    fun loadProxyEnabled(): Boolean?
    fun saveProxyEnabled(enabled: Boolean)
    fun loadTranscodeMode(): String?
    fun saveTranscodeMode(mode: String)
    fun loadMaxResolution(): String?
    fun saveMaxResolution(resolution: String)
    fun loadUseHardwareAcceleration(): Boolean?
    fun saveUseHardwareAcceleration(enabled: Boolean)
    fun loadTranscodeAudioToAac(): Boolean?
    fun saveTranscodeAudioToAac(enabled: Boolean)
}
