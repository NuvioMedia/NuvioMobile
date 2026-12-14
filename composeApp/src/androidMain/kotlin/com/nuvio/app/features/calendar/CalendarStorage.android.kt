package com.nuvio.app.features.calendar

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object CalendarStorage {
    private const val preferencesName = "nuvio_calendar"
    private const val payloadKey = "calendar_payload"
    private const val viewModeKey = "calendar_view_mode"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadPayload(profileId: Int): String? =
        preferences?.getString(ProfileScopedKey.of(payloadKey, profileId), null)

    actual fun savePayload(profileId: Int, payload: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(payloadKey, profileId), payload)
            ?.apply()
    }

    actual fun loadViewMode(): String? =
        preferences?.getString(ProfileScopedKey.of(viewModeKey), null)

    actual fun saveViewMode(value: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(viewModeKey), value)
            ?.apply()
    }
}
