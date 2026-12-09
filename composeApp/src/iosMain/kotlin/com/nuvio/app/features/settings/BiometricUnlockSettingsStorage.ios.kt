package com.nuvio.app.features.settings

internal actual object BiometricUnlockSettingsPlatform {
    actual val isSupported: Boolean = false
}

internal actual object BiometricUnlockSettingsStorage {
    actual fun loadEnabled(): Boolean? = false
    actual fun saveEnabled(enabled: Boolean) = Unit
}
