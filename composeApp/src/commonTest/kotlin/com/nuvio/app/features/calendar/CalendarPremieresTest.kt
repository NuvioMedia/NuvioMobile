package com.nuvio.app.features.calendar

import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.tracking.TrackingListStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CalendarPremieresTest {

    private val now = parseEpisodeReleaseEpochMs("2026-12-02T12:00:00.000Z")!!
    private val day = CALENDAR_DAY_MS

    @Test
    fun onlyNeverWatchedRecentLibrarySeriesAreCandidates() {
        val candidates = calendarPremiereCandidates(
            library = listOf(
                library("new"),
                library("announced", releaseInfo = "2027"),
                library("last-year", releaseInfo = "2025-"),
                library("old", releaseInfo = "2019-2023"),
                library("in-progress"),
                library("watched-sibling"),
                library("watched"),
                library("dropped"),
                library("simkl-dropped", listKeys = setOf("simkl:status:dropped")),
                library("nuvio-dropped", status = TrackingListStatus.DROPPED),
                library("dynamic-list", listKeys = setOf("mdblist:dynamic:1")),
                library("movie", type = "movie"),
                library("srv1:connection:item"),
            ),
            progressContentIds = setOf("in-progress"),
            progressSeriesIds = emptySet(),
            watchedContentIds = setOf("tmdb:7", "watched"),
            siblings = mapOf("watched-sibling" to setOf("tmdb:7")),
            isDropped = { it == "dropped" },
            currentYear = 2026,
        )

        assertEquals(listOf("new", "announced", "last-year"), candidates.map { it.contentId })
    }

    @Test
    fun newestLibraryAdditionsWinWhenThereAreMoreCandidatesThanTheLimit() {
        val candidates = calendarPremiereCandidates(
            library = listOf(
                library("first", savedAt = 10),
                library("third", savedAt = 30),
                library("second", savedAt = 20),
            ),
            progressContentIds = emptySet(),
            progressSeriesIds = emptySet(),
            watchedContentIds = emptySet(),
            siblings = emptyMap(),
            isDropped = { false },
            currentYear = 2026,
            limit = 2,
        )

        assertEquals(listOf("third", "second"), candidates.map { it.contentId })
    }

    @Test
    fun seriesWatchedUnderAVideoIdOfAnotherNamespaceIsNotACandidate() {
        val candidates = calendarPremiereCandidates(
            library = listOf(library("kitsu:13209"), library("kitsu:500")),
            progressContentIds = setOf("tt7441658"),
            progressSeriesIds = setOf("tt7441658", "kitsu:13209"),
            watchedContentIds = emptySet(),
            siblings = emptyMap(),
            isDropped = { false },
            currentYear = 2026,
        )

        assertEquals(listOf("kitsu:500"), candidates.map { it.contentId })
    }

    @Test
    fun progressUnderAnAmbiguousIdDoesNotHideOtherSeasons() {
        val candidates = calendarPremiereCandidates(
            library = listOf(library("tmdb:2")),
            progressContentIds = setOf("tt-anthology"),
            progressSeriesIds = emptySet(),
            watchedContentIds = emptySet(),
            siblings = mapOf(
                "tt-anthology" to setOf("__ambiguous__"),
                "tmdb:2" to setOf("tt-anthology", "trakt:2"),
            ),
            isDropped = { false },
            currentYear = 2026,
        )

        assertEquals(listOf("tmdb:2"), candidates.map { it.contentId })
    }

    @Test
    fun releaseStartYearIsReadFromTheFirstYearInTheReleaseInfo() {
        assertEquals(2019, releaseStartYear("2019-2023"))
        assertEquals(2026, releaseStartYear("2026"))
        assertNull(releaseStartYear(null))
        assertNull(releaseStartYear("TBA"))
    }

    @Test
    fun seriesIsCheckedUntilItsPremiereIsOlderThanTheWindow() {
        assertTrue(needsPremiereCheck(null, now))
        assertTrue(needsPremiereCheck(series(emptyList()), now))
        assertTrue(needsPremiereCheck(series(listOf(episode(1, 1, "2026-12-09"))), now))
        assertTrue(needsPremiereCheck(series(listOf(episode(1, 1, "2026-11-28"))), now))
        assertFalse(needsPremiereCheck(series(listOf(episode(1, 1, "2026-11-20"))), now))
        assertFalse(needsPremiereCheck(series(listOf(episode(1, 8, "2026-11-30"))), now))
    }

    private fun library(
        id: String,
        type: String = "series",
        releaseInfo: String? = null,
        savedAt: Long = 0L,
        listKeys: Set<String> = emptySet(),
        status: TrackingListStatus? = null,
    ) = LibraryItem(
        id = id,
        type = type,
        name = id,
        releaseInfo = releaseInfo,
        listKeys = listKeys,
        savedAtEpochMs = savedAt,
        status = status,
    )

    private fun series(episodes: List<CalendarEpisode>) = CalendarSeries(
        contentId = "show",
        contentType = "series",
        name = "Show",
        episodes = episodes,
        fetchedAt = now - day,
        nextRefreshAt = now + day,
    )

    private fun episode(season: Int, number: Int, released: String) = CalendarEpisode(
        videoId = "show:$season:$number",
        season = season,
        episode = number,
        released = released,
    )
}
