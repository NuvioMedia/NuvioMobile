package com.nuvio.app.features.home

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.storage.ProfileScopedKey

actual object HomeCatalogSettingsStorage {
    private const val preferencesName = "nuvio_home_catalog_settings"
    private const val payloadKey = "catalog_settings_payload"
    private const val addonFilterKey = "home_addon_filter_groups"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadPayload(): String? =
        preferences?.getString(ProfileScopedKey.of(payloadKey), null)

    actual fun savePayload(payload: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(payloadKey), payload)
            ?.apply()
    }

    actual fun isInitialized(): Boolean = preferences != null

    actual fun loadAddonFilterGroups(): String? =
        preferences?.getString(ProfileScopedKey.of(addonFilterKey), null)

    actual fun saveAddonFilterGroups(payload: String?) {
        preferences
            ?.edit()
            ?.apply {
                val key = ProfileScopedKey.of(addonFilterKey)
                if (payload == null) remove(key) else putString(key, payload)
            }
            ?.apply()
    }
}
