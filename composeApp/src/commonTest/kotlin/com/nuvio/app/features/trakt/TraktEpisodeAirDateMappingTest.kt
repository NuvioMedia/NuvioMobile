package com.nuvio.app.features.trakt

import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TraktEpisodeAirDateMappingTest {
    private val week = 7L * 24 * 60 * 60 * 1000
    private val hour = 60L * 60 * 1000
    private val start = 1_365_948_900_000L

    private fun weekly(
        seasons: List<Int>,
        absoluteNumbers: Boolean = false,
        skip: Set<Int> = emptySet(),
        offsetMs: Long = 0L
    ): List<EpisodeMappingEntry> {
        var absolute = 0
        var slot = 0
        val entries = mutableListOf<EpisodeMappingEntry>()
        seasons.forEachIndexed { seasonIndex, count ->
            var inSeason = 0
            while (inSeason < count) {
                slot += 1
                if (slot in skip) continue
                absolute += 1
                inSeason += 1
                entries += EpisodeMappingEntry(
                    season = seasonIndex + 1,
                    episode = if (absoluteNumbers) absolute else inSeason,
                    airedAtMs = start + slot * week + offsetMs
                )
            }
        }
        return entries
    }

    @Test
    fun `an episode only the target has no longer shifts the later ones`() = runTest {
        val addon = weekly(listOf(8, 12), skip = setOf(10), offsetMs = 4 * hour)
        val trakt = weekly(listOf(20), absoluteNumbers = true)

        val mapped = TraktEpisodeMappingService.remapEpisodeByTitleOrIndex(
            requestedSeason = 2,
            requestedEpisode = 5,
            requestedVideoId = null,
            requestedTitle = null,
            addonEpisodes = addon,
            traktEpisodes = trakt
        )

        assertEquals(EpisodeMappingEntry(1, 14, airedAtMs = trakt[13].airedAtMs), mapped)
    }

    @Test
    fun `an episode without a date counts from the nearest dated one`() = runTest {
        val addon = weekly(listOf(8, 12), skip = setOf(10)).map { entry ->
            if (entry.season == 2 && entry.episode == 7) entry.copy(airedAtMs = null) else entry
        }
        val trakt = weekly(listOf(20), absoluteNumbers = true)

        val mapped = TraktEpisodeMappingService.remapEpisodeByTitleOrIndex(
            requestedSeason = 2,
            requestedEpisode = 7,
            requestedVideoId = null,
            requestedTitle = null,
            addonEpisodes = addon,
            traktEpisodes = trakt
        )

        assertEquals(16, mapped?.episode)
    }

    @Test
    fun `reading back maps the same way`() = runTest {
        val addon = weekly(listOf(8, 12), skip = setOf(10), offsetMs = -30 * hour)
        val trakt = weekly(listOf(20), absoluteNumbers = true)

        val mapped = TraktEpisodeMappingService.reverseRemapEpisodeByTitleOrIndex(
            requestedSeason = 1,
            requestedEpisode = 14,
            requestedTitle = null,
            addonEpisodes = addon,
            traktEpisodes = trakt
        )

        assertEquals(2, mapped?.season)
        assertEquals(5, mapped?.episode)
    }

    @Test
    fun `a lone date that disagrees with its neighbours is ignored`() = runTest {
        val trakt = weekly(listOf(10), absoluteNumbers = true)
        val addon = weekly(listOf(10)).mapIndexed { index, entry ->
            when (index) {
                3 -> entry.copy(airedAtMs = trakt[4].airedAtMs)
                4 -> entry.copy(airedAtMs = null)
                else -> entry
            }
        }

        val mapped = TraktEpisodeMappingService.remapEpisodeByTitleOrIndex(
            requestedSeason = 1,
            requestedEpisode = 4,
            requestedVideoId = null,
            requestedTitle = null,
            addonEpisodes = addon,
            traktEpisodes = trakt
        )

        assertEquals(4, mapped?.episode)
    }

    @Test
    fun `daily episodes are too close to tell apart and fall back`() = runTest {
        val day = 24 * hour
        val addon = (1..30).map { EpisodeMappingEntry(1, it, airedAtMs = start + it * day) } +
            (1..30).map { EpisodeMappingEntry(2, it, airedAtMs = start + (30 + it) * day) }
        val trakt = (1..28).map { EpisodeMappingEntry(1, it, airedAtMs = start + it * day) } +
            (1..30).map { EpisodeMappingEntry(2, it, airedAtMs = start + (30 + it) * day) }

        val mapped = TraktEpisodeMappingService.remapEpisodeByTitleOrIndex(
            requestedSeason = 2,
            requestedEpisode = 10,
            requestedVideoId = null,
            requestedTitle = null,
            addonEpisodes = addon,
            traktEpisodes = trakt,
            preferSameNumberOverIndex = true
        )

        assertEquals(2, mapped?.season)
        assertEquals(10, mapped?.episode)
    }

    @Test
    fun `air dates are read from instants and plain dates`() {
        assertEquals(1_365_948_900_000L, parseEpisodeReleaseEpochMs("2013-04-14T14:15:00.000Z"))
        assertEquals(1_365_897_600_000L, parseEpisodeReleaseEpochMs("2013-04-14"))
        assertNull(parseEpisodeReleaseEpochMs("soon"))
    }
}
