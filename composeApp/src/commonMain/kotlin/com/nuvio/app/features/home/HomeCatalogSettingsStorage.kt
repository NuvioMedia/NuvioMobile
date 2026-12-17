package com.nuvio.app.features.home

internal expect object HomeCatalogSettingsStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)
    fun isInitialized(): Boolean
    fun loadAddonFilterGroups(): String?
    fun saveAddonFilterGroups(payload: String?)
}
