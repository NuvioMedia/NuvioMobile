package com.nuvio.app.features.calendar

import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.tracking.TrackingListStatus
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

        assertEquals(listOf("finished", "paused", "library", "long-ago"), targets.map { it.contentId })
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
    fun nuvioLibraryPausedAndDroppedSeriesAreLeftOut() {
        val targets = calendarTargets(
            library = listOf(
                library("hold", savedAt = now - 1 * day, localStatus = TrackingListStatus.ON_HOLD),
                library("dropped", savedAt = now - 2 * day, localStatus = TrackingListStatus.DROPPED),
                library("watching", savedAt = now - 3 * day, localStatus = TrackingListStatus.WATCHING),
                library("plan", savedAt = now - 4 * day, localStatus = TrackingListStatus.PLAN_TO_WATCH),
            ),
            progress = listOf(progress("dropped", lastUpdated = now - day)),
            nowMs = now,
        )

        assertEquals(listOf("watching", "plan"), targets.map { it.contentId })
    }

    @Test
    fun skipsMoviesAndServerItemsAndFollowsOldProgressAfterTheLibrary() {
        val targets = calendarTargets(
            library = listOf(
                library("movie", type = "movie"),
                library("srv1:abc:item"),
                library("tv", type = "tv"),
            ),
            progress = listOf(progress("stale", lastUpdated = now - 91 * day)),
            nowMs = now,
        )

        assertEquals(listOf("tv", "stale"), targets.map { it.contentId })
    }

    @Test
    fun seriesOnlyOnReadOnlyMdbListListsAreNotFollowed() {
        val targets = calendarTargets(
            library = listOf(
                library("dynamic", listKeys = setOf("mdblist:dynamic:1")),
                library("external", listKeys = setOf("mdblist:external:2")),
                library("liked", listKeys = setOf("mdblist:liked:3")),
                library("own-list", listKeys = setOf("mdblist:liked:3", "mdblist:list:4")),
                library("watchlist", listKeys = setOf("mdblist:watchlist")),
            ),
            progress = emptyList(),
            nowMs = now,
        )

        assertEquals(listOf("own-list", "watchlist"), targets.map { it.contentId })
    }

    @Test
    fun watchHistoryFillsThePlacesLeftAfterTheLibraryAndCompletedSeriesComeLast() {
        val targets = calendarTargets(
            library = listOf(
                library("completed", savedAt = now - day, status = "simkl:status:completed"),
                library("plain", savedAt = now - 2 * day),
                library("paused", savedAt = now - 3 * day, status = "simkl:status:hold"),
            ),
            progress = listOf(
                progress("older", lastUpdated = now - 300 * day),
                progress("paused", lastUpdated = now - 200 * day),
            ),
            nowMs = now,
            watched = listOf(watched("between-seasons", markedAt = now - 120 * day)),
        )

        assertEquals(listOf("plain", "between-seasons", "older", "completed"), targets.map { it.contentId })
    }

    @Test
    fun sameSeriesUnderAnotherIdTakesOnePlace() {
        val targets = calendarTargets(
            library = listOf(library("tt1", savedAt = now - day), library("tmdb:1", savedAt = now - 2 * day)),
            progress = listOf(progress("kitsu:1", lastUpdated = now - day)),
            nowMs = now,
            siblings = mapOf("tt1" to setOf("tmdb:1", "kitsu:1"), "kitsu:1" to setOf("tt1", "tmdb:1")),
        )

        assertEquals(listOf("kitsu:1"), targets.map { it.contentId })
    }

    @Test
    fun seasonsSharingAnAmbiguousIdStaySeparateTargets() {
        val targets = calendarTargets(
            library = listOf(library("tmdb:1", savedAt = now - day), library("tmdb:2", savedAt = now - 2 * day)),
            progress = emptyList(),
            nowMs = now,
            siblings = mapOf(
                "tt-anthology" to setOf("__ambiguous__"),
                "tmdb:1" to setOf("tt-anthology", "trakt:1"),
                "tmdb:2" to setOf("tt-anthology", "trakt:2"),
            ),
        )

        assertEquals(listOf("tmdb:1", "tmdb:2"), targets.map { it.contentId })
    }

    @Test
    fun validSiblingIdsSkipTheAmbiguousMarkerAndAmbiguousSiblings() {
        val siblings = mapOf(
            "tt-anthology" to setOf("__ambiguous__"),
            "tmdb:1" to setOf("tt-anthology", "trakt:1"),
        )

        assertEquals(setOf("tt-anthology"), siblings.validSiblingIds("tt-anthology"))
        assertEquals(setOf("tmdb:1", "trakt:1"), siblings.validSiblingIds("tmdb:1"))
        assertEquals(setOf("tt-other"), siblings.validSiblingIds("tt-other"))
    }

    @Test
    fun seriesIdIsReadFromKnownVideoIdNamespaces() {
        assertEquals("tt7441658", videoSeriesId("tt7441658:1:2"))
        assertEquals("kitsu:13209", videoSeriesId("kitsu:13209:42"))
        assertEquals("mal:63292", videoSeriesId("mal:63292:1"))
        assertEquals(null, videoSeriesId("tt7441658"))
        assertEquals(null, videoSeriesId("custom:abc:1"))
        assertEquals(null, videoSeriesId("kitsu::1"))
    }

    @Test
    fun seriesPastTheLimitStaysFollowedWhileAnEpisodeIsAnnounced() {
        val targets = calendarTargets(
            library = (1..5).map { library("tt$it", savedAt = now - it) },
            progress = emptyList(),
            nowMs = now,
            siblings = mapOf("tt5" to setOf("kitsu:5")),
            upcomingIds = setOf("tt4", "kitsu:5"),
            limit = 2,
        )

        assertEquals(listOf("tt1", "tt2", "tt4", "tt5"), targets.map { it.contentId })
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
        listKeys: Set<String> = setOfNotNull(status),
        localStatus: TrackingListStatus? = null,
    ) = LibraryItem(
        id = id,
        type = type,
        name = id,
        banner = "banner-$id",
        listKeys = listKeys,
        savedAtEpochMs = savedAt,
        status = localStatus,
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
