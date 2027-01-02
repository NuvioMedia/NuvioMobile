package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SubtitleTapSyncTest {

    @Test
    fun lateSubtitle_voiceThenText_shiftsEarlier() {
        val step1 = SubtitleTapSyncState().tapVoice(positionMs = 10_000L, currentDelayMs = 0)
        assertNull(step1.appliedDelayMs)
        assertEquals(SubtitleTapMark.VOICE, step1.state.pendingMark)

        val step2 = step1.state.tapText(positionMs = 12_400L, currentDelayMs = 0)
        assertEquals(-2_400, step2.appliedDelayMs)
        assertEquals(-2_400, step2.state.lastAppliedDeltaMs)
        assertEquals(0, step2.state.previousDelayMs)
        assertNull(step2.state.pendingMark)
    }

    @Test
    fun earlySubtitle_textThenVoice_shiftsLater() {
        val step1 = SubtitleTapSyncState().tapText(positionMs = 20_000L, currentDelayMs = 0)
        assertNull(step1.appliedDelayMs)
        assertEquals(SubtitleTapMark.TEXT, step1.state.pendingMark)

        val step2 = step1.state.tapVoice(positionMs = 23_150L, currentDelayMs = 0)
        assertEquals(3_150, step2.appliedDelayMs)
        assertEquals(3_150, step2.state.lastAppliedDeltaMs)
        assertEquals(0, step2.state.previousDelayMs)
        assertNull(step2.state.pendingMark)
    }

    @Test
    fun accumulatesOnExistingDelayAndSupportsUndo() {
        val step1 = SubtitleTapSyncState().tapVoice(positionMs = 50_000L, currentDelayMs = 1_500)
        val step2 = step1.state.tapText(positionMs = 52_000L, currentDelayMs = 1_500)
        assertEquals(-500, step2.appliedDelayMs)
        assertEquals(-2_000, step2.state.lastAppliedDeltaMs)
        assertEquals(1_500, step2.state.previousDelayMs)

        val undone = step2.state.undo()
        assertEquals(1_500, undone.appliedDelayMs)
        assertNull(undone.state.previousDelayMs)
    }

    @Test
    fun retappingSameButtonReplacesPendingTimestamp() {
        val first = SubtitleTapSyncState().tapVoice(positionMs = 5_000L, currentDelayMs = 0)
        val updated = first.state.tapVoice(positionMs = 9_000L, currentDelayMs = 0)
        assertNull(updated.appliedDelayMs)
        assertEquals(9_000L, updated.state.pendingPositionMs)

        val done = updated.state.tapText(positionMs = 10_200L, currentDelayMs = 0)
        assertEquals(-1_200, done.appliedDelayMs)
    }

    @Test
    fun clampsToDelayBoundsAndClearPendingKeepsUndo() {
        val huge = SubtitleTapSyncState()
            .tapText(positionMs = 1_000L, currentDelayMs = 0)
            .state
            .tapVoice(positionMs = 500_000L, currentDelayMs = 0, minDelayMs = -60_000, maxDelayMs = 60_000)
        assertEquals(60_000, huge.appliedDelayMs)

        val pending = huge.state.tapVoice(positionMs = 600_000L, currentDelayMs = 60_000).state
        val cleared = pending.clearPending()
        assertNull(cleared.pendingMark)
        assertEquals(0, cleared.previousDelayMs)
    }
}
