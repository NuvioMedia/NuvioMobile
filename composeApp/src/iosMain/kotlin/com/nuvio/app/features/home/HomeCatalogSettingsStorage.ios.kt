package com.nuvio.app.features.home

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults

actual object HomeCatalogSettingsStorage {
    private const val payloadKey = "catalog_settings_payload"
    private const val addonFilterKey = "home_addon_filter_groups"

    actual fun loadPayload(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(payloadKey))

    actual fun savePayload(payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = ProfileScopedKey.of(payloadKey))
    }

    actual fun isInitialized(): Boolean = true

    actual fun loadAddonFilterGroups(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(addonFilterKey))

    actual fun saveAddonFilterGroups(payload: String?) {
        val key = ProfileScopedKey.of(addonFilterKey)
        if (payload == null) {
            NSUserDefaults.standardUserDefaults.removeObjectForKey(key)
        } else {
            NSUserDefaults.standardUserDefaults.setObject(payload, forKey = key)
        }
    }
}
