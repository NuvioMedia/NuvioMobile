package com.nuvio.app.features.profiles

import com.nuvio.app.features.calendar.CalendarDay
import com.nuvio.app.features.calendar.CalendarEntry
import com.nuvio.app.features.calendar.CalendarUiState
import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.library.LibraryUiState
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.WatchedUiState
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressUiState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProfileInsightsTest {
    @Test
    fun aggregatesOnlyLoadedProfileDataAndDeduplicatesEntries() {
        val insights = calculateProfileInsights(
            library = LibraryUiState(
                items = listOf(
                    libraryItem("movie-1", listOf("Sci-Fi", "Drama")),
                    libraryItem("movie-1", listOf("Drama")),
                    libraryItem("series-1", listOf("Drama")),
                ),
                isLoaded = true,
            ),
            watched = WatchedUiState(
                items = listOf(
                    WatchedItem("series-1", "series", "Show", season = 1, episode = 1, markedAtEpochMs = 1),
                    WatchedItem("series-1", "series", "Show", season = 1, episode = 2, markedAtEpochMs = 2),
                    WatchedItem("movie-1", "movie", "Movie", markedAtEpochMs = 3),
                ),
                isLoaded = true,
            ),
            progress = WatchProgressUiState(
                entries = listOf(
                    progressEntry("series-1", "s1e1", 30_000, 100_000),
                    progressEntry("series-1", "s1e1", 30_000, 100_000),
                    progressEntry("series-1", "s1e2", 90_000, 100_000),
                ),
                isLoaded = true,
            ),
            calendar = CalendarUiState(
                days = listOf(
                    CalendarDay(
                        epochDay = 1,
                        entries = listOf(
                            calendarEntry("future-episode", releasedAt = 2_000),
                            calendarEntry("future-episode", releasedAt = 2_000),
                            calendarEntry("past-episode", releasedAt = 500),
                        ),
                    ),
                ),
                hasRefreshed = true,
            ),
            nowEpochMs = 1_000,
        )

        assertEquals(1, insights.watchingCount)
        assertEquals(2, insights.savedCount)
        assertEquals(1, insights.upcomingCount)
        assertEquals(2, insights.watchedCount)
        assertEquals(120_000L, insights.watchTimeMs)
        assertEquals(listOf("Drama", "Sci-Fi"), insights.genres.map { it.genre })
        assertEquals(2, insights.genres.first().titleCount)
    }

    @Test
    fun unloadedSourcesAreNotReportedAsZero() {
        val insights = calculateProfileInsights(
            library = LibraryUiState(),
            watched = WatchedUiState(),
            progress = WatchProgressUiState(),
            calendar = CalendarUiState(),
            nowEpochMs = 1_000,
        )

        assertNull(insights.watchingCount)
        assertNull(insights.savedCount)
        assertNull(insights.upcomingCount)
        assertNull(insights.watchedCount)
        assertNull(insights.watchTimeMs)
    }

    private fun libraryItem(id: String, genres: List<String>) = LibraryItem(
        id = id,
        type = "movie",
        name = id,
        genres = genres,
        savedAtEpochMs = 1,
    )

    private fun progressEntry(
        parentId: String,
        videoId: String,
        positionMs: Long,
        durationMs: Long,
    ) = WatchProgressEntry(
        contentType = "series",
        parentMetaId = parentId,
        parentMetaType = "series",
        videoId = videoId,
        title = parentId,
        lastPositionMs = positionMs,
        durationMs = durationMs,
        lastUpdatedEpochMs = 1,
    )

    private fun calendarEntry(key: String, releasedAt: Long) = CalendarEntry(
        key = key,
        contentId = "series-1",
        contentType = "series",
        name = "Show",
        poster = null,
        background = null,
        episode = com.nuvio.app.features.calendar.CalendarEpisode(
            videoId = key,
            season = 1,
            episode = 1,
            released = "",
        ),
        releasedAt = releasedAt,
    )
}
