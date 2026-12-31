package com.nuvio.app.features.calendar

import com.nuvio.app.core.time.isoUtcTimestamp
import com.nuvio.app.core.time.parseZonedIsoDateTimeToEpochMs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CalendarPolicyTest {

    private val now = parseZonedIsoDateTimeToEpochMs("2026-11-30T12:00:00Z")!!
    private val hour = 3_600_000L
    private val day = 24 * hour

    @Test
    fun trimKeepsTheRecentWindowSortedAndDropsOlderEpisodes() {
        val episodes = listOf(
            episode(3, "2026-12-10T02:00:00Z"),
            episode(1, "2026-09-01T02:00:00Z"),
            episode(2, "2026-11-20T02:00:00Z"),
            episode(4, "not a date"),
        )

        assertEquals(listOf(2, 3), trimCalendarEpisodes(episodes, now).map { it.episode })
    }

    @Test
    fun trimRemovesDuplicateSeasonAndEpisodeNumbers() {
        val trimmed = trimCalendarEpisodes(
            listOf(
                episode(1, "2026-12-02T02:00:00Z", videoId = "late"),
                episode(1, "2026-12-01T02:00:00Z", videoId = "early"),
            ),
            now,
        )

        assertEquals(listOf("early"), trimmed.map { it.videoId })
    }

    @Test
    fun trimCapsTheEpisodeCount() {
        val many = (1..200).map { episode(it, isoUtcTimestamp(now + it * hour)) }

        val trimmed = trimCalendarEpisodes(many, now)

        assertEquals(CALENDAR_MAX_EPISODES, trimmed.size)
        assertEquals(1, trimmed.first().episode)
    }

    @Test
    fun trimKeepsEpisodesFromTheStartOfLastMonth() {
        val trimmed = trimCalendarEpisodes(listOf(episode(1, "2026-10-01T02:00:00Z")), now)

        assertEquals(listOf(1), trimmed.map { it.episode })
    }

    @Test
    fun trimJudgesTheWindowEdgeByTheExactInstant() {
        val trimmed = trimCalendarEpisodes(
            listOf(
                episode(1, "2026-09-28T23:00:00Z"),
                episode(2, "2026-09-29T03:00:00-10:00"),
                episode(3, "2026-09-27"),
            ),
            now,
        )

        assertEquals(listOf(2), trimmed.map { it.episode })
    }

    @Test
    fun trimSplitsTheCapBetweenAiredAndUpcomingEpisodes() {
        val trimmed = trimCalendarEpisodes(aired(80) + upcoming(80, from = 81), now)

        assertEquals((51..110).toList(), trimmed.map { it.episode })
    }

    @Test
    fun trimGivesUnusedRoomToTheBusierSide() {
        val mostlyUpcoming = trimCalendarEpisodes(aired(5) + upcoming(100, from = 6), now)
        val mostlyAired = trimCalendarEpisodes(aired(100) + upcoming(2, from = 101), now)

        assertEquals((1..60).toList(), mostlyUpcoming.map { it.episode })
        assertEquals((43..102).toList(), mostlyAired.map { it.episode })
    }

    @Test
    fun dateOnlyReleasesAreKept() {
        assertEquals(1, trimCalendarEpisodes(listOf(episode(1, "2026-12-03")), now).size)
    }

    @Test
    fun nextRefreshIsShortlyAfterTheNextEpisodeAirs() {
        val airsAt = now + 2 * day

        val next = nextCalendarRefreshAt(listOf(episode(1, isoUtcTimestamp(airsAt))), now)

        assertEquals(airsAt + CALENDAR_AFTER_AIR_MS, next)
    }

    @Test
    fun aFarUpcomingEpisodeIsRecheckedWithinAWeek() {
        val next = nextCalendarRefreshAt(listOf(episode(1, "2027-03-01T02:00:00Z")), now)

        assertEquals(now + CALENDAR_MAX_WAIT_MS, next)
    }

    @Test
    fun aShowThatJustAiredWithNothingAnnouncedIsRecheckedSoon() {
        val next = nextCalendarRefreshAt(listOf(episode(1, isoUtcTimestamp(now - 3 * day))), now)

        assertEquals(now + CALENDAR_AIRING_RECHECK_MS, next)
    }

    @Test
    fun aShowThatAiredWeeksAgoIsRecheckedWeekly() {
        val next = nextCalendarRefreshAt(listOf(episode(1, isoUtcTimestamp(now - 30 * day))), now)

        assertEquals(now + CALENDAR_MAX_WAIT_MS, next)
    }

    @Test
    fun aShowWithNoRecentEpisodesWaitsLongest() {
        assertEquals(now + CALENDAR_IDLE_RECHECK_MS, nextCalendarRefreshAt(emptyList(), now))
    }

    @Test
    fun retriesBackOffAndCapAtADay() {
        assertEquals(now + 30 * 60_000L, calendarRetryAt(1, now))
        assertEquals(now + 60 * 60_000L, calendarRetryAt(2, now))
        assertEquals(now + 4 * hour, calendarRetryAt(4, now))
        assertEquals(now + day, calendarRetryAt(20, now))
    }

    @Test
    fun dueRulesRespectRefreshTimeAndRetryTime() {
        val fresh = series(nextRefreshAt = now + hour)
        val expired = series(nextRefreshAt = now - 1)

        assertTrue(isCalendarDue(null, null, now))
        assertFalse(isCalendarDue(fresh, null, now))
        assertTrue(isCalendarDue(expired, null, now))
        assertFalse(isCalendarDue(expired, now + hour, now))
        assertTrue(isCalendarDue(expired, now - 1, now))
        assertFalse(isCalendarDue(null, now + hour, now))
    }

    @Test
    fun rowsAreStaleAfterSixtyDaysWithoutAFetch() {
        assertTrue(isCalendarStale(series(fetchedAt = now - CALENDAR_STALE_MS - 1), now))
        assertFalse(isCalendarStale(series(fetchedAt = now - day), now))
    }

    private fun episode(number: Int, released: String, videoId: String = "tt1:1:$number") =
        CalendarEpisode(videoId = videoId, season = 1, episode = number, released = released)

    private fun aired(count: Int) = (0 until count).map { index ->
        episode(index + 1, isoUtcTimestamp(now - (count - index) * hour))
    }

    private fun upcoming(count: Int, from: Int) = (0 until count).map { index ->
        episode(from + index, isoUtcTimestamp(now + (index + 1) * hour))
    }

    private fun series(nextRefreshAt: Long = now, fetchedAt: Long = now) = CalendarSeries(
        contentId = "tt1",
        contentType = "series",
        name = "Show",
        fetchedAt = fetchedAt,
        nextRefreshAt = nextRefreshAt,
    )
}
