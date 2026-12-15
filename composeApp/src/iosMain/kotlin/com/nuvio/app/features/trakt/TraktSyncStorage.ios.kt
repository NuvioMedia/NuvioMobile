package com.nuvio.app.features.trakt

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults

internal actual object TraktSyncStorage {
    private const val PAYLOAD_KEY = "trakt_sync_snapshot"
    private const val PLAYBACK_KEY = "trakt_sync_playback"
    private const val MAPPINGS_KEY = "trakt_episode_mappings"

    actual fun loadPayload(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(PAYLOAD_KEY, profileId))

    actual fun savePayload(profileId: Int, payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = ProfileScopedKey.of(PAYLOAD_KEY, profileId))
        NSUserDefaults.standardUserDefaults.removeObjectForKey(ProfileScopedKey.of(PLAYBACK_KEY, profileId))
    }

    actual fun loadPlayback(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(PLAYBACK_KEY, profileId))

    actual fun savePlayback(profileId: Int, payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = ProfileScopedKey.of(PLAYBACK_KEY, profileId))
    }

    actual fun removeProfile(profileId: Int) {
        NSUserDefaults.standardUserDefaults.removeObjectForKey(ProfileScopedKey.of(PAYLOAD_KEY, profileId))
        NSUserDefaults.standardUserDefaults.removeObjectForKey(ProfileScopedKey.of(PLAYBACK_KEY, profileId))
        NSUserDefaults.standardUserDefaults.removeObjectForKey(ProfileScopedKey.of(MAPPINGS_KEY, profileId))
    }

    actual fun loadEpisodeMappings(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(MAPPINGS_KEY, profileId))

    actual fun saveEpisodeMappings(profileId: Int, payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = ProfileScopedKey.of(MAPPINGS_KEY, profileId))
    }
}
