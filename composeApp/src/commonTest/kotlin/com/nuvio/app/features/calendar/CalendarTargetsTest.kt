package com.nuvio.app.features.calendar

import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlin.test.Test
import kotlin.test.assertEquals

class CalendarTargetsTest {

    private val now = 1_800_000_000_000L
    private val day = CALENDAR_DAY_MS

    @Test
    fun recentProgressComesFirstThenLibraryByDateAdded() {
        val targets = calendarTargets(
            library = listOf(
                library("old", savedAt = now - 30 * day),
                library("new", savedAt = now - day),
                library("watched", savedAt = now - 300 * day),
            ),
            progress = listOf(
                progress("watched", lastUpdated = now - 2 * day),
                progress("latest", lastUpdated = now - day),
                progress("latest", lastUpdated = now - 5 * day),
            ),
            nowMs = now,
        )

        assertEquals(listOf("latest", "watched", "new", "old"), targets.map { it.contentId })
    }

    @Test
    fun droppedSeriesAreLeftOutFromProgressAndLibrary() {
        val targets = calendarTargets(
            library = listOf(
                library("kept", savedAt = now - 2 * day),
                library("dropped-library", savedAt = now - day),
            ),
            progress = listOf(
                progress("dropped-progress", lastUpdated = now - day),
                progress("watching", lastUpdated = now - 2 * day),
            ),
            nowMs = now,
            isDropped = { it == "dropped-library" || it == "dropped-progress" },
        )

        assertEquals(listOf("watching", "kept"), targets.map { it.contentId })
    }

    @Test
    fun finishedEpisodesCountAsRecentlyWatched() {
        val targets = calendarTargets(
            library = listOf(library("library", savedAt = now - day)),
            progress = listOf(progress("paused", lastUpdated = now - 3 * day)),
            nowMs = now,
            watched = listOf(
                watched("finished", markedAt = now - day),
                watched("long-ago", markedAt = now - 200 * day),
                watched("movie", markedAt = now - day, type = "movie"),
            ),
        )

        assertEquals(listOf("finished", "paused", "library"), targets.map { it.contentId })
    }

    @Test
    fun simklStatusesOrderTheLibraryAndLeaveOutPausedAndDroppedSeries() {
        val targets = calendarTargets(
            library = listOf(
                library("completed", savedAt = now - 1 * day, status = "simkl:status:completed"),
                library("plan", savedAt = now - 2 * day, status = "simkl:status:plantowatch"),
                library("hold", savedAt = now - 3 * day, status = "simkl:status:hold"),
                library("dropped", savedAt = now - 4 * day, status = "simkl:status:dropped"),
                library("watching", savedAt = now - 6 * day, status = "simkl:status:watching"),
                library("plain", savedAt = now - 5 * day),
            ),
            progress = listOf(progress("dropped", lastUpdated = now - day)),
            nowMs = now,
        )

        assertEquals(listOf("watching", "plain", "plan", "completed"), targets.map { it.contentId })
    }

    @Test
    fun skipsMoviesServerItemsAndOldProgress() {
        val targets = calendarTargets(
            library = listOf(
                library("movie", type = "movie"),
                library("srv1:abc:item"),
                library("tv", type = "tv"),
            ),
            progress = listOf(progress("stale", lastUpdated = now - 91 * day)),
            nowMs = now,
        )

        assertEquals(listOf("tv"), targets.map { it.contentId })
    }

    @Test
    fun capsTheNumberOfTargets() {
        val library = (1..200).map { library("tt$it", savedAt = now - it) }

        val targets = calendarTargets(library, emptyList(), now)

        assertEquals(CALENDAR_MAX_TARGETS, targets.size)
        assertEquals("tt1", targets.first().contentId)
    }

    private fun library(
        id: String,
        type: String = "series",
        savedAt: Long = now,
        status: String? = null,
    ) = LibraryItem(
        id = id,
        type = type,
        name = id,
        banner = "banner-$id",
        listKeys = setOfNotNull(status),
        savedAtEpochMs = savedAt,
    )

    private fun watched(id: String, markedAt: Long, type: String = "series") = WatchedItem(
        id = id,
        type = type,
        name = id,
        season = 1,
        episode = 1,
        markedAtEpochMs = markedAt,
    )

    private fun progress(id: String, lastUpdated: Long) = WatchProgressEntry(
        contentType = "series",
        parentMetaId = id,
        parentMetaType = "series",
        videoId = "$id:1:1",
        title = id,
        lastPositionMs = 1_000L,
        durationMs = 2_000L,
        lastUpdatedEpochMs = lastUpdated,
    )
}
