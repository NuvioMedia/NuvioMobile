package com.nuvio.app.features.plugins.cloudstream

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
    fun mappedEpisodeExceedingEpisodeCountFallsBackToTmdb() = runBlocking {
        val tempDir = Files.createTempDirectory("anime_mapper_bounds").toFile()
        try {
            val fetcher: (String) -> java.io.InputStream = {
                ByteArrayInputStream(sampleAnimeListJson.toByteArray(Charsets.UTF_8))
            }
            AnimeIdMapper.refreshIfNeeded(tempDir, { 1_000_000L }, fetcher)
            val mappedOutOfRange = AnimeIdMapper.resolveForTmdb(
                tmdbId = "220542",
                tmdbSeason = 1,
                episode = 60, // 60 - 24 = 36 > 24
                storageDir = tempDir,
                clockMs = { 1_000_100L },
                streamFetcher = fetcher,
            )
            assertNotNull(mappedOutOfRange)
            assertEquals(36, mappedOutOfRange.localEpisode)
            assertTrue(ExternalExtensionRunner.isMappedEpisodeOutOfBounds(mappedOutOfRange.localEpisode, 24))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun mergeCandidateTitlesUnionsAnimeAndTmdbWithoutDuplicates() {
        val merged = ExternalExtensionRunner.mergeCandidateTitles(
            primary = listOf("Kusuriya no Hitorigoto 2nd Season", "The Apothecary Diaries Season 2"),
            secondary = listOf("The Apothecary Diaries Season 2", "The Apothecary Diaries", "Kusuriya no Hitorigoto"),
        )
        assertEquals(
            listOf(
                "Kusuriya no Hitorigoto 2nd Season",
                "The Apothecary Diaries Season 2",
                "The Apothecary Diaries",
                "Kusuriya no Hitorigoto",
            ),
            merged,
        )
    }
}
