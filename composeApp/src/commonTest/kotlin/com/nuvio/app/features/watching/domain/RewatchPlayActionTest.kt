package com.nuvio.app.features.watching.domain

import kotlin.test.Test
import kotlin.test.assertEquals

class RewatchPlayActionTest {

    @Test
    fun `a mark of the run step advances the run`() {
        assertEquals(RewatchPlayAction.ADVANCE, action(markEpisode = 8, markedAt = 2_000L))
    }

    @Test
    fun `a canonical episode past the run step retires the run when it is newer`() {
        assertEquals(RewatchPlayAction.REJECT, action(markEpisode = 9, markedAt = 2_000L))
    }

    @Test
    fun `the original watch past the run step does not retire it`() {
        assertEquals(RewatchPlayAction.KEEP, action(markEpisode = 10, markedAt = 500L))
    }

    @Test
    fun `a mark behind the run step keeps the run`() {
        assertEquals(RewatchPlayAction.KEEP, action(markEpisode = 5, markedAt = 2_000L))
    }

    @Test
    fun `a run with no date is kept`() {
        assertEquals(RewatchPlayAction.KEEP, action(markEpisode = 10, markedAt = 2_000L, runMarkedAt = 0L))
    }

    @Test
    fun `a run without a next step does not decide`() {
        assertEquals(
            RewatchPlayAction.REJECT,
            rewatchPlayActionFor(
                runMarkedAtEpochMs = 1_000L,
                expectedNextSeason = null,
                expectedNextEpisode = null,
                latestMarkSeason = 1,
                latestMarkEpisode = 5,
                latestMarkedAtEpochMs = 2_000L,
            ),
        )
    }

    private fun action(markEpisode: Int, markedAt: Long, runMarkedAt: Long = 1_000L) = rewatchPlayActionFor(
        runMarkedAtEpochMs = runMarkedAt,
        expectedNextSeason = 1,
        expectedNextEpisode = 8,
        latestMarkSeason = 1,
        latestMarkEpisode = markEpisode,
        latestMarkedAtEpochMs = markedAt,
    )
}
