package com.nuvio.app.features.settings

internal expect object DnsOverHttpsSettingsStorage {
    fun loadEnabled(): Boolean?
    fun saveEnabled(enabled: Boolean)
}
