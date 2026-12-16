package com.nuvio.app.features.player

import android.app.Application
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.AddonStorage
import com.nuvio.app.features.debrid.DebridSettingsStorage
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.plugins.PluginRuntimeResult
import com.nuvio.app.features.plugins.PluginScraper
import com.nuvio.app.features.plugins.PluginsUiState
import com.nuvio.app.features.streams.NrFallbackCoordinator
import com.nuvio.app.features.streams.SmartPluginRouter
import com.nuvio.app.features.streams.StreamBadgeSettingsStorage
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamLoadCompletion
import com.nuvio.app.features.streams.StreamsUiState
import com.nuvio.app.features.tmdb.TmdbEnrichment
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayerStreamsRoutingTest {

    @BeforeTest
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        PlayerSettingsStorage.initialize(context)
        AddonStorage.initialize(context)
        StreamBadgeSettingsStorage.initialize(context)
        DebridSettingsStorage.initialize(context)
        PlayerSettingsRepository.clearLocalState()
        AddonRepository.clearLocalState()
        MetaDetailsRepository.clear()
        PlayerStreamsRepository.clearAll()
        PlayerStreamsRepository.setRoutingDependenciesForTest()
    }

    @AfterTest
    fun tearDown() {
        PlayerStreamsRepository.clearAll()
        PlayerStreamsRepository.setRoutingDependenciesForTest()
        PlayerSettingsRepository.clearLocalState()
        AddonRepository.clearLocalState()
        MetaDetailsRepository.clear()
    }

    private fun testScraper(id: String, name: String): PluginScraper = PluginScraper(
        id = id,
        repositoryUrl = "https://example.com/repo.json",
        name = name,
        description = "",
        version = "1",
        filename = "$id.cs3",
        supportedTypes = listOf("series", "movie"),
        enabled = true,
        manifestEnabled = true,
        code = "",
    )

    private fun testEnrichment(
        genres: List<String>,
        countries: List<String> = emptyList(),
        language: String? = null,
    ): TmdbEnrichment = TmdbEnrichment(
        originalTitle = null,
        localizedTitle = null,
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

    private suspend fun awaitSourcesDone() {
        withTimeout(5_000L) {
            while (PlayerStreamsRepository.sourceState.value.isAnyLoading) {
                delay(15L)
            }
        }
    }

    @Test
    fun animeSearchesPrimaryOnlyWhenHighQualityFound() = runBlocking {
        val primaryExecuted = mutableListOf<String>()
        val fallbackExecuted = mutableListOf<String>()
        val scrapers = listOf(
            testScraper("animeblkom", "AnimeBlkom"),
            testScraper("akwam", "Akwam"),
        )
        val coordinator = NrFallbackCoordinator(
            summaryExpander = { _, _ -> },
            outcomeRecorder = { _, _ -> },
            scraperExecutor = { scraper, _, _, _, _ ->
                fallbackExecuted += scraper.id
                Result.success(emptyList())
            },
            enrichmentFetcher = { _, _ -> testEnrichment(genres = listOf("Anime"), countries = listOf("JP"), language = "ja") },
            metaProvider = { null },
        )
        PlayerStreamsRepository.setRoutingDependenciesForTest(
            fallbackCoordinator = coordinator,
            pluginUiState = PluginsUiState(pluginsEnabled = true, scrapers = scrapers),
            enabledScrapers = { scrapers },
            streamSearch = { _, targets, _ ->
                flow {
                    targets.pluginProviderGroups.forEach { pg ->
                        pg.scrapers.forEach { primaryExecuted += it.id }
                        emit(
                            StreamLoadCompletion.PluginScraper(
                                addonId = pg.addonId,
                                streams = listOf(
                                    StreamItem(
                                        addonName = pg.addonName,
                                        addonId = pg.addonId,
                                        title = "1080p",
                                        url = "https://example.com/1080.mp4",
                                    ),
                                ),
                                error = null,
                            ),
                        )
                    }
                }
            },
        )

        PlayerStreamsRepository.loadSources(
            type = "series",
            videoId = "tt26743760:3:6",
            season = 3,
            episode = 6,
            parentMetaId = "tt26743760",
        )
        awaitSourcesDone()

        assertEquals(listOf("animeblkom"), primaryExecuted)
        assertTrue(fallbackExecuted.isEmpty())
    }

    @Test
    fun animeTriggersFallbackOnPrimaryEmpty() = runBlocking {
        val fallbackExecuted = mutableListOf<String>()
        val scrapers = listOf(
            testScraper("animeblkom", "AnimeBlkom"),
            testScraper("akwam", "Akwam"),
        )
        val coordinator = NrFallbackCoordinator(
            summaryExpander = { _, _ -> },
            outcomeRecorder = { _, _ -> },
            scraperExecutor = { scraper, _, _, _, _ ->
                fallbackExecuted += scraper.id
                Result.success(
                    listOf(
                        PluginRuntimeResult(
                            name = "Akwam 1080p",
                            title = "Akwam 1080p",
                            url = "https://example.com/akwam.mp4",
                        ),
                    ),
                )
            },
            enrichmentFetcher = { _, _ -> testEnrichment(genres = listOf("Anime"), countries = listOf("JP"), language = "ja") },
            metaProvider = { null },
        )
        PlayerStreamsRepository.setRoutingDependenciesForTest(
            fallbackCoordinator = coordinator,
            pluginUiState = PluginsUiState(pluginsEnabled = true, scrapers = scrapers),
            enabledScrapers = { scrapers },
            streamSearch = { _, targets, _ ->
                flow {
                    targets.pluginProviderGroups.forEach { pg ->
                        emit(StreamLoadCompletion.PluginScraper(addonId = pg.addonId, streams = emptyList(), error = null))
                    }
                }
            },
        )

        PlayerStreamsRepository.loadSources(
            type = "series",
            videoId = "tt26743760:3:6",
            season = 3,
            episode = 6,
            parentMetaId = "tt26743760",
        )
        awaitSourcesDone()
        coordinator.awaitFallback()

        assertEquals(listOf("akwam"), fallbackExecuted)
        assertTrue(PlayerStreamsRepository.sourceState.value.allStreams.any { it.url == "https://example.com/akwam.mp4" })
    }

    @Test
    fun animeTriggersFallbackOnPrimaryLowQuality() = runBlocking {
        val fallbackExecuted = mutableListOf<String>()
        val scrapers = listOf(
            testScraper("animeblkom", "AnimeBlkom"),
            testScraper("akwam", "Akwam"),
        )
        val coordinator = NrFallbackCoordinator(
            summaryExpander = { _, _ -> },
            outcomeRecorder = { _, _ -> },
            scraperExecutor = { scraper, _, _, _, _ ->
                fallbackExecuted += scraper.id
                Result.success(emptyList())
            },
            enrichmentFetcher = { _, _ -> testEnrichment(genres = listOf("Anime"), countries = listOf("JP"), language = "ja") },
            metaProvider = { null },
        )
        PlayerStreamsRepository.setRoutingDependenciesForTest(
            fallbackCoordinator = coordinator,
            pluginUiState = PluginsUiState(pluginsEnabled = true, scrapers = scrapers),
            enabledScrapers = { scrapers },
            streamSearch = { _, targets, _ ->
                flow {
                    targets.pluginProviderGroups.forEach { pg ->
                        emit(
                            StreamLoadCompletion.PluginScraper(
                                addonId = pg.addonId,
                                streams = listOf(
                                    StreamItem(
                                        addonName = pg.addonName,
                                        addonId = pg.addonId,
                                        title = "480p",
                                        url = "https://example.com/480.mp4",
                                    ),
                                ),
                                error = null,
                            ),
                        )
                    }
                }
            },
        )

        PlayerStreamsRepository.loadSources(
            type = "series",
            videoId = "tt26743760:3:6",
            season = 3,
            episode = 6,
            parentMetaId = "tt26743760",
        )
        awaitSourcesDone()
        coordinator.awaitFallback()

        assertEquals(listOf("akwam"), fallbackExecuted)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun animeFallbackTriggersAfter45sTimeoutWhenPrimaryEmpty() = runTest {
        val fallbackExecuted = mutableListOf<String>()
        val fallbackScraper = testScraper("akwam", "Akwam")
        val coordinator = NrFallbackCoordinator(
            summaryExpander = { _, _ -> },
            outcomeRecorder = { _, _ -> },
            scraperExecutor = { scraper, _, _, _, _ ->
                fallbackExecuted += scraper.id
                Result.success(emptyList())
            },
            enrichmentFetcher = { _, _ -> testEnrichment(genres = listOf("Anime"), countries = listOf("JP"), language = "ja") },
            metaProvider = { null },
        )
        val uiState = MutableStateFlow(StreamsUiState(requestToken = "req-1"))
        val routing = coordinator.resolveRoutingPlan(
            type = "series",
            videoId = "tt26743760:3:6",
            parentMetaId = "tt26743760",
            allEnabledScrapers = listOf(testScraper("animeblkom", "AnimeBlkom"), fallbackScraper),
            pluginUiState = PluginsUiState(pluginsEnabled = true),
        )
        coordinator.arm(
            timerScope = this,
            fallbackScope = this,
            requestToken = "req-1",
            requestKey = "req-1",
            type = "series",
            videoId = "tt26743760:3:6",
            season = 3,
            episode = 6,
            fallbackGroups = routing.fallbackGroups,
            installedAddonOrder = emptyList(),
            preferredGroupIds = emptySet(),
            uiState = uiState,
            isPrimaryEmpty = { true },
        )

        advanceTimeBy(SmartPluginRouter.FALLBACK_TIMEOUT_MS - 1_000L)
        runCurrent()
        assertTrue(fallbackExecuted.isEmpty())

        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(listOf("akwam"), fallbackExecuted)
    }

    @Test
    fun nonAnimeAndFailOpenSearchAllScrapers() = runBlocking {
        val scrapers = listOf(
            testScraper("animeblkom", "AnimeBlkom"),
            testScraper("akwam", "Akwam"),
        )

        suspend fun runWithEnrichment(enrichment: TmdbEnrichment?, id: String): List<String> {
            val executed = mutableListOf<String>()
            val coordinator = NrFallbackCoordinator(
                summaryExpander = { _, _ -> },
                outcomeRecorder = { _, _ -> },
                enrichmentFetcher = { _, _ -> enrichment },
                metaProvider = { null },
            )
            PlayerStreamsRepository.setRoutingDependenciesForTest(
                fallbackCoordinator = coordinator,
                pluginUiState = PluginsUiState(pluginsEnabled = true, scrapers = scrapers),
                enabledScrapers = { scrapers },
                streamSearch = { _, targets, _ ->
                    flow {
                        targets.pluginProviderGroups.forEach { pg ->
                            pg.scrapers.forEach { executed += it.id }
                            emit(StreamLoadCompletion.PluginScraper(addonId = pg.addonId, streams = emptyList(), error = null))
                        }
                    }
                },
            )
            PlayerStreamsRepository.loadSources(
                type = "series",
                videoId = id,
                season = 1,
                episode = 1,
                parentMetaId = id.substringBefore(':'),
            )
            awaitSourcesDone()
            return executed
        }

        val nonAnimeExecuted = runWithEnrichment(
            enrichment = testEnrichment(genres = listOf("Drama"), countries = listOf("US"), language = "en"),
            id = "tt0944947:1:1",
        )
        assertEquals(setOf("animeblkom", "akwam"), nonAnimeExecuted.toSet())

        val failOpenExecuted = runWithEnrichment(
            enrichment = null,
            id = "tt9999999:1:1",
        )
        assertEquals(setOf("animeblkom", "akwam"), failOpenExecuted.toSet())
    }

    @Test
    fun loadingStaysTrueWithoutGapUntilFallbackFinishesForEmptyAndLowQuality() = runBlocking {
        suspend fun verifyContinuousLoading(primaryStreams: List<StreamItem>) {
            PlayerStreamsRepository.clearAll()
            val scrapers = listOf(
                testScraper("animeblkom", "AnimeBlkom"),
                testScraper("akwam", "Akwam"),
            )
            val fallbackStarted = CompletableDeferred<Unit>()
            val releaseFallback = CompletableDeferred<Unit>()
            val coordinator = NrFallbackCoordinator(
                summaryExpander = { _, _ -> },
                outcomeRecorder = { _, _ -> },
                scraperExecutor = { _, _, _, _, _ ->
                    fallbackStarted.complete(Unit)
                    releaseFallback.await()
                    Result.success(
                        listOf(
                            PluginRuntimeResult(
                                name = "Akwam 1080p",
                                title = "Akwam 1080p",
                                url = "https://example.com/akwam.mp4",
                            ),
                        ),
                    )
                },
                enrichmentFetcher = { _, _ -> testEnrichment(genres = listOf("Anime"), countries = listOf("JP"), language = "ja") },
                metaProvider = { null },
            )
            PlayerStreamsRepository.setRoutingDependenciesForTest(
                fallbackCoordinator = coordinator,
                pluginUiState = PluginsUiState(pluginsEnabled = true, scrapers = scrapers),
                enabledScrapers = { scrapers },
                streamSearch = { _, targets, _ ->
                    flow {
                        targets.pluginProviderGroups.forEach { pg ->
                            emit(StreamLoadCompletion.PluginScraper(addonId = pg.addonId, streams = primaryStreams, error = null))
                        }
                    }
                },
            )

            val observedLoadingStatesBeforeFallbackDone = mutableListOf<Boolean>()
            var fallbackFinished = false
            val collectorJob = launch {
                PlayerStreamsRepository.sourceState.collect { state ->
                    if (!fallbackFinished && state.requestToken != null) {
                        observedLoadingStatesBeforeFallbackDone += state.isAnyLoading
                    }
                }
            }

            PlayerStreamsRepository.loadSources(
                type = "series",
                videoId = "tt26743760:3:6",
                season = 3,
                episode = 6,
                parentMetaId = "tt26743760",
            )
            withTimeout(5_000L) { fallbackStarted.await() }
            delay(50L)
            assertTrue(observedLoadingStatesBeforeFallbackDone.isNotEmpty())
            assertTrue(
                observedLoadingStatesBeforeFallbackDone.all { it },
                "isAnyLoading dropped to false before fallback completed: $observedLoadingStatesBeforeFallbackDone",
            )

            fallbackFinished = true
            releaseFallback.complete(Unit)
            coordinator.awaitFallback()
            awaitSourcesDone()
            collectorJob.cancel()
        }

        // PRIMARY_EMPTY
        verifyContinuousLoading(emptyList())

        // PRIMARY_LOW_QUALITY
        verifyContinuousLoading(
            listOf(
                StreamItem(
                    addonName = "AnimeBlkom",
                    addonId = "plugin:animeblkom",
                    title = "480p",
                    url = "https://example.com/480.mp4",
                ),
            ),
        )
    }
}
