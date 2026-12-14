package com.nuvio.app.features.streams

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.AddonStorage
import com.nuvio.app.features.debrid.DebridSettingsStorage
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.PlayerSettingsStorage
import com.nuvio.app.features.plugins.PluginRuntimeResult
import com.nuvio.app.features.plugins.PluginScraper
import com.nuvio.app.features.plugins.PluginsUiState
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tmdb.TmdbEnrichment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-port")
class StreamsRoutingWindowTest {
    @get:Rule
    val compose = createComposeRule()

    @BeforeTest
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        PlayerSettingsStorage.initialize(context)
        AddonStorage.initialize(context)
        BingeGroupCacheStorage.initialize(context)
        StreamBadgeSettingsStorage.initialize(context)
        DebridSettingsStorage.initialize(context)
        PlayerSettingsRepository.clearLocalState()
        AddonRepository.clearLocalState()
        MetaDetailsRepository.clear()
        StreamsRepository.resetRoutingDependencies()
        StreamsRepository.clear()
    }

    @AfterTest
    fun tearDown() {
        StreamsRepository.clear()
        StreamsRepository.resetRoutingDependencies()
        PlayerSettingsRepository.clearLocalState()
        AddonRepository.clearLocalState()
        MetaDetailsRepository.clear()
    }

    private fun testScraper(id: String, name: String) = PluginScraper(
        id = id,
        repositoryUrl = "https://example.com/repo.json",
        name = name,
        description = "",
        version = "1",
        filename = "$name.cs3",
        supportedTypes = listOf("series", "movie"),
        enabled = true,
        manifestEnabled = true,
        code = "",
    )

    private fun testEnrichment(
        genres: List<String>,
        countries: List<String>,
        language: String?,
        originalTitle: String? = null,
    ) = TmdbEnrichment(
        originalTitle = originalTitle,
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

    @Test
    fun nonAnimeKeepsInitialStateIdenticalBeforeAndAfterRouting() = runBlocking {
        val routingStarted = CompletableDeferred<Unit>()
        val routingRelease = CompletableDeferred<Unit>()
        val searchEntered = CompletableDeferred<Unit>()
        val searchRelease = CompletableDeferred<Unit>()

        val scrapers = listOf(
            testScraper("a1", "AnimeBlkom"),
            testScraper("g1", "Top Cinema"),
        )
        val coordinator = NrFallbackCoordinator(
            summaryExpander = { _, _ -> },
            outcomeRecorder = { _, _ -> },
            enrichmentFetcher = { _, _ ->
                routingStarted.complete(Unit)
                routingRelease.await()
                testEnrichment(genres = listOf("Drama"), countries = listOf("US"), language = "en")
            },
            metaProvider = { null },
        )
        StreamsRepository.setRoutingDependenciesForTest(
            fallbackCoordinator = coordinator,
            pluginUiState = PluginsUiState(pluginsEnabled = true, scrapers = scrapers),
            enabledScrapers = { scrapers },
            streamSearch = { _, targets, _ ->
                flow {
                    searchEntered.complete(Unit)
                    searchRelease.await()
                    targets.pluginProviderGroups.forEach { pg ->
                        emit(
                            StreamLoadCompletion.PluginScraper(
                                addonId = pg.addonId,
                                streams = listOf(
                                    StreamItem(
                                        addonName = pg.addonName,
                                        addonId = pg.addonId,
                                        name = "${pg.addonName} 1080p",
                                        url = "https://cdn.example.com/${pg.addonId}.mp4",
                                    ),
                                ),
                                error = null,
                            ),
                        )
                    }
                }
            },
        )

        StreamsRepository.load(type = "series", videoId = "tt100", season = 1, episode = 1)
        val beforeRouting = StreamsRepository.uiState.value
        assertTrue(beforeRouting.isAnyLoading)
        assertEquals(listOf("plugin:a1", "plugin:g1"), beforeRouting.groups.map { it.addonId })

        withTimeout(5_000) { routingStarted.await() }
        routingRelease.complete(Unit)
        withTimeout(5_000) { searchEntered.await() }

        val afterRouting = StreamsRepository.uiState.value
        assertEquals(beforeRouting, afterRouting)

        searchRelease.complete(Unit)
        withTimeout(5_000) { StreamsRepository.awaitActiveJobForTest() }
        assertFalse(StreamsRepository.uiState.value.isAnyLoading)
        assertEquals(2, StreamsRepository.uiState.value.groups.size)
    }

    @Test
    fun animeRemovesFallbackGroupsAfterRoutingAndNeverEmitsNoStreamsBeforeFallbackCompletes() = runBlocking {
        val routingStarted = CompletableDeferred<Unit>()
        val routingRelease = CompletableDeferred<Unit>()
        val searchEntered = CompletableDeferred<Unit>()
        val searchRelease = CompletableDeferred<Unit>()

        val scrapers = listOf(
            testScraper("a1", "AnimeBlkom"),
            testScraper("f1", "Top Cinema"),
        )
        val coordinator = NrFallbackCoordinator(
            summaryExpander = { _, _ -> },
            outcomeRecorder = { _, _ -> },
            scraperExecutor = { scraper, _, _, _, _ ->
                Result.success(
                    listOf(
                        PluginRuntimeResult(
                            title = "1080p MP4",
                            name = "${scraper.name} 1080p",
                            url = "https://cdn.example.com/fallback.mp4",
                        ),
                    ),
                )
            },
            enrichmentFetcher = { _, _ ->
                routingStarted.complete(Unit)
                routingRelease.await()
                testEnrichment(
                    genres = listOf("Animation", "Action"),
                    countries = listOf("JP"),
                    language = "ja",
                    originalTitle = "薬屋のひとりごと",
                )
            },
            metaProvider = { null },
        )
        StreamsRepository.setRoutingDependenciesForTest(
            fallbackCoordinator = coordinator,
            pluginUiState = PluginsUiState(pluginsEnabled = true, scrapers = scrapers),
            enabledScrapers = { scrapers },
            streamSearch = { _, targets, _ ->
                flow {
                    searchEntered.complete(Unit)
                    searchRelease.await()
                    targets.pluginProviderGroups.forEach { pg ->
                        emit(StreamLoadCompletion.PluginScraper(pg.addonId, emptyList(), null))
                    }
                }
            },
        )

        val observedStates = mutableListOf<StreamsUiState>()
        val collectorJob = launch(Dispatchers.Unconfined) {
            StreamsRepository.uiState.collect { observedStates += it }
        }

        StreamsRepository.load(type = "series", videoId = "tt26743760", season = 1, episode = 1)
        val initial = StreamsRepository.uiState.value
        assertTrue(initial.isAnyLoading)
        assertEquals(listOf("plugin:a1", "plugin:f1"), initial.groups.map { it.addonId })

        withTimeout(5_000) { routingStarted.await() }
        routingRelease.complete(Unit)
        withTimeout(5_000) { searchEntered.await() }

        val afterRouting = StreamsRepository.uiState.value
        assertEquals(listOf("plugin:a1"), afterRouting.groups.map { it.addonId })
        assertEquals(1, afterRouting.fallbackScraperCount)
        assertTrue(afterRouting.isAnyLoading)

        searchRelease.complete(Unit)
        withTimeout(5_000) { StreamsRepository.awaitActiveJobForTest() }
        withTimeout(5_000) { StreamsRepository.awaitFallbackForTest() }
        collectorJob.cancel()

        val activeRequestStates = observedStates.filter { it.requestToken != null }
        assertTrue(activeRequestStates.isNotEmpty())
        assertTrue(activeRequestStates.none { it.emptyStateReason == StreamsEmptyStateReason.NoStreamsFound })
        assertTrue(activeRequestStates.none { !it.hasAnyStreams && !it.isAnyLoading })

        val finalState = StreamsRepository.uiState.value
        val fallbackGroup = finalState.groups.firstOrNull { it.addonId == "plugin:f1" }
        assertTrue(fallbackGroup != null && fallbackGroup.streams.size == 1 && !fallbackGroup.isLoading)
        assertFalse(finalState.isAnyLoading)
        assertFalse(finalState.isLoadingFallback)

        // Confirm StreamList renders loading (never "No streams found") for the intermediate states.
        compose.setContent {
            NuvioTheme {
                StreamList(
                    uiState = afterRouting,
                    debridEnabled = false,
                    appendInstantServiceToDefaultName = false,
                    onStreamSelected = { _, _, _ -> },
                    onStreamLongPress = {},
                    resumePositionMs = null,
                    resumeProgressFraction = null,
                )
            }
        }
        compose.onNodeWithText("Finding streams…").assertIsDisplayed()
        compose.onNodeWithText("No streams found").assertDoesNotExist()
    }

    @Test
    fun noProvidersOrAddonsSetsNotLoadingAndEmptyReasonAfterLoad() = runBlocking {
        StreamsRepository.setRoutingDependenciesForTest(
            fallbackCoordinator = NrFallbackCoordinator(metaProvider = { null }),
            pluginUiState = PluginsUiState(pluginsEnabled = true, scrapers = emptyList()),
            enabledScrapers = { emptyList() },
        )

        StreamsRepository.load(type = "series", videoId = "tt999", season = 1, episode = 1)
        withTimeout(5_000) { StreamsRepository.awaitActiveJobForTest() }

        val noAddonsState = StreamsRepository.uiState.value
        assertFalse(noAddonsState.isAnyLoading)
        assertTrue(noAddonsState.groups.isEmpty())
        assertEquals(StreamsEmptyStateReason.NoAddonsInstalled, noAddonsState.emptyStateReason)

        // With only an incompatible addon (supports movie only on a series request)
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody(
                    """{"id":"movieonly","name":"Movie Only","description":"","version":"1","resources":["stream"],"types":["movie"],"catalogs":[]}""",
                ),
            )
            AddonStorage.saveInstalledAddonUrls(
                ProfileRepository.activeProfileId,
                listOf(server.url("/manifest.json").toString()),
            )
            AddonRepository.initialize()
            withTimeout(5_000) { AddonRepository.awaitManifestsLoaded() }

            StreamsRepository.load(type = "series", videoId = "tt999", season = 1, episode = 2)
            withTimeout(5_000) { StreamsRepository.awaitActiveJobForTest() }

            val noCompatibleState = StreamsRepository.uiState.value
            assertFalse(noCompatibleState.isAnyLoading)
            assertTrue(noCompatibleState.groups.isEmpty())
            assertEquals(StreamsEmptyStateReason.NoCompatibleAddons, noCompatibleState.emptyStateReason)
        }
    }

    @Test
    fun routingTimeout300msFailsOpenKeepingAllEnabledProviders() = runBlocking {
        val searchEntered = CompletableDeferred<Unit>()
        val searchRelease = CompletableDeferred<Unit>()
        val scrapers = listOf(
            testScraper("a1", "AnimeBlkom"),
            testScraper("f1", "Top Cinema"),
        )
        val coordinator = NrFallbackCoordinator(
            summaryExpander = { _, _ -> },
            outcomeRecorder = { _, _ -> },
            enrichmentFetcher = { _, _ ->
                delay(1_000L)
                testEnrichment(genres = listOf("Animation"), countries = listOf("JP"), language = "ja")
            },
            metaProvider = { null },
        )
        StreamsRepository.setRoutingDependenciesForTest(
            fallbackCoordinator = coordinator,
            pluginUiState = PluginsUiState(pluginsEnabled = true, scrapers = scrapers),
            enabledScrapers = { scrapers },
            streamSearch = { _, _, _ ->
                flow {
                    searchEntered.complete(Unit)
                    searchRelease.await()
                }
            },
        )

        StreamsRepository.load(type = "series", videoId = "tt26743760", season = 1, episode = 1)
        withTimeout(5_000) { searchEntered.await() }

        val stateAfterTimeout = StreamsRepository.uiState.value
        assertEquals(listOf("plugin:a1", "plugin:f1"), stateAfterTimeout.groups.map { it.addonId })
        assertEquals(0, stateAfterTimeout.fallbackScraperCount)
        assertTrue(stateAfterTimeout.isAnyLoading)

        searchRelease.complete(Unit)
        withTimeout(5_000) { StreamsRepository.awaitActiveJobForTest() }
    }
}
