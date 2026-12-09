package com.nuvio.app.features.settings

import android.content.Context
import android.content.SharedPreferences
import android.os.Build

internal actual object BiometricUnlockSettingsPlatform {
    actual val isSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
}

internal actual object BiometricUnlockSettingsStorage {
    private const val preferencesName = "nuvio_biometric_settings"
    private const val enabledKey = "app_unlock_enabled"

    @Volatile
    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadEnabled(): Boolean? =
        preferences?.let { prefs ->
            if (prefs.contains(enabledKey)) prefs.getBoolean(enabledKey, false) else null
        }

    actual fun saveEnabled(enabled: Boolean) {
        preferences?.edit()?.putBoolean(enabledKey, enabled)?.apply()
    }
}
