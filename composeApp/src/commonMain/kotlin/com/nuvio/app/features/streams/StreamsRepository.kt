package com.nuvio.app.features.streams

import co.touchlab.kermit.Logger
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.debrid.BuiltInTorrentEngine
import com.nuvio.app.features.debrid.DirectDebridStreamPreparer
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DebridStreamPresentation
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.plugins.PluginRunProblems
import com.nuvio.app.features.plugins.PluginScraper
import com.nuvio.app.features.plugins.PluginsUiState
import com.nuvio.app.features.plugins.pluginContentId
import com.nuvio.app.features.plugins.pluginSearchKey
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.usenet.BuiltInUsenetOrder
import com.nuvio.app.features.usenet.UsenetPlayback
import com.nuvio.app.features.usenet.UsenetRepository
import com.nuvio.app.features.usenet.UsenetStreamSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val ENRICHMENT_ROUTING_TIMEOUT_MS = 2_500L

object StreamsRepository {
    private val log = Logger.withTag("StreamsRepo")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _uiState = MutableStateFlow(StreamsUiState())
    val uiState: StateFlow<StreamsUiState> = _uiState.asStateFlow()

    private val _retryingPluginIds = MutableStateFlow<Set<String>>(emptySet())
    val retryingPluginIds: StateFlow<Set<String>> = _retryingPluginIds.asStateFlow()

    private var activeJob: Job? = null
    // Allow cold IMDb->TMDB lookup + enrichment when opening from Continue Watching without MetaDetails.
    private val nrFallback = NrFallbackCoordinator(enrichmentTimeoutMs = ENRICHMENT_ROUTING_TIMEOUT_MS)
    private var fallbackCoordinatorOverride: NrFallbackCoordinator? = null
    private var pluginUiStateOverride: PluginsUiState? = null
    private var enabledScrapersProvider: ((String) -> List<PluginScraper>)? = null
    private var streamSearchOverride: ((Int, StreamSearchTargets, Boolean) -> Flow<StreamLoadCompletion>)? = null
    private var activeRequestKey: String? = null

    private val activeFallback: NrFallbackCoordinator
        get() = fallbackCoordinatorOverride ?: nrFallback

    internal fun setRoutingDependenciesForTest(
        fallbackCoordinator: NrFallbackCoordinator? = null,
        pluginUiState: PluginsUiState? = null,
        enabledScrapers: ((String) -> List<PluginScraper>)? = null,
        streamSearch: ((Int, StreamSearchTargets, Boolean) -> Flow<StreamLoadCompletion>)? = null,
    ) {
        fallbackCoordinatorOverride = fallbackCoordinator
        pluginUiStateOverride = pluginUiState
        enabledScrapersProvider = enabledScrapers
        streamSearchOverride = streamSearch
    }

    internal fun resetRoutingDependencies() {
        fallbackCoordinatorOverride?.reset()
        fallbackCoordinatorOverride = null
        pluginUiStateOverride = null
        enabledScrapersProvider = null
        streamSearchOverride = null
    }

    internal suspend fun awaitActiveJobForTest() {
        activeJob?.join()
    }

    internal suspend fun awaitFallbackForTest() {
        activeFallback.awaitFallback()
    }

    fun loadMoreFallbackStreams() {
        scope.launch {
            activeFallback.triggerManualFallback(scope, _uiState)
        }
    }

    init {
        // A release that just failed for good, or played, is relabelled and moved in the list on screen.
        scope.launch {
            UsenetPlayback.outcomeChanges.drop(1).collect {
                _uiState.update { current ->
                    val groups = UsenetPlayback.arrangeOutcomes(current.groups)
                    if (groups === current.groups) current else current.copy(groups = groups)
                }
            }
        }
    }

    fun retryPluginScraper(
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        scraperId: String,
    ) {
        if (scraperId in _retryingPluginIds.value) return
        val pluginState = PluginRepository.uiState.value
        val scraper = pluginState.scrapers.firstOrNull { it.id == scraperId } ?: return
        _retryingPluginIds.update { it + scraperId }
        scope.launch {
            try {
                val summaryKey = pluginSearchKey(type, videoId, season, episode)
                val problems = PluginRunProblems()
                val result = kotlinx.coroutines.withContext(problems) {
                    PluginRepository.executeScraper(
                        scraper = scraper,
                        tmdbId = pluginContentId(videoId = videoId, season = season, episode = episode),
                        mediaType = type,
                        season = season,
                        episode = episode,
                    )
                }
                result.onFailure { problems.noteFailure(it) }
                val items = result.getOrNull().orEmpty()
                PluginRepository.recordSearchOutcome(summaryKey, problems.outcome(scraper.id, items.size))
                if (items.isNotEmpty()) {
                    val repoByUrl = pluginState.repositories.associateBy { it.manifestUrl }
                    val addonName = if (pluginState.groupStreamsByRepository) {
                        repoByUrl[scraper.repositoryUrl]?.name?.takeIf { it.isNotBlank() } ?: scraper.name
                    } else {
                        scraper.name
                    }
                    val addonId = if (pluginState.groupStreamsByRepository) {
                        "plugin_repo_${scraper.repositoryUrl}"
                    } else {
                        "plugin_${scraper.id}"
                    }
                    val newStreams = items.map { it.toStreamItem(scraper, addonName, addonId, includeScraperNameInSubtitle = false) }
                    _uiState.update { current ->
                        val existingIdx = current.groups.indexOfFirst { it.addonId == addonId || it.addonName == addonName }
                        val updatedGroups = if (existingIdx >= 0) {
                            val existingGroup = current.groups[existingIdx]
                            val seen = existingGroup.streams.mapTo(HashSet()) { listOfNotNull(it.url, it.ytId, it.infoHash, it.name).joinToString("|") }
                            val novel = newStreams.filter { seen.add(listOfNotNull(it.url, it.ytId, it.infoHash, it.name).joinToString("|")) }
                            if (novel.isEmpty()) current.groups
                            else current.groups.toMutableList().apply {
                                set(existingIdx, existingGroup.copy(streams = (existingGroup.streams + novel).sortedForGroupedDisplay(), isLoading = false, error = null))
                            }
                        } else {
                            current.groups + AddonStreamGroup(addonName, addonId, newStreams.sortedForGroupedDisplay(), isLoading = false)
                        }
                        current.copy(groups = updatedGroups, isAnyLoading = updatedGroups.any { it.isLoading })
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log.w(e) { "Retry plugin $scraperId failed: ${e.message}" }
            } finally {
                _retryingPluginIds.update { it - scraperId }
            }
        }
    }

    fun requestToken(
        type: String,
        videoId: String,
        season: Int? = null,
        episode: Int? = null,
        manualSelection: Boolean = false,
    ): String =
        "$type::$videoId::$season::$episode::$manualSelection"

    fun load(type: String, videoId: String, parentMetaId: String? = null, season: Int? = null, episode: Int? = null, manualSelection: Boolean = false) {
        PluginRepository.setLocalPluginSearchPaused(false)
        load(
            type = type,
            videoId = videoId,
            parentMetaId = parentMetaId,
            season = season,
            episode = episode,
            manualSelection = manualSelection,
            forceRefresh = false,
        )
    }

    fun reload(type: String, videoId: String, parentMetaId: String? = null, season: Int? = null, episode: Int? = null, manualSelection: Boolean = false) {
        PluginRepository.setLocalPluginSearchPaused(false)
        load(
            type = type,
            videoId = videoId,
            parentMetaId = parentMetaId,
            season = season,
            episode = episode,
            manualSelection = manualSelection,
            forceRefresh = true,
        )
    }

    private fun load(type: String, videoId: String, parentMetaId: String?, season: Int?, episode: Int?, manualSelection: Boolean, forceRefresh: Boolean) {
        val pluginUiState = pluginUiStateOverride ?: if (AppFeaturePolicy.pluginsEnabled) {
            PluginRepository.initialize()
            PluginRepository.uiState.value
        } else {
            PluginsUiState(pluginsEnabled = false)
        }
        val requestToken = requestToken(
            type = type,
            videoId = videoId,
            season = season,
            episode = episode,
            manualSelection = manualSelection,
        )
        val requestKey = "$requestToken::pluginsGrouped=${pluginUiState.groupStreamsByRepository}"
        val currentState = _uiState.value
        if (
            !forceRefresh &&
            activeRequestKey == requestKey &&
            (currentState.groups.isNotEmpty() || currentState.emptyStateReason != null || currentState.isAnyLoading)
        ) {
            log.d { "Skipping stream reload for unchanged request type=$type id=$videoId" }
            return
        }

        activeRequestKey = requestKey
        activeJob?.cancel()
        activeFallback.reset()
        _uiState.value = StreamsUiState(requestToken = requestToken, isAnyLoading = true)

        PlayerSettingsRepository.ensureLoaded()
        val playerSettings = PlayerSettingsRepository.uiState.value
        val debridSettings = DebridSettingsRepository.snapshot()
        val streamBadgeRules = StreamBadgeSettingsRepository.snapshot()
        val autoPlayMode = playerSettings.streamAutoPlayMode
        val isAutoPlayEnabled = !manualSelection && autoPlayMode != StreamAutoPlayMode.MANUAL &&
            !(autoPlayMode == StreamAutoPlayMode.REGEX_MATCH &&
                !StreamAutoPlayPolicy.isRegexSelectionConfigured(playerSettings.streamAutoPlayRegex))

        // Look up persisted binge group when both settings are enabled
        val persistedBingeGroup = if (
            playerSettings.streamAutoPlayPreferBingeGroup &&
            playerSettings.streamAutoPlayReuseBingeGroup
        ) {
            parentMetaId?.let { BingeGroupCacheRepository.get(it) }
        } else null
        val persistedFilename = if (persistedBingeGroup != null) {
            parentMetaId?.let { BingeGroupCacheRepository.getFilename(it) }
        } else null
        val persistedInfoHash = if (persistedBingeGroup != null) {
            parentMetaId?.let { BingeGroupCacheRepository.getInfoHash(it) }
        } else null

        // Enable direct auto-play flow if normal auto-play is enabled,
        // OR if we have a persisted binge group in MANUAL mode
        val bingeGroupDirectFlow = !manualSelection &&
            persistedBingeGroup != null &&
            autoPlayMode == StreamAutoPlayMode.MANUAL
        val isDirectAutoPlayFlow = isAutoPlayEnabled || bingeGroupDirectFlow

        if (isDirectAutoPlayFlow) {
            _uiState.value = StreamsUiState(
                requestToken = requestToken,
                isAnyLoading = true,
                isDirectAutoPlayFlow = true,
                autoPlayDecided = true,
                showDirectAutoPlayOverlay = true,
            )
        }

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
            _uiState.value = StreamsUiState(
                requestToken = requestToken,
                groups = listOf(presentedGroup),
                autoPlayDecided = true,
                activeAddonIds = setOf("embedded"),
                isAnyLoading = false,
            )
            return
        }

        val isNativeServerRequest = ServerStreams.isNativeRequest(videoId)
        val smartTorrentSource = if (!isNativeServerRequest && debridSettings.hasResolverProvider) {
            listOf(
                com.nuvio.app.features.servers.ServerStreamSource(
                    addonId = BuiltInTorrentEngine.ADDON_ID,
                    addonName = BuiltInTorrentEngine.GROUP_NAME,
                    preferred = false,
                    loader = { BuiltInTorrentEngine.search(type, videoId, season, episode) },
                ),
            )
        } else {
            emptyList()
        }
        val serverSources = ServerStreams.sources(type, videoId, season, episode, forceRefresh) + smartTorrentSource
        val preferredGroupIds = serverSources.filter { it.preferred }.mapTo(mutableSetOf()) { it.addonId }
        val installedAddons = if (isNativeServerRequest) emptyList() else AddonRepository.uiState.value.addons.enabledAddons()
        val allEnabledScrapers = when {
            isNativeServerRequest -> emptyList()
            enabledScrapersProvider != null -> enabledScrapersProvider!!.invoke(type)
            AppFeaturePolicy.pluginsEnabled -> PluginRepository.getEnabledScrapersForType(type)
            else -> emptyList()
        }
        val allPluginGroups = allEnabledScrapers.toPluginProviderGroups(
            repositories = pluginUiState.repositories,
            groupByRepository = pluginUiState.groupStreamsByRepository,
        )
        // Built-in sources are searched on play, so a title can play even with no addon installed.
        val usenetSource = if (isNativeServerRequest) null else UsenetStreamSource.create(type, videoId, season, episode, parentMetaId)

        if (installedAddons.isEmpty() && allPluginGroups.isEmpty() && serverSources.isEmpty() && usenetSource == null) {
            _uiState.value = StreamsUiState(
                requestToken = requestToken,
                isAnyLoading = false,
                emptyStateReason = StreamsEmptyStateReason.NoAddonsInstalled,
                autoPlayDecided = true,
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

        log.d { "Found ${streamAddons.size} addons for stream type=$type id=$videoId" }

        if (streamAddons.isEmpty() && allPluginGroups.isEmpty() && serverSources.isEmpty() && usenetSource == null) {
            _uiState.value = StreamsUiState(
                requestToken = requestToken,
                isAnyLoading = false,
                emptyStateReason = StreamsEmptyStateReason.NoCompatibleAddons,
                autoPlayDecided = true,
            )
            return
        }

        // Built-in Usenet is listed where it was placed among the addons, and counts as one for auto-play.
        val installedAddonOrder = BuiltInUsenetOrder.sourceOrder(
            addonNames = streamAddons.map { it.addonName },
            addonUrls = streamAddons.map { it.manifestUrl },
            usenetName = usenetSource?.addonName,
            addonsAbove = UsenetRepository.sources().addonsAbove,
        )
        fun buildLoadingGroups(pluginGroups: List<PluginProviderGroup>): List<AddonStreamGroup> =
            StreamAutoPlaySelector.orderAddonStreams(
                streamAddons.map { addon ->
                    AddonStreamGroup(
                        addonName = addon.addonName,
                        addonId = addon.addonId,
                        streams = emptyList(),
                        isLoading = true,
                    )
                } + pluginGroups.map { providerGroup ->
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

        val initialGroups = buildLoadingGroups(allPluginGroups)
        val isInitiallyLoading = initialGroups.any { it.isLoading }
        _uiState.value = StreamsUiState(
            requestToken = requestToken,
            groups = initialGroups,
            activeAddonIds = initialGroups.map { it.addonId }.toSet(),
            isAnyLoading = isInitiallyLoading,
            emptyStateReason = null,
            isDirectAutoPlayFlow = isDirectAutoPlayFlow,
            autoPlayDecided = true,
            showDirectAutoPlayOverlay = isDirectAutoPlayFlow,
        )

        activeJob = scope.launch {
        val routing = activeFallback.resolveRoutingPlan(type, videoId, parentMetaId, allEnabledScrapers, pluginUiState)
        val pluginProviderGroups = routing.primaryGroups
        val routedGroups = if (routing.fallbackGroups.isNotEmpty()) {
            buildLoadingGroups(pluginProviderGroups)
        } else {
            initialGroups
        }
        val routedGroupIds = routedGroups.map { it.addonId }.toSet()
        if (routing.fallbackGroups.isNotEmpty()) {
            _uiState.update { current ->
                if (current.requestToken != requestToken) {
                    current
                } else {
                    current.copy(
                        groups = routedGroups,
                        activeAddonIds = routedGroupIds,
                        isAnyLoading = routedGroups.any { it.isLoading } || routing.fallbackGroups.isNotEmpty(),
                        emptyStateReason = null,
                        fallbackScraperCount = routing.fallbackScraperCount,
                    )
                }
            }
        }

        // Initialise loading placeholders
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

            val pluginRemainingByAddonId = pluginProviderGroups
                .associate { it.addonId to it.scrapers.size }
                .toMutableMap()
            val pluginFirstErrorByAddonId = mutableMapOf<String, String>()
                pluginProviderGroups.sumOf { it.scrapers.size } +
                serverSources.size

            val installedAddonNames = installedAddonOrder.toSet()
            val installedAddonIds = streamAddons.map { it.addonId }.toSet()
            val autoPlayAddonIds = installedAddonIds + listOfNotNull(usenetSource?.addonId)
            var autoSelectTriggered = false
            var timeoutElapsed = false
            fun evaluateAutoPlay(bingeGroupOnly: Boolean = false): StreamAutoPlayEvaluation =
                StreamAutoPlaySelector.evaluateAutoPlayStream(
                    streams = _uiState.value.groups.flatMap { it.streams },
                    mode = autoPlayMode,
                    regexPattern = playerSettings.streamAutoPlayRegex,
                    source = playerSettings.streamAutoPlaySource,
                    installedAddonNames = installedAddonNames,
                    selectedAddons = playerSettings.streamAutoPlaySelectedAddons,
                    selectedPlugins = playerSettings.streamAutoPlaySelectedPlugins,
                    preferredBingeGroup = persistedBingeGroup,
                    preferBingeGroupInSelection = persistedBingeGroup != null,
                    bingeGroupOnly = bingeGroupOnly,
                    debridEnabled = debridSettings.canResolvePlayableLinks,
                    activeResolverProviderId = debridSettings.activeResolverProviderId,
                )

            fun settleAutoPlay(evaluation: StreamAutoPlayEvaluation) {
                if (autoSelectTriggered) return
                autoSelectTriggered = true
                _uiState.update { current ->
                    if (evaluation.stream == null) {
                        current.copy(
                            autoPlayStream = null,
                            autoPlayCandidates = emptyList(),
                            isDirectAutoPlayFlow = false,
                            showDirectAutoPlayOverlay = false,
                        )
                    } else {
                        current.copy(
                            autoPlayStream = evaluation.stream,
                            autoPlayCandidates = evaluation.readyStreams,
                        )
                    }
                }
            }

            fun updateAutoPlayAfterStreamsChanged() {
                if (!isDirectAutoPlayFlow || autoSelectTriggered) return

                // Try binge group + filename first (most precise), then infoHash
                if (persistedBingeGroup != null && !timeoutElapsed) {
                    val allStreams = _uiState.value.groups.flatMap { it.streams }
                    // Filename match
                    if (persistedFilename != null) {
                        val nextFilename = run {
                            val extracted = FilenameEpisodeMatcher.extractSeasonEpisode(persistedFilename)
                            if (extracted != null) {
                                FilenameEpisodeMatcher.buildNextFilename(
                                    persistedFilename, extracted.first, extracted.second, season, episode ?: 0
                                ) ?: persistedFilename
                            } else persistedFilename
                        }
                        val bingeAndFilename = allStreams.firstOrNull { stream ->
                            stream.behaviorHints.bingeGroup == persistedBingeGroup &&
                                FilenameEpisodeMatcher.matches(stream.behaviorHints.filename, nextFilename)
                        }
                        if (bingeAndFilename != null) {
                            settleAutoPlay(StreamAutoPlayEvaluation(bingeAndFilename, allStreams))
                            return
                        }
                    }
                    // InfoHash match (fallback when filename didn't match or was null)
                    if (persistedInfoHash != null) {
                        val bingeAndInfoHash = allStreams.firstOrNull { stream ->
                            stream.behaviorHints.bingeGroup == persistedBingeGroup &&
                                stream.infoHash?.equals(persistedInfoHash, ignoreCase = true) == true
                        }
                        if (bingeAndInfoHash != null) {
                            settleAutoPlay(StreamAutoPlayEvaluation(bingeAndInfoHash, allStreams))
                            return
                        }
                    }
                }

                val earlyEvaluation = when {
                    timeoutElapsed -> evaluateAutoPlay()
                    persistedBingeGroup != null -> evaluateAutoPlay(bingeGroupOnly = true)
                    else -> null
                }
                if (earlyEvaluation?.stream != null) {
                    settleAutoPlay(earlyEvaluation)
                    return
                }

                if (
                    _uiState.value.groups.areAutoPlaySourcesLoaded(
                        source = playerSettings.streamAutoPlaySource,
                        installedAddonIds = autoPlayAddonIds,
                    )
                ) {
                    settleAutoPlay(evaluateAutoPlay())
                }
            }

            fun presentStreamGroup(group: AddonStreamGroup): AddonStreamGroup {
                // Results held from earlier predate releases tried since: label and arrange them again.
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

            val primaryPluginStreams = SynchronizedStreamList()
            fun resolveEmptyStateReason(
                updated: List<AddonStreamGroup>,
                anyLoading: Boolean,
                primarySnapshot: List<StreamItem>,
            ): Pair<Boolean, StreamsEmptyStateReason?> {
                val keepLoadingForFallback = !anyLoading &&
                    pluginRemainingByAddonId.values.all { it <= 0 } &&
                    activeFallback.willTriggerOnCompletion(primarySnapshot)
                return if (keepLoadingForFallback) {
                    true to null
                } else {
                    anyLoading to updated.toEmptyStateReason(anyLoading)
                }
            }

            fun publishAddonGroup(group: AddonStreamGroup, primarySnapshot: List<StreamItem>) {
                _uiState.update { current ->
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
                updateAutoPlayAfterStreamsChanged()
            }

            updateAutoPlayAfterStreamsChanged()

            val timeoutJob = if (isDirectAutoPlayFlow) {
                val timeoutSeconds = playerSettings.streamAutoPlayTimeoutSeconds
                val isUnlimitedTimeout = timeoutSeconds == Int.MAX_VALUE
                // Timeout semantics:
                // - 0 (instant): timeoutElapsed immediately, full select on each response
                // - 1-30 (bounded): wait the configured delay, then full select
                // - unlimited (Int.MAX_VALUE): timeoutElapsed immediately, full select on each response,
                //   with 60s hard fallback to stream picker
                if (timeoutSeconds <= 0 || isUnlimitedTimeout) {
                    timeoutElapsed = true
                    // For unlimited: launch a hard 60s fallback to dismiss overlay
                    if (isUnlimitedTimeout) {
                        launch {
                            delay(60_000L)
                            if (!autoSelectTriggered) {
                                settleAutoPlay(evaluateAutoPlay())
                            }
                        }
                    } else {
                        null
                    }
                } else {
                    // Bounded timeout (1-30s)
                    launch {
                        delay(timeoutSeconds * 1_000L)
                        timeoutElapsed = true
                        if (!autoSelectTriggered) {
                            val allStreams = _uiState.value.groups.flatMap { it.streams }
                            if (allStreams.isNotEmpty()) {
                                val evaluation = evaluateAutoPlay()
                                if (evaluation.stream != null || !evaluation.hasPendingDebridCandidate) {
                                    settleAutoPlay(evaluation)
                                }
                            }
                        }
                    }
                }
            } else {
                null
            }

            activeFallback.arm(this, scope, requestToken, requestKey, type, videoId, season, episode, routing.fallbackGroups, installedAddonOrder, preferredGroupIds, _uiState) { primaryPluginStreams.isEmpty() }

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
                        val result = completion.group
                        publishAddonGroup(presentStreamGroup(result), primaryPluginStreams.snapshot())
                    }

                    is StreamLoadCompletion.PluginScraper -> {
                        primaryPluginStreams.addAll(completion.streams)
                        val primarySnapshot = primaryPluginStreams.snapshot()
                        val remaining = (pluginRemainingByAddonId[completion.addonId] ?: 1) - 1
                        pluginRemainingByAddonId[completion.addonId] = remaining.coerceAtLeast(0)
                        if (!completion.error.isNullOrBlank() && pluginFirstErrorByAddonId[completion.addonId].isNullOrBlank()) {
                            pluginFirstErrorByAddonId[completion.addonId] = completion.error
                        }

                        _uiState.update { current ->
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
                        updateAutoPlayAfterStreamsChanged()
                    }

                }
            }

            val primarySnapshot = primaryPluginStreams.snapshot()
            val fallbackWillTrigger = activeFallback.willTriggerOnCompletion(primarySnapshot)
            // A search dropped before it finished leaves its remaining sources without a result.
            _uiState.update {
                it.withoutPendingGroups(
                    onlyAddonIds = routedGroupIds,
                    preserveLoadingForFallback = fallbackWillTrigger,
                )
            }

            val preparableGroupIds = installedAddonIds + BuiltInTorrentEngine.ADDON_ID
            launch {
                DirectDebridStreamPreparer.prepare(
                    streams = _uiState.value.groups
                        .filter { it.addonId in preparableGroupIds }
                        .flatMap { it.streams },
                    season = season,
                    episode = episode,
                    playerSettings = playerSettings,
                    installedAddonNames = installedAddonNames,
                ) { original, prepared ->
                    _uiState.update { current ->
                        current.copy(
                            groups = DirectDebridStreamPreparer.replacePreparedStream(
                                groups = current.groups,
                                original = original,
                                prepared = prepared,
                                eligibleGroupIds = preparableGroupIds,
                            ),
                        )
                    }
                    updateAutoPlayAfterStreamsChanged()
                }
            }

            if (isDirectAutoPlayFlow && !autoSelectTriggered) {
                settleAutoPlay(evaluateAutoPlay())
            }
            timeoutJob?.cancel()
            activeFallback.onPrimaryCompleted(scope, primarySnapshot, _uiState)
        }
    }

    fun selectFilter(addonId: String?) {
        _uiState.update { it.copy(selectedFilter = addonId) }
    }

    fun selectQualityFilter(filter: StreamQualityFilter) {
        _uiState.update { it.copy(selectedQualityFilter = filter) }
    }

    fun consumeAutoPlay() {
        activeRequestKey = null
        _uiState.update {
            it.copy(
                autoPlayStream = null,
                autoPlayCandidates = emptyList(),
                isDirectAutoPlayFlow = false,
                showDirectAutoPlayOverlay = false,
            )
        }
    }

    fun skipAutoPlayStream(stream: StreamItem): Boolean {
        var hasNext = false
        _uiState.update { current ->
            val failedIndex = current.autoPlayCandidates.indexOf(stream)
            val remaining = if (failedIndex >= 0) {
                current.autoPlayCandidates.drop(failedIndex + 1)
            } else {
                current.autoPlayCandidates.drop(1)
            }
            hasNext = remaining.isNotEmpty()
            current.copy(
                autoPlayStream = remaining.firstOrNull(),
                autoPlayCandidates = remaining,
                isDirectAutoPlayFlow = remaining.isNotEmpty(),
                showDirectAutoPlayOverlay = remaining.isNotEmpty(),
                overlayMessage = null,
            )
        }
        return hasNext
    }

    fun cancelLoading() {
        PluginRepository.setLocalPluginSearchPaused(true)
        activeJob?.cancel()
        activeJob = null
        _uiState.update { current ->
            if (!current.isAnyLoading && current.groups.none { it.isLoading }) {
                current
            } else {
                val updatedGroups = current.groups.map { group ->
                    if (group.isLoading) group.copy(isLoading = false) else group
                }
                current.copy(
                    groups = updatedGroups,
                    isAnyLoading = false,
                    emptyStateReason = if (updatedGroups.isEmpty()) {
                        current.emptyStateReason
                    } else {
                        updatedGroups.toEmptyStateReason(anyLoading = false)
                    },
                )
            }
        }
    }

    fun clear() {
        PluginRepository.setLocalPluginSearchPaused(true)
        activeJob?.cancel()
        activeJob = null
        activeFallback.reset()
        activeRequestKey = null
        _uiState.value = StreamsUiState()
    }

    fun setOverlayVisible(visible: Boolean, message: String? = null) {
        _uiState.update { it.copy(showDirectAutoPlayOverlay = visible, overlayMessage = message) }
    }
}
