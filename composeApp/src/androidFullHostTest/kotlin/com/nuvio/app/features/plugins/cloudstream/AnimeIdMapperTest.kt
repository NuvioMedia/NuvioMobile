package com.nuvio.app.features.plugins.cloudstream

import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnimeIdMapperTest {
    private val sampleAnimeListJson = """
        [
          {
            "type": "SPECIAL",
            "anilist_id": 999999,
            "themoviedb_id": { "tv": 220542 },
            "season": { "tmdb": 1 }
          },
          {
            "type": "TV",
            "anilist_id": 888888,
            "themoviedb_id": { "tv": 220542 }
          },
          {
            "type": "TV",
            "anilist_id": 161645,
            "kitsu_id": 47083,
            "mal_id": 54492,
            "themoviedb_id": { "tv": 220542 },
            "season": { "tvdb": 1, "tmdb": 1 }
          },
          {
            "type": "TV",
            "anilist_id": 176301,
            "kitsu_id": 48649,
            "mal_id": 58514,
            "themoviedb_id": { "tv": 220542 },
            "season": { "tvdb": 2, "tmdb": 1 },
            "episode_offset": { "tmdb": 24 }
          }
        ]
    """.trimIndent()

    @BeforeTest
    fun reset() {
        AnimeIdMapper.clearCacheForTests()
        AnimeEnrichmentService.clearCacheForTests()
    }

    private fun readFixture(name: String): String {
        val candidates = listOf(
            File("src/androidFullHostTest/resources/fixtures/$name"),
            File("composeApp/src/androidFullHostTest/resources/fixtures/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Missing test fixture: fixtures/$name")
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun realFribb220542FixtureMapsS1E10AndS1E30() = runBlocking {
        val raw = readFixture("fribb_220542.json")
        val tempDir = Files.createTempDirectory("anime_mapper_fribb_fixture").toFile()
        try {
            val fetcher: (String) -> java.io.InputStream = {
                ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8))
            }
            AnimeIdMapper.refreshIfNeeded(tempDir, { 1_000_000L }, fetcher)

            val s1e10 = AnimeIdMapper.resolveForTmdb(
                tmdbId = "220542",
                tmdbSeason = 1,
                episode = 10,
                storageDir = tempDir,
                clockMs = { 1_000_100L },
                streamFetcher = fetcher,
            )
            assertNotNull(s1e10)
            assertEquals("anilist:161645:10", s1e10.animeId)
            assertEquals(10, s1e10.localEpisode)

            val s1e30 = AnimeIdMapper.resolveForTmdb(
                tmdbId = "220542",
                tmdbSeason = 1,
                episode = 30,
                storageDir = tempDir,
                clockMs = { 1_000_100L },
                streamFetcher = fetcher,
            )
            assertNotNull(s1e30)
            assertEquals("anilist:176301:6", s1e30.animeId)
            assertEquals(6, s1e30.localEpisode)

            val s2e6 = AnimeIdMapper.resolveForTmdb(
                tmdbId = "220542",
                tmdbSeason = 2,
                episode = 6,
                storageDir = tempDir,
                clockMs = { 1_000_100L },
                streamFetcher = fetcher,
            )
            assertNotNull(s2e6)
            assertEquals("anilist:176301:6", s2e6.animeId)
            assertEquals(6, s2e6.localEpisode)

            val s3e1 = AnimeIdMapper.resolveForTmdb(
                tmdbId = "220542",
                tmdbSeason = 3,
                episode = 1,
                storageDir = tempDir,
                clockMs = { 1_000_100L },
                streamFetcher = fetcher,
            )
            assertNotNull(s3e1)
            assertEquals("anilist:195516:1", s3e1.animeId)
            assertEquals(1, s3e1.localEpisode)

            val missingSeason = AnimeIdMapper.resolveForTmdb(
                tmdbId = "220542",
                tmdbSeason = 99,
                episode = 1,
                storageDir = tempDir,
                clockMs = { 1_000_100L },
                streamFetcher = fetcher,
            )
            assertNull(missingSeason)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun apothecaryDiariesS1E10AndS1E30MapToCorrectSeasonAndLocalEpisode() = runBlocking {
        val tempDir = Files.createTempDirectory("anime_mapper_test").toFile()
        try {
            val downloads = AtomicInteger(0)
            val fetcher: (String) -> java.io.InputStream = {
                downloads.incrementAndGet()
                ByteArrayInputStream(sampleAnimeListJson.toByteArray(Charsets.UTF_8))
            }

            // First call with no index on disk: returns null immediately (non-blocking) and triggers background refresh.
            val firstImmediate = AnimeIdMapper.resolveForTmdb(
                tmdbId = "220542",
                tmdbSeason = 1,
                episode = 10,
                storageDir = tempDir,
                clockMs = { 1_000_000L },
                streamFetcher = fetcher,
            )
            assertNull(firstImmediate)

            // Wait for background refresh to finish writing atomic index.
            AnimeIdMapper.scheduleBackgroundRefresh(tempDir, { 1_000_000L }, fetcher).join()
            assertTrue(File(tempDir, "anime_tmdb_index.json").isFile)
            assertFalse(File(tempDir, "anime_tmdb_index.json.tmp").exists())

            val s1e10 = AnimeIdMapper.resolveForTmdb(
                tmdbId = "220542",
                tmdbSeason = 1,
                episode = 10,
                storageDir = tempDir,
                clockMs = { 1_000_100L },
                streamFetcher = fetcher,
            )
            assertNotNull(s1e10)
            assertEquals("anilist:161645:10", s1e10.animeId)
            assertEquals(10, s1e10.localEpisode)

            val s1e30 = AnimeIdMapper.resolveForTmdb(
                tmdbId = "220542",
                tmdbSeason = 1,
                episode = 30,
                storageDir = tempDir,
                clockMs = { 1_000_500L },
                streamFetcher = fetcher,
            )
            assertNotNull(s1e30)
            assertEquals("anilist:176301:6", s1e30.animeId)
            assertEquals(6, s1e30.localEpisode)

            // Weekly cache: only 1 download within 7 days.
            assertEquals(1, downloads.get())

            // Non-existent TMDB ID returns null (falls back to old TMDB path).
            val missing = AnimeIdMapper.resolveForTmdb(
                tmdbId = "9999999",
                tmdbSeason = 1,
                episode = 1,
                storageDir = tempDir,
                clockMs = { 1_000_600L },
                streamFetcher = fetcher,
            )
            assertNull(missing)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun corruptedOrMissingIndexReturnsNullWithoutException() = runBlocking {
        val tempDir = Files.createTempDirectory("anime_mapper_corrupt").toFile()
        try {
            File(tempDir, "anime_tmdb_index.json").writeText("{broken json", Charsets.UTF_8)
            val res = AnimeIdMapper.resolveForTmdb(
                tmdbId = "220542",
                tmdbSeason = 1,
                episode = 30,
                storageDir = tempDir,
                streamFetcher = { null },
            )
            assertNull(res)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun downloadFailureEnforcesOneHourBackoffAcross20Calls() = runBlocking {
        val tempDir = Files.createTempDirectory("anime_mapper_backoff").toFile()
        try {
            val attempts = AtomicInteger(0)
            val failingFetcher: (String) -> java.io.InputStream? = { url ->
                if (url.contains("raw.githubusercontent")) attempts.incrementAndGet()
                null
            }

            // First failed refresh
            AnimeIdMapper.refreshIfNeeded(tempDir, { 10_000L }, failingFetcher)
            assertEquals(1, attempts.get())

            // 20 subsequent resolveForTmdb calls within 1 hour -> 0 new download attempts
            for (i in 1..20) {
                val res = AnimeIdMapper.resolveForTmdb(
                    tmdbId = "220542",
                    tmdbSeason = 1,
                    episode = 30,
                    storageDir = tempDir,
                    clockMs = { 10_000L + i * 1_000L },
                    streamFetcher = failingFetcher,
                )
                assertNull(res)
            }
            assertEquals(1, attempts.get())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun resolveSearchMetadataFallsBackToLegacyTmdbWhenLocalEpisodeExceedsEpisodeCount() = runBlocking {
        val tempDir = Files.createTempDirectory("anime_mapper_bounds").toFile()
        try {
            val fetcher: (String) -> java.io.InputStream = {
                ByteArrayInputStream(sampleAnimeListJson.toByteArray(Charsets.UTF_8))
            }
            AnimeIdMapper.refreshIfNeeded(tempDir, { 1_000_000L }, fetcher)

            val legacyTmdb = com.nuvio.app.features.tmdb.TmdbEnrichment(
                originalTitle = "Kusuriya no Hitorigoto",
                localizedTitle = "The Apothecary Diaries",
                description = null,
                genres = listOf("Animation"),
                backdrop = null,
                logo = null,
                poster = null,
                people = emptyList(),
                director = emptyList(),
                writer = emptyList(),
                releaseInfo = "2023-10-22",
                rating = null,
                runtimeMinutes = null,
                ageRating = null,
                status = null,
                countries = emptyList(),
                language = null,
                productionCompanies = emptyList(),
                networks = emptyList(),
                seasonEpisodeCounts = mapOf(1 to 72),
            )
            val resolved = ExternalExtensionRunner.resolveSearchMetadata(
                contentId = "220542",
                mediaType = "series",
                season = 1,
                episode = 60, // 60 - 24 = 36 > episodeCount (24)
                allowAnimeMapping = true,
                animeFetcher = {
                    AnimeEnrichment(
                        primaryTitle = "Kusuriya no Hitorigoto 2nd Season",
                        candidateTitles = listOf("Kusuriya no Hitorigoto 2nd Season"),
                        year = 2025,
                        episodeCount = 24,
                    )
                },
                tmdbFetcher = { _, _ -> legacyTmdb },
                tmdbMapper = { id, s, ep ->
                    AnimeIdMapper.resolveForTmdb(id, s, ep, tempDir, { 1_000_100L }, fetcher)
                },
            )
            assertNotNull(resolved)
            assertEquals("The Apothecary Diaries", resolved.title)
            assertEquals(false, resolved.isAnimeId)
            assertNull(resolved.mappedLocalEpisode)
            assertEquals(mapOf(1 to 72), resolved.seasonEpisodeCounts)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun mergeCandidateTitlesSkipsTmdbWhenAnimeHasSeasonMarkerAndRejectsUnseasonedResult() {
        val merged = ExternalExtensionRunner.mergeCandidateTitles(
            primary = listOf("Kusuriya no Hitorigoto 2nd Season", "The Apothecary Diaries Season 2"),
            secondary = listOf("The Apothecary Diaries", "Kusuriya no Hitorigoto"),
        )
        assertEquals(
            listOf(
                "Kusuriya no Hitorigoto 2nd Season",
                "The Apothecary Diaries Season 2",
            ),
            merged,
        )

        val unseasonedResult = object : MainAPI() {
            override var name: String = "Test"
        }.newTvSeriesSearchResponse(
            name = "The Apothecary Diaries",
            url = "https://example.com/apothecary",
            type = TvType.TvSeries,
        ) {
            year = 2023
        }
        assertNull(
            ExternalExtensionRunner.findBestMatch(
                results = listOf(unseasonedResult),
                candidateTitles = merged,
                targetYear = 2025,
                mediaType = "series",
                strictSeasonMarker = true,
            ),
        )
    }

    @Test
    fun mergeCandidateTitlesUnionsUnseasonedAnimeAndTmdbWithoutDuplicates() {
        val merged = ExternalExtensionRunner.mergeCandidateTitles(
            primary = listOf("Kusuriya no Hitorigoto"),
            secondary = listOf("Kusuriya no Hitorigoto", "The Apothecary Diaries"),
        )
        assertEquals(
            listOf(
                "Kusuriya no Hitorigoto",
                "The Apothecary Diaries",
            ),
            merged,
        )
    }

    @OptIn(com.lagradost.cloudstream3.Prerelease::class)
    @Test
    fun mergedProviderRejectedOnMappedPathFallsBackToLegacyTmdbPath() = runBlocking {
        val mergedSiteApi = object : MainAPI() {
            override var name: String = "MergedSite"
            override var mainUrl: String = "https://merged.example.com"
            override var lang: String = "en"

            override suspend fun search(query: String, page: Int): SearchResponseList? {
                val item: SearchResponse = newTvSeriesSearchResponse(
                    name = "The Apothecary Diaries",
                    url = "$mainUrl/series/apothecary",
                    type = TvType.TvSeries,
                ) {
                    year = 2023
                }
                return newSearchResponseList(listOf(item), hasNext = false)
            }

            override suspend fun load(url: String): LoadResponse {
                val eps = (1..48).map { ep ->
                    newEpisode("$mainUrl/ep/$ep") {
                        this.season = 1
                        this.episode = ep
                    }
                }
                return newTvSeriesLoadResponse("The Apothecary Diaries", url, TvType.TvSeries, eps)
            }

            override suspend fun loadLinks(
                data: String,
                isCasting: Boolean,
                subtitleCallback: (SubtitleFile) -> Unit,
                callback: (ExtractorLink) -> Unit,
            ): Boolean {
                if (data == "$mainUrl/ep/30") {
                    @Suppress("DEPRECATION", "OPT_IN_USAGE")
                    callback(
                        ExtractorLink(
                            source = name,
                            name = "Ep 30 Stream",
                            url = "https://cdn.example.com/ep30.m3u8",
                            referer = "",
                            quality = Qualities.P1080.value,
                            type = ExtractorLinkType.M3U8,
                        ),
                    )
                    return true
                }
                return false
            }
        }

        val results = ExternalExtensionRunner.executeSearchBasedWithFallback(
            api = mergedSiteApi,
            tmdbId = "220542",
            mediaType = "series",
            season = 1,
            episode = 30,
        ) { allowAnimeMapping ->
            if (allowAnimeMapping) {
                ExternalExtensionRunner.ResolvedSearchMetadata(
                    title = "Kusuriya no Hitorigoto 2nd Season",
                    year = 2025,
                    candidateTitles = listOf("Kusuriya no Hitorigoto 2nd Season"),
                    genres = listOf("Anime"),
                    isAnimeId = true,
                    mappedLocalEpisode = 6,
                )
            } else {
                ExternalExtensionRunner.ResolvedSearchMetadata(
                    title = "The Apothecary Diaries",
                    year = 2023,
                    candidateTitles = listOf("The Apothecary Diaries", "Kusuriya no Hitorigoto"),
                    genres = listOf("Animation"),
                    seasonEpisodeCounts = mapOf(1 to 48),
                    isAnimeId = false,
                    mappedLocalEpisode = null,
                )
            }
        }

        assertEquals(1, results.size)
        assertEquals("https://cdn.example.com/ep30.m3u8", results.single().url)
    }

    @Test
    fun oldIndexWithoutSchemaVersionTriggersRebuild() = runBlocking {
        val tempDir = Files.createTempDirectory("anime_mapper_schema_v1").toFile()
        try {
            // Write a fresh v1 index (no "v" field, recent updatedAtMs) without tvdb season info.
            val oldIndexFile = File(tempDir, "anime_tmdb_index.json")
            oldIndexFile.writeText(
                """{"updatedAtMs":999000,"entries":{"220542":[{"s":1,"off":0,"al":161645}]}}""",
                Charsets.UTF_8,
            )

            val raw = readFixture("fribb_220542.json")
            val downloads = AtomicInteger(0)
            val fetcher: (String) -> java.io.InputStream = {
                downloads.incrementAndGet()
                ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8))
            }

            // First call reads old v1 index (missing S2) and schedules background rebuild despite fresh timestamp.
            val initial = AnimeIdMapper.resolveForTmdb(
                tmdbId = "220542",
                tmdbSeason = 2,
                episode = 6,
                storageDir = tempDir,
                clockMs = { 1_000_000L },
                streamFetcher = fetcher,
            )
            assertNull(initial)

            AnimeIdMapper.scheduleBackgroundRefresh(tempDir, { 1_000_000L }, fetcher).join()
            assertEquals(1, downloads.get(), "Expected v1 index without schemaVersion to trigger rebuild")

            val rebuilt = AnimeIdMapper.resolveForTmdb(
                tmdbId = "220542",
                tmdbSeason = 2,
                episode = 6,
                storageDir = tempDir,
                clockMs = { 1_000_100L },
                streamFetcher = fetcher,
            )
            assertNotNull(rebuilt)
            assertEquals("anilist:176301:6", rebuilt.animeId)
            assertEquals(6, rebuilt.localEpisode)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun realFribb20111AndTvdbOffsetEntriesResolveWithTvdbOffsetRule() = runBlocking {
        val raw = """
            [
              {
                "type": "TV",
                "anilist_id": 93,
                "kitsu_id": 72,
                "mal_id": 93,
                "themoviedb_id": { "tv": 20111 },
                "season": { "tvdb": 1, "tmdb": 1 }
              },
              {
                "type": "TV",
                "anilist_id": 94,
                "kitsu_id": 73,
                "mal_id": 94,
                "themoviedb_id": { "tv": 20111 },
                "season": { "tvdb": 1, "tmdb": 1 }
              },
              {
                "type": "TV",
                "anilist_id": 690,
                "kitsu_id": 7754,
                "mal_id": 690,
                "themoviedb_id": { "tv": 42460 },
                "season": { "tvdb": 1, "tmdb": 1 },
                "episode_offset": { "tvdb": 1, "tmdb": 1 }
              },
              {
                "type": "TV",
                "anilist_id": 7001,
                "themoviedb_id": { "tv": 99001 },
                "season": { "tvdb": 2 }
              },
              {
                "type": "TV",
                "anilist_id": 7002,
                "themoviedb_id": { "tv": 99001 },
                "season": { "tvdb": 2 },
                "episode_offset": { "tvdb": 12 }
              }
            ]
        """.trimIndent()
        val tempDir = Files.createTempDirectory("anime_mapper_tvdb_offset").toFile()
        try {
            val fetcher: (String) -> java.io.InputStream = {
                ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8))
            }
            AnimeIdMapper.refreshIfNeeded(tempDir, { 1_000_000L }, fetcher)

            val gundamEp1 = AnimeIdMapper.resolveForTmdb("20111", 1, 1, tempDir, { 1_000_100L }, fetcher)
            assertNull(gundamEp1)

            val gundamEp2 = AnimeIdMapper.resolveForTmdb("20111", 1, 2, tempDir, { 1_000_100L }, fetcher)
            assertNull(gundamEp2)

            val miyuEp2 = AnimeIdMapper.resolveForTmdb("42460", 1, 2, tempDir, { 1_000_100L }, fetcher)
            assertNotNull(miyuEp2)
            assertEquals("anilist:690:1", miyuEp2.animeId)
            assertEquals(1, miyuEp2.localEpisode)

            val tvdbOnlyOffset = AnimeIdMapper.resolveForTmdb("99001", 2, 15, tempDir, { 1_000_100L }, fetcher)
            assertNotNull(tvdbOnlyOffset)
            assertEquals("anilist:7002:3", tvdbOnlyOffset.animeId)
            assertEquals(3, tvdbOnlyOffset.localEpisode)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun refreshIfNeededFallsBackToSecondUrlWhenFirstThrows() = runBlocking {
        val raw = """
            [
              {
                "type": "TV",
                "anilist_id": 161645,
                "themoviedb_id": { "tv": 220542 },
                "season": { "tmdb": 1 }
              }
            ]
        """.trimIndent()
        val tempDir = Files.createTempDirectory("anime_mapper_fallback_url").toFile()
        try {
            val seenUrls = mutableListOf<String>()
            val fetcher: (String) -> java.io.InputStream? = { url ->
                seenUrls += url
                if (seenUrls.size == 1) {
                    throw RuntimeException("simulated primary failure")
                }
                ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8))
            }
            val result = AnimeIdMapper.refreshIfNeeded(tempDir, { 1_000_000L }, fetcher)
            assertNotNull(result)
            assertEquals(2, seenUrls.size)
            assertTrue(result.entries.containsKey("220542"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun refreshIfNeededReturnsNullWhenAllUrlsReturnEmpty() = runBlocking {
        val tempDir = Files.createTempDirectory("anime_mapper_all_empty").toFile()
        try {
            val seenUrls = mutableListOf<String>()
            val fetcher: (String) -> java.io.InputStream? = { url ->
                seenUrls += url
                ByteArrayInputStream("[]".toByteArray(Charsets.UTF_8))
            }
            val result = AnimeIdMapper.refreshIfNeeded(tempDir, { 1_000_000L }, fetcher)
            assertNull(result)
            assertTrue(seenUrls.size >= 2)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
