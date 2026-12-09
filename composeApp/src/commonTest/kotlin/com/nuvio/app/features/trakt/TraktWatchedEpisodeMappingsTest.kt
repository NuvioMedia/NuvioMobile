package com.nuvio.app.features.trakt

import com.nuvio.app.features.watched.watchedItemKey
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TraktWatchedEpisodeMappingsTest {
    private val jujutsu = traktShow(
        imdb = "tt12343534",
        tmdb = 95479,
        trakt = 172169,
        title = "Jujutsu Kaisen",
        episodes = listOf(
            watchedEpisode(1, 24, "2026-12-01T20:00:00Z"),
            watchedEpisode(1, 25, "2026-12-02T20:00:00Z"),
            watchedEpisode(0, 1, "2026-12-03T20:00:00Z"),
        ),
    )
    private val projection = TraktSnapshotProjection.create(syncedSnapshot(shows = listOf(jujutsu)))
    private val requests = mutableListOf<Triple<String, Int, Int>>()
    private var profileId = 1

    @BeforeTest
    fun setUp() {
        TraktWatchedEpisodeMappings.clear()
        TraktWatchedEpisodeMappings.projection = { projection }
        TraktWatchedEpisodeMappings.activeProfileId = { profileId }
        TraktWatchedEpisodeMappings.resolveEpisode = { contentId, season, episode ->
            requests += Triple(contentId, season, episode)
            when (season to episode) {
                1 to 25 -> AddonEpisodeResolution.Mapped(EpisodeMappingEntry(2, 1, videoId = "kitsu:42203:1"))
                0 to 1 -> AddonEpisodeResolution.Mapped(EpisodeMappingEntry(0, 2))
                else -> AddonEpisodeResolution.Unchanged
            }
        }
    }

    @AfterTest
    fun tearDown() {
        TraktWatchedEpisodeMappings.clear()
        TraktWatchedEpisodeMappings.projection = { TraktSyncRepository.projection.value }
        TraktWatchedEpisodeMappings.activeProfileId = { com.nuvio.app.features.profiles.ProfileRepository.activeProfileId }
        TraktWatchedEpisodeMappings.resolveEpisode = { contentId, season, episode ->
            TraktEpisodeMappingService.resolveAddonEpisode(contentId, "series", season, episode)
        }
    }

    @Test
    fun `watched episodes of a resolved show are listed in the addon numbering`() = runTest {
        TraktWatchedEpisodeMappings.resolve("tt12343534")

        val watched = projection.watchedInAddonNumbering(TraktWatchedEpisodeMappings.remapped.value)
        val episodes = watched.items.map { Triple(it.season, it.episode, it.videoId) }.toSet()
        assertEquals(setOf(Triple(1, 24, null), Triple(2, 1, "kitsu:42203:1"), Triple(0, 2, "tt12343534:0:2")), episodes)
        assertTrue(watchedItemKey("series", "tt12343534", 2, 1) in watched.extraWatchedKeys)
        assertTrue(watchedItemKey("series", "tmdb:95479", 2, 1) in watched.extraWatchedKeys)
        assertFalse(watchedItemKey("series", "tt12343534", 1, 25) in watched.extraWatchedKeys)
    }

    @Test
    fun `any id of the show resolves it once, specials included`() = runTest {
        TraktWatchedEpisodeMappings.resolve("tmdb:95479")
        TraktWatchedEpisodeMappings.resolve("tt12343534")

        assertEquals(setOf(1 to 24, 1 to 25, 0 to 1), requests.map { it.second to it.third }.toSet())
        assertEquals(3, requests.size)
        assertEquals(
            setOf("tt12343534", "tmdb:95479", "trakt:172169"),
            TraktWatchedEpisodeMappings.remapped.value.keys,
        )
    }

    @Test
    fun `a show the addon cannot list is retried and keeps the Trakt numbering`() = runTest {
        TraktWatchedEpisodeMappings.resolveEpisode = { contentId, season, episode ->
            requests += Triple(contentId, season, episode)
            AddonEpisodeResolution.Unavailable
        }
        TraktWatchedEpisodeMappings.resolve("tt12343534")
        TraktWatchedEpisodeMappings.resolve("tt12343534")

        assertEquals(2, requests.size)
        assertTrue(TraktWatchedEpisodeMappings.remapped.value.isEmpty())
        assertEquals(projection.watchedItems, projection.watchedInAddonNumbering(emptyMap()).items)
    }

    @Test
    fun `a mapping resolved for another profile is dropped`() = runTest {
        TraktWatchedEpisodeMappings.resolveEpisode = { _, season, episode ->
            profileId = 2
            if (season == 1 && episode == 25) {
                AddonEpisodeResolution.Mapped(EpisodeMappingEntry(2, 1))
            } else {
                AddonEpisodeResolution.Unchanged
            }
        }
        TraktWatchedEpisodeMappings.resolve("tt12343534")

        assertTrue(TraktWatchedEpisodeMappings.remapped.value.isEmpty())
    }

    @Test
    fun `an unknown show is not looked up`() = runTest {
        TraktWatchedEpisodeMappings.resolve("tt0000001")

        assertTrue(requests.isEmpty())
    }
}
