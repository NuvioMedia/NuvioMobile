package com.nuvio.app.features.library

import com.nuvio.app.features.tracking.TrackingListStatus
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.watchedItemKey
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlin.test.Test
import kotlin.test.assertEquals

class LibraryStatusRulesTest {

    @Test
    fun `finished movie becomes completed at the watch time`() {
        val changes = LibraryStatusRules.changes(
            items = listOf(item("m", "movie", TrackingListStatus.PLAN_TO_WATCH, 10L)),
            progress = emptyList(),
            watched = listOf(watched("m", at = 50L)),
            fullyWatchedSeriesKeys = emptySet(),
        )

        assertEquals(listOf(LibraryStatusChange("m", "movie", TrackingListStatus.COMPLETED, 50L)), changes)
    }

    @Test
    fun `finished playback counts as completing a movie`() {
        val changes = LibraryStatusRules.changes(
            items = listOf(item("m", "movie", TrackingListStatus.PLAN_TO_WATCH, 10L)),
            progress = listOf(progress("m", at = 50L, percent = 95f)),
            watched = emptyList(),
            fullyWatchedSeriesKeys = emptySet(),
        )

        assertEquals(listOf(LibraryStatusChange("m", "movie", TrackingListStatus.COMPLETED, 50L)), changes)
    }

    @Test
    fun `movie that is only playing stays put`() {
        val changes = LibraryStatusRules.changes(
            items = listOf(item("m", "movie", TrackingListStatus.PLAN_TO_WATCH, 10L)),
            progress = listOf(progress("m", at = 50L, percent = 40f)),
            watched = emptyList(),
            fullyWatchedSeriesKeys = emptySet(),
        )

        assertEquals(emptyList(), changes)
    }

    @Test
    fun `rewatch in progress does not complete a movie again`() {
        val changes = LibraryStatusRules.changes(
            items = listOf(item("m", "movie", TrackingListStatus.DROPPED, 10L)),
            progress = listOf(progress("m", at = 80L, percent = 30f)),
            watched = listOf(watched("m", at = 50L)),
            fullyWatchedSeriesKeys = emptySet(),
        )

        assertEquals(emptyList(), changes)
    }

    @Test
    fun `playing a series moves it to watching from any other status`() {
        listOf(
            TrackingListStatus.PLAN_TO_WATCH,
            TrackingListStatus.ON_HOLD,
            TrackingListStatus.DROPPED,
            TrackingListStatus.COMPLETED,
        ).forEach { status ->
            val changes = LibraryStatusRules.changes(
                items = listOf(item("s", "series", status, 10L)),
                progress = listOf(progress("s", at = 60L, percent = 20f, season = 2, episode = 1)),
                watched = emptyList(),
                fullyWatchedSeriesKeys = emptySet(),
            )

            assertEquals(listOf(LibraryStatusChange("s", "series", TrackingListStatus.WATCHING, 60L)), changes)
        }
    }

    @Test
    fun `fully watched series becomes completed whatever type it was saved as`() {
        val changes = LibraryStatusRules.changes(
            items = listOf(item("s", "anime", TrackingListStatus.WATCHING, 10L)),
            progress = emptyList(),
            watched = listOf(watched("s", at = 70L, season = 1, episode = 12)),
            fullyWatchedSeriesKeys = setOf(watchedItemKey(type = "series", id = "s")),
        )

        assertEquals(listOf(LibraryStatusChange("s", "anime", TrackingListStatus.COMPLETED, 70L)), changes)
    }

    @Test
    fun `status picked after the last watch is kept`() {
        val changes = LibraryStatusRules.changes(
            items = listOf(
                item("s", "series", TrackingListStatus.ON_HOLD, 90L),
                item("m", "movie", TrackingListStatus.PLAN_TO_WATCH, 90L),
            ),
            progress = listOf(progress("s", at = 60L, percent = 20f, season = 1, episode = 3)),
            watched = listOf(watched("m", at = 50L)),
            fullyWatchedSeriesKeys = emptySet(),
        )

        assertEquals(emptyList(), changes)
    }

    @Test
    fun `automatic watching is upgraded once the series is known to be done`() {
        val automatic = item("s", "series", TrackingListStatus.WATCHING, 70L)
        val manual = item("t", "series", TrackingListStatus.WATCHING, 71L)

        val changes = LibraryStatusRules.changes(
            items = listOf(automatic, manual),
            progress = emptyList(),
            watched = listOf(
                watched("s", at = 70L, season = 1, episode = 8),
                watched("t", at = 70L, season = 1, episode = 8),
            ),
            fullyWatchedSeriesKeys = setOf(watchedItemKey("series", "s"), watchedItemKey("series", "t")),
        )

        assertEquals(listOf(LibraryStatusChange("s", "series", TrackingListStatus.COMPLETED, 71L)), changes)
    }

    @Test
    fun `items without history or of other types are ignored`() {
        val changes = LibraryStatusRules.changes(
            items = listOf(
                item("quiet", "series", TrackingListStatus.PLAN_TO_WATCH, 0L),
                item("channel", "channel", TrackingListStatus.PLAN_TO_WATCH, 0L),
            ),
            progress = listOf(progress("channel", at = 60L, percent = 20f)),
            watched = listOf(watched("channel", at = 60L)),
            fullyWatchedSeriesKeys = emptySet(),
        )

        assertEquals(emptyList(), changes)
    }

    @Test
    fun `items without a stored status are treated as plan to watch`() {
        val changes = LibraryStatusRules.changes(
            items = listOf(item("m", "movie", null, 0L), item("n", "movie", null, 0L)),
            progress = emptyList(),
            watched = listOf(watched("m", at = 5L)),
            fullyWatchedSeriesKeys = emptySet(),
        )

        assertEquals(listOf(LibraryStatusChange("m", "movie", TrackingListStatus.COMPLETED, 5L)), changes)
    }

    @Test
    fun `new item without history starts as plan to watch`() {
        val status = LibraryStatusRules.initialStatus(
            item = item("m", "movie", null, 0L),
            progress = emptyList(),
            watched = emptyList(),
            fullyWatchedSeriesKeys = emptySet(),
        )

        assertEquals(TrackingListStatus.PLAN_TO_WATCH, status)
    }

    @Test
    fun `new item takes its status from watch history`() {
        val progress = listOf(
            progress("started", at = 40L, percent = 50f, season = 1, episode = 2),
            progress("playing", at = 30L, percent = 40f),
        )
        val watched = listOf(
            watched("seen", at = 30L),
            watched("finished", at = 20L, season = 1, episode = 1),
        )
        fun initial(id: String, type: String) = LibraryStatusRules.initialStatus(
            item = item(id, type, null, 0L),
            progress = progress,
            watched = watched,
            fullyWatchedSeriesKeys = setOf(watchedItemKey("series", "finished")),
        )

        assertEquals(TrackingListStatus.COMPLETED, initial("seen", "movie"))
        assertEquals(TrackingListStatus.PLAN_TO_WATCH, initial("playing", "movie"))
        assertEquals(TrackingListStatus.WATCHING, initial("started", "series"))
        assertEquals(TrackingListStatus.COMPLETED, initial("finished", "series"))
    }

    @Test
    fun `initial status ignores the current status`() {
        val status = LibraryStatusRules.initialStatus(
            item = item("s", "series", TrackingListStatus.WATCHING, 999L),
            progress = listOf(progress("s", at = 40L, percent = 50f, season = 1, episode = 1)),
            watched = emptyList(),
            fullyWatchedSeriesKeys = emptySet(),
        )

        assertEquals(TrackingListStatus.WATCHING, status)
    }

    private fun item(id: String, type: String, status: TrackingListStatus?, statusUpdatedAt: Long) =
        LibraryItem(
            id = id,
            type = type,
            name = id,
            savedAtEpochMs = 1L,
            status = status,
            statusUpdatedAt = statusUpdatedAt,
        )

    private fun watched(id: String, at: Long, season: Int? = null, episode: Int? = null) =
        WatchedItem(
            id = id,
            type = if (season == null) "movie" else "series",
            name = id,
            season = season,
            episode = episode,
            markedAtEpochMs = at,
        )

    private fun progress(id: String, at: Long, percent: Float, season: Int? = null, episode: Int? = null) =
        WatchProgressEntry(
            contentType = if (season == null) "movie" else "series",
            parentMetaId = id,
            parentMetaType = if (season == null) "movie" else "series",
            videoId = id,
            title = id,
            seasonNumber = season,
            episodeNumber = episode,
            lastPositionMs = (percent * 60_000).toLong(),
            durationMs = 6_000_000L,
            lastUpdatedEpochMs = at,
        )
}
