package com.nuvio.app.features.streams

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.plugins.DEV_SIDELOAD_REPOSITORY_URL
import com.nuvio.app.features.plugins.PluginRuntimeResult
import com.nuvio.app.features.plugins.PluginScraper
import com.nuvio.app.features.plugins.PluginsUiState
import com.nuvio.app.features.tmdb.TmdbEnrichment
import com.nuvio.app.features.tmdb.extractImdbId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SmartPluginRouterTest {

    private fun scraper(id: String, name: String, filename: String = "$name.cs3") = PluginScraper(
        id = id,
        repositoryUrl = "https://example.com/repo.json",
        name = name,
        description = "",
        version = "1",
        filename = filename,
        supportedTypes = listOf("series", "movie"),
        enabled = true,
        manifestEnabled = true,
        code = "",
    )

    private fun enrichment(
        originalTitle: String?,
        localizedTitle: String?,
        genres: List<String>,
        countries: List<String>,
        language: String?,
    ) = TmdbEnrichment(
        originalTitle = originalTitle,
        localizedTitle = localizedTitle,
        description = null,
        genres = genres,
        backdrop = null,
        logo = null,
        poster = null,
        people = emptyList(),
        director = emptyList(),
        writer = emptyList(),
        releaseInfo = null,
        rating = null,
        runtimeMinutes = null,
        ageRating = null,
        status = null,
        countries = countries,
        language = language,
        productionCompanies = emptyList(),
        networks = emptyList(),
    )

    private fun stream(name: String, streamType: String = "http", url: String? = "https://cdn.example.com/v.mp4") =
        StreamItem(
            addonName = "Test",
            addonId = "test",
            name = name,
            title = name,
            description = null,
            url = url,
            streamType = streamType,
        )

    @Test
    fun detectsAnimeFromJapaneseOriginalTitleOrArabicGenres() {
        val jpMeta = MetaDetails(
            id = "tt26743760",
            type = "series",
            name = "The Apothecary Diaries",
            genres = listOf("Animation", "Mystery"),
        )
        val jpEnrichment = enrichment(
            originalTitle = "薬屋のひとりごと",
            localizedTitle = "The Apothecary Diaries",
            genres = listOf("Animation", "Mystery"),
            countries = listOf("JP"),
            language = "ja",
        )
        assertTrue(
            SmartPluginRouter.isAnimeContent(
                type = "series",
                videoId = "tt26743760",
                parentMetaId = null,
                meta = jpMeta,
                enrichment = jpEnrichment,
            ),
        )

        val arabicAnimeMeta = MetaDetails(
            id = "tt0000001",
            type = "series",
            name = "أنمي",
            genres = listOf("أنمي", "أكشن"),
        )
        assertTrue(
            SmartPluginRouter.isAnimeContent(
                type = "series",
                videoId = "tt0000001",
                parentMetaId = null,
                meta = arabicAnimeMeta,
                enrichment = null,
            ),
        )
    }

    @Test
    fun treatsDonghuaArcaneAndInvincibleAsNonAnimeOnAllProviders() {
        val donghuaMeta = MetaDetails(
            id = "tt13721912",
            type = "series",
            name = "Ling Cage",
            genres = listOf("Animation", "Sci-Fi"),
            country = "CN",
            language = "zh",
        )
        val donghuaEnrichment = enrichment(
            originalTitle = "灵笼",
            localizedTitle = "Ling Cage",
            genres = listOf("Animation", "Sci-Fi"),
            countries = listOf("CN"),
            language = "zh",
        )
        assertFalse(
            SmartPluginRouter.isAnimeContent(
                type = "series",
                videoId = "tt13721912",
                parentMetaId = null,
                meta = donghuaMeta,
                enrichment = donghuaEnrichment,
            ),
        )

        val arcaneMeta = MetaDetails(
            id = "tt11126994",
            type = "series",
            name = "Arcane",
            genres = listOf("Animation", "Action", "Drama"),
            country = "US",
            language = "en",
        )
        assertFalse(
            SmartPluginRouter.isAnimeContent(
                type = "series",
                videoId = "tt11126994",
                parentMetaId = null,
                meta = arcaneMeta,
                enrichment = null,
            ),
        )

        val invincibleMeta = MetaDetails(
            id = "tt6741278",
            type = "series",
            name = "Invincible",
            genres = listOf("Animation", "Action", "Adventure"),
            country = "US",
            language = "en",
        )
        assertFalse(
            SmartPluginRouter.isAnimeContent(
                type = "series",
                videoId = "tt6741278",
                parentMetaId = null,
                meta = invincibleMeta,
                enrichment = null,
            ),
        )

        val japaneseLiveActionDrama = MetaDetails(
            id = "tt7890001",
            type = "series",
            name = "Unnatural",
            genres = listOf("Drama", "Mystery"),
            country = "JP",
            language = "ja",
        )
        val japaneseDramaEnrichment = enrichment(
            originalTitle = "アンナチュラル",
            localizedTitle = "Unnatural",
            genres = listOf("Drama", "Mystery"),
            countries = listOf("JP"),
            language = "ja",
        )
        assertFalse(
            SmartPluginRouter.isAnimeContent(
                type = "series",
                videoId = "tt7890001",
                parentMetaId = null,
                meta = japaneseLiveActionDrama,
                enrichment = japaneseDramaEnrichment,
            ),
        )

        val ghibliMovie = MetaDetails(
            id = "tt0096283",
            type = "movie",
            name = "My Neighbor Totoro",
            genres = listOf("Animation", "Fantasy"),
            country = "JP",
            language = "ja",
        )
        val ghibliEnrichment = enrichment(
            originalTitle = "となりのトトロ",
            localizedTitle = "My Neighbor Totoro",
            genres = listOf("Animation", "Fantasy"),
            countries = listOf("JP"),
            language = "ja",
        )
        assertTrue(
            SmartPluginRouter.isAnimeContent(
                type = "movie",
                videoId = "tt0096283",
                parentMetaId = null,
                meta = ghibliMovie,
                enrichment = ghibliEnrichment,
            ),
        )
    }

    @Test
    fun splitsPrimaryAndFallbackScrapersForAnimeWithoutFilteringNonAnime() {
        val all = listOf(
            scraper("1", "AnimeBlkom"),
            scraper("2", "Witanime"),
            scraper("3", "Top Cinema"),
            scraper("4", "EgyBest"),
        )

        val animePlan = SmartPluginRouter.splitScrapersForContent(all, isAnime = true)
        assertEquals(listOf("AnimeBlkom", "Witanime"), animePlan.primary.map { it.name })
        assertEquals(listOf("Top Cinema", "EgyBest"), animePlan.fallback.map { it.name })

        // Non-anime keeps ALL providers (no filterNot).
        val nonAnimePlan = SmartPluginRouter.splitScrapersForContent(all, isAnime = false)
        assertEquals(listOf("AnimeBlkom", "Witanime", "Top Cinema", "EgyBest"), nonAnimePlan.primary.map { it.name })
        assertTrue(nonAnimePlan.fallback.isEmpty())
    }

    @Test
    fun routesKickAssAnimeIntoPrimaryScrapersForAnime() {
        val all = listOf(
            scraper("kaa", "KickAssAnime"),
            scraper("tc", "Top Cinema"),
        )

        val animePlan = SmartPluginRouter.splitScrapersForContent(all, isAnime = true)
        assertEquals(listOf("KickAssAnime"), animePlan.primary.map { it.name })
        assertEquals(listOf("Top Cinema"), animePlan.fallback.map { it.name })
    }

    @Test
    fun routesSnoAnimeAndDevSnoAnimeIntoPrimaryForAnimeAndKeepsAllPrimaryForNonAnime() {
        val repoSnoAnime = scraper("repo:snoanime", "SnoAnime", "SnoAnime.cs3")
        val enabledDevSnoAnime = scraper("dev:SnoAnime", "SnoAnime", "SnoAnime.cs3").copy(
            repositoryUrl = DEV_SIDELOAD_REPOSITORY_URL,
            enabled = true,
        )
        val disabledDevSnoAnime = enabledDevSnoAnime.copy(enabled = false)
        val other = scraper("tc", "Top Cinema")

        val animePlan = SmartPluginRouter.splitScrapersForContent(
            listOf(repoSnoAnime, enabledDevSnoAnime, other),
            isAnime = true,
        )
        assertEquals(listOf("repo:snoanime", "dev:SnoAnime"), animePlan.primary.map { it.id })
        assertEquals(listOf("tc"), animePlan.fallback.map { it.id })

        val animeWithDisabledDev = SmartPluginRouter.splitScrapersForContent(
            listOf(repoSnoAnime, disabledDevSnoAnime, other),
            isAnime = true,
        )
        assertEquals(listOf("repo:snoanime"), animeWithDisabledDev.primary.map { it.id })
        assertEquals(listOf("tc"), animeWithDisabledDev.fallback.map { it.id })

        val nonAnimePlan = SmartPluginRouter.splitScrapersForContent(
            listOf(repoSnoAnime, enabledDevSnoAnime, other),
            isAnime = false,
        )
        assertEquals(listOf("repo:snoanime", "dev:SnoAnime", "tc"), nonAnimePlan.primary.map { it.id })
        assertTrue(nonAnimePlan.fallback.isEmpty())
    }

    @Test
    fun detectsCompletionFallbackReasonsEmptyLowQualityAndHighQuality() {
        assertEquals(FallbackTriggerReason.PRIMARY_EMPTY, SmartPluginRouter.completionFallbackReason(emptyList()))
        assertEquals(
            FallbackTriggerReason.PRIMARY_LOW_QUALITY,
            SmartPluginRouter.completionFallbackReason(listOf(stream("Server 480p"))),
        )
        assertNull(SmartPluginRouter.completionFallbackReason(listOf(stream("Server 1080p"))))
        assertNull(
            SmartPluginRouter.completionFallbackReason(
                listOf(stream("Master", streamType = "hls", url = "https://cdn.example.com/master.m3u8")),
            ),
        )
    }

    @Test
    fun twelveSecondTimerTriggersFallbackOnceWithoutDuplicateOnEmptyCompletion() = runTest {
        val guard = FallbackTriggerGuard()
        val triggeredReasons = mutableListOf<FallbackTriggerReason>()
        val primaryStreams = mutableListOf<StreamItem>()

        val timerJob = launch {
            delay(SmartPluginRouter.FALLBACK_TIMEOUT_MS)
            if (primaryStreams.isEmpty() && guard.tryAcquire()) {
                triggeredReasons += FallbackTriggerReason.TIMEOUT_45S
            }
        }

        // Before 45s: fallback has not started yet.
        advanceTimeBy(44_999L)
        runCurrent()
        assertTrue(triggeredReasons.isEmpty())

        // At 45s with no primary streams: fallback starts with TIMEOUT_45S.
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf(FallbackTriggerReason.TIMEOUT_45S), triggeredReasons)

        // Later when primary finishes empty: guard prevents duplicate fallback launch.
        SmartPluginRouter.completionFallbackReason(primaryStreams)?.let { reason ->
            if (guard.tryAcquire()) {
                triggeredReasons += reason
            }
        }
        timerJob.cancel()
        advanceUntilIdle()
        assertEquals(listOf(FallbackTriggerReason.TIMEOUT_45S), triggeredReasons)
    }

    @Test
    fun fallbackPopulatesUiStateOnEmptyPrimaryCompletion() = runTest {
        var executions = 0
        val coordinator = NrFallbackCoordinator(
            summaryExpander = { _, _ -> },
            outcomeRecorder = { _, _ -> },
            scraperExecutor = { _, _, _, _, _ ->
                executions++
                Result.success(
                    listOf(
                        PluginRuntimeResult(
                            title = "1080p MP4",
                            name = "Top Cinema 1080p",
                            url = "https://cdn.example.com/fallback.mp4",
                        ),
                    ),
                )
            },
        )
        val fallbackGroup = PluginProviderGroup(
            addonId = "plugin:topcinema",
            addonName = "Top Cinema",
            scrapers = listOf(scraper("tc1", "Top Cinema")),
        )
        val uiState = MutableStateFlow(StreamsUiState(requestToken = "req1"))

        coordinator.arm(
            timerScope = this,
            fallbackScope = this,
            requestToken = "req1",
            requestKey = "req1",
            type = "series",
            videoId = "tt26743760",
            season = 2,
            episode = 6,
            fallbackGroups = listOf(fallbackGroup),
            installedAddonOrder = emptyList(),
            preferredGroupIds = emptySet(),
            uiState = uiState,
            isPrimaryEmpty = { true },
        )

        coordinator.onPrimaryCompleted(this, emptyList(), uiState)
        advanceUntilIdle()

        assertEquals(1, executions)
        val group = uiState.value.groups.firstOrNull { it.addonId == "plugin:topcinema" }
        assertTrue(group != null && group.streams.size == 1 && !group.isLoading)
    }

    @Test
    fun fallbackPopulatesUiStateAt12sTimerWithoutDuplicateOnLaterEmptyCompletion() = runTest {
        var executions = 0
        val coordinator = NrFallbackCoordinator(
            summaryExpander = { _, _ -> },
            outcomeRecorder = { _, _ -> },
            scraperExecutor = { _, _, _, _, _ ->
                executions++
                Result.success(
                    listOf(
                        PluginRuntimeResult(
                            title = "720p Stream",
                            name = "EgyBest 720p",
                            url = "https://cdn.example.com/egy.mp4",
                        ),
                    ),
                )
            },
        )
        val fallbackGroup = PluginProviderGroup(
            addonId = "plugin:egybest",
            addonName = "EgyBest",
            scrapers = listOf(scraper("eb1", "EgyBest")),
        )
        val uiState = MutableStateFlow(StreamsUiState(requestToken = "req2"))

        coordinator.arm(
            timerScope = this,
            fallbackScope = this,
            requestToken = "req2",
            requestKey = "req2",
            type = "series",
            videoId = "tt26743760",
            season = 2,
            episode = 6,
            fallbackGroups = listOf(fallbackGroup),
            installedAddonOrder = emptyList(),
            preferredGroupIds = emptySet(),
            uiState = uiState,
            isPrimaryEmpty = { true },
        )

        advanceTimeBy(45_000L)
        runCurrent()
        advanceUntilIdle()

        assertEquals(1, executions)
        val group = uiState.value.groups.firstOrNull { it.addonId == "plugin:egybest" }
        assertTrue(group != null && group.streams.size == 1)

        // Primary finishing empty later must not launch fallback a second time.
        coordinator.onPrimaryCompleted(this, emptyList(), uiState)
        advanceUntilIdle()
        assertEquals(1, executions)
    }

    @Test
    fun fallbackDoesNotStartAt12sWithEmptyPrimaryAndStartsAt45s() = runTest {
        var executions = 0
        val coordinator = NrFallbackCoordinator(
            summaryExpander = { _, _ -> },
            outcomeRecorder = { _, _ -> },
            scraperExecutor = { _, _, _, _, _ ->
                executions++
                Result.success(
                    listOf(
                        PluginRuntimeResult(
                            title = "720p Stream",
                            name = "EgyBest 720p",
                            url = "https://cdn.example.com/egy.mp4",
                        ),
                    ),
                )
            },
        )
        val fallbackGroup = PluginProviderGroup(
            addonId = "plugin:egybest",
            addonName = "EgyBest",
            scrapers = listOf(scraper("eb1", "EgyBest")),
        )
        val uiState = MutableStateFlow(StreamsUiState(requestToken = "req-45s"))

        coordinator.arm(
            timerScope = this,
            fallbackScope = this,
            requestToken = "req-45s",
            requestKey = "req-45s",
            type = "series",
            videoId = "tt26743760",
            season = 2,
            episode = 6,
            fallbackGroups = listOf(fallbackGroup),
            installedAddonOrder = emptyList(),
            preferredGroupIds = emptySet(),
            uiState = uiState,
            isPrimaryEmpty = { true },
        )

        advanceTimeBy(12_000L)
        runCurrent()
        assertEquals(0, executions)

        advanceTimeBy(33_000L)
        runCurrent()
        advanceUntilIdle()
        assertEquals(1, executions)
    }

    @Test
    fun routingFailsOpenWithAllScrapersAsPrimaryOnTimeoutOrException() = runTest {
        val allScrapers = listOf(
            scraper("1", "AnimeBlkom"),
            scraper("2", "Top Cinema"),
        )
        val pluginUiState = PluginsUiState()

        val timeoutCoordinator = NrFallbackCoordinator(
            enrichmentFetcher = { _, _ ->
                delay(1_000L)
                null
            },
            metaProvider = { null },
        )
        val timeoutOutcome = timeoutCoordinator.resolveRoutingPlan(
            type = "series",
            videoId = "tt26743760",
            parentMetaId = null,
            allEnabledScrapers = allScrapers,
            pluginUiState = pluginUiState,
        )
        assertEquals(listOf("AnimeBlkom", "Top Cinema"), timeoutOutcome.primaryGroups.flatMap { it.scrapers }.map { it.name })
        assertTrue(timeoutOutcome.fallbackGroups.isEmpty())

        val errorCoordinator = NrFallbackCoordinator(
            enrichmentFetcher = { _, _ -> error("network down") },
            metaProvider = { null },
        )
        val errorOutcome = errorCoordinator.resolveRoutingPlan(
            type = "series",
            videoId = "tt26743760",
            parentMetaId = null,
            allEnabledScrapers = allScrapers,
            pluginUiState = pluginUiState,
        )
        assertEquals(listOf("AnimeBlkom", "Top Cinema"), errorOutcome.primaryGroups.flatMap { it.scrapers }.map { it.name })
        assertTrue(errorOutcome.fallbackGroups.isEmpty())
    }

    @Test
    fun fallbackCompletionWith20ConcurrentProvidersClearsAllLoadingFlags() = runBlocking {
        val scrapersCount = 20
        val sharedAddonId = "plugin-repo:shared"
        repeat(200) { iteration ->
            val gate = CompletableDeferred<Unit>()
            val startedLock = kotlinx.coroutines.sync.Mutex()
            var startedCount = 0
            val coordinator = NrFallbackCoordinator(
                summaryExpander = { _, _ -> },
                outcomeRecorder = { _, _ -> },
                scraperExecutor = { scraper, _, _, _, _ ->
                    withContext(Dispatchers.Default) {
                        startedLock.lock()
                        try {
                            startedCount++
                            if (startedCount == scrapersCount) {
                                gate.complete(Unit)
                            }
                        } finally {
                            startedLock.unlock()
                        }
                        gate.await()
                        Result.success(
                            listOf(
                                PluginRuntimeResult(
                                    title = "1080p MP4",
                                    name = "${scraper.name} 1080p",
                                    url = "https://cdn.example.com/${scraper.id}.mp4",
                                ),
                            ),
                        )
                    }
                },
            )
            val fallbackGroup = PluginProviderGroup(
                addonId = sharedAddonId,
                addonName = "Shared Repo",
                scrapers = (1..scrapersCount).map { idx -> scraper("s$idx", "Shared $idx") },
            )
            val token = "req-20-$iteration"
            val uiState = MutableStateFlow(StreamsUiState(requestToken = token))
            val scopeJob = kotlinx.coroutines.SupervisorJob()
            val fallbackScope = kotlinx.coroutines.CoroutineScope(Dispatchers.Default + scopeJob)

            try {
                coordinator.arm(
                    timerScope = this,
                    fallbackScope = fallbackScope,
                    requestToken = token,
                    requestKey = token,
                    type = "series",
                    videoId = "tt26743760",
                    season = 2,
                    episode = 6,
                    fallbackGroups = listOf(fallbackGroup),
                    installedAddonOrder = emptyList(),
                    preferredGroupIds = emptySet(),
                    uiState = uiState,
                    isPrimaryEmpty = { true },
                )

                coordinator.onPrimaryCompleted(fallbackScope, emptyList(), uiState)
                coordinator.awaitFallback()

                val group = uiState.value.groups.singleOrNull { it.addonId == sharedAddonId }
                assertTrue(group != null, "Missing shared group on iteration $iteration")
                assertEquals(scrapersCount, group.streams.size, "Lost streams on iteration $iteration")
                assertFalse(group.isLoading, "Group stayed loading on iteration $iteration")
                assertFalse(uiState.value.isAnyLoading, "isAnyLoading stayed true on iteration $iteration")
                assertFalse(uiState.value.isLoadingFallback, "isLoadingFallback stayed true on iteration $iteration")
            } finally {
                coordinator.reset()
                scopeJob.cancel()
            }
        }
    }

    @Test
    fun staleFallbackCompletionAfterResetAndNewRequestDoesNotModifyNewUiState() = runTest {
        val oldStarted = CompletableDeferred<Unit>()
        val oldRelease = CompletableDeferred<Unit>()
        val oldCompleted = CompletableDeferred<Unit>()
        val coordinator = NrFallbackCoordinator(
            summaryExpander = { _, _ -> },
            outcomeRecorder = { _, _ -> },
            scraperExecutor = { scraper, _, _, _, _ ->
                if (scraper.id == "old-1") {
                    withContext(NonCancellable) {
                        oldStarted.complete(Unit)
                        oldRelease.await()
                        try {
                            Result.success(
                                listOf(
                                    PluginRuntimeResult(
                                        title = "1080p MP4",
                                        name = "Stale Old Stream",
                                        url = "https://cdn.example.com/old.mp4",
                                    ),
                                ),
                            )
                        } finally {
                            oldCompleted.complete(Unit)
                        }
                    }
                } else {
                    Result.success(emptyList())
                }
            },
        )
        val oldGroup = PluginProviderGroup(
            addonId = "plugin:old-fb",
            addonName = "Old Fallback",
            scrapers = listOf(scraper("old-1", "Old Fallback")),
        )
        val uiState = MutableStateFlow(StreamsUiState(requestToken = "req-old"))

        coordinator.arm(
            timerScope = this,
            fallbackScope = this,
            requestToken = "req-old",
            requestKey = "req-old::pluginsGrouped=false",
            type = "series",
            videoId = "tt111",
            season = 1,
            episode = 1,
            fallbackGroups = listOf(oldGroup),
            installedAddonOrder = emptyList(),
            preferredGroupIds = emptySet(),
            uiState = uiState,
            isPrimaryEmpty = { true },
        )
        coordinator.onPrimaryCompleted(this, emptyList(), uiState)
        oldStarted.await()

        coordinator.reset()
        val newGroupState = AddonStreamGroup(
            addonName = "New Group",
            addonId = "addon:new",
            streams = emptyList(),
            isLoading = true,
        )
        val expectedNewState = StreamsUiState(
            requestToken = "req-new",
            groups = listOf(newGroupState),
            activeAddonIds = setOf("addon:new"),
            isAnyLoading = true,
            isLoadingFallback = false,
            fallbackScraperCount = 1,
        )
        uiState.value = expectedNewState

        coordinator.arm(
            timerScope = this,
            fallbackScope = this,
            requestToken = "req-new",
            requestKey = "req-new::pluginsGrouped=false",
            type = "series",
            videoId = "tt222",
            season = 1,
            episode = 2,
            fallbackGroups = listOf(
                PluginProviderGroup(
                    addonId = "plugin:new-fb",
                    addonName = "New Fallback",
                    scrapers = listOf(scraper("new-1", "New Fallback")),
                ),
            ),
            installedAddonOrder = emptyList(),
            preferredGroupIds = emptySet(),
            uiState = uiState,
            isPrimaryEmpty = { true },
        )

        oldRelease.complete(Unit)
        oldCompleted.await()
        runCurrent()

        assertEquals(expectedNewState, uiState.value)
        coordinator.reset()
        advanceUntilIdle()
    }

    @Test
    fun updateIfCurrentSkipsStaleRequestTokenAndProtectsNewRequestState() = runTest {
        val initialNewState = StreamsUiState(
            requestToken = "req-new",
            groups = listOf(
                AddonStreamGroup(
                    addonName = "New Group",
                    addonId = "addon:new",
                    streams = emptyList(),
                    isLoading = true,
                ),
            ),
            activeAddonIds = setOf("addon:new"),
            isAnyLoading = true,
            isLoadingFallback = false,
            fallbackScraperCount = 0,
        )
        val uiState = MutableStateFlow(initialNewState)

        // Direct guard test: stale token write is rejected without altering new request state.
        val applied = uiState.updateIfCurrent("req-old") { current ->
            current.copy(isLoadingFallback = true, groups = emptyList(), isAnyLoading = false)
        }
        assertFalse(applied)
        assertEquals(initialNewState, uiState.value)

        // Coordinator test: stale context triggered after uiState moved to req-new does not touch req-new.
        var executed = 0
        val coordinator = NrFallbackCoordinator(
            summaryExpander = { _, _ -> },
            outcomeRecorder = { _, _ -> },
            scraperExecutor = { _, _, _, _, _ ->
                executed++
                Result.success(emptyList())
            },
        )
        val oldUiState = MutableStateFlow(StreamsUiState(requestToken = "req-old"))
        coordinator.arm(
            timerScope = this,
            fallbackScope = this,
            requestToken = "req-old",
            requestKey = "req-old",
            type = "series",
            videoId = "tt111",
            season = 1,
            episode = 1,
            fallbackGroups = listOf(
                PluginProviderGroup(
                    addonId = "plugin:old-fb",
                    addonName = "Old Fallback",
                    scrapers = listOf(scraper("old-1", "Old Fallback")),
                ),
            ),
            installedAddonOrder = emptyList(),
            preferredGroupIds = emptySet(),
            uiState = oldUiState,
            isPrimaryEmpty = { true },
        )
        oldUiState.value = initialNewState
        coordinator.onPrimaryCompleted(this, emptyList(), oldUiState)
        runCurrent()

        assertEquals(0, executed)
        assertEquals(initialNewState, oldUiState.value)
        coordinator.reset()
    }

    @Test
    fun synchronizedStreamListHandlesConcurrentWritesAndReadsSafely() = runBlocking {
        val list = SynchronizedStreamList()
        val gate = CompletableDeferred<Unit>()
        val jobs = withContext(Dispatchers.Default) {
            val writers = (1..20).map { writerIdx ->
                launch {
                    gate.await()
                    repeat(25) { itemIdx ->
                        list.addAll(listOf(stream("W$writerIdx-$itemIdx")))
                    }
                }
            }
            val readers = (1..10).map {
                launch {
                    gate.await()
                    repeat(25) {
                        list.isEmpty()
                        list.snapshot()
                    }
                }
            }
            gate.complete(Unit)
            writers + readers
        }
        jobs.forEach { it.join() }

        assertFalse(list.isEmpty())
        assertEquals(500, list.snapshot().size)
    }

    @Test
    fun extractImdbIdParsesOnlyStrictTtIds() {
        assertEquals("tt26743760", extractImdbId("tt26743760:3:6"))
        assertEquals("tt123", extractImdbId("tt123"))
        assertNull(extractImdbId("tmdb:5"))
        assertNull(extractImdbId("12345"))
        assertNull(extractImdbId("kitsu:7"))
    }

    @Test
    fun animeIdPrefixRoutesAsAnimeWithoutCallingEnrichmentFetcher() = runTest {
        var fetcherCalls = 0
        val coordinator = NrFallbackCoordinator(
            enrichmentFetcher = { _, _ ->
                fetcherCalls++
                null
            },
            metaProvider = { null },
        )
        val allScrapers = listOf(
            scraper("1", "AnimeBlkom"),
            scraper("2", "Top Cinema"),
        )
        val outcome = coordinator.resolveRoutingPlan(
            type = "series",
            videoId = "kitsu:12345:1",
            parentMetaId = null,
            allEnabledScrapers = allScrapers,
            pluginUiState = PluginsUiState(),
        )
        assertEquals(0, fetcherCalls)
        assertEquals(listOf("AnimeBlkom"), outcome.primaryGroups.flatMap { it.scrapers }.map { it.name })
        assertEquals(listOf("Top Cinema"), outcome.fallbackGroups.flatMap { it.scrapers }.map { it.name })
    }

    @Test
    fun injectedTimeoutFailsOpenWhenEnrichmentExceedsWindow() = runTest {
        val coordinator = NrFallbackCoordinator(
            enrichmentFetcher = { _, _ ->
                delay(500L)
                enrichment(originalTitle = null, localizedTitle = null, genres = listOf("Animation"), countries = listOf("JP"), language = "ja")
            },
            metaProvider = { null },
            enrichmentTimeoutMs = 50L,
        )
        val allScrapers = listOf(
            scraper("1", "AnimeBlkom"),
            scraper("2", "Top Cinema"),
        )
        val outcome = coordinator.resolveRoutingPlan(
            type = "series",
            videoId = "tt26743760:3:6",
            parentMetaId = "tt26743760",
            allEnabledScrapers = allScrapers,
            pluginUiState = PluginsUiState(),
        )
        assertEquals(listOf("AnimeBlkom", "Top Cinema"), outcome.primaryGroups.flatMap { it.scrapers }.map { it.name })
        assertTrue(outcome.fallbackGroups.isEmpty())
    }

    @Test
    fun coldWindow2500msRoutesAnimeIntoPrimaryAndFallbackWhenEnrichmentSucceeds() = runTest {
        val animeNames = listOf(
            "WitAnime", "AnimeBlkom", "AnimeWitcher", "RistoAnime",
            "AnimeRift", "Anime4Up", "TukTukVip", "anime-phoenix", "Animerco",
            "KickAssAnime",
        )
        val allScrapers = animeNames.mapIndexed { idx, name -> scraper("a$idx", name) } +
            (1..34).map { idx -> scraper("o$idx", "OtherProvider$idx") }
        val coordinator = NrFallbackCoordinator(
            enrichmentFetcher = { _, _ ->
                enrichment(originalTitle = null, localizedTitle = null, genres = listOf("Animation"), countries = listOf("JP"), language = "ja")
            },
            metaProvider = { null },
            enrichmentTimeoutMs = 2_500L,
        )
        val outcome = coordinator.resolveRoutingPlan(
            type = "series",
            videoId = "tt26743760:3:6",
            parentMetaId = "tt26743760",
            allEnabledScrapers = allScrapers,
            pluginUiState = PluginsUiState(),
        )
        assertEquals(10, outcome.primaryGroups.sumOf { it.scrapers.size })
        assertEquals(34, outcome.fallbackGroups.sumOf { it.scrapers.size })
    }

    @Test
    fun devSideloadScraperRoutesToPrimaryOnlyWhenEnabledAndPreserves9Over34WhenDisabled() {
        val animeNames = listOf(
            "WitAnime", "AnimeBlkom", "AnimeWitcher", "RistoAnime",
            "AnimeRift", "Anime4Up", "TukTukVip", "anime-phoenix", "Animerco",
            "KickAssAnime",
        )
        val baseScrapers = animeNames.mapIndexed { idx, name -> scraper("a$idx", name) } +
            (1..34).map { idx -> scraper("o$idx", "OtherProvider$idx") }

        val enabledDev = scraper("dev:KaaPrototype", "KaaPrototype", "kaa.cs3").copy(
            repositoryUrl = DEV_SIDELOAD_REPOSITORY_URL,
            enabled = true,
        )
        val disabledDev = enabledDev.copy(enabled = false)

        val animeWithEnabledDev = SmartPluginRouter.splitScrapersForContent(baseScrapers + enabledDev, isAnime = true)
        assertEquals(11, animeWithEnabledDev.primary.size)
        assertEquals(34, animeWithEnabledDev.fallback.size)
        assertTrue(animeWithEnabledDev.primary.any { it.id == "dev:KaaPrototype" })
        assertFalse(animeWithEnabledDev.fallback.any { it.id == "dev:KaaPrototype" })

        val nonAnimeWithEnabledDev = SmartPluginRouter.splitScrapersForContent(baseScrapers + enabledDev, isAnime = false)
        assertTrue(nonAnimeWithEnabledDev.primary.any { it.id == "dev:KaaPrototype" })
        assertTrue(nonAnimeWithEnabledDev.fallback.isEmpty())

        val animeWithDisabledDev = SmartPluginRouter.splitScrapersForContent(baseScrapers + disabledDev, isAnime = true)
        assertEquals(10, animeWithDisabledDev.primary.size)
        assertEquals(34, animeWithDisabledDev.fallback.size)
        assertFalse(animeWithDisabledDev.primary.any { it.id == "dev:KaaPrototype" })
        assertFalse(animeWithDisabledDev.fallback.any { it.id == "dev:KaaPrototype" })
    }

    @Test
    fun manualFallbackRunsOnceAndIgnoresSecondPress() = runTest {
        var executions = 0
        val coordinator = NrFallbackCoordinator(
            summaryExpander = { _, _ -> },
            outcomeRecorder = { _, _ -> },
            scraperExecutor = { _, _, _, _, _ ->
                executions += 1
                Result.success(
                    listOf(
                        PluginRuntimeResult(
                            title = "1080p MP4",
                            name = "Top Cinema 1080p",
                            url = "https://example.com/manual.mp4",
                        ),
                    ),
                )
            },
        )
        val fallbackGroup = PluginProviderGroup(
            addonId = "plugin:topcinema",
            addonName = "Top Cinema",
            scrapers = listOf(scraper("tc1", "Top Cinema")),
        )
        val uiState = MutableStateFlow(StreamsUiState(requestToken = "req-manual", fallbackScraperCount = 1))

        coordinator.arm(
            timerScope = this,
            fallbackScope = this,
            requestToken = "req-manual",
            requestKey = "req-manual",
            type = "series",
            videoId = "tt26743760",
            season = 2,
            episode = 6,
            fallbackGroups = listOf(fallbackGroup),
            installedAddonOrder = emptyList(),
            preferredGroupIds = emptySet(),
            uiState = uiState,
            isPrimaryEmpty = { false },
        )

        coordinator.triggerManualFallback(this, uiState)
        coordinator.triggerManualFallback(this, uiState)
        advanceUntilIdle()

        assertEquals(1, executions)
        assertEquals(0, uiState.value.fallbackScraperCount)
        assertFalse(uiState.value.isLoadingFallback)
        val group = uiState.value.groups.firstOrNull { it.addonId == "plugin:topcinema" }
        assertTrue(group != null && group.streams.size == 1 && !group.isLoading)
    }

    @Test
    fun manualFallbackDoesNotDuplicateWithAutomaticCompletion() = runTest {
        var executionsAfterManual = 0
        val coordinatorAfterManual = NrFallbackCoordinator(
            summaryExpander = { _, _ -> },
            outcomeRecorder = { _, _ -> },
            scraperExecutor = { _, _, _, _, _ ->
                executionsAfterManual += 1
                Result.success(
                    listOf(
                        PluginRuntimeResult(
                            title = "1080p MP4",
                            name = "Top Cinema 1080p",
                            url = "https://example.com/1.mp4",
                        ),
                    ),
                )
            },
        )
        val fallbackGroup = PluginProviderGroup(
            addonId = "plugin:topcinema",
            addonName = "Top Cinema",
            scrapers = listOf(scraper("tc1", "Top Cinema")),
        )
        val uiState1 = MutableStateFlow(StreamsUiState(requestToken = "req-m1", fallbackScraperCount = 1))
        coordinatorAfterManual.arm(
            timerScope = this,
            fallbackScope = this,
            requestToken = "req-m1",
            requestKey = "req-m1",
            type = "series",
            videoId = "tt26743760",
            season = 2,
            episode = 6,
            fallbackGroups = listOf(fallbackGroup),
            installedAddonOrder = emptyList(),
            preferredGroupIds = emptySet(),
            uiState = uiState1,
            isPrimaryEmpty = { true },
        )
        coordinatorAfterManual.triggerManualFallback(this, uiState1)
        coordinatorAfterManual.onPrimaryCompleted(this, emptyList(), uiState1)
        advanceUntilIdle()
        assertEquals(1, executionsAfterManual)

        var executionsAfterAuto = 0
        val coordinatorAfterAuto = NrFallbackCoordinator(
            summaryExpander = { _, _ -> },
            outcomeRecorder = { _, _ -> },
            scraperExecutor = { _, _, _, _, _ ->
                executionsAfterAuto += 1
                Result.success(
                    listOf(
                        PluginRuntimeResult(
                            title = "1080p MP4",
                            name = "Top Cinema 1080p",
                            url = "https://example.com/2.mp4",
                        ),
                    ),
                )
            },
        )
        val uiState2 = MutableStateFlow(StreamsUiState(requestToken = "req-m2", fallbackScraperCount = 1))
        coordinatorAfterAuto.arm(
            timerScope = this,
            fallbackScope = this,
            requestToken = "req-m2",
            requestKey = "req-m2",
            type = "series",
            videoId = "tt26743760",
            season = 2,
            episode = 6,
            fallbackGroups = listOf(fallbackGroup),
            installedAddonOrder = emptyList(),
            preferredGroupIds = emptySet(),
            uiState = uiState2,
            isPrimaryEmpty = { true },
        )
        coordinatorAfterAuto.onPrimaryCompleted(this, emptyList(), uiState2)
        coordinatorAfterAuto.triggerManualFallback(this, uiState2)
        advanceUntilIdle()
        assertEquals(1, executionsAfterAuto)
        assertEquals(0, uiState2.value.fallbackScraperCount)
        assertFalse(uiState2.value.isLoadingFallback)
    }

    @Test
    fun manualFallbackDoesNothingWhenFallbackGroupsEmpty() = runTest {
        var executions = 0
        val coordinator = NrFallbackCoordinator(
            summaryExpander = { _, _ -> },
            outcomeRecorder = { _, _ -> },
            scraperExecutor = { _, _, _, _, _ ->
                executions += 1
                Result.success(emptyList())
            },
        )
        val uiState = MutableStateFlow(StreamsUiState(requestToken = "req-empty"))
        coordinator.arm(
            timerScope = this,
            fallbackScope = this,
            requestToken = "req-empty",
            requestKey = "req-empty",
            type = "series",
            videoId = "tt26743760",
            season = 2,
            episode = 6,
            fallbackGroups = emptyList(),
            installedAddonOrder = emptyList(),
            preferredGroupIds = emptySet(),
            uiState = uiState,
            isPrimaryEmpty = { false },
        )

        coordinator.triggerManualFallback(this, uiState)
        advanceUntilIdle()

        assertEquals(0, executions)
        assertEquals(0, uiState.value.fallbackScraperCount)
        assertFalse(uiState.value.isLoadingFallback)
    }
}
