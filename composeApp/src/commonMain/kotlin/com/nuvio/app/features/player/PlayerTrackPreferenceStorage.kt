package com.nuvio.app.features.player

data class PersistedPlayerTrackPreference(
    val subtitleType: String? = null,
    val subtitleLanguage: String? = null,
    val subtitleName: String? = null,
    val subtitleTrackId: String? = null,
    val addonSubtitleId: String? = null,
    val addonSubtitleUrl: String? = null,
    val addonSubtitleAddonName: String? = null,
    val audioLanguage: String? = null,
    val audioName: String? = null,
    val audioTrackId: String? = null,
    val subtitleIsForced: Boolean? = null,
)

object PersistedSubtitleSelectionType {
    const val INTERNAL = "INTERNAL"
    const val ADDON = "ADDON"
    const val DEVICE = "DEVICE"
    const val DISABLED = "DISABLED"
}

internal expect object PlayerTrackPreferenceStorage {
    fun load(contentId: String): PersistedPlayerTrackPreference?
    fun save(contentId: String, preference: PersistedPlayerTrackPreference)
    fun loadDeviceSubtitle(videoId: String): PersistedPlayerTrackPreference?
    fun saveDeviceSubtitle(videoId: String, preference: PersistedPlayerTrackPreference?)
    fun clearDeviceSubtitles(profileId: Int)
    fun loadSubtitleDelayMs(videoId: String): Int?
    fun saveSubtitleDelayMs(videoId: String, delayMs: Int)
    fun loadAudioDelayMs(audioOutputKey: String): Int?
    fun saveAudioDelayMs(audioOutputKey: String, delayMs: Int)
}

/** A legacy URL still needs the store's full directory and digest validation before use. */
internal fun LocalSubtitleTarget.devicePreference() =
    PlayerTrackPreferenceStorage.loadDeviceSubtitle(preferenceKey)
        ?: PlayerTrackPreferenceStorage.loadDeviceSubtitle(videoId)?.takeIf { ownsLegacyPreference(it) }

internal fun LocalSubtitleTarget.ownsLegacyPreference(preference: PersistedPlayerTrackPreference): Boolean =
    preference.addonSubtitleUrl?.let { DeviceSubtitleStorage.ownsUrl(this, it) } == true

internal fun LocalSubtitleTarget.clearLegacyDevicePreference() {
    val legacy = PlayerTrackPreferenceStorage.loadDeviceSubtitle(videoId) ?: return
    if (ownsLegacyPreference(legacy)) {
        PlayerTrackPreferenceStorage.saveDeviceSubtitle(videoId, null)
        PlayerTrackPreferenceStorage.saveSubtitleDelayMs(videoId, 0)
    }
}
