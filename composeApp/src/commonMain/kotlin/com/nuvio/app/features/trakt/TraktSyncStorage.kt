package com.nuvio.app.features.trakt

internal expect object TraktSyncStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)
    fun removeProfile(profileId: Int)
}
