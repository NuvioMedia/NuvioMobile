package com.nuvio.app.features.home

import com.nuvio.app.features.tracking.RewatchRunPosition
import com.nuvio.app.features.watching.domain.WatchingContentRef
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContinueWatchingRewatchMarksTest {

    @Test
    fun `a mark of the run's own next up card advances the run`() {
        val advanced = optimisticRewatchRunFor(
            item = nextUp(season = 1, episode = 3, seedSeason = 1, seedEpisode = 2),
            accountRuns = listOf(run(season = 1, episode = 2)),
            optimisticRuns = emptyMap(),
            nowEpochMs = 5_000L,
        )

        assertEquals(1, advanced?.seasonNumber)
        assertEquals(3, advanced?.episodeNumber)
        assertEquals(5_000L, advanced?.markedAtEpochMs)
    }

    @Test
    fun `a canonical card seeded elsewhere does not advance the run`() {
        assertNull(
            optimisticRewatchRunFor(
                item = nextUp(season = 4, episode = 1, seedSeason = 3, seedEpisode = 10),
                accountRuns = listOf(run(season = 1, episode = 2)),
                optimisticRuns = emptyMap(),
                nowEpochMs = 5_000L,
            ),
        )
    }

    @Test
    fun `an optimistic run behind the account run in season is not built on`() {
        val advanced = optimisticRewatchRunFor(
            item = nextUp(season = 2, episode = 2, seedSeason = 2, seedEpisode = 1),
            accountRuns = listOf(run(season = 2, episode = 1)),
            optimisticRuns = mapOf(SHOW to run(season = 1, episode = 10)),
            nowEpochMs = 5_000L,
        )

        assertEquals(2, advanced?.seasonNumber)
        assertEquals(2, advanced?.episodeNumber)
    }

    @Test
    fun `the optimistic run replaces the account run in the row`() {
        val optimistic = run(season = 1, episode = 3, markedAt = 9_000L)

        val merged = mergeOptimisticRewatchRuns(listOf(run(season = 1, episode = 2)), mapOf(SHOW to optimistic))

        assertEquals(listOf(optimistic), merged)
    }

    @Test
    fun `the account catches up at the mark, past it in another season, or when the run is gone`() {
        val optimistic = run(season = 1, episode = 10)

        assertFalse(accountCaughtUpWithOptimisticRun(listOf(run(season = 1, episode = 9)), optimistic))
        assertTrue(accountCaughtUpWithOptimisticRun(listOf(run(season = 1, episode = 10)), optimistic))
        assertTrue(accountCaughtUpWithOptimisticRun(listOf(run(season = 2, episode = 1)), optimistic))
        assertTrue(accountCaughtUpWithOptimisticRun(emptyList(), optimistic))
    }

    @Test
    fun `only the card seeded at the run position is the run card`() {
        val runs = listOf(run(season = 1, episode = 2))

        assertTrue(isRewatchRunCard(runs, SHOW, seedSeason = 1, seedEpisode = 2))
        assertFalse(isRewatchRunCard(runs, SHOW, seedSeason = 3, seedEpisode = 10))
        assertFalse(isRewatchRunCard(runs, "tt0000002", seedSeason = 1, seedEpisode = 2))
    }

    @Test
    fun `a run behind the canonical card does not lead its series`() {
        val runs = listOf(run(season = 1, episode = 2))

        assertEquals(runs, runsLeadingTheirSeries(listOf(candidate(season = 1, episode = 2)), runs))
        assertTrue(runsLeadingTheirSeries(listOf(candidate(season = 3, episode = 10)), runs).isEmpty())
    }

    private fun run(season: Int, episode: Int, markedAt: Long = 1_000L) = RewatchRunPosition(
        contentId = SHOW,
        seasonNumber = season,
        episodeNumber = episode,
        markedAtEpochMs = markedAt,
    )

    private fun candidate(season: Int, episode: Int) = CompletedSeriesCandidate(
        content = WatchingContentRef(type = "series", id = SHOW),
        seasonNumber = season,
        episodeNumber = episode,
        markedAtEpochMs = 1_000L,
    )

    private fun nextUp(season: Int, episode: Int, seedSeason: Int, seedEpisode: Int) = ContinueWatchingItem(
        parentMetaId = SHOW,
        parentMetaType = "series",
        videoId = "$SHOW:$season:$episode",
        title = "Show",
        subtitle = "",
        imageUrl = null,
        seasonNumber = season,
        episodeNumber = episode,
        isNextUp = true,
        nextUpSeedSeasonNumber = seedSeason,
        nextUpSeedEpisodeNumber = seedEpisode,
        resumePositionMs = 0L,
        durationMs = 0L,
        progressFraction = 0f,
    )

    private companion object {
        const val SHOW = "tt0000001"
    }
}
