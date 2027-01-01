package com.nuvio.app.features.player

import android.os.SystemClock

/** Native player events only. Progress, stalling and buffering are measured by the common player. */
internal class MpvPlaybackIssueAnalytics : PlaybackIssueAnalyticsSource {
    private val startedAt = SystemClock.elapsedRealtime()
    private val events = ArrayDeque<PlaybackIssuePlaybackEventDto>()
    private var failure: PlaybackIssueErrorDto? = null
    private var lastSample: Long? = null

    override var reportRetryCount = 0
        private set
    override val reportMpvEvents get() = events.toList()
    override fun playbackIssueError() = failure

    @Volatile
    override var reportMpvStats: PlaybackIssueMpvStats? = null
        private set

    // Called only by the mpv dispatcher. A report on the UI thread reads the last complete
    // sample without blocking playback or touching a potentially released native player.
    fun sampleStats(property: (String) -> String?) {
        val now = SystemClock.elapsedRealtime()
        if (lastSample?.let { now - it < 5_000L } == true) return
        lastSample = now
        runCatching { playbackIssueMpvStats(property) }.onSuccess { reportMpvStats = it }
    }

    fun started() {
        failure = null
        record("mpv_start_file")
    }

    fun loaded(snapshot: PlayerPlaybackSnapshot, restart: Boolean) {
        failure = null
        record(if (restart) "mpv_playback_restart" else "mpv_file_loaded", snapshot)
    }

    fun ended(snapshot: PlayerPlaybackSnapshot) = record("mpv_end_file", snapshot)

    fun retry(httpStatus: Int? = null) {
        reportRetryCount++
        failure = null
        record(if (httpStatus == null) "mpv_retry" else "mpv_ua_fallback_retry", httpStatus = httpStatus)
    }

    fun failed(code: String, httpStatus: Int? = null, cause: String? = null) {
        failure = PlaybackIssueErrorDto(
            errorCodeName = code,
            causeMessage = cause.reportText(500),
            httpStatus = httpStatus,
        )
        record("player_error", httpStatus = httpStatus, code = code)
    }

    private fun record(
        name: String,
        snapshot: PlayerPlaybackSnapshot? = null,
        httpStatus: Int? = null,
        code: String? = null,
    ) {
        events.addLast(
            PlaybackIssuePlaybackEventDto(
                timeMs = System.currentTimeMillis(),
                elapsedMs = SystemClock.elapsedRealtime() - startedAt,
                name = name,
                positionMs = snapshot?.positionMs?.takeIf { it >= 0 },
                bufferedPositionMs = snapshot?.bufferedPositionMs?.takeIf { it >= 0 },
                details = buildMap {
                    put("attempt", (reportRetryCount + 1).toString())
                    if (httpStatus != null) put("httpStatus", httpStatus.toString())
                    if (code != null) put("errorCodeName", code)
                },
            ),
        )
        if (events.size > 140) events.removeFirst()
    }
}
