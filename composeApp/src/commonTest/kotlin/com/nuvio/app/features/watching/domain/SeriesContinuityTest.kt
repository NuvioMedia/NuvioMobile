package com.nuvio.app.features.watching.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SeriesContinuityTest {
    private val show = WatchingContentRef(type = "series", id = "show")
    private val episodes = listOf(
        WatchingReleasedEpisode(videoId = "ep1", seasonNumber = 1, episodeNumber = 1, title = "Episode 1", releasedDate = "2026-03-01"),
        WatchingReleasedEpisode(videoId = "ep2", seasonNumber = 1, episodeNumber = 2, title = "Episode 2", releasedDate = "2026-03-08"),
        WatchingReleasedEpisode(videoId = "ep3", seasonNumber = 1, episodeNumber = 3, title = "Episode 3", releasedDate = "2026-03-15"),
    )

    @Test
    fun decideSeriesPrimaryAction_restarts_completed_series_from_first_episode() {
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = episodes,
            progressRecords = listOf(
                WatchingProgressRecord(
                    content = show,
                    videoId = "show:1:3",
                    seasonNumber = 1,
                    episodeNumber = 3,
                    lastUpdatedEpochMs = 100L,
                    isCompleted = true,
                ),
            ),
            watchedRecords = emptyList(),
            todayIsoDate = "2026-03-30",
            defaultVideoId = "ep2",
            allowRewatch = true,
        )

        assertNotNull(action)
        assertEquals("show:1:1", action.videoId)
        assertEquals("Watch again S1 E1", action.label)
        assertNull(action.resumePositionMs)
    }

    @Test
    fun decideSeriesPrimaryAction_has_no_next_up_after_final_episode() {
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = episodes,
            progressRecords = emptyList(),
            watchedRecords = listOf(
                WatchingWatchedRecord(content = show, seasonNumber = 1, episodeNumber = 3, markedAtEpochMs = 100L),
            ),
            todayIsoDate = "2026-03-30",
        )

        assertNull(action)
    }

    @Test
    fun decideSeriesPrimaryAction_does_not_rewatch_unavailable_episodes() {
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = episodes.map { it.copy(available = false, releasedDate = null) },
            progressRecords = emptyList(),
            watchedRecords = listOf(
                WatchingWatchedRecord(content = show, seasonNumber = 1, episodeNumber = 3, markedAtEpochMs = 100L),
            ),
            todayIsoDate = "2026-03-30",
            allowRewatch = true,
        )

        assertNull(action)
    }

    @Test
    fun continueWatchingProgressEntries_drops_older_resume_when_latest_series_progress_is_completed() {
        val result = continueWatchingProgressEntries(
            progressRecords = listOf(
                WatchingProgressRecord(
                    content = show,
                    videoId = "show:1:4",
                    seasonNumber = 1,
                    episodeNumber = 4,
                    lastUpdatedEpochMs = 100L,
                    lastPositionMs = 10_000L,
                ),
                WatchingProgressRecord(
                    content = show,
                    videoId = "show:1:5",
                    seasonNumber = 1,
                    episodeNumber = 5,
                    lastUpdatedEpochMs = 200L,
                    isCompleted = true,
                ),
            ),
        )

        assertEquals(emptyList(), result)
    }

    @Test
    fun continueWatchingProgressEntries_keeps_newer_resume_and_independent_movies() {
        val movieA = WatchingContentRef(type = "movie", id = "movie-a")
        val movieB = WatchingContentRef(type = "movie", id = "movie-b")
        val result = continueWatchingProgressEntries(
            progressRecords = listOf(
                WatchingProgressRecord(
                    content = show,
                    videoId = "show:1:4",
                    seasonNumber = 1,
                    episodeNumber = 4,
                    lastUpdatedEpochMs = 100L,
                    isCompleted = true,
                ),
                WatchingProgressRecord(
                    content = show,
                    videoId = "show:1:5",
                    seasonNumber = 1,
                    episodeNumber = 5,
                    lastUpdatedEpochMs = 400L,
                    lastPositionMs = 10_000L,
                ),
                WatchingProgressRecord(
                    content = movieA,
                    videoId = "movie-a",
                    lastUpdatedEpochMs = 300L,
                    lastPositionMs = 10_000L,
                ),
                WatchingProgressRecord(
                    content = movieB,
                    videoId = "movie-b",
                    lastUpdatedEpochMs = 200L,
                    lastPositionMs = 10_000L,
                ),
            ),
        )

        assertEquals(listOf("show:1:5", "movie-a", "movie-b"), result.map { it.videoId })
    }

    @Test
    fun resumeProgressForSeries_coalesces_series_type_variants_independent_of_input_order() {
        val staleResume = WatchingProgressRecord(
            content = WatchingContentRef(type = "SeRiEs", id = "show"),
            videoId = "show:1:4",
            seasonNumber = 1,
            episodeNumber = 4,
            lastUpdatedEpochMs = 100L,
            lastPositionMs = 10_000L,
        )
        val completed = WatchingProgressRecord(
            content = WatchingContentRef(type = "tV", id = "show"),
            videoId = "show:1:5",
            seasonNumber = 1,
            episodeNumber = 5,
            lastUpdatedEpochMs = 200L,
            isCompleted = true,
        )
        val inputOrders = listOf(
            listOf(staleResume, completed),
            listOf(completed, staleResume),
        )

        listOf("series", "TV", "Show", "TvShow").forEach { requestedType ->
            inputOrders.forEach { progressRecords ->
                assertNull(
                    resumeProgressForSeries(
                        content = WatchingContentRef(type = requestedType, id = "show"),
                        progressRecords = progressRecords,
                    ),
                )
            }
        }
    }

    @Test
    fun resumeProgressForSeries_keeps_non_series_content_types_exact() {
        val movieResume = WatchingProgressRecord(
            content = WatchingContentRef(type = "movie", id = "shared"),
            videoId = "shared",
            lastUpdatedEpochMs = 100L,
            lastPositionMs = 10_000L,
        )
        val differentlyCasedMovie = movieResume.copy(
            content = WatchingContentRef(type = "Movie", id = "shared"),
            lastUpdatedEpochMs = 200L,
            isCompleted = true,
        )

        assertEquals(
            movieResume,
            resumeProgressForSeries(
                content = WatchingContentRef(type = "movie", id = "shared"),
                progressRecords = listOf(differentlyCasedMovie, movieResume),
            ),
        )
    }

    @Test
    fun decideSeriesPrimaryAction_prefers_up_next_when_completed_is_newer_than_resume() {
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = episodes,
            progressRecords = listOf(
                WatchingProgressRecord(
                    content = show,
                    videoId = "show:1:2",
                    seasonNumber = 1,
                    episodeNumber = 2,
                    lastUpdatedEpochMs = 100L,
                    lastPositionMs = 1_000L,
                ),
            ),
            watchedRecords = listOf(
                WatchingWatchedRecord(
                    content = show,
                    seasonNumber = 1,
                    episodeNumber = 2,
                    markedAtEpochMs = 200L,
                ),
            ),
            todayIsoDate = "2026-03-30",
            allowRewatch = true,
        )

        assertNotNull(action)
        assertEquals("Next Up • S1 E3", action.label)
        assertEquals("show:1:3", action.videoId)
        assertEquals(3, action.episodeNumber)
    }

    @Test
    fun decideSeriesPrimaryAction_resumes_the_run_episode_with_saved_progress() {
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = episodes,
            progressRecords = listOf(
                WatchingProgressRecord(
                    content = show,
                    videoId = "show:1:2",
                    seasonNumber = 1,
                    episodeNumber = 2,
                    lastUpdatedEpochMs = 300L,
                    lastPositionMs = 1_500L,
                ),
            ),
            watchedRecords = emptyList(),
            todayIsoDate = "2026-03-30",
            rewatchSeasonNumber = 1,
            rewatchEpisodeNumber = 1,
        )

        assertNotNull(action)
        assertEquals("Resume S1 E2", action.label)
        assertEquals("show:1:2", action.videoId)
        assertEquals(1_500L, action.resumePositionMs)
    }

    @Test
    fun decideSeriesPrimaryAction_prefers_resume_when_resume_is_newer_than_completed() {
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = episodes,
            progressRecords = listOf(
                WatchingProgressRecord(
                    content = show,
                    videoId = "show:1:2",
                    seasonNumber = 1,
                    episodeNumber = 2,
                    lastUpdatedEpochMs = 300L,
                    lastPositionMs = 1_500L,
                ),
            ),
            watchedRecords = listOf(
                WatchingWatchedRecord(
                    content = show,
                    seasonNumber = 1,
                    episodeNumber = 1,
                    markedAtEpochMs = 200L,
                ),
            ),
            todayIsoDate = "2026-03-30",
            allowRewatch = true,
        )

        assertNotNull(action)
        assertEquals("Resume S1 E2", action.label)
        assertEquals("show:1:2", action.videoId)
        assertEquals(1_500L, action.resumePositionMs)
    }

    @Test
    fun decideSeriesPrimaryAction_skips_specials_for_initial_play() {
        val episodesWithSpecials = listOf(
            WatchingReleasedEpisode(videoId = "sp1", seasonNumber = 0, episodeNumber = 1, title = "Special 1", releasedDate = "2026-01-01"),
            WatchingReleasedEpisode(videoId = "ep1", seasonNumber = 1, episodeNumber = 1, title = "Pilot", releasedDate = "2026-01-15"),
            WatchingReleasedEpisode(videoId = "ep2", seasonNumber = 1, episodeNumber = 2, title = "Episode 2", releasedDate = "2026-01-22"),
            WatchingReleasedEpisode(videoId = "ep3", seasonNumber = 2, episodeNumber = 1, title = "S2 Premiere", releasedDate = "2026-03-01"),
        )
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = episodesWithSpecials,
            progressRecords = emptyList(),
            watchedRecords = emptyList(),
            todayIsoDate = "2026-03-30",
        )

        assertNotNull(action)
        assertEquals("Play S1 E1", action.label)
        assertEquals("show:1:1", action.videoId)
    }

    @Test
    fun nextReleasedEpisodeAfter_global_index_fallback_ignores_specials() {
        val episodesWithSpecials = listOf(
            WatchingReleasedEpisode(videoId = "sp1", seasonNumber = 0, episodeNumber = 1, title = "Special 1", releasedDate = "2026-01-01"),
            WatchingReleasedEpisode(videoId = "s1e1", seasonNumber = 1, episodeNumber = 1, title = "Episode 1", releasedDate = "2026-01-08"),
            WatchingReleasedEpisode(videoId = "s1e2", seasonNumber = 1, episodeNumber = 2, title = "Episode 2", releasedDate = "2026-01-15"),
            WatchingReleasedEpisode(videoId = "s2e1", seasonNumber = 2, episodeNumber = 1, title = "Episode 3", releasedDate = "2026-01-22"),
            WatchingReleasedEpisode(videoId = "s2e2", seasonNumber = 2, episodeNumber = 2, title = "Episode 4", releasedDate = "2026-01-29"),
        )

        val nextEpisode = nextReleasedEpisodeAfter(
            content = show,
            episodes = episodesWithSpecials,
            seasonNumber = 1,
            episodeNumber = 3,
            todayIsoDate = "2026-02-01",
        )

        assertNotNull(nextEpisode)
        assertEquals(2, nextEpisode.seasonNumber)
        assertEquals(2, nextEpisode.episodeNumber)
        assertEquals("s2e2", nextEpisode.videoId)
    }

    @Test
    fun nextReleasedEpisodeAfter_skips_explicitly_unavailable_phantom_episode() {
        val episodesWithPhantom = listOf(
            WatchingReleasedEpisode(videoId = "s1e1", seasonNumber = 1, episodeNumber = 1, title = "Episode 1", releasedDate = "2026-01-01"),
            WatchingReleasedEpisode(videoId = "s3e1", seasonNumber = 3, episodeNumber = 1, title = "Episode 1", releasedDate = null, available = false),
        )

        val nextEpisode = nextReleasedEpisodeAfter(
            content = show,
            episodes = episodesWithPhantom,
            seasonNumber = 1,
            episodeNumber = 1,
            todayIsoDate = "2026-07-05",
            showUnairedNextUp = true,
        )

        assertNull(nextEpisode)
    }

    @Test
    fun nextReleasedEpisodeAfter_surfaces_dated_unavailable_upcoming_episode_when_enabled() {
        val episodes = listOf(
            WatchingReleasedEpisode(videoId = "s1e1", seasonNumber = 1, episodeNumber = 1, title = "Episode 1", releasedDate = "2026-07-01"),
            WatchingReleasedEpisode(videoId = "s1e2", seasonNumber = 1, episodeNumber = 2, title = "Episode 2", releasedDate = "2026-07-12", available = false),
        )

        val nextEpisode = nextReleasedEpisodeAfter(
            content = show,
            episodes = episodes,
            seasonNumber = 1,
            episodeNumber = 1,
            todayIsoDate = "2026-07-05",
            showUnairedNextUp = true,
        )

        assertNotNull(nextEpisode)
        assertEquals("s1e2", nextEpisode.videoId)
    }

    @Test
    fun nextReleasedEpisodeAfter_keeps_dated_unavailable_episode_on_release_day() {
        val episodes = listOf(
            WatchingReleasedEpisode(videoId = "s1e1", seasonNumber = 1, episodeNumber = 1, title = "Episode 1", releasedDate = "2026-07-01"),
            WatchingReleasedEpisode(videoId = "s1e2", seasonNumber = 1, episodeNumber = 2, title = "Episode 2", releasedDate = "2026-07-12T20:00:00", available = false),
        )

        val nextEpisode = nextReleasedEpisodeAfter(
            content = show,
            episodes = episodes,
            seasonNumber = 1,
            episodeNumber = 1,
            todayIsoDate = "2026-07-12",
            showUnairedNextUp = true,
        )

        assertNotNull(nextEpisode)
        assertEquals("s1e2", nextEpisode.videoId)
    }

    @Test
    fun decideSeriesPrimaryAction_falls_back_to_specials_when_no_main_season() {
        val specialsOnly = listOf(
            WatchingReleasedEpisode(videoId = "sp1", seasonNumber = 0, episodeNumber = 1, title = "Special 1", releasedDate = "2026-01-01"),
            WatchingReleasedEpisode(videoId = "sp2", seasonNumber = 0, episodeNumber = 2, title = "Special 2", releasedDate = "2026-01-15"),
        )
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = specialsOnly,
            progressRecords = emptyList(),
            watchedRecords = emptyList(),
            todayIsoDate = "2026-03-30",
        )

        assertNotNull(action)
        assertEquals("Play S0 E1", action.label)
    }

    @Test
    fun decideSeriesPrimaryAction_skips_watched_episodes_after_rewatch() {
        val twoSeasons = listOf(
            WatchingReleasedEpisode(videoId = "ep1", seasonNumber = 1, episodeNumber = 1, title = "S1E1", releasedDate = "2026-01-01"),
            WatchingReleasedEpisode(videoId = "ep2", seasonNumber = 1, episodeNumber = 2, title = "S1E2", releasedDate = "2026-01-08"),
            WatchingReleasedEpisode(videoId = "ep3", seasonNumber = 1, episodeNumber = 3, title = "S1E3", releasedDate = "2026-01-15"),
            WatchingReleasedEpisode(videoId = "ep4", seasonNumber = 2, episodeNumber = 1, title = "S2E1", releasedDate = "2026-03-01"),
            WatchingReleasedEpisode(videoId = "ep5", seasonNumber = 2, episodeNumber = 2, title = "S2E2", releasedDate = "2026-03-08"),
        )
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = twoSeasons,
            progressRecords = listOf(
                // All of season 1 completed
                WatchingProgressRecord(content = show, videoId = "show:1:1", seasonNumber = 1, episodeNumber = 1, lastUpdatedEpochMs = 100L, isCompleted = true),
                WatchingProgressRecord(content = show, videoId = "show:1:2", seasonNumber = 1, episodeNumber = 2, lastUpdatedEpochMs = 200L, isCompleted = true),
                WatchingProgressRecord(content = show, videoId = "show:1:3", seasonNumber = 1, episodeNumber = 3, lastUpdatedEpochMs = 300L, isCompleted = true),
                // S2E1 completed
                WatchingProgressRecord(content = show, videoId = "show:2:1", seasonNumber = 2, episodeNumber = 1, lastUpdatedEpochMs = 400L, isCompleted = true),
                // Re-watched S1E1 recently — newer timestamp but earlier episode
                WatchingProgressRecord(content = show, videoId = "show:1:1", seasonNumber = 1, episodeNumber = 1, lastUpdatedEpochMs = 900L, isCompleted = true),
            ),
            watchedRecords = emptyList(),
            todayIsoDate = "2026-03-30",
        )

        assertNotNull(action)
        assertEquals("Next Up • S2 E2", action.label)
        assertEquals("show:2:2", action.videoId)
    }

    // ── shouldPreferResume – position-aware stale checks (PR #4854) ──────────────

    /**
     * Seed map: resumed S2E4 at time 100 L; "furthest" completed is S2E2 at time 300 L
     * (behind the resume's position).
     *
     * preferFurthestEpisode=true  → S2E2 is behind S2E4 → NOT stale → prefer resume
     * preferFurthestEpisode=false → any newer completion → stale → do NOT prefer resume
     */
    @Test
    fun shouldPreferResume_true_keeps_resume_when_completion_is_behind_resume_position() {
        val resume = WatchingProgressRecord(
            content = show,
            videoId = "show:2:4",
            seasonNumber = 2,
            episodeNumber = 4,
            lastUpdatedEpochMs = 100L,
            lastPositionMs = 15_000L,
        )
        val completionBehind = WatchingCompletedEpisode(
            seasonNumber = 2,
            episodeNumber = 2, // position 2-2 < 2-4
            markedAtEpochMs = 300L, // newer than resume
        )

        assertTrue(
            shouldPreferResume(resume, completionBehind, preferFurthestEpisode = true),
            "Completion behind resume episode must not make resume stale (preferFurthestEpisode=true)",
        )
        assertFalse(
            shouldPreferResume(resume, completionBehind, preferFurthestEpisode = false),
            "Any newer completion stales resume when preferFurthestEpisode=false",
        )
    }

    /**
     * Completion is at the same episode as the resume (S2E4) but newer.
     * With preferFurthestEpisode=true the timestamp check applies → stale.
     */
    @Test
    fun shouldPreferResume_true_drops_resume_when_completion_at_same_episode_and_newer() {
        val resume = WatchingProgressRecord(
            content = show,
            videoId = "show:2:4",
            seasonNumber = 2,
            episodeNumber = 4,
            lastUpdatedEpochMs = 100L,
            lastPositionMs = 15_000L,
        )
        val completionAtSame = WatchingCompletedEpisode(
            seasonNumber = 2,
            episodeNumber = 4, // same position
            markedAtEpochMs = 200L, // newer
        )

        assertFalse(
            shouldPreferResume(resume, completionAtSame, preferFurthestEpisode = true),
            "Completion at the same episode and newer must stale the resume",
        )
    }

    /**
     * Completion is after the resume position (S2E5 > S2E4) and newer.
     * Both modes should consider the resume stale.
     */
    @Test
    fun shouldPreferResume_drops_resume_when_completion_is_after_resume_and_newer() {
        val resume = WatchingProgressRecord(
            content = show,
            videoId = "show:2:4",
            seasonNumber = 2,
            episodeNumber = 4,
            lastUpdatedEpochMs = 100L,
            lastPositionMs = 15_000L,
        )
        val completionAfter = WatchingCompletedEpisode(
            seasonNumber = 2,
            episodeNumber = 5,
            markedAtEpochMs = 200L,
        )

        assertFalse(shouldPreferResume(resume, completionAfter, preferFurthestEpisode = true))
        assertFalse(shouldPreferResume(resume, completionAfter, preferFurthestEpisode = false))
    }

    /**
     * Completion is after the resume position (S3E1 > S2E4) but *older* than the resume.
     * With preferFurthestEpisode=true the timestamp check applies → resume is newer → not stale.
     */
    @Test
    fun shouldPreferResume_true_keeps_resume_when_completion_after_position_but_older() {
        val resume = WatchingProgressRecord(
            content = show,
            videoId = "show:2:4",
            seasonNumber = 2,
            episodeNumber = 4,
            lastUpdatedEpochMs = 300L,
            lastPositionMs = 15_000L,
        )
        val completionAfterOlder = WatchingCompletedEpisode(
            seasonNumber = 3,
            episodeNumber = 1, // further in series
            markedAtEpochMs = 100L, // older than resume
        )

        assertTrue(
            shouldPreferResume(resume, completionAfterOlder, preferFurthestEpisode = true),
            "Even if completion is after resume position, resume wins when it is newer",
        )
    }

    // ── decideSeriesPrimaryAction – position-aware stale check integration ───────

    private val twoSeasonEpisodesForStaleTests = listOf(
        WatchingReleasedEpisode(videoId = "s2e1", seasonNumber = 2, episodeNumber = 1, title = "S2E1", releasedDate = "2026-02-01"),
        WatchingReleasedEpisode(videoId = "s2e2", seasonNumber = 2, episodeNumber = 2, title = "S2E2", releasedDate = "2026-02-08"),
        WatchingReleasedEpisode(videoId = "s2e3", seasonNumber = 2, episodeNumber = 3, title = "S2E3", releasedDate = "2026-02-15"),
        WatchingReleasedEpisode(videoId = "s2e4", seasonNumber = 2, episodeNumber = 4, title = "S2E4", releasedDate = "2026-02-22"),
        WatchingReleasedEpisode(videoId = "s2e5", seasonNumber = 2, episodeNumber = 5, title = "S2E5", releasedDate = "2026-03-01"),
    )

    /**
     * User: S2E4 half-watched (resume at time 100 L). Later they re-watched S2E2
     * (watchedRecord at time 300 L — newer but *behind* S2E4).
     *
     * preferFurthestEpisode=true  → S2E2 behind S2E4 → resume is NOT stale → "Resume S2 E4"
     */
    @Test
    fun decideSeriesPrimaryAction_prefers_resume_when_watchedRecord_is_behind_resume_position() {
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = twoSeasonEpisodesForStaleTests,
            progressRecords = listOf(
                WatchingProgressRecord(
                    content = show,
                    videoId = "show:2:4",
                    seasonNumber = 2,
                    episodeNumber = 4,
                    lastUpdatedEpochMs = 100L,
                    lastPositionMs = 15_000L,
                ),
            ),
            watchedRecords = listOf(
                WatchingWatchedRecord(
                    content = show,
                    seasonNumber = 2,
                    episodeNumber = 2, // behind S2E4
                    markedAtEpochMs = 300L, // newer than resume
                ),
            ),
            todayIsoDate = "2026-03-30",
            preferFurthestEpisode = true,
        )

        assertNotNull(action)
        assertEquals("Resume S2 E4", action.label)
        assertEquals("show:2:4", action.videoId)
        assertEquals(15_000L, action.resumePositionMs)
    }

    /**
     * Same scenario with preferFurthestEpisode=false: any newer completion → resume stale
     * → next-up after the most-recently-completed episode (S2E2).
     */
    @Test
    fun decideSeriesPrimaryAction_drops_resume_when_watchedRecord_behind_but_prefer_furthest_is_false() {
        val action = decideSeriesPrimaryAction(
            content = show,
            episodes = twoSeasonEpisodesForStaleTests,
            progressRecords = listOf(
                WatchingProgressRecord(
                    content = show,
                    videoId = "show:2:4",
                    seasonNumber = 2,
                    episodeNumber = 4,
                    lastUpdatedEpochMs = 100L,
                    lastPositionMs = 15_000L,
                ),
            ),
            watchedRecords = listOf(
                WatchingWatchedRecord(
                    content = show,
                    seasonNumber = 2,
                    episodeNumber = 2,
                    markedAtEpochMs = 300L,
                ),
            ),
            todayIsoDate = "2026-03-30",
            preferFurthestEpisode = false,
        )

        assertNotNull(action)
        assertEquals("Next Up • S2 E3", action.label)
        assertEquals("show:2:3", action.videoId)
        assertNull(action.resumePositionMs)
    }

    // ── continueWatchingProgressEntries – position-aware stale check ─────────────

    /**
     * Series: S2E4 is in-progress at time 100 L; S2E2 is completed at time 200 L
     * (behind S2E4 but newer).
     *
     * preferFurthestEpisode=true  → S2E2 is behind S2E4 → NOT stale → S2E4 is kept
     * preferFurthestEpisode=false → any newer completion → stale → list is empty
     */
    @Test
    fun continueWatchingProgressEntries_keeps_resume_when_completion_is_behind_with_preferFurthestEpisode_true() {
        val records = listOf(
            WatchingProgressRecord(
                content = show,
                videoId = "show:2:4",
                seasonNumber = 2,
                episodeNumber = 4,
                lastUpdatedEpochMs = 100L,
                lastPositionMs = 15_000L,
            ),
            WatchingProgressRecord(
                content = show,
                videoId = "show:2:2",
                seasonNumber = 2,
                episodeNumber = 2,
                lastUpdatedEpochMs = 200L,
                isCompleted = true,
            ),
        )

        val kept = continueWatchingProgressEntries(records, preferFurthestEpisode = true)
        assertEquals(listOf("show:2:4"), kept.map { it.videoId })
    }

    @Test
    fun continueWatchingProgressEntries_drops_resume_when_completion_is_behind_with_preferFurthestEpisode_false() {
        val records = listOf(
            WatchingProgressRecord(
                content = show,
                videoId = "show:2:4",
                seasonNumber = 2,
                episodeNumber = 4,
                lastUpdatedEpochMs = 100L,
                lastPositionMs = 15_000L,
            ),
            WatchingProgressRecord(
                content = show,
                videoId = "show:2:2",
                seasonNumber = 2,
                episodeNumber = 2,
                lastUpdatedEpochMs = 200L,
                isCompleted = true,
            ),
        )

        val dropped = continueWatchingProgressEntries(records, preferFurthestEpisode = false)
        assertEquals(emptyList(), dropped)
    }

    /**
     * Completion is at the same episode as the resume (S2E4) and newer → stale in both modes.
     */
    @Test
    fun continueWatchingProgressEntries_drops_resume_when_completion_at_same_position_and_newer() {
        val records = listOf(
            WatchingProgressRecord(
                content = show,
                videoId = "show:2:4",
                seasonNumber = 2,
                episodeNumber = 4,
                lastUpdatedEpochMs = 100L,
                lastPositionMs = 15_000L,
            ),
            WatchingProgressRecord(
                content = show,
                videoId = "show:2:4",
                seasonNumber = 2,
                episodeNumber = 4,
                lastUpdatedEpochMs = 200L,
                isCompleted = true,
            ),
        )

        assertEquals(emptyList(), continueWatchingProgressEntries(records, preferFurthestEpisode = true))
        assertEquals(emptyList(), continueWatchingProgressEntries(records, preferFurthestEpisode = false))
    }
}
