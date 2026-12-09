package com.nuvio.app.features.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal expect object BiometricUnlockSettingsStorage {
    fun loadEnabled(): Boolean?
    fun saveEnabled(enabled: Boolean)
}

internal expect object BiometricUnlockSettingsPlatform {
    val isSupported: Boolean
}

internal object BiometricUnlockSettingsRepository {
    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    val isSupported: Boolean
        get() = BiometricUnlockSettingsPlatform.isSupported

    private var hasLoaded = false

    fun ensureLoaded() {
        if (hasLoaded) return
        hasLoaded = true
        _enabled.value = BiometricUnlockSettingsStorage.loadEnabled() ?: false
    }

    fun setEnabled(enabled: Boolean) {
        check(!enabled || isSupported) { "Biometric unlock is not supported on this device" }
        ensureLoaded()
        if (_enabled.value == enabled) return
        _enabled.value = enabled
        BiometricUnlockSettingsStorage.saveEnabled(enabled)
    }
}
