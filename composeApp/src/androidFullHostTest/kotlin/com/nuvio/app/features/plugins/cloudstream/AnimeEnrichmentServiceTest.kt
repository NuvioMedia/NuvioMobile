package com.nuvio.app.features.plugins.cloudstream

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.nuvio.app.features.plugins.matchPluginEpisodeIndex
import com.nuvio.app.features.plugins.resolvePluginSeasonEpisode
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnimeEnrichmentServiceTest {
    private val testApi = object : MainAPI() {
        override var name: String = "TestAnime"
    }

    private fun readFixture(name: String): String {
        javaClass.classLoader?.getResourceAsStream("fixtures/$name")?.let { stream ->
            return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        val candidates = listOf(
            java.io.File("src/androidFullHostTest/resources/fixtures/$name"),
            java.io.File("composeApp/src/androidFullHostTest/resources/fixtures/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Missing test fixture: fixtures/$name (cwd=${java.io.File(".").absolutePath})")
        return file.readText(Charsets.UTF_8)
    }

    @BeforeTest
    fun resetCache() {
        AnimeEnrichmentService.clearCacheForTests()
    }

    @Test
    fun kitsu48649ApothecaryDiariesSeason2MatchesFindBestMatchAndResolvesEpisode6() = runBlocking {
        val kitsuFixture = readFixture("kitsu_48649.json")

        val enrichment = AnimeEnrichmentService.fetchAnimeEnrichment(
            rawId = "kitsu:48649:6",
            httpGet = { url ->
                assertTrue(url.endsWith("/anime/48649"))
                kitsuFixture
            },
        )
        assertNotNull(enrichment)
        assertEquals("Kusuriya no Hitorigoto 2nd Season", enrichment.primaryTitle)
        assertEquals(2025, enrichment.year)
        assertEquals(24, enrichment.episodeCount)
        assertTrue(enrichment.candidateTitles.contains("The Apothecary Diaries Season 2"))

        val siteResult = testApi.newAnimeSearchResponse(
            name = "Kusuriya no Hitorigoto 2nd Season",
            url = "https://animeblkom.net/anime/kusuriya-no-hitorigoto-2nd-season",
            type = TvType.Anime,
        ) {
            year = 2025
        }
        val matched = ExternalExtensionRunner.findBestMatch(
            results = listOf(siteResult),
            candidateTitles = enrichment.candidateTitles,
            targetYear = enrichment.year,
            mediaType = "series",
        )
        assertEquals(siteResult, matched)

        val (resolvedSeason, resolvedEp) = resolvePluginSeasonEpisode("kitsu:48649:6", season = 1, episode = 6)
        assertNull(resolvedSeason)
        assertEquals(6, resolvedEp)

        val siteEpisodes = (1..24).map { null as Int? to it as Int? }
        assertEquals(5, matchPluginEpisodeIndex(siteEpisodes, resolvedSeason, resolvedEp))
    }

    @Test
    fun aniList176301And161645AndMal58514ParseRealFixtures() = runBlocking {
        val aniListS2Fixture = readFixture("anilist_176301.json")
        val aniListS1Fixture = readFixture("anilist_161645.json")

        val seenQueries = mutableListOf<String>()
        val s2 = AnimeEnrichmentService.fetchAnimeEnrichment(
            rawId = "anilist:176301:6",
            httpPostJson = { _, body ->
                seenQueries.add(body)
                aniListS2Fixture
            },
        )
        assertNotNull(s2)
        assertEquals(2025, s2.year)
        assertEquals(24, s2.episodeCount)
        assertTrue(s2.candidateTitles.contains("Kusuriya no Hitorigoto 2nd Season"))
        assertTrue(seenQueries.last().contains("Media(id:176301"))

        val s1 = AnimeEnrichmentService.fetchAnimeEnrichment(
            rawId = "anilist:161645:10",
            httpPostJson = { _, body ->
                seenQueries.add(body)
                aniListS1Fixture
            },
        )
        assertNotNull(s1)
        assertEquals(2023, s1.year)
        assertEquals(24, s1.episodeCount)
        assertTrue(s1.candidateTitles.contains("Kusuriya no Hitorigoto"))
        assertTrue(seenQueries.last().contains("Media(id:161645"))

        val mal = AnimeEnrichmentService.fetchAnimeEnrichment(
            rawId = "mal:58514:6",
            httpPostJson = { _, body ->
                seenQueries.add(body)
                aniListS2Fixture
            },
        )
        assertNotNull(mal)
        assertTrue(seenQueries.last().contains("Media(idMal:58514"))
    }

    @Test
    fun singleFlightSharesOneNetworkCallAcross20ConcurrentRequests() = runBlocking {
        val kitsuFixture = readFixture("kitsu_48649.json")
        val calls = AtomicInteger(0)

        val results = (1..20).map { ep ->
            async {
                AnimeEnrichmentService.fetchAnimeEnrichment(
                    rawId = "kitsu:48649:$ep",
                    httpGet = {
                        calls.incrementAndGet()
                        Thread.sleep(40)
                        kitsuFixture
                    },
                )
            }
        }.awaitAll()

        assertEquals(20, results.size)
        assertTrue(results.all { it?.primaryTitle == "Kusuriya no Hitorigoto 2nd Season" })
        assertEquals(1, calls.get())
    }

    @Test
    fun failureIsCachedFor60sAcross20ConcurrentRequests() = runBlocking {
        val calls = AtomicInteger(0)
        val results = (1..20).map { ep ->
            async {
                AnimeEnrichmentService.fetchAnimeEnrichment(
                    rawId = "kitsu:999999:$ep",
                    httpGet = {
                        calls.incrementAndGet()
                        Thread.sleep(40)
                        null
                    },
                    clockMs = { 1_000L },
                )
            }
        }.awaitAll()

        assertEquals(20, results.size)
        assertTrue(results.all { it == null })
        assertEquals(1, calls.get())
    }

    @Test
    fun failuresReturnNullSafely() = runBlocking {
        val failed = AnimeEnrichmentService.fetchAnimeEnrichment(
            rawId = "kitsu:999999:1",
            httpGet = { throw RuntimeException("network down") },
        )
        assertNull(failed)
        assertNull(AnimeEnrichmentService.fetchAnimeEnrichment(rawId = "anidb:1234:1"))
    }
}
