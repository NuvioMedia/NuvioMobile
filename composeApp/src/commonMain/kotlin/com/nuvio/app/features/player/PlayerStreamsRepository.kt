package com.nuvio.app.features.player

import co.touchlab.kermit.Logger
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DebridStreamPresentation
import com.nuvio.app.features.debrid.DirectDebridStreamPreparer
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.plugins.PluginsUiState
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.InstalledStreamAddonTarget
import com.nuvio.app.features.streams.NrFallbackCoordinator
import com.nuvio.app.features.streams.PluginProviderGroup
import com.nuvio.app.features.streams.StreamAutoPlaySelector
import com.nuvio.app.features.streams.StreamBadgePresentation
import com.nuvio.app.features.streams.StreamBadgeSettingsRepository
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamLoadCompletion
import com.nuvio.app.features.streams.StreamQualityFilter
import com.nuvio.app.features.streams.StreamSearchSessions
import com.nuvio.app.features.streams.StreamSearchTargets
import com.nuvio.app.features.streams.StreamsEmptyStateReason
import com.nuvio.app.features.streams.withoutPendingGroups
import com.nuvio.app.features.streams.StreamsUiState
import com.nuvio.app.features.streams.SynchronizedStreamList
import com.nuvio.app.features.streams.sortedForGroupedDisplay
import com.nuvio.app.features.streams.streamAddonInstanceId
import com.nuvio.app.features.streams.supportsStream
import com.nuvio.app.features.streams.toEmptyStateReason
import com.nuvio.app.features.streams.toPluginProviderGroups
import com.nuvio.app.features.streams.updateIfCurrent
import com.nuvio.app.features.usenet.BuiltInUsenetOrder
import com.nuvio.app.features.usenet.UsenetPlayback
import com.nuvio.app.features.usenet.UsenetRepository
import com.nuvio.app.features.usenet.UsenetStreamSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val PLAYER_ENRICHMENT_ROUTING_TIMEOUT_MS = 2_500L

/**
 * Dedicated stream fetcher for use inside the player (sources & episodes panels).
 * Uses its own state so it doesn't interfere with the main [StreamsRepository].
 */
object PlayerStreamsRepository {
    private val log = Logger.withTag("PlayerStreamsRepo")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var requestSeq = 0L

    // source panel
    private val _sourceState = MutableStateFlow(StreamsUiState())
    val sourceState: StateFlow<StreamsUiState> = _sourceState.asStateFlow()
    private var sourceJob: Job? = null
    private var sourceRequestKey: String? = null
    private val sourceFallback = NrFallbackCoordinator(enrichmentTimeoutMs = PLAYER_ENRICHMENT_ROUTING_TIMEOUT_MS)

    // episode streams panel
    private val _episodeStreamsState = MutableStateFlow(StreamsUiState())
    val episodeStreamsState: StateFlow<StreamsUiState> = _episodeStreamsState.asStateFlow()
    private var episodeStreamsJob: Job? = null
    private var episodeStreamsRequestKey: String? = null
    private val episodeFallback = NrFallbackCoordinator(enrichmentTimeoutMs = PLAYER_ENRICHMENT_ROUTING_TIMEOUT_MS)

    private var fallbackCoordinatorOverride: NrFallbackCoordinator? = null
    private var pluginUiStateOverride: PluginsUiState? = null
    private var enabledScrapersOverride: ((String) -> List<com.nuvio.app.features.plugins.PluginScraper>)? = null
    private var streamSearchOverride: ((Int, StreamSearchTargets, Boolean) -> Flow<StreamLoadCompletion>)? = null

    internal fun setRoutingDependenciesForTest(
        fallbackCoordinator: NrFallbackCoordinator? = null,
        pluginUiState: PluginsUiState? = null,
        enabledScrapers: ((String) -> List<com.nuvio.app.features.plugins.PluginScraper>)? = null,
        streamSearch: ((Int, StreamSearchTargets, Boolean) -> Flow<StreamLoadCompletion>)? = null,
    ) {
        fallbackCoordinatorOverride = fallbackCoordinator
        pluginUiStateOverride = pluginUiState
        enabledScrapersOverride = enabledScrapers
        streamSearchOverride = streamSearch
    }

    init {
        // A release that just failed for good, or played, is relabelled and moved in both panels.
        scope.launch {
            UsenetPlayback.outcomeChanges.drop(1).collect {
                for (state in listOf(_sourceState, _episodeStreamsState)) {
                    state.update { current ->
                        val groups = UsenetPlayback.arrangeOutcomes(current.groups)
                        if (groups === current.groups) current else current.copy(groups = groups)
                    }
                }
            }
        }
    }

    /** [parentMetaId] is the title's own id, which built-in Usenet maps an anime catalog's episode by. */
    fun loadSources(
        type: String,
        videoId: String,
        season: Int? = null,
        episode: Int? = null,
        forceRefresh: Boolean = false,
        parentMetaId: String? = null,
    ) {
        _sourceState.update { it.copy(selectedQualityFilter = StreamQualityFilter.ALL) }
        fetchStreams(
            type = type,
            videoId = videoId,
            season = season,
            episode = episode,
            forceRefresh = forceRefresh,
            parentMetaId = parentMetaId,
            stateFlow = _sourceState,
            fallback = fallbackCoordinatorOverride ?: sourceFallback,
            requestKeyHolder = { sourceRequestKey },
            setRequestKey = { sourceRequestKey = it },
            jobHolder = { sourceJob },
            setJob = { sourceJob = it },
        )
    }

    fun loadEpisodeStreams(
        type: String,
        videoId: String,
        season: Int? = null,
        episode: Int? = null,
        forceRefresh: Boolean = false,
        parentMetaId: String? = null,
    ) {
        fetchStreams(
            type = type,
            videoId = videoId,
            season = season,
            episode = episode,
            forceRefresh = forceRefresh,
            parentMetaId = parentMetaId,
            stateFlow = _episodeStreamsState,
            fallback = fallbackCoordinatorOverride ?: episodeFallback,
            requestKeyHolder = { episodeStreamsRequestKey },
            setRequestKey = { episodeStreamsRequestKey = it },
            jobHolder = { episodeStreamsJob },
            setJob = { episodeStreamsJob = it },
        )
    }

    fun stopSourcesLoading() {
        PluginRepository.setLocalPluginSearchPaused(true)
        cancelSourceJob()
    }

    fun pauseSearchForPlayback() {
        PluginRepository.setLocalPluginSearchPaused(true)
        cancelSourceJob()
        cancelEpisodeStreamsJob()
    }

    private fun cancelSourceJob() {
        (fallbackCoordinatorOverride ?: sourceFallback).reset()
        val job = sourceJob ?: return
        job.cancel()
        sourceJob = null
        sourceRequestKey = null
        _sourceState.update { current ->
            current.copy(
                isAnyLoading = false,
                groups = current.groups.map { group ->
                    if (group.isLoading) group.copy(isLoading = false) else group
                },
            )
        }
    }

    private fun cancelEpisodeStreamsJob() {
        (fallbackCoordinatorOverride ?: episodeFallback).reset()
        val job = episodeStreamsJob ?: return
        job.cancel()
        episodeStreamsJob = null
        // Keep requestKey and loaded results intact so that a preloaded next
        // episode cache hit is not discarded when the current episode starts
        // playback (pauseSearchForPlayback). Only clear if still loading.
        val current = _episodeStreamsState.value
        if (current.isAnyLoading) {
            episodeStreamsRequestKey = null
            _episodeStreamsState.update {
                it.copy(
                    isAnyLoading = false,
                    groups = it.groups.map { group ->
                        if (group.isLoading) group.copy(isLoading = false) else group
                    },
                )
            }
        }
    }

    fun selectSourceFilter(addonId: String?) {
        _sourceState.update { it.copy(selectedFilter = addonId) }
    }

    fun selectSourceQualityFilter(filter: StreamQualityFilter) {
        _sourceState.update { it.copy(selectedQualityFilter = filter) }
    }

    fun selectEpisodeStreamsFilter(addonId: String?) {
        _episodeStreamsState.update { it.copy(selectedFilter = addonId) }
    }

    fun clearEpisodeStreams() {
        PluginRepository.setLocalPluginSearchPaused(true)
        (fallbackCoordinatorOverride ?: episodeFallback).reset()
        episodeStreamsJob?.cancel()
        episodeStreamsRequestKey = null
        _episodeStreamsState.value = StreamsUiState()
    }

    fun clearAll() {
        PluginRepository.setLocalPluginSearchPaused(true)
        (fallbackCoordinatorOverride ?: sourceFallback).reset()
        sourceJob?.cancel()
        sourceRequestKey = null
        _sourceState.value = StreamsUiState()
        clearEpisodeStreams()
    }

    private fun fetchStreams(
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        forceRefresh: Boolean,
        parentMetaId: String?,
        stateFlow: MutableStateFlow<StreamsUiState>,
        fallback: NrFallbackCoordinator,
        requestKeyHolder: () -> String?,
        setRequestKey: (String?) -> Unit,
        jobHolder: () -> Job?,
        setJob: (Job) -> Unit,
    ) {
        val pluginUiState = pluginUiStateOverride ?: if (AppFeaturePolicy.pluginsEnabled) {
            PluginRepository.initialize()
            PluginRepository.uiState.value
        } else {
            PluginsUiState(pluginsEnabled = false)
        }
        val requestKey = "$type::$videoId::$season::$episode::pluginsGrouped=${pluginUiState.groupStreamsByRepository}"
        PluginRepository.setLocalPluginSearchPaused(false)
        val current = stateFlow.value
        val cachedKey = requestKeyHolder()
        if (
            !forceRefresh &&
            cachedKey == requestKey &&
            (current.groups.isNotEmpty() || current.emptyStateReason != null || current.isAnyLoading)
        ) {
            return
        }

        setRequestKey(requestKey)
        fallback.reset()
        jobHolder()?.cancel()
        val requestToken = "$requestKey::${++requestSeq}"
        stateFlow.value = StreamsUiState(requestToken = requestToken)

        val streamBadgeRules = StreamBadgeSettingsRepository.snapshot()
        val embeddedStreams = MetaDetailsRepository.findEmbeddedStreams(videoId)
        if (embeddedStreams.isNotEmpty()) {
            log.d { "Using ${embeddedStreams.size} embedded streams for type=$type id=$videoId" }
            val group = AddonStreamGroup(
                addonName = embeddedStreams.first().addonName,
                addonId = "embedded",
                streams = embeddedStreams,
                isLoading = false,
            )
            val presentedGroup = StreamBadgePresentation.apply(
                groups = listOf(group),
                rules = streamBadgeRules,
            ).firstOrNull() ?: group
            stateFlow.value = StreamsUiState(
                groups = listOf(presentedGroup),
                activeAddonIds = setOf("embedded"),
                isAnyLoading = false,
            )
            return
        }

        val isNativeServerRequest = ServerStreams.isNativeRequest(videoId)
        PlayerSettingsRepository.ensureLoaded()
        val playerSettings = PlayerSettingsRepository.uiState.value
        val debridSettings = DebridSettingsRepository.snapshot()
        val smartTorrentSource = if (!isNativeServerRequest && debridSettings.hasResolverProvider) {
            listOf(
                com.nuvio.app.features.servers.ServerStreamSource(
                    addonId = com.nuvio.app.features.debrid.BuiltInTorrentEngine.ADDON_ID,
                    addonName = com.nuvio.app.features.debrid.BuiltInTorrentEngine.GROUP_NAME,
                    preferred = false,
                    loader = { com.nuvio.app.features.debrid.BuiltInTorrentEngine.search(type, videoId, season, episode) },
                ),
            )
        } else {
            emptyList()
        }
        val serverSources = ServerStreams.sources(type, videoId, season, episode, forceRefresh) + smartTorrentSource
        val preferredGroupIds = serverSources.filter { it.preferred }.mapTo(mutableSetOf()) { it.addonId }
        val installedAddons = if (isNativeServerRequest) emptyList() else AddonRepository.uiState.value.addons.enabledAddons()
        val allEnabledScrapers = enabledScrapersOverride?.invoke(type) ?: if (AppFeaturePolicy.pluginsEnabled && !isNativeServerRequest) {
            PluginRepository.getEnabledScrapersForType(type)
        } else {
            emptyList()
        }
        val initialPluginProviderGroups = allEnabledScrapers.toPluginProviderGroups(
            repositories = pluginUiState.repositories,
            groupByRepository = pluginUiState.groupStreamsByRepository,
        )
        // The same targets as the stream screen, so both share one search.
        val usenetSource = if (isNativeServerRequest) null else UsenetStreamSource.create(type, videoId, season, episode, parentMetaId)

        if (installedAddons.isEmpty() && initialPluginProviderGroups.isEmpty() && serverSources.isEmpty() && usenetSource == null) {
            stateFlow.value = StreamsUiState(
                requestToken = requestToken,
                isAnyLoading = false,
                emptyStateReason = com.nuvio.app.features.streams.StreamsEmptyStateReason.NoAddonsInstalled,
            )
            return
        }

        val streamAddons = installedAddons
            .mapNotNull { addon ->
                val manifest = addon.manifest ?: return@mapNotNull null
                if (!manifest.supportsStream(type, videoId)) return@mapNotNull null

                InstalledStreamAddonTarget(
                    addonName = addon.displayTitle.ifBlank { manifest.name },
                    addonId = addon.streamAddonInstanceId(manifest.id),
                    manifest = manifest,
                    manifestUrl = addon.manifestUrl,
                )
            }

        if (streamAddons.isEmpty() && initialPluginProviderGroups.isEmpty() && serverSources.isEmpty() && usenetSource == null) {
            stateFlow.value = StreamsUiState(
                requestToken = requestToken,
                isAnyLoading = false,
                emptyStateReason = com.nuvio.app.features.streams.StreamsEmptyStateReason.NoCompatibleAddons,
            )
            return
        }

        val installedAddonOrder = BuiltInUsenetOrder.sourceOrder(
            addonNames = streamAddons.map { it.addonName },
            addonUrls = streamAddons.map { it.manifestUrl },
            usenetName = usenetSource?.addonName,
            addonsAbove = UsenetRepository.sources().addonsAbove,
        )
        fun buildLoadingGroups(providerGroups: List<PluginProviderGroup>): List<AddonStreamGroup> =
            StreamAutoPlaySelector.orderAddonStreams(
                streamAddons.map { addon ->
                    AddonStreamGroup(
                        addonName = addon.addonName,
                        addonId = addon.addonId,
                        streams = emptyList(),
                        isLoading = true,
                    )
                } + providerGroups.map { providerGroup ->
                    AddonStreamGroup(
                        addonName = providerGroup.addonName,
                        addonId = providerGroup.addonId,
                        streams = emptyList(),
                        isLoading = true,
                    )
                } + serverSources.map { it.loadingGroup() } + listOfNotNull(usenetSource?.loadingGroup()),
                installedAddonOrder,
                preferredGroupIds,
            )
        val initialGroups = buildLoadingGroups(initialPluginProviderGroups)
        val isInitiallyLoading = initialGroups.any { it.isLoading }
        stateFlow.value = StreamsUiState(
            requestToken = requestToken,
            groups = initialGroups,
            activeAddonIds = initialGroups.map { it.addonId }.toSet(),
            isAnyLoading = isInitiallyLoading,
        )

        val job = scope.launch {
            val routing = fallback.resolveRoutingPlan(type, videoId, parentMetaId, allEnabledScrapers, pluginUiState)
            val pluginProviderGroups = routing.primaryGroups
            val routedGroups = if (routing.fallbackGroups.isNotEmpty()) {
                buildLoadingGroups(pluginProviderGroups)
            } else {
                initialGroups
            }
            val routedGroupIds = routedGroups.map { it.addonId }.toSet()
            if (routing.fallbackGroups.isNotEmpty()) {
                stateFlow.updateIfCurrent(requestToken) { current ->
                    current.copy(
                        groups = routedGroups,
                        activeAddonIds = routedGroupIds,
                        isAnyLoading = routedGroups.any { it.isLoading } || routing.fallbackGroups.isNotEmpty(),
                        emptyStateReason = null,
                        fallbackScraperCount = routing.fallbackScraperCount,
                    )
                }
            }

            val searchTargets = StreamSearchTargets(
                type = type,
                videoId = videoId,
                season = season,
                episode = episode,
                streamAddons = streamAddons,
                serverSources = serverSources,
                pluginProviderGroups = pluginProviderGroups,
                usenetSource = usenetSource,
            )
            val installedAddonIds = streamAddons.map { it.addonId }.toSet()
            val installedAddonNames = installedAddonOrder.toSet()
            val pluginRemainingByAddonId = pluginProviderGroups
                .associate { it.addonId to it.scrapers.size }
                .toMutableMap()
            val pluginFirstErrorByAddonId = mutableMapOf<String, String>()
            val primaryPluginStreams = SynchronizedStreamList()

            fun resolveEmptyStateReason(
                updated: List<AddonStreamGroup>,
                anyLoading: Boolean,
                primarySnapshot: List<StreamItem>,
            ): Pair<Boolean, StreamsEmptyStateReason?> {
                val keepLoadingForFallback = !anyLoading &&
                    pluginRemainingByAddonId.values.all { it <= 0 } &&
                    fallback.willTriggerOnCompletion(primarySnapshot)
                return if (keepLoadingForFallback) {
                    true to null
                } else {
                    anyLoading to updated.toEmptyStateReason(anyLoading)
                }
            }

            fun presentStreamGroup(group: AddonStreamGroup): AddonStreamGroup {
                val arrangedGroup = UsenetPlayback.arrangeOutcomes(group)
                val badgeGroup = StreamBadgePresentation.apply(
                    groups = listOf(arrangedGroup),
                    rules = streamBadgeRules,
                ).firstOrNull() ?: arrangedGroup
                return DebridStreamPresentation.apply(
                    groups = listOf(badgeGroup),
                    settings = debridSettings,
                ).firstOrNull() ?: badgeGroup
            }

            fun publishStreamGroup(group: AddonStreamGroup, primarySnapshot: List<StreamItem>) {
                stateFlow.update { current ->
                    val updated = StreamAutoPlaySelector.orderAddonStreams(
                        groups = current.groups.map { currentGroup ->
                            if (currentGroup.addonId == group.addonId) group else currentGroup
                        },
                        installedOrder = installedAddonOrder,
                        preferredGroupIds = preferredGroupIds,
                    )
                    val anyLoading = updated.any { it.isLoading }
                    val (effectiveLoading, emptyReason) = resolveEmptyStateReason(updated, anyLoading, primarySnapshot)
                    current.copy(
                        groups = updated,
                        isAnyLoading = effectiveLoading,
                        emptyStateReason = emptyReason,
                    )
                }
            }

            fallback.arm(
                timerScope = this,
                fallbackScope = scope,
                requestToken = requestToken,
                requestKey = requestKey,
                type = type,
                videoId = videoId,
                season = season,
                episode = episode,
                fallbackGroups = routing.fallbackGroups,
                installedAddonOrder = installedAddonOrder,
                preferredGroupIds = preferredGroupIds,
                uiState = stateFlow,
            ) { primaryPluginStreams.isEmpty() }

            val searchFlow = streamSearchOverride?.invoke(
                ProfileRepository.activeProfileId,
                searchTargets,
                forceRefresh,
            ) ?: StreamSearchSessions.search(
                profileId = ProfileRepository.activeProfileId,
                targets = searchTargets,
                forceRefresh = forceRefresh,
            )
            searchFlow.collect { completion ->
                when (completion) {
                    is StreamLoadCompletion.Addon -> {
                        publishStreamGroup(presentStreamGroup(completion.group), primaryPluginStreams.snapshot())
                    }

                    is StreamLoadCompletion.PluginScraper -> {
                        primaryPluginStreams.addAll(completion.streams)
                        val primarySnapshot = primaryPluginStreams.snapshot()
                        val remaining = (pluginRemainingByAddonId[completion.addonId] ?: 1) - 1
                        pluginRemainingByAddonId[completion.addonId] = remaining.coerceAtLeast(0)
                        if (!completion.error.isNullOrBlank() && pluginFirstErrorByAddonId[completion.addonId].isNullOrBlank()) {
                            pluginFirstErrorByAddonId[completion.addonId] = completion.error
                        }

                        stateFlow.update { current ->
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
                                            pluginFirstErrorByAddonId[completion.addonId]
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
                                installedOrder = installedAddonOrder,
                                preferredGroupIds = preferredGroupIds,
                            )
                            val anyLoading = updated.any { it.isLoading }
                            val (effectiveLoading, emptyReason) = resolveEmptyStateReason(updated, anyLoading, primarySnapshot)
                            current.copy(
                                groups = updated,
                                isAnyLoading = effectiveLoading,
                                emptyStateReason = emptyReason,
                            )
                        }
                    }
                }
            }

            val primarySnapshot = primaryPluginStreams.snapshot()
            val fallbackWillTrigger = fallback.willTriggerOnCompletion(primarySnapshot)
            // A search dropped before it finished leaves its remaining sources without a result.
            stateFlow.update {
                it.withoutPendingGroups(
                    onlyAddonIds = routedGroupIds,
                    preserveLoadingForFallback = fallbackWillTrigger,
                )
            }
            fallback.onPrimaryCompleted(scope, primarySnapshot, stateFlow)

            launch {
                DirectDebridStreamPreparer.prepare(
                    streams = stateFlow.value.groups
                        .filter { it.addonId in installedAddonIds }
                        .flatMap { it.streams },
                    season = season,
                    episode = episode,
                    playerSettings = playerSettings,
                    installedAddonNames = installedAddonNames,
                ) { original, prepared ->
                    stateFlow.update { current ->
                        current.copy(
                            groups = DirectDebridStreamPreparer.replacePreparedStream(
                                groups = current.groups,
                                original = original,
                                prepared = prepared,
                                eligibleGroupIds = installedAddonIds,
                            ),
                        )
                    }
                }
            }
        }
        setJob(job)
    }
}
private data class PlayerInstalledStreamAddonTarget(
    val addonName: String,
    val addonId: String,
    val manifest: com.nuvio.app.features.addons.AddonManifest,
)

private fun StreamsUiState.streamDiagnostics(): String {
    val streamCount = groups.sumOf { it.streams.size }
    val loadingCount = groups.count { it.isLoading }
    val errorCount = groups.count { !it.error.isNullOrBlank() }
    val sampleGroups = groups.take(4).joinToString(prefix = "[", postfix = "]") { group ->
        buildString {
            append(group.addonName)
            append(':')
            append(group.streams.size)
            if (group.isLoading) append(":loading")
            if (!group.error.isNullOrBlank()) append(":error")
        }
    }
    val suffix = if (groups.size > 4) "+${groups.size - 4}" else ""
    return "groups=${groups.size} streams=$streamCount isAnyLoading=$isAnyLoading " +
        "loadingGroups=$loadingCount errorGroups=$errorCount empty=${emptyStateReason ?: "none"} " +
        "sample=$sampleGroups$suffix"
}

private fun com.nuvio.app.features.addons.ManagedAddon.streamAddonInstanceId(manifestId: String): String =
    "addon:$manifestId:$manifestUrl"

