package com.nuvio.app.features.player.skip

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerNextEpisodeRulesTest {
    private fun outro(startSec: Double, endSec: Double) =
        SkipInterval(startTime = startSec, endTime = endSec, type = "outro", provider = "introdb")

    @Test
    fun postCreditsSkipStartsAtTheOutroFollowedByAnExplicitScene() {
        val intervals = listOf(
            outro(startSec = 2_400.0, endSec = 2_520.0),
            SkipInterval(startTime = 2_525.0, endTime = 2_580.0, type = "post-credits", provider = "introdb"),
        )
        assertEquals(2_400_000L, PlayerNextEpisodeRules.postCreditsSkipStartMs(intervals, 2_600_000L))
    }

    @Test
    fun postCreditsSkipStartsAtTheOutroFollowedByALongTail() {
        val intervals = listOf(outro(startSec = 2_400.0, endSec = 2_520.0))
        assertEquals(2_400_000L, PlayerNextEpisodeRules.postCreditsSkipStartMs(intervals, 2_600_000L))
    }

    @Test
    fun noPostCreditsSkipWhenTheOutroEndsAtTheFileEnd() {
        val intervals = listOf(outro(startSec = 2_400.0, endSec = 2_598.0))
        assertNull(PlayerNextEpisodeRules.postCreditsSkipStartMs(intervals, 2_600_000L))
    }

    @Test
    fun noPostCreditsSkipWithoutCreditsIntervals() {
        val intervals = listOf(
            SkipInterval(startTime = 60.0, endTime = 150.0, type = "intro", provider = "introdb"),
        )
        assertNull(PlayerNextEpisodeRules.postCreditsSkipStartMs(intervals, 2_600_000L))
    }
    private val outroAfterFileEnd = listOf(outro(startSec = 2_506.0, endSec = 2_531.0))

    private fun shouldShowWithOutro(
        positionMs: Long,
        durationMs: Long,
        mode: NextEpisodeThresholdMode = NextEpisodeThresholdMode.MINUTES_BEFORE_END,
    ) = PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
        positionMs = positionMs,
        durationMs = durationMs,
        skipIntervals = outroAfterFileEnd,
        thresholdMode = mode,
        thresholdPercent = 99f,
        thresholdMinutesBeforeEnd = 1f,
    )

    @Test
    fun anOutroStartingAfterTheEndOfTheFileFallsBackToThePercentageThreshold() {
        val mode = NextEpisodeThresholdMode.PERCENTAGE
        assertFalse(shouldShowWithOutro(positionMs = 2_403_000L, durationMs = 2_428_000L, mode = mode))
        assertTrue(shouldShowWithOutro(positionMs = 2_404_000L, durationMs = 2_428_000L, mode = mode))
    }

    @Test
    fun anOutroStartingAfterTheEndOfTheFileFallsBackToTheMinutesThreshold() {
        assertFalse(shouldShowWithOutro(positionMs = 2_367_000L, durationMs = 2_428_000L))
        assertTrue(shouldShowWithOutro(positionMs = 2_368_000L, durationMs = 2_428_000L))
    }

    @Test
    fun anOutroEndingNearTheFileEndStillFiresAtTheOutroStart() {
        assertFalse(shouldShowWithOutro(positionMs = 2_505_000L, durationMs = 2_533_000L))
        assertTrue(shouldShowWithOutro(positionMs = 2_506_000L, durationMs = 2_533_000L))
    }

    @Test
    fun aShortHeuristicTailAfterAnOutroShowsNoCard() {
        assertFalse(shouldShowWithOutro(positionMs = 2_540_000L, durationMs = 2_550_000L))
    }

    private val today = "2026-09-04"
    private val todayComponents = DateComponents(2026, 9, 4)
    private val noTimezone: (Long) -> String? = { error("plain dates must not use the timezone") }

    private fun label(released: String?, todayIso: String = today) =
        PlayerNextEpisodeRules.unairedEpisodeLabel(released, todayIso, noTimezone)

    @Test
    fun usesContinueWatchingDayWindows() {
        assertEquals(UnairedEpisodeLabel.Tomorrow, label("2026-09-05"))
        assertEquals(UnairedEpisodeLabel.InDays(2), label("2026-09-06"))
        assertEquals(UnairedEpisodeLabel.InDays(7), label("2026-09-11"))
        assertEquals(UnairedEpisodeLabel.OnDate("2026-09-12"), label("2026-09-12"))
    }

    @Test
    fun countsDaysAcrossYearEnd() {
        assertEquals(UnairedEpisodeLabel.InDays(3), label("2027-01-02", todayIso = "2026-12-30"))
    }

    @Test
    fun missingOrInvalidDatesFallBackToUnknown() {
        assertEquals(UnairedEpisodeLabel.Unknown, label(null))
        assertEquals(UnairedEpisodeLabel.Unknown, label("  "))
        assertEquals(UnairedEpisodeLabel.Unknown, label("TBA"))
    }

    @Test
    fun malformedFutureDateIsUnairedAndFallsBackToUnknown() {
        val released = "2027-02-30"

        assertFalse(PlayerNextEpisodeRules.hasEpisodeAired(released, todayComponents))
        assertEquals(UnairedEpisodeLabel.Unknown, label(released))
    }

    @Test
    fun dateBeforeTodayFallsBackToCalendarDate() {
        val released = "2026-09-03"

        assertEquals(UnairedEpisodeLabel.OnDate(released), label(released))
    }

    @Test
    fun timestampAiringLaterTodayLocallyIsUnairedAndLabelledToday() {
        // 02:00 UTC on Sep 5 is still Sep 4 for a viewer in UTC-5.
        val released = "2026-09-05T02:00:00Z"

        assertFalse(PlayerNextEpisodeRules.hasEpisodeAired(released, todayComponents))
        assertEquals(
            UnairedEpisodeLabel.Today,
            PlayerNextEpisodeRules.unairedEpisodeLabel(released, today) { "2026-09-04" },
        )
    }

    @Test
    fun plainDateForTodayStaysAiredAndPlayable() {
        assertTrue(PlayerNextEpisodeRules.hasEpisodeAired("2026-09-04", todayComponents))
        assertFalse(PlayerNextEpisodeRules.hasEpisodeAired("2026-09-05", todayComponents))
    }

    @Test
    fun missingDatesStayAired() {
        assertTrue(PlayerNextEpisodeRules.hasEpisodeAired(null, todayComponents))
        assertTrue(PlayerNextEpisodeRules.hasEpisodeAired("  ", todayComponents))
        assertTrue(PlayerNextEpisodeRules.hasEpisodeAired("TBA", todayComponents))
    }
}
