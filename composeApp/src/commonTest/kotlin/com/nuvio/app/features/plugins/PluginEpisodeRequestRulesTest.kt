package com.nuvio.app.features.plugins

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PluginEpisodeRequestRulesTest {
    @Test
    fun computeAbsoluteAnimeEpisodeSumsPreviousSeasons() {
        val counts = mapOf(1 to 12, 2 to 12, 3 to 50)
        assertEquals(5, computeAbsoluteAnimeEpisode(season = 1, episode = 5, seasonEpisodeCounts = counts))
        assertEquals(13, computeAbsoluteAnimeEpisode(season = 2, episode = 1, seasonEpisodeCounts = counts))
        assertEquals(29, computeAbsoluteAnimeEpisode(season = 3, episode = 5, seasonEpisodeCounts = counts))
    }

    @Test
    fun computeAbsoluteAnimeEpisodeReturnsNullWhenPreviousSeasonMissing() {
        val incompleteCounts = mapOf(1 to 12, 3 to 50)
        assertNull(computeAbsoluteAnimeEpisode(season = 3, episode = 5, seasonEpisodeCounts = incompleteCounts))
    }

    @Test
    fun matchPluginEpisodeIndexMatchesFlatContiguousCatalogUsingAbsoluteEpisode() {
        val flatEntries = (1..74).map { ep -> 1 as Int? to ep as Int? }
        val idx = matchPluginEpisodeIndex(
            entries = flatEntries,
            season = 3,
            episode = 5,
            absoluteAnimeEpisode = 29,
        )
        assertEquals(28, idx)
    }

    @Test
    fun matchPluginEpisodeIndexPrefersExactSeasonMatchOverAbsolute() {
        val multiSeasonEntries =
            (1..12).map { 1 as Int? to it as Int? } +
                (1..12).map { 2 as Int? to it as Int? } +
                (1..50).map { 3 as Int? to it as Int? }
        val idx = matchPluginEpisodeIndex(
            entries = multiSeasonEntries,
            season = 3,
            episode = 5,
            absoluteAnimeEpisode = 29,
        )
        assertEquals(28, idx)
    }

    @Test
    fun matchPluginEpisodeIndexDoesNotUseAbsoluteOnNonFlatCatalog() {
        val nonFlatEntries =
            (1..12).map { 1 as Int? to it as Int? } +
                (1..12).map { 2 as Int? to it as Int? }
        val idx = matchPluginEpisodeIndex(
            entries = nonFlatEntries,
            season = 3,
            episode = 5,
            absoluteAnimeEpisode = 29,
        )
        assertNull(idx)
    }
}
