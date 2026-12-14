package com.nuvio.app.features.plugins

import kotlinx.coroutines.flow.StateFlow

expect object PluginRepository {
    val uiState: StateFlow<PluginsUiState>
    val searchSummaries: StateFlow<Map<String, PluginSearchSummary>>

    fun initialize()

    suspend fun preload(profileId: Int)

    fun onProfileChanged(profileId: Int)

    fun clearLocalState()

    suspend fun pullFromServer(profileId: Int)

    suspend fun addRepository(rawUrl: String): AddPluginRepositoryResult

    fun removeRepository(manifestUrl: String)

    fun refreshAll()

    fun refreshRepository(manifestUrl: String, pushAfterRefresh: Boolean = false)

    fun toggleScraper(scraperId: String, enabled: Boolean)

    fun setPluginsEnabled(enabled: Boolean)

    fun setGroupStreamsByRepository(enabled: Boolean)

    fun setScraperTimeoutSeconds(seconds: Int)

    fun setLocalPluginSearchPaused(paused: Boolean)

    fun getEnabledScrapersForType(type: String): List<PluginScraper>

    fun startSearchSummary(contentKey: String, total: Int)

    fun expandSearchSummary(contentKey: String, additionalTotal: Int)

    fun recordSearchOutcome(contentKey: String, outcome: PluginRunOutcome)

    fun finishSearchSummary(contentKey: String, plannedScraperIds: List<String>)

    suspend fun runHealthCheck()

    suspend fun testScraper(scraperId: String): Result<List<PluginRuntimeResult>>

    suspend fun executeScraper(
        scraper: PluginScraper,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
    ): Result<List<PluginRuntimeResult>>
}