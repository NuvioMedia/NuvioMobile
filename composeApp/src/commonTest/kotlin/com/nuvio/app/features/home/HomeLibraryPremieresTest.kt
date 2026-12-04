package com.nuvio.app.features.home

import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import com.nuvio.app.features.calendar.CalendarEpisode
import com.nuvio.app.features.calendar.CalendarSeries
import com.nuvio.app.features.calendar.PREMIERE_LEAD_MS
import com.nuvio.app.features.calendar.PREMIERE_WINDOW_MS
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import com.nuvio.app.features.watchprogress.nextUpDismissKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HomeLibraryPremieresTest {

    private val now = parseEpisodeReleaseEpochMs("2026-12-02T12:00:00.000Z")!!

    @Test
    fun premieresShowFromAWeekBeforeUntilTheWindowEnds() {
        val items = items(
            series("soon", "2026-12-06"),
            series("far", "2026-12-20"),
            series("aired", "2026-11-20"),
            series("old", "2026-09-01"),
            series("no-premiere", "2026-11-30", episode = 2),
        )

        assertEquals(setOf("soon", "aired"), items.keys)
        val (soonSort, soon) = items.getValue("soon")
        assertTrue(soon.isPremiere)
        assertTrue(soon.isNextUp)
        assertFalse(soon.isReleaseAlert)
        assertEquals(0L, soonSort)
        assertEquals(1, soon.nextUpSeedSeasonNumber)
        assertEquals(0, soon.nextUpSeedEpisodeNumber)
        val (airedSort, aired) = items.getValue("aired")
        assertTrue(aired.isReleaseAlert)
        assertEquals(parseEpisodeReleaseEpochMs("2026-11-20"), airedSort)
    }

    @Test
    fun unairedPremieresFollowTheUnairedSettingAndDismissedPremieresStayHidden() {
        val hidden = libraryPremiereItems(
            series = listOf(series("soon", "2026-12-06"), series("aired", "2026-11-20")),
            nowMs = now,
            dismissedNextUpKeys = setOf(nextUpDismissKey("aired", 1, 0)),
            showUnairedNextUp = false,
        )

        assertTrue(hidden.isEmpty())
    }

    @Test
    fun premieresJoinOnlyForSeriesWithoutANextUpItem() {
        val premieres = items(series("premiere", "2026-11-20"), series("shown", "2026-11-21"))
        val shown = mapOf("shown" to (now - 1_000L to premieres.getValue("shown").second.copy(isPremiere = false)))

        val merged = shown.withLibraryPremieres(premieres)

        assertEquals(setOf("shown", "premiere"), merged.keys)
        assertFalse(merged.getValue("shown").second.isPremiere)
    }

    @Test
    fun nextChangeIsTheNearestLeadStartReleaseOrWindowEnd() {
        val soon = parseEpisodeReleaseEpochMs("2026-12-06")!!
        val far = parseEpisodeReleaseEpochMs("2026-12-20")!!
        val aired = parseEpisodeReleaseEpochMs("2026-11-20")!!

        assertEquals(soon, nextLibraryPremiereChangeMs(listOf(series("soon", "2026-12-06")), now))
        assertEquals(far - PREMIERE_LEAD_MS, nextLibraryPremiereChangeMs(listOf(series("far", "2026-12-20")), now))
        assertEquals(aired + PREMIERE_WINDOW_MS, nextLibraryPremiereChangeMs(listOf(series("aired", "2026-11-20")), now))
        assertNull(nextLibraryPremiereChangeMs(listOf(series("old", "2026-09-01")), now))
    }

    private fun items(vararg series: CalendarSeries): Map<String, Pair<Long, ContinueWatchingItem>> =
        libraryPremiereItems(
            series = series.toList(),
            nowMs = now,
            dismissedNextUpKeys = emptySet(),
            showUnairedNextUp = true,
        )

    private fun series(id: String, released: String, episode: Int = 1) = CalendarSeries(
        contentId = id,
        contentType = "series",
        name = id,
        episodes = listOf(
            CalendarEpisode(videoId = "$id:1:$episode", season = 1, episode = episode, released = released),
        ),
        fetchedAt = now,
        nextRefreshAt = now,
    )
}
