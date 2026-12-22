package com.nuvio.app.features.player

import com.nuvio.app.features.tracking.TRACKING_COMPLETION_BAR_PERCENT
import kotlin.math.abs

/** A seek this close to the end can finish before a position is read there. */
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
 * An expired link or a server that stops answering ends the file mid-way. After a seek the engines
 * report its target before anything shows there, and when that seek finds no data, mpv with
 * `keep-open` even moves to the end of the file. What counts is where playback really got to.
 */
internal class ReachedPlaybackPosition {
    private var reachedMs = 0L
    private var seekTargetMs: Long? = null
    private var hasRendered = false

    /** What to keep while a seek is on its way: never ahead of what played. */
    private val beforeArrivalMs: Long
        get() = seekTargetMs?.let { minOf(it, reachedMs) } ?: reachedMs

    fun onLoad(startMs: Long) {
        reachedMs = startMs
        seekTargetMs = null
        hasRendered = false
    }

    fun onSeek(targetMs: Long) {
        seekTargetMs = targetMs
        // Before anything has shown, a seek only moves the start.
        if (!hasRendered) reachedMs = targetMs
    }

    /** [snapshot] with an end that came early marked as such, at the position playback got to. */
    fun resolve(snapshot: PlayerPlaybackSnapshot): PlayerPlaybackSnapshot {
        val durationMs = snapshot.durationMs
        if (!snapshot.isEnded && !snapshot.isOnItsWay) {
            onReached(snapshot.positionMs)
            return snapshot
        }
        if (!snapshot.isEnded && snapshot.positionMs < durationMs - NEAR_END_MS) return snapshot
        val positionMs = atEnd(snapshot.positionMs, durationMs)
        val endedEarly = snapshot.isEnded && !(hasRendered && hasReachedPlaybackEnd(positionMs, durationMs))
        return snapshot.copy(
            positionMs = positionMs,
            isEnded = snapshot.isEnded && !endedEarly,
            endedEarly = endedEarly,
        )
    }

    /** A resolved [snapshot] at the position to save or to report as watched: a seek target only once it shows. */
    fun reached(snapshot: PlayerPlaybackSnapshot): PlayerPlaybackSnapshot =
        if (snapshot.isOnItsWay) snapshot.copy(positionMs = beforeArrivalMs) else snapshot

    private val PlayerPlaybackSnapshot.isOnItsWay: Boolean
        get() = isLoading || isOpening

    private fun onReached(positionMs: Long) {
        // A position read just before the seek runs is still the old one: it does not reach the target.
        seekTargetMs = seekTargetMs?.takeIf { abs(positionMs - it) > abs(positionMs - reachedMs) }
        reachedMs = positionMs
        hasRendered = true
    }

    private fun atEnd(reportedMs: Long, durationMs: Long): Long {
        val endMs = seekTargetMs?.takeIf { it >= durationMs - SEEK_TO_END_MS } ?: beforeArrivalMs
        val endedEarly = hasReachedPlaybackEnd(reportedMs, durationMs) && !hasReachedPlaybackEnd(endMs, durationMs)
        return if (endedEarly) endMs else reportedMs
    }
}
