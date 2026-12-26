package com.nuvio.app.features.notifications

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults

internal actual object EpisodeReleaseNotificationsStorage {
    private const val deviceSettingsKey = "episode_release_notifications_device_settings"
    private const val payloadKey = "episode_release_notifications_payload"

    actual fun loadDeviceSettingsPayload(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(deviceSettingsKey)

    actual fun saveDeviceSettingsPayload(payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(
            payload,
            forKey = deviceSettingsKey,
        )
    }

    actual fun loadLegacyProfilePayload(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(payloadKey, profileId))
}