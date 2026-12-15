package com.nuvio.app.features.trakt

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object TraktSyncStorage {
    private const val PREFERENCES_NAME = "nuvio_trakt_sync"
    private const val PAYLOAD_KEY = "trakt_sync_snapshot"
    private const val PLAYBACK_KEY = "trakt_sync_playback"
    private const val MAPPINGS_PREFERENCES_NAME = "nuvio_trakt_episode_mappings"
    private const val MAPPINGS_KEY = "trakt_episode_mappings"

    private var preferences: SharedPreferences? = null
    private var mappingPreferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        mappingPreferences = context.getSharedPreferences(MAPPINGS_PREFERENCES_NAME, Context.MODE_PRIVATE)
    }

    actual fun loadPayload(profileId: Int): String? =
        preferences?.getString(ProfileScopedKey.of(PAYLOAD_KEY, profileId), null)

    actual fun savePayload(profileId: Int, payload: String) {
        preferences?.edit()
            ?.putString(ProfileScopedKey.of(PAYLOAD_KEY, profileId), payload)
            ?.remove(ProfileScopedKey.of(PLAYBACK_KEY, profileId))
            ?.apply()
    }

    actual fun loadPlayback(profileId: Int): String? =
        preferences?.getString(ProfileScopedKey.of(PLAYBACK_KEY, profileId), null)

    actual fun savePlayback(profileId: Int, payload: String) {
        preferences?.edit()?.putString(ProfileScopedKey.of(PLAYBACK_KEY, profileId), payload)?.apply()
    }

    actual fun removeProfile(profileId: Int) {
        preferences?.edit()
            ?.remove(ProfileScopedKey.of(PAYLOAD_KEY, profileId))
            ?.remove(ProfileScopedKey.of(PLAYBACK_KEY, profileId))
            ?.apply()
        mappingPreferences?.edit()?.remove(ProfileScopedKey.of(MAPPINGS_KEY, profileId))?.apply()
    }

    actual fun loadEpisodeMappings(profileId: Int): String? =
        mappingPreferences?.getString(ProfileScopedKey.of(MAPPINGS_KEY, profileId), null)

    actual fun saveEpisodeMappings(profileId: Int, payload: String) {
        mappingPreferences?.edit()?.putString(ProfileScopedKey.of(MAPPINGS_KEY, profileId), payload)?.apply()
    }
}
