package com.nuvio.app.features.trakt

internal expect object TraktSyncStorage {
    fun loadPayload(profileId: Int): String?
    fun savePayload(profileId: Int, payload: String)
    fun loadPlayback(profileId: Int): String?
    fun savePlayback(profileId: Int, payload: String)
    fun loadEpisodeMappings(profileId: Int): String?
    fun saveEpisodeMappings(profileId: Int, payload: String)
    fun removeProfile(profileId: Int)
}
