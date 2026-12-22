package com.nuvio.app.features.player

import com.nuvio.app.features.tracking.TRACKING_COMPLETION_BAR_PERCENT
import kotlin.math.abs

/** A seek this close to the end can finish before a playing position is read. */
private const val SEEK_TO_END_MS = 5_000L

/** How close to the duration an engine can report the end of the file. */
private const val NEAR_END_MS = 500L

/**
 * Whether the position is where a viewing ends. An unknown duration is left to the normal path.
 */
internal fun hasReachedPlaybackEnd(positionMs: Long, durationMs: Long): Boolean =
    durationMs <= 0L || positionMs * 100.0 / durationMs >= TRACKING_COMPLETION_BAR_PERCENT

/**
 * Tells the real end of a playback from the one an engine reports when the stream dies.
 *
 * An expired link or a server that stops answering ends the file mid-way. When a seek lands on such a
 * stream there is no frame to show, and mpv with `keep-open` moves to the end of the file: it reports
 * a position that never played. The end is judged by what really played.
 */
internal class ReachedPlaybackPosition {
    private var playedMs = 0L
    private var seekTargetMs: Long? = null
    private var hasPlayed = false

    fun onLoad(startMs: Long) {
        playedMs = startMs
        seekTargetMs = null
        hasPlayed = false
    }

    fun onSeek(targetMs: Long) {
        seekTargetMs = targetMs
        // Before anything has played, a seek only moves the start.
        if (!hasPlayed) playedMs = targetMs
    }

    /** [snapshot] with an end that came early marked as such, at the position playback got to. */
    fun resolve(snapshot: PlayerPlaybackSnapshot): PlayerPlaybackSnapshot {
        val durationMs = snapshot.durationMs
        if (snapshot.isPlaying && !snapshot.isLoading && !snapshot.isEnded) {
            onPlaying(snapshot.positionMs)
            return snapshot
        }
        if (!snapshot.isEnded && snapshot.positionMs < durationMs - NEAR_END_MS) return snapshot
        val positionMs = atEnd(snapshot.positionMs, durationMs)
        val endedEarly = snapshot.isEnded && !(hasPlayed && hasReachedPlaybackEnd(positionMs, durationMs))
        return snapshot.copy(
            positionMs = positionMs,
            isEnded = snapshot.isEnded && !endedEarly,
            endedEarly = endedEarly,
        )
    }

    private fun onPlaying(positionMs: Long) {
        // A position read just before the seek runs is still the old one: it does not reach the target.
        seekTargetMs = seekTargetMs?.takeIf { abs(positionMs - it) > abs(positionMs - playedMs) }
        playedMs = positionMs
        hasPlayed = true
    }

    private fun atEnd(reportedMs: Long, durationMs: Long): Long {
        val target = seekTargetMs
        val reachedMs = when {
            target == null -> playedMs
            target >= durationMs - SEEK_TO_END_MS -> target
            else -> minOf(target, playedMs)
        }
        val neverPlayedThere =
            hasReachedPlaybackEnd(reportedMs, durationMs) && !hasReachedPlaybackEnd(reachedMs, durationMs)
        return if (neverPlayedThere) reachedMs else reportedMs
    }
}
