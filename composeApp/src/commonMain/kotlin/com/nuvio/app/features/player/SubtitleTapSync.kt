package com.nuvio.app.features.player

/**
 * Interactive two-tap manual subtitle sync ("I hear voice" / "I see text").
 *
 * Works in either order on any subtitle track (embedded, addon, device, or personal):
 * - Tap [tapVoice] when hearing a line, then [tapText] when seeing it -> shifts subtitle earlier.
 * - Tap [tapText] when seeing a line, then [tapVoice] when hearing it -> shifts subtitle later.
 *
 * Because both taps share the user's natural reaction time, reaction latency cancels out:
 * `delta = (t_voice + r) - (t_text + r) = t_voice - t_text`.
 */
internal enum class SubtitleTapMark {
    VOICE,
    TEXT,
}

internal data class SubtitleTapSyncState(
    val pendingMark: SubtitleTapMark? = null,
    val pendingPositionMs: Long = 0L,
    val capturedDelayMs: Int = 0,
    val previousDelayMs: Int? = null,
    val lastAppliedDeltaMs: Int? = null,
) {
    fun tapVoice(
        positionMs: Long,
        currentDelayMs: Int,
        minDelayMs: Int = SUBTITLE_DELAY_MIN_MS,
        maxDelayMs: Int = SUBTITLE_DELAY_MAX_MS,
    ): SubtitleTapSyncResult = tap(SubtitleTapMark.VOICE, positionMs, currentDelayMs, minDelayMs, maxDelayMs)

    fun tapText(
        positionMs: Long,
        currentDelayMs: Int,
        minDelayMs: Int = SUBTITLE_DELAY_MIN_MS,
        maxDelayMs: Int = SUBTITLE_DELAY_MAX_MS,
    ): SubtitleTapSyncResult = tap(SubtitleTapMark.TEXT, positionMs, currentDelayMs, minDelayMs, maxDelayMs)

    fun undo(): SubtitleTapSyncResult {
        val prior = previousDelayMs ?: return SubtitleTapSyncResult(this, null)
        return SubtitleTapSyncResult(
            state = copy(
                pendingMark = null,
                pendingPositionMs = 0L,
                previousDelayMs = null,
                lastAppliedDeltaMs = null,
            ),
            appliedDelayMs = prior,
        )
    }

    fun clearPending(): SubtitleTapSyncState = copy(
        pendingMark = null,
        pendingPositionMs = 0L,
    )

    private fun tap(
        mark: SubtitleTapMark,
        positionMs: Long,
        currentDelayMs: Int,
        minDelayMs: Int,
        maxDelayMs: Int,
    ): SubtitleTapSyncResult {
        val safePos = positionMs.coerceAtLeast(0L)
        if (pendingMark == null || pendingMark == mark) {
            return SubtitleTapSyncResult(
                state = copy(
                    pendingMark = mark,
                    pendingPositionMs = safePos,
                    capturedDelayMs = currentDelayMs,
                    lastAppliedDeltaMs = null,
                ),
                appliedDelayMs = null,
            )
        }
        val voiceMs = if (mark == SubtitleTapMark.VOICE) safePos else pendingPositionMs
        val textMs = if (mark == SubtitleTapMark.TEXT) safePos else pendingPositionMs
        val rawDelta = (voiceMs - textMs).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
        val nextDelay = (capturedDelayMs.toLong() + rawDelta.toLong())
            .coerceIn(minDelayMs.toLong(), maxDelayMs.toLong())
            .toInt()
        val appliedDelta = nextDelay - capturedDelayMs
        return SubtitleTapSyncResult(
            state = SubtitleTapSyncState(
                pendingMark = null,
                pendingPositionMs = 0L,
                capturedDelayMs = nextDelay,
                previousDelayMs = capturedDelayMs,
                lastAppliedDeltaMs = appliedDelta,
            ),
            appliedDelayMs = nextDelay,
        )
    }
}

internal data class SubtitleTapSyncResult(
    val state: SubtitleTapSyncState,
    val appliedDelayMs: Int?,
)
