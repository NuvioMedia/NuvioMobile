package com.nuvio.app.features.calendar

import com.nuvio.app.features.library.LibraryItem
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

    private fun library(id: String, type: String = "series", savedAt: Long = now) = LibraryItem(
        id = id,
        type = type,
        name = id,
        banner = "banner-$id",
        savedAtEpochMs = savedAt,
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
