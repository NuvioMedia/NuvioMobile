package com.nuvio.app.features.calendar

import com.nuvio.app.core.time.parseZonedIsoDateTimeToEpochMs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CalendarSnapshotTest {

    private val now = parseZonedIsoDateTimeToEpochMs("2026-11-30T12:00:00Z")!!
    private val target = CalendarTarget("tt1", "series", "Target name", "poster", "background", "logo")

    @Test
    fun foundSchedulesReplaceTheSeriesAndMarkItPending() {
        val schedule = EpisodeSchedule(
            name = "Show",
            poster = null,
            background = "art",
            logo = null,
            episodes = listOf(CalendarEpisode("tt1:1:1", 1, 1, released = "2026-12-03")),
        )

        val snapshot = CalendarSnapshot(retries = mapOf("tt1" to CalendarRetry(2, now)))
            .withResults(listOf(target to EpisodeScheduleResult.Found(schedule)), now)

        val series = snapshot.series.single()
        assertEquals("Show", series.name)
        assertEquals("poster", series.poster)
        assertEquals("art", series.background)
        assertEquals(1, series.episodes.size)
        assertEquals(now, series.fetchedAt)
        assertEquals(setOf("tt1"), snapshot.pending)
        assertTrue(snapshot.retries.isEmpty())
    }

    @Test
    fun scheduleWhoseEpisodesAllAiredLongAgoIsCheckedMonthlyAndOneWithoutDatesEveryTwoWeeks() {
        val ended = EpisodeSchedule(null, null, null, null, listOf(CalendarEpisode("tt1:1:1", 1, 1, released = "2025-01-10")))
        val undated = EpisodeSchedule(null, null, null, null, emptyList())

        val endedSeries = CalendarSnapshot()
            .withResults(listOf(target to EpisodeScheduleResult.Found(ended)), now)
            .series.single()
        val undatedSeries = CalendarSnapshot()
            .withResults(listOf(target to EpisodeScheduleResult.Found(undated)), now)
            .series.single()

        assertEquals(now + CALENDAR_ENDED_RECHECK_MS, endedSeries.nextRefreshAt)
        assertEquals(now + CALENDAR_IDLE_RECHECK_MS, undatedSeries.nextRefreshAt)
    }

    @Test
    fun failuresKeepTheSeriesAndCountRetries() {
        val existing = series("tt1", fetchedAt = now - 1)

        val snapshot = CalendarSnapshot(series = listOf(existing))
            .withResults(listOf(target to EpisodeScheduleResult.Failed), now)
            .withResults(listOf(target to EpisodeScheduleResult.Failed), now)

        assertEquals(listOf(existing), snapshot.series)
        assertEquals(2, snapshot.retries.getValue("tt1").failures)
        assertEquals(calendarRetryAt(2, now), snapshot.retries.getValue("tt1").retryAt)
        assertTrue(snapshot.pending.isEmpty())
    }

    @Test
    fun remoteRowsWinOnlyWhenNewerAndAdvanceTheCursor() {
        val local = CalendarSnapshot(
            series = listOf(series("tt1", fetchedAt = 200), series("tt2", fetchedAt = 200)),
            pending = setOf("tt1", "tt2"),
        )

        val merged = local.withRemote(
            listOf(
                remote("tt1", fetchedAt = 300, updatedAt = "2026-11-30T10:00:00.123456+00:00"),
                remote("tt2", fetchedAt = 100, updatedAt = "2026-11-30T11:00:00+00:00"),
            ),
        )

        assertEquals(300, merged.series.first { it.contentId == "tt1" }.fetchedAt)
        assertEquals(200, merged.series.first { it.contentId == "tt2" }.fetchedAt)
        assertEquals(setOf("tt2"), merged.pending)
        assertEquals(parseZonedIsoDateTimeToEpochMs("2026-11-30T11:00:00Z"), merged.cursor)
    }

    @Test
    fun pullStartsShortlyBeforeTheCursor() {
        assertNull(calendarPullSince(null))
        assertEquals("2026-11-30T11:58:00.000Z", calendarPullSince(now))
    }

    @Test
    fun pruningDropsStaleUntrackedSeriesOnly() {
        val snapshot = CalendarSnapshot(
            series = listOf(
                series("tracked", fetchedAt = now - CALENDAR_STALE_MS - 1),
                series("recent", fetchedAt = now),
                series("stale", fetchedAt = now - CALENDAR_STALE_MS - 1),
            ),
            pending = setOf("stale", "recent"),
            retries = mapOf("gone" to CalendarRetry(1, now)),
        )

        val pruned = snapshot.pruned(setOf("tracked"), now)

        assertEquals(listOf("tracked", "recent"), pruned.series.map { it.contentId })
        assertEquals(setOf("recent"), pruned.pending)
        assertTrue(pruned.retries.isEmpty())
    }

    private fun series(id: String, fetchedAt: Long) = CalendarSeries(
        contentId = id,
        contentType = "series",
        name = id,
        fetchedAt = fetchedAt,
        nextRefreshAt = fetchedAt,
    )

    private fun remote(id: String, fetchedAt: Long, updatedAt: String) = CalendarRemoteSeries(
        contentId = id,
        name = id,
        fetchedAt = fetchedAt,
        nextRefreshAt = fetchedAt,
        updatedAt = updatedAt,
    )
}
