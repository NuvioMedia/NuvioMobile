package com.nuvio.app.features.settings

import com.nuvio.app.core.diagnostics.SentryConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object SentrySettingsRepository {
    val isSupported: Boolean
        get() = SentrySettingsPlatform.crashReportsSupported && SentryConfig.DSN.isNotBlank()

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private var hasLoaded = false

    fun ensureLoaded() {
        if (hasLoaded) return
        loadFromDisk()
    }

    private fun loadFromDisk() {
        hasLoaded = true
        _enabled.value = SentrySettingsStorage.loadEnabled() ?: false
    }

    fun setEnabled(enabled: Boolean) {
        ensureLoaded()
        if (_enabled.value == enabled) return
        _enabled.value = enabled
        SentrySettingsStorage.saveEnabled(enabled)
    }
}
