package com.nuvio.app.features.downloads

internal expect object DownloadsSettingsStorage {
    fun loadPayload(): String?

    fun savePayload(payload: String)
}
