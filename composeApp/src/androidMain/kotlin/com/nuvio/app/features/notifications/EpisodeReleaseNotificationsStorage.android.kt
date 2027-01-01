package com.nuvio.app.features.notifications

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object EpisodeReleaseNotificationsStorage {
    private const val preferencesName = "nuvio_episode_release_notifications"
    private const val deviceSettingsKey = "episode_release_notifications_device_settings"
    private const val payloadKey = "episode_release_notifications_payload"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadDeviceSettingsPayload(): String? =
        preferences?.getString(deviceSettingsKey, null)

    actual fun saveDeviceSettingsPayload(payload: String) {
        preferences
            ?.edit()
            ?.putString(deviceSettingsKey, payload)
            ?.apply()
    }

    actual fun loadLegacyProfilePayload(profileId: Int): String? =
        preferences?.getString(ProfileScopedKey.of(payloadKey, profileId), null)
}