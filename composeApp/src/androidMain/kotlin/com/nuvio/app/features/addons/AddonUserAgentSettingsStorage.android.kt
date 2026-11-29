package com.nuvio.app.features.addons

import android.content.Context
import android.content.SharedPreferences

internal actual object AddonUserAgentSettingsStorage {
    private const val preferencesName = "nuvio_addon_request_settings"
    private const val suffixKey = "user_agent_suffix"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadSuffix(): String? =
        preferences?.getString(suffixKey, null)

    actual fun saveSuffix(suffix: String) {
        preferences
            ?.edit()
            ?.putString(suffixKey, suffix)
            ?.apply()
    }
}
