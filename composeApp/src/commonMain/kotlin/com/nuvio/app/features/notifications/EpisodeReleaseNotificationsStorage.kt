package com.nuvio.app.features.notifications

internal expect object EpisodeReleaseNotificationsStorage {
    fun loadDeviceSettingsPayload(): String?
    fun saveDeviceSettingsPayload(payload: String)
    fun loadLegacyProfilePayload(profileId: Int): String?
}