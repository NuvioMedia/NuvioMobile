package com.nuvio.app.features.calendar

import com.nuvio.app.core.time.isoEpochDay
import com.nuvio.app.features.watched.watchedItemKey
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CalendarDaysTest {

    private val today = isoEpochDay("2026-11-30")

    @Test
    fun monthsStepAcrossYearsAndKnowTheirLength() {
        val january = CalendarMonth(2026, 1)

        assertEquals(CalendarMonth(2025, 12), january.plus(-1))
        assertEquals(CalendarMonth(2027, 2), january.plus(13))
        assertEquals(29, CalendarMonth(2024, 2).length)
        assertEquals(isoEpochDay("2026-11-01"), CalendarMonth.of(today).firstDay)
        assertEquals(january, CalendarMonth.fromIndex(january.index))
    }

    @Test
    fun weekdaysFollowIsoNumbering() {
        assertEquals(4, isoDayOfWeek(0))
        assertEquals(1, isoDayOfWeek(today))
        assertEquals(7, isoDayOfWeek(isoEpochDay("2026-11-29")))
    }

    @Test
    fun gridStartsOnTheChosenFirstDayOfWeek() {
        val november = CalendarMonth(2026, 11)

        val sundayFirst = buildMonthGrid(november, firstDayOfWeek = 7, today = today, daysByDate = emptyMap())
        val mondayFirst = buildMonthGrid(november, firstDayOfWeek = 1, today = today, daysByDate = emptyMap())

        assertEquals(isoEpochDay("2026-11-01"), sundayFirst.first().epochDay)
        assertEquals(isoEpochDay("2026-10-26"), mondayFirst.first().epochDay)
        assertEquals(CALENDAR_GRID_CELLS, mondayFirst.size)
        assertFalse(mondayFirst.first().inMonth)
        assertTrue(mondayFirst.single { it.isToday }.inMonth)
    }

    @Test
    fun gridCellsShowTheFirstShowAndCountTheRest() {
        val day = buildCalendarDays(
            listOf(
                series("tt1", poster = "one", episode(1, "2026-11-30T12:00:00Z")),
                series("tt2", poster = "two", episode(1, "2026-11-30T10:00:00Z"), episode(2, "2026-11-30T11:00:00Z")),
            ),
            from = today,
            to = today,
        ).single()

        val cell = buildMonthGrid(CalendarMonth(2026, 11), 1, today, mapOf(today to day)).single { it.isToday }

        assertEquals("two", cell.artwork)
        assertEquals(1, cell.overflow)
        assertEquals(listOf("tt2", "tt2", "tt1"), day.entries.map { it.contentId })
    }

    @Test
    fun stateCoversLastMonthAndFocusesTheNextAiringDay() {
        val state = buildCalendarUiState(
            series = listOf(
                series(
                    "tt1",
                    poster = null,
                    episode(1, "2026-10-01"),
                    episode(2, "2026-11-20"),
                    episode(3, "2026-12-03"),
                    episode(4, "2027-06-01"),
                ),
            ),
            today = today,
            isRefreshing = false,
            hasRefreshed = true,
        )

        assertEquals(CalendarMonth(2026, 10), state.firstMonth)
        assertEquals(CalendarMonth(2026, 12), state.lastMonth)
        assertEquals(3, state.daysByDate.size)
        assertEquals(listOf(isoEpochDay("2026-12-03")), state.days.map { it.epochDay })
        assertEquals(0, state.focusDayIndex)
        assertFalse(state.isLoading)
        assertEquals(isoEpochDay("2026-12-03"), nextCalendarDayWithEpisodes(state.daysByDate, today))
        assertNull(nextCalendarDayWithEpisodes(state.daysByDate, isoEpochDay("2026-12-03")))
    }

    @Test
    fun theSameEpisodeFromSiblingEntriesIsShownOnce() {
        val day = buildCalendarDays(
            listOf(
                series("mal:2", poster = null, episode(5, "2026-11-30T12:00:00Z")).copy(name = "Show"),
                series("mal:1", poster = null, episode(5, "2026-11-30T12:00:00Z")).copy(name = "Show"),
                series("mal:3", poster = null, episode(5, "2026-11-30T12:00:00Z")).copy(name = "Other"),
            ),
            from = today,
            to = today,
        ).single()

        assertEquals(listOf("mal:3", "mal:2"), day.entries.map { it.contentId })
    }

    @Test
    fun watchedEpisodesAreTrackedOnlyWhileBlurIsOn() {
        val series = listOf(series("tt1", poster = null, episode(1, "2026-11-25"), episode(2, "2026-11-26")))
        val isWatched: (CalendarEntry) -> Boolean = { it.episode.episode == 1 }

        val blurred = buildCalendarUiState(
            series = series,
            today = today,
            isRefreshing = false,
            hasRefreshed = true,
            artwork = CalendarArtwork(blurUnwatchedEpisodes = true, useEpisodeThumbnails = false),
            isWatched = isWatched,
        )
        val unblurred = buildCalendarUiState(series, today, isRefreshing = false, hasRefreshed = true, isWatched = isWatched)

        assertEquals(setOf("tt1|v1"), blurred.watchedKeys)
        assertFalse(blurred.useEpisodeThumbnails)
        assertTrue(unblurred.watchedKeys.isEmpty())
    }

    @Test
    fun completedProgressAndWatchedMarksCountAsWatched() {
        val completed = completedCalendarEpisodes(
            listOf(
                progress("tt1", season = 1, episode = 2, completed = true),
                progress("tt1", season = 1, episode = 3, completed = false),
            ),
        )
        val watched = CalendarWatched(
            watchedKeys = setOf(watchedItemKey("series", "tt1", 1, 1)),
            completedEpisodes = completed,
        )

        assertEquals(setOf("tt1|1|2"), completed)
        assertTrue(watched.contains(entry("tt1", episode(1, "2026-11-25"))))
        assertTrue(watched.contains(entry("tt1", episode(2, "2026-11-26"))))
    }

    private fun entry(id: String, episode: CalendarEpisode) = CalendarEntry(
        key = "$id|${episode.videoId}",
        contentId = id,
        contentType = "series",
        name = id,
        poster = null,
        background = null,
        episode = episode,
        releasedAt = 0,
    )

    private fun progress(id: String, season: Int, episode: Int, completed: Boolean) = WatchProgressEntry(
        contentType = "series",
        parentMetaId = id,
        parentMetaType = "series",
        videoId = "$id:$season:$episode",
        title = id,
        seasonNumber = season,
        episodeNumber = episode,
        lastPositionMs = if (completed) 2_000L else 100L,
        durationMs = 2_000L,
        lastUpdatedEpochMs = 0L,
        isCompleted = completed,
    )

    private fun episode(number: Int, released: String) =
        CalendarEpisode(videoId = "v$number", season = 1, episode = number, released = released)

    private fun series(id: String, poster: String?, vararg episodes: CalendarEpisode) = CalendarSeries(
        contentId = id,
        contentType = "series",
        name = id,
        poster = poster,
        episodes = episodes.toList(),
        fetchedAt = 0,
        nextRefreshAt = 0,
    )
}
