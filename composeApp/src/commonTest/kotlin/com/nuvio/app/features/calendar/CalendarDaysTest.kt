package com.nuvio.app.features.calendar

import com.nuvio.app.core.time.isoEpochDay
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
            blurUnwatchedEpisodes = false,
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
