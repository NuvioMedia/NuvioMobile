package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReachedPlaybackPositionTest {
    private val reached = ReachedPlaybackPosition().apply { onLoad(0L) }

    @Test
    fun aPlaybackThatReachesTheEndIsAnEnd() {
        reached.resolve(playing(599_800L))

        assertEquals(ended(DURATION_MS), reached.resolve(ended(DURATION_MS)))
    }

    @Test
    fun aForwardSeekThatFindsNoDataEndsWhereItLastPlayed() {
        reached.resolve(playing(120_000L))
        reached.onSeek(300_000L)

        assertEndsEarlyAt(120_000L)
    }

    @Test
    fun aBackwardSeekThatFindsNoDataEndsAtItsTarget() {
        reached.resolve(playing(540_000L))
        reached.onSeek(120_000L)
        // Read just before the seek ran.
        reached.resolve(playing(540_100L))

        assertEndsEarlyAt(120_000L)
    }

    @Test
    fun aSeekThatPlayedIsOver() {
        reached.resolve(playing(120_000L))
        reached.onSeek(580_000L)
        // The keyframe before the target.
        reached.resolve(playing(576_000L))
        reached.resolve(playing(599_800L))

        assertTrue(reached.resolve(ended(DURATION_MS)).isEnded)
    }

    @Test
    fun aLoadThatNeverPlayedStaysAtItsStart() {
        reached.onLoad(510_000L)

        assertEndsEarlyAt(510_000L, reported = 510_000L)
    }

    @Test
    fun aSeekTargetIsNotKeptBeforeItShows() {
        reached.resolve(playing(120_000L))
        reached.onSeek(570_000L)
        val seeking = PlayerPlaybackSnapshot(isLoading = true, positionMs = 570_000L, durationMs = DURATION_MS)
        assertEquals(120_000L, reached.reached(reached.resolve(seeking)).positionMs)

        // Shown while paused.
        val shown = PlayerPlaybackSnapshot(isLoading = false, positionMs = 570_100L, durationMs = DURATION_MS)
        assertEquals(570_100L, reached.reached(reached.resolve(shown)).positionMs)

        reached.onSeek(60_000L)
        assertEquals(60_000L, reached.reached(reached.resolve(seeking.copy(positionMs = 60_000L))).positionMs)
    }

    @Test
    fun thePositionWhileSeekingIsKeptAwayFromTheEnd() {
        reached.resolve(playing(120_000L))
        reached.onSeek(540_000L)
        val seeking = PlayerPlaybackSnapshot(isLoading = true, positionMs = 540_000L, durationMs = DURATION_MS)

        assertEquals(seeking, reached.resolve(seeking))
        // The jump to the end of the file, before the engine reports the end.
        assertEquals(120_000L, reached.resolve(seeking.copy(positionMs = DURATION_MS)).positionMs)
    }

    private fun assertEndsEarlyAt(positionMs: Long, reported: Long = DURATION_MS) {
        val snapshot = reached.resolve(ended(reported))
        assertFalse(snapshot.isEnded)
        assertTrue(snapshot.endedEarly)
        assertEquals(positionMs, snapshot.positionMs)
    }

    private fun playing(positionMs: Long) =
        PlayerPlaybackSnapshot(isLoading = false, isPlaying = true, positionMs = positionMs, durationMs = DURATION_MS)

    private fun ended(positionMs: Long) =
        PlayerPlaybackSnapshot(isLoading = false, isEnded = true, positionMs = positionMs, durationMs = DURATION_MS)

    private companion object {
        const val DURATION_MS = 600_000L
    }
}
