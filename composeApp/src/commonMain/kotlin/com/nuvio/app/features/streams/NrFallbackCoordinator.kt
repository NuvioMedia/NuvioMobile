package com.nuvio.app.features.streams

import co.touchlab.kermit.Logger
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.plugins.PluginRunOutcome
import com.nuvio.app.features.plugins.PluginRunProblems
import com.nuvio.app.features.plugins.PluginRunState
import com.nuvio.app.features.plugins.PluginRuntimeResult
import com.nuvio.app.features.plugins.PluginScraper
import com.nuvio.app.features.plugins.PluginsUiState
import com.nuvio.app.features.plugins.pluginContentId
import com.nuvio.app.features.plugins.pluginSearchKey
import com.nuvio.app.features.tmdb.TmdbEnrichment
import com.nuvio.app.features.tmdb.TmdbMetadataService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Applies [transform] only while [MutableStateFlow.value]'s `requestToken` still matches [requestToken]. */
internal fun MutableStateFlow<StreamsUiState>.updateIfCurrent(
    requestToken: String,
    transform: (StreamsUiState) -> StreamsUiState,
): Boolean {
    var applied = false
    update { current ->
        if (current.requestToken != requestToken) {
            applied = false
            current
        } else {
            applied = true
            transform(current)
        }
    }
    return applied
}

internal data class NrRoutingOutcome(
    val primaryGroups: List<PluginProviderGroup>,
    val fallbackGroups: List<PluginProviderGroup>,
    val fallbackScraperCount: Int,
)

private data class NrFallbackSearchContext(
    val requestToken: String,
    val requestKey: String,
    val type: String,
    val videoId: String,
    val season: Int?,
    val episode: Int?,
    val fallbackGroups: List<PluginProviderGroup>,
    val installedAddonOrder: List<String>,
    val preferredGroupIds: Set<String>,
)

internal class NrFallbackCoordinator(
    private val summaryExpander: (String, Int) -> Unit = PluginRepository::expandSearchSummary,
    private val outcomeRecorder: (String, PluginRunOutcome) -> Unit = PluginRepository::recordSearchOutcome,
    private val scraperExecutor: suspend (PluginScraper, String, String, Int?, Int?) -> Result<List<PluginRuntimeResult>> =
        { scraper, tmdbId, mediaType, season, episode ->
            PluginRepository.executeScraper(
                scraper = scraper,
                tmdbId = tmdbId,
                mediaType = mediaType,
                season = season,
                episode = episode,
            )
        },
    private val enrichmentFetcher: suspend (String, String) -> TmdbEnrichment? =
        TmdbMetadataService::fetchPluginEnrichment,
    private val metaProvider: () -> com.nuvio.app.features.details.MetaDetails? =
        { MetaDetailsRepository.uiState.value.meta },
    private val enrichmentTimeoutMs: Long = 300L,
) {
    private val animeMapLog = Logger.withTag("AnimeMap")
    private var fallbackJob: Job? = null
    private var fallbackTimerJob: Job? = null
    private var fallbackContext: NrFallbackSearchContext? = null
    private var fallbackGuard: FallbackTriggerGuard? = null

    internal suspend fun awaitFallback() {
        fallbackJob?.join()
    }

    fun reset() {
        fallbackTimerJob?.cancel()
        fallbackJob?.cancel()
        fallbackTimerJob = null
        fallbackJob = null
        fallbackContext = null
        fallbackGuard = null
    }

    suspend fun resolveRoutingPlan(
        type: String,
        videoId: String,
        parentMetaId: String?,
        allEnabledScrapers: List<PluginScraper>,
        pluginUiState: PluginsUiState,
    ): NrRoutingOutcome {
        val startMs = kotlin.time.TimeSource.Monotonic.markNow()
        val failOpenPlan = PluginRoutingPlan(primary = allEnabledScrapers, fallback = emptyList())
        val routingPlan = try {
            val currentMeta = metaProvider()
                ?.takeIf { meta ->
                    val targetParent = parentMetaId ?: videoId.substringBefore(':')
                    meta.id == targetParent || meta.imdbId == targetParent
                }
            val hasAnimeIdPrefix = listOfNotNull(videoId, parentMetaId).any { id ->
                id.startsWith("kitsu:", ignoreCase = true) ||
                    id.startsWith("mal:", ignoreCase = true) ||
                    id.startsWith("anilist:", ignoreCase = true)
            }
            var timedOut = false
            val enrichment = if (currentMeta == null && !hasAnimeIdPrefix && allEnabledScrapers.isNotEmpty()) {
                val fetched = withTimeoutOrNull(enrichmentTimeoutMs) {
                    enrichmentFetcher(
                        pluginContentId(videoId = videoId, season = null, episode = null),
                        type,
                    )
                }
                if (fetched == null) timedOut = true
                fetched
            } else {
                null
            }
            if (currentMeta == null && !hasAnimeIdPrefix && timedOut && allEnabledScrapers.isNotEmpty()) {
                animeMapLog.i {
                    "SmartPluginRouter: fail-open (${enrichmentTimeoutMs}ms timeout) elapsed=${startMs.elapsedNow().inWholeMilliseconds}ms primary=${allEnabledScrapers.size}"
                }
                failOpenPlan
            } else {
                val isAnime = SmartPluginRouter.isAnimeContent(
                    type = type,
                    videoId = videoId,
                    parentMetaId = parentMetaId,
                    meta = currentMeta,
                    enrichment = enrichment,
                )
                SmartPluginRouter.splitScrapersForContent(allEnabledScrapers, isAnime).also { plan ->
                    animeMapLog.i {
                        "SmartPluginRouter: isAnime=$isAnime primary=${plan.primary.size} fallback=${plan.fallback.size} routingMs=${startMs.elapsedNow().inWholeMilliseconds} type=$type id=$videoId"
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            animeMapLog.i {
                "SmartPluginRouter: fail-open (${e.message ?: e::class.simpleName}) elapsed=${startMs.elapsedNow().inWholeMilliseconds}ms primary=${allEnabledScrapers.size}"
            }
            failOpenPlan
        }
        return NrRoutingOutcome(
            primaryGroups = routingPlan.primary.toPluginProviderGroups(
                repositories = pluginUiState.repositories,
                groupByRepository = pluginUiState.groupStreamsByRepository,
            ),
            fallbackGroups = routingPlan.fallback.toPluginProviderGroups(
                repositories = pluginUiState.repositories,
                groupByRepository = pluginUiState.groupStreamsByRepository,
            ),
            fallbackScraperCount = routingPlan.fallback.size,
        )
    }

    fun arm(
        timerScope: CoroutineScope,
        fallbackScope: CoroutineScope,
        requestToken: String,
        requestKey: String,
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        fallbackGroups: List<PluginProviderGroup>,
        installedAddonOrder: List<String>,
        preferredGroupIds: Set<String>,
        uiState: MutableStateFlow<StreamsUiState>,
        isPrimaryEmpty: suspend () -> Boolean,
    ) {
        if (fallbackGroups.isEmpty()) return
        val ctx = NrFallbackSearchContext(
            requestToken = requestToken,
            requestKey = requestKey,
            type = type,
            videoId = videoId,
            season = season,
            episode = episode,
            fallbackGroups = fallbackGroups,
            installedAddonOrder = installedAddonOrder,
            preferredGroupIds = preferredGroupIds,
        )
        val guard = FallbackTriggerGuard()
        fallbackContext = ctx
        fallbackGuard = guard
        fallbackTimerJob = timerScope.launch {
            delay(SmartPluginRouter.FALLBACK_TIMEOUT_MS)
            if (isPrimaryEmpty()) {
                trigger(fallbackScope, ctx, guard, FallbackTriggerReason.TIMEOUT_45S, uiState)
            }
        }
    }

    fun willTriggerOnCompletion(primaryStreams: List<StreamItem>): Boolean =
        fallbackContext != null &&
            fallbackGuard != null &&
            SmartPluginRouter.completionFallbackReason(primaryStreams) != null

    suspend fun onPrimaryCompleted(
        fallbackScope: CoroutineScope,
        primaryStreams: List<StreamItem>,
        uiState: MutableStateFlow<StreamsUiState>,
    ) {
        fallbackTimerJob?.cancel()
        val ctx = fallbackContext ?: return
        val guard = fallbackGuard ?: return
        val reason = SmartPluginRouter.completionFallbackReason(primaryStreams) ?: return
        trigger(fallbackScope, ctx, guard, reason, uiState)
    }

    suspend fun triggerManualFallback(
        fallbackScope: CoroutineScope,
        uiState: MutableStateFlow<StreamsUiState>,
    ) {
        fallbackTimerJob?.cancel()
        val ctx = fallbackContext ?: return
        val guard = fallbackGuard ?: return
        if (uiState.value.requestToken != ctx.requestToken) return
        trigger(fallbackScope, ctx, guard, FallbackTriggerReason.MANUAL, uiState)
    }

    private suspend fun trigger(
        fallbackScope: CoroutineScope,
        ctx: NrFallbackSearchContext,
        guard: FallbackTriggerGuard,
        reason: FallbackTriggerReason,
        uiState: MutableStateFlow<StreamsUiState>,
    ) {
        if (!guard.tryAcquire()) return
        val scrapersTotal = ctx.fallbackGroups.sumOf { it.scrapers.size }
        animeMapLog.i { "SmartPluginRouter: starting fallback count=$scrapersTotal reason=${reason.logLabel}" }
        launchFallbackSearch(fallbackScope, ctx, uiState)
    }

    private fun launchFallbackSearch(
        fallbackScope: CoroutineScope,
        ctx: NrFallbackSearchContext,
        uiState: MutableStateFlow<StreamsUiState>,
    ) {
        if (fallbackJob?.isActive == true) return
        fallbackContext = null
        val scrapersTotal = ctx.fallbackGroups.sumOf { it.scrapers.size }
        if (scrapersTotal == 0 || uiState.value.requestToken != ctx.requestToken) return

        val remainingByAddonId = ctx.fallbackGroups
            .associate { it.addonId to it.scrapers.size }
            .toMutableMap()
        val firstErrorByAddonId = mutableMapOf<String, String>()
        val stateMutex = Mutex()
        val summaryKey = pluginSearchKey(ctx.type, ctx.videoId, ctx.season, ctx.episode)
        summaryExpander(summaryKey, scrapersTotal)

        val appliedInitial = uiState.updateIfCurrent(ctx.requestToken) { current ->
            val existingIds = current.groups.map { it.addonId }.toSet()
            val addedLoadingGroups = ctx.fallbackGroups
                .filter { it.addonId !in existingIds }
                .map { pg ->
                    AddonStreamGroup(
                        addonName = pg.addonName,
                        addonId = pg.addonId,
                        streams = emptyList(),
                        isLoading = true,
                    )
                }
            val updatedGroups = StreamAutoPlaySelector.orderAddonStreams(
                groups = current.groups.map { g ->
                    if (ctx.fallbackGroups.any { it.addonId == g.addonId }) g.copy(isLoading = true) else g
                } + addedLoadingGroups,
                installedOrder = ctx.installedAddonOrder,
                preferredGroupIds = ctx.preferredGroupIds,
            )
            current.copy(
                groups = updatedGroups,
                activeAddonIds = updatedGroups.map { it.addonId }.toSet(),
                isAnyLoading = true,
                isLoadingFallback = true,
                fallbackScraperCount = 0,
            )
        }
        if (!appliedInitial) return

        fallbackJob = fallbackScope.launch {
            try {
                coroutineScope {
                    ctx.fallbackGroups.forEach { providerGroup ->
                        providerGroup.scrapers.forEach { scraper ->
                            launch {
                                val problems = PluginRunProblems()
                                val completion = withContext(problems) {
                                    scraperExecutor(
                                        scraper,
                                        pluginContentId(
                                            videoId = ctx.videoId,
                                            season = ctx.season,
                                            episode = ctx.episode,
                                        ),
                                        ctx.type,
                                        ctx.season,
                                        ctx.episode,
                                    )
                                }.fold(
                                    onSuccess = { results ->
                                        outcomeRecorder(summaryKey, problems.outcome(scraper.id, results.size))
                                        StreamLoadCompletion.PluginScraper(
                                            addonId = providerGroup.addonId,
                                            streams = results.map { result ->
                                                result.toStreamItem(
                                                    scraper = scraper,
                                                    addonName = providerGroup.addonName,
                                                    addonId = providerGroup.addonId,
                                                    includeScraperNameInSubtitle = false,
                                                )
                                            },
                                            error = null,
                                        )
                                    },
                                    onFailure = { error ->
                                        if (error is CancellationException) {
                                            outcomeRecorder(summaryKey, PluginRunOutcome(scraper.id, PluginRunState.STOPPED))
                                            throw error
                                        }
                                        problems.noteFailure(error)
                                        outcomeRecorder(summaryKey, problems.outcome(scraper.id, 0))
                                        StreamLoadCompletion.PluginScraper(
                                            addonId = providerGroup.addonId,
                                            streams = emptyList(),
                                            error = error.message,
                                        )
                                    },
                                )
                                stateMutex.withLock {
                                    val remaining = ((remainingByAddonId[completion.addonId] ?: 1) - 1).coerceAtLeast(0)
                                    remainingByAddonId[completion.addonId] = remaining
                                    if (!completion.error.isNullOrBlank() && firstErrorByAddonId[completion.addonId].isNullOrBlank()) {
                                        firstErrorByAddonId[completion.addonId] = completion.error
                                    }
                                    val anyFallbackRemaining = remainingByAddonId.values.any { it > 0 }
                                    val firstError = firstErrorByAddonId[completion.addonId]
                                    uiState.updateIfCurrent(ctx.requestToken) { current ->
                                        val updated = StreamAutoPlaySelector.orderAddonStreams(
                                            groups = current.groups.map { group ->
                                                if (group.addonId != completion.addonId) {
                                                    group
                                                } else {
                                                    val mergedStreams = if (completion.streams.isEmpty()) {
                                                        group.streams
                                                    } else {
                                                        (group.streams + completion.streams).sortedForGroupedDisplay()
                                                    }
                                                    val stillLoading = remaining > 0
                                                    val finalError = if (mergedStreams.isEmpty() && !stillLoading) {
                                                        firstError
                                                    } else {
                                                        null
                                                    }
                                                    group.copy(
                                                        streams = mergedStreams,
                                                        isLoading = stillLoading,
                                                        error = finalError,
                                                    )
                                                }
                                            },
                                            installedOrder = ctx.installedAddonOrder,
                                            preferredGroupIds = ctx.preferredGroupIds,
                                        )
                                        val anyLoading = updated.any { it.isLoading }
                                        current.copy(
                                            groups = updated,
                                            isAnyLoading = anyLoading,
                                            isLoadingFallback = anyFallbackRemaining,
                                            emptyStateReason = updated.toEmptyStateReason(anyLoading),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    stateMutex.withLock {
                        uiState.updateIfCurrent(ctx.requestToken) { current ->
                            current.copy(isLoadingFallback = false)
                        }
                    }
                }
            }
        }
    }
}
