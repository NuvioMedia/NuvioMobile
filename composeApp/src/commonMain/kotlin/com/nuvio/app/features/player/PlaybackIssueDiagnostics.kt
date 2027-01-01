package com.nuvio.app.features.player

import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.TimeSource

/** One timeline per source/episode/engine. ExoPlayer supplies its own detailed analytics. */
internal class PlaybackIssueDiagnostics(
    private val startedAtMs: Long = Clock.System.now().toEpochMilliseconds(),
    private val launchDelayMs: Long = 0L,
    private val elapsed: () -> Long = TimeSource.Monotonic.markNow().let { start ->
        { start.elapsedNow().inWholeMilliseconds }
    },
) {
    val elapsedMs get() = elapsed().coerceAtLeast(0)
    private val stages = ArrayDeque<PlaybackIssueLoadingEventDto>()
    private val lines = ArrayDeque<String>()
    private var phaseStartMs = 0L
    private var stageCount = 0
    private var firstFrameMs: Long? = null
    val hasFirstFrame get() = firstFrameMs != null
    val phaseElapsedMs get() = (elapsedMs - phaseStartMs).coerceAtLeast(0)
    val currentStage get() = stages.lastOrNull()
    val startupStages get() = stages.toList()
    val startupLines get() = lines.toList()

    private val events = ArrayDeque<PlaybackIssuePlaybackEventDto>()
    private val health = ArrayDeque<PlaybackIssuePlaybackHealthSnapshotDto>()
    private var eventCount = 0
    private var state: String? = null
    private var rebufferStart: Long? = null
    private var rebufferTotal = 0L
    private var rebufferCount = 0
    private var lastPosition: Long? = null
    private var advancedAt = 0L
    private var stalled = false
    private var stallCount = 0
    private var longestStall = 0L
    private var lastSpeed: Float? = null

    fun stage(phase: String, message: String? = null, progress: Float? = null, detail: String? = null) {
        val last = currentStage
        val safeProgress = progress?.takeIf(Float::isFinite)?.coerceIn(0f, 1f)
        val safeMessage = message.reportText(240)
        val safePhase = phase.reportText(80) ?: "unknown"
        val safeDetail = detail.reportText(240)
        if (last?.phase == safePhase && last.message == safeMessage && last.detail == safeDetail &&
            last.progress?.times(1000)?.toInt() == safeProgress?.times(1000)?.toInt()
        ) return
        val ms = elapsedMs
        if (last?.phase != safePhase) phaseStartMs = ms
        stageCount++
        stages.appendBounded(PlaybackIssueLoadingEventDto(
            timeMs = startedAtMs + ms, elapsedMs = ms, phase = safePhase,
            message = safeMessage, progress = safeProgress, detail = safeDetail,
        ), 80)
        lines.appendBounded(
            "STARTUP_STAGE: seq=$stageCount phase=$safePhase elapsedMs=$ms phaseElapsedMs=${ms - phaseStartMs} " +
                "message=${safeMessage ?: "n/a"} progress=${safeProgress ?: -1f} detail=${safeDetail ?: "n/a"}",
            120,
        )
    }

    fun observe(snapshot: PlayerPlaybackSnapshot, source: PlaybackIssueAnalyticsSource?, playWhenReady: Boolean) {
        val ms = elapsedMs
        val rendered = source?.reportFirstFrameRendered
        val first = !hasFirstFrame && (rendered ?: (!snapshot.isOpening && !snapshot.isLoading && !snapshot.isEnded))
        if (first) {
            firstFrameMs = ms
            stage("first_frame", progress = 1f)
        }
        // Media3's AnalyticsListener measures these events at the actual decoder callbacks.
        if (rendered != null) return
        fun record(name: String, details: Map<String, String> = emptyMap()) {
            eventCount++
            events.appendBounded(PlaybackIssuePlaybackEventDto(
                timeMs = startedAtMs + ms, elapsedMs = ms, name = name, playbackState = state,
                positionMs = snapshot.positionMs.coerceAtLeast(0L),
                bufferedPositionMs = snapshot.bufferedPositionMs.coerceAtLeast(0L), details = details,
            ), 140)
        }
        val nextState = when {
            snapshot.isEnded -> "ENDED"
            snapshot.isOpening -> "OPENING"
            snapshot.isLoading -> "BUFFERING"
            snapshot.isPlaying -> "PLAYING"
            else -> "PAUSED"
        }
        val stateChanged = nextState != state
        if (stateChanged) {
            state = nextState
            record("playback_state")
        }
        if (first) record("rendered_first_frame")
        if (hasFirstFrame && snapshot.isLoading && !snapshot.isEnded) {
            if (rebufferStart == null) {
                rebufferStart = ms
                rebufferCount++
                record("rebuffer_start")
            }
        } else {
            rebufferStart?.let {
                rebufferTotal += ms - it
                record("rebuffer_end", mapOf("durationMs" to (ms - it).toString()))
                rebufferStart = null
            }
        }
        val speed = snapshot.playbackSpeed.takeIf { it.isFinite() && it > 0 }
        if (speed != lastSpeed) {
            lastSpeed = speed
            record("playback_parameters", mapOf("speed" to speed.toString()))
        }
        val previous = lastPosition
        if (!snapshot.isPlaying || snapshot.isLoading || !playWhenReady || stateChanged ||
            previous == null || abs(snapshot.positionMs - previous) >= 250
        ) {
            if (stalled) record("position_stall_recovered")
            stalled = false
            lastPosition = snapshot.positionMs
            advancedAt = ms
        } else if (ms - advancedAt >= 5_000L) {
            longestStall = maxOf(longestStall, ms - advancedAt)
            if (!stalled) {
                stalled = true
                stallCount++
                record("position_stall")
            }
        }
        val lastSample = health.lastOrNull()
        if (lastSample == null || ms - lastSample.elapsedMs >= 5_000L || stateChanged) {
            health.appendBounded(PlaybackIssuePlaybackHealthSnapshotDto(
                timeMs = startedAtMs + ms, elapsedMs = ms, playbackState = state,
                playWhenReady = playWhenReady, isPlaying = snapshot.isPlaying, isLoading = snapshot.isLoading,
                playbackSpeed = speed, positionMs = snapshot.positionMs.coerceAtLeast(0),
                bufferedPositionMs = snapshot.bufferedPositionMs.coerceAtLeast(0),
                durationMs = snapshot.durationMs.takeIf { it > 0 }, bufferedPercentage = snapshot.bufferPercent(),
                rebufferCount = rebufferCount, rebufferTotalMs = rebufferTotal,
            ), 80)
        }
    }

    private fun currentRebuffer(ms: Long) = rebufferStart?.let { (ms - it).coerceAtLeast(0) } ?: 0L

    fun snapshot(
        playback: PlayerPlaybackSnapshot,
        playWhenReady: Boolean,
        startPositionMs: Long,
        source: PlaybackIssueAnalyticsSource?,
        mpv: PlaybackIssueMpvStats?,
    ): PlaybackIssuePlaybackAnalyticsDto {
        val exo = source?.playbackIssueAnalytics()
        if (exo != null) {
            val frame = exo.firstFrameElapsedMs?.let {
                (exo.sessionStartedAtMs - startedAtMs + it).coerceIn(0L, elapsedMs)
            } ?: firstFrameMs
            return exo.copy(
                startupStages = startupStages,
                clickToFirstFrameMs = frame?.plus(launchDelayMs) ?: exo.clickToFirstFrameMs,
                startPositionMs = exo.startPositionMs ?: startPositionMs.takeIf { it > 0 },
            )
        }
        val ms = elapsedMs
        val native = source?.reportMpvEvents.orEmpty()
        val combined = (events + native).sortedBy { it.timeMs }.takeLast(140)
        val raw = combined.map { "PLAYBACK_EVENT: name=${it.name} elapsedMs=${it.elapsedMs} state=${it.playbackState} positionMs=${it.positionMs}" }
        return PlaybackIssuePlaybackAnalyticsDto(
            sessionStartedAtMs = startedAtMs, capturedAtMs = startedAtMs + ms, elapsedMs = ms,
            clickToFirstFrameMs = firstFrameMs?.plus(launchDelayMs), initToFirstFrameMs = firstFrameMs,
            startPositionMs = startPositionMs.takeIf { it > 0 },
            eventCount = eventCount + native.size, lastEventElapsedMs = combined.lastOrNull()?.elapsedMs,
            playbackStateName = state, playWhenReady = playWhenReady,
            isPlaying = playback.isPlaying, isLoading = playback.isLoading, playbackSpeed = lastSpeed,
            positionMs = playback.positionMs.coerceAtLeast(0), durationMs = playback.durationMs.takeIf { it > 0 },
            bufferedPositionMs = playback.bufferedPositionMs.coerceAtLeast(0), bufferedPercentage = playback.bufferPercent(),
            firstFrameElapsedMs = firstFrameMs, renderedFirstFrameCount = if (hasFirstFrame) 1 else 0,
            rebufferCount = rebufferCount, rebufferTotalMs = rebufferTotal,
            currentRebufferMs = currentRebuffer(ms), positionStallCount = stallCount,
            longestPositionStallMs = longestStall, healthSnapshots = health.toList(),
            droppedFrames = mpv?.droppedFrames ?: 0, videoDroppedBuffers = mpv?.decoderDrops,
            videoDecoderName = mpv?.videoDecoder, audioDecoderName = mpv?.audioDecoder,
            bandwidthEstimateBps = mpv?.bandwidthEstimateBps,
            rawEventLines = raw, rawEvents = raw, events = combined, startupStages = startupStages,
            stutterSignals = combined.filter {
                it.name.startsWith("position_stall") || it.name.startsWith("rebuffer_") || it.name.endsWith("_error")
            }.takeLast(120),
        )
    }
}

private fun PlayerPlaybackSnapshot.bufferPercent(): Int? =
    if (durationMs > 0) (100.0 * bufferedPositionMs / durationMs).toInt().coerceIn(0, 100) else null

private fun <T> ArrayDeque<T>.appendBounded(item: T, limit: Int) {
    if (size >= limit) removeFirst()
    addLast(item)
}
