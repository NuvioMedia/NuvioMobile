package com.nuvio.app.features.player

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import com.nuvio.app.core.auth.findCause
import java.io.IOException

private const val HEALTH_INTERVAL_MS = 5_000L
private const val STALL_THRESHOLD_MS = 5_000L
private const val POSITION_EPSILON_MS = 250L
private val warningEvents = setOf(
    "dropped_video_frames", "audio_underrun", "position_stall", "position_stall_recovered",
    "rebuffer_start", "rebuffer_end", "load_error", "player_error",
)

/**
 * One opt-in session per source. The analytics listener, progress sampler and report action
 * all run on the player's application thread. Keep bounded, sanitized values only.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class ExoPlaybackIssueAnalytics(host: String?, initialPositionMs: Long?) : AnalyticsListener {
    val connectionEvents = PlaybackConnectionEvents()
    private val traceHost = host.reportHost() ?: "unknown"
    private val started = SystemClock.elapsedRealtime()
    private val events = ArrayDeque<PlaybackIssuePlaybackEventDto>()
    private val lines = ArrayDeque<String>()
    private val health = ArrayDeque<PlaybackIssuePlaybackHealthSnapshotDto>()
    private var stats = PlaybackIssuePlaybackAnalyticsDto(
        sessionStartedAtMs = System.currentTimeMillis(),
        startPositionMs = initialPositionMs?.takeIf { it > 0 },
    )
    private var rebufferStarted: Long? = null
    private var lastProgressAt = started
    private var lastPosition: Long? = null
    private var stalled = false
    private var processingOffsetUs = 0L
    private var processingFrameCount = 0L
    private var videoCounters: DecoderCounters? = null
    var lastPlayerError: PlaybackIssueErrorDto? = null
        private set
    val firstFrameRendered get() = stats.firstFrameElapsedMs != null
    var tunnelingEnabled: Boolean? = null
        private set

    fun onPrepare(attempt: Int, positionMs: Long?) {
        lastPlayerError = null
        record("prepare", null, "attempt" to attempt, "startPositionMs" to positionMs)
    }

    fun onFractionResume(targetMs: Long) {
        stats = stats.copy(startPositionMs = targetMs.coerceAtLeast(0L))
    }

    fun recordProgress(player: ExoPlayer, snapshot: PlayerPlaybackSnapshot) {
        val now = SystemClock.elapsedRealtime()
        val duration = player.duration
        val position = snapshot.positionMs.coerceAtLeast(0L)
        val state = player.playbackState
        tunnelingEnabled = player.isTunnelingEnabled
        stats = stats.copy(
            playbackState = state,
            playbackStateName = state.playbackStateName(),
            isPlaying = snapshot.isPlaying,
            isLoading = player.isLoading,
            playWhenReady = player.playWhenReady,
            playbackSpeed = snapshot.playbackSpeed.validSpeed(),
            playbackPitch = player.playbackParameters.pitch.validSpeed(),
            positionMs = position,
            bufferedPositionMs = snapshot.bufferedPositionMs.coerceAtLeast(position),
            durationMs = duration.takeIf { it > 0 },
            bufferedPercentage = safeBufferedPercentage(snapshot.bufferedPositionMs, duration),
        )
        if (stats.firstFrameElapsedMs == null && snapshot.isPlaying &&
            player.currentTracks.containsType(C.TRACK_TYPE_AUDIO) && !player.currentTracks.containsType(C.TRACK_TYPE_VIDEO)
        ) {
            // Audio-only playback never receives a video frame callback.
            stats = stats.copy(firstFrameElapsedMs = now - started)
            record("first_frame_ready", null, "source" to "audio_only")
        }
        if (health.isEmpty() || now - started - health.last().elapsedMs >= HEALTH_INTERVAL_MS) {
            sampleHealth(now)
        }

        val previous = lastPosition
        val advancing = stats.firstFrameElapsedMs != null && snapshot.isPlaying && player.playWhenReady && state == Player.STATE_READY
        val stallMs = (now - lastProgressAt).coerceAtLeast(0)
        if (!advancing || previous == null || position < previous || position - previous > POSITION_EPSILON_MS) {
            if (stalled && advancing) record("position_stall_recovered", null, "stallMs" to stallMs, "positionMs" to position)
            lastPosition = if (advancing) position else null
            lastProgressAt = now
            stalled = false
        } else if (stallMs >= STALL_THRESHOLD_MS) {
            stats = stats.copy(longestPositionStallMs = maxOf(stats.longestPositionStallMs, stallMs))
            if (!stalled) {
                stalled = true
                stats = stats.copy(positionStallCount = stats.positionStallCount + 1)
                record("position_stall", null, "stallMs" to stallMs, "positionMs" to position,
                    "bufferedPositionMs" to stats.bufferedPositionMs, "state" to stats.playbackStateName)
            }
        }
    }

    override fun onPlaybackStateChanged(eventTime: EventTime, state: Int) {
        stats = stats.copy(playbackState = state, playbackStateName = state.playbackStateName())
        record("playback_state", eventTime, "state" to stats.playbackStateName)
        if (state == Player.STATE_READY) lastPlayerError = null
        // Startup buffering is counted separately, exactly as in the TV report.
        val bufferingSince = rebufferStarted
        if (state == Player.STATE_BUFFERING && stats.firstFrameElapsedMs != null && bufferingSince == null) {
            rebufferStarted = SystemClock.elapsedRealtime()
            stats = stats.copy(rebufferCount = stats.rebufferCount + 1)
            record("rebuffer_start", eventTime, "count" to stats.rebufferCount, "positionMs" to eventTime.currentPlaybackPositionMs)
        } else if (state != Player.STATE_BUFFERING && bufferingSince != null) {
            val duration = (SystemClock.elapsedRealtime() - bufferingSince).coerceAtLeast(0L)
            rebufferStarted = null
            stats = stats.copy(rebufferTotalMs = stats.rebufferTotalMs + duration)
            record("rebuffer_end", eventTime, "lastDurationMs" to duration, "totalMs" to stats.rebufferTotalMs)
        }
    }

    override fun onPlayWhenReadyChanged(eventTime: EventTime, playWhenReady: Boolean, reason: Int) {
        stats = stats.copy(playWhenReady = playWhenReady)
        record("play_when_ready", eventTime, "ready" to playWhenReady, "reason" to reason)
    }

    override fun onIsPlayingChanged(eventTime: EventTime, isPlaying: Boolean) {
        stats = stats.copy(isPlaying = isPlaying)
        record("is_playing", eventTime, "playing" to isPlaying)
    }

    override fun onIsLoadingChanged(eventTime: EventTime, isLoading: Boolean) {
        stats = stats.copy(isLoading = isLoading)
        record("is_loading", eventTime, "loading" to isLoading)
    }

    override fun onPlaybackParametersChanged(eventTime: EventTime, playbackParameters: PlaybackParameters) {
        stats = stats.copy(playbackSpeed = playbackParameters.speed.validSpeed(), playbackPitch = playbackParameters.pitch.validSpeed())
        record("playback_parameters", eventTime, "speed" to stats.playbackSpeed, "pitch" to stats.playbackPitch)
    }

    override fun onRenderedFirstFrame(eventTime: EventTime, output: Any, renderTimeMs: Long) {
        stats = stats.copy(
            renderedFirstFrameCount = stats.renderedFirstFrameCount + 1,
            firstFrameElapsedMs = stats.firstFrameElapsedMs ?: (SystemClock.elapsedRealtime() - started),
        )
        record("rendered_first_frame", eventTime)
    }

    override fun onVideoDecoderInitialized(eventTime: EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
        stats = stats.copy(videoDecoderName = decoderName.reportText(160), videoDecoderInitMs = initializationDurationMs.coerceAtLeast(0))
        record("video_decoder_initialized", eventTime, "decoder" to stats.videoDecoderName, "initMs" to stats.videoDecoderInitMs)
    }

    override fun onVideoDecoderReleased(eventTime: EventTime, decoderName: String) {
        stats = stats.copy(videoDecoderReleaseCount = stats.videoDecoderReleaseCount + 1)
        record("video_decoder_released", eventTime, "decoder" to decoderName, "count" to stats.videoDecoderReleaseCount)
    }

    override fun onAudioDecoderInitialized(eventTime: EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
        stats = stats.copy(audioDecoderName = decoderName.reportText(160), audioDecoderInitMs = initializationDurationMs.coerceAtLeast(0))
        record("audio_decoder_initialized", eventTime, "decoder" to stats.audioDecoderName, "initMs" to stats.audioDecoderInitMs)
    }

    override fun onAudioDecoderReleased(eventTime: EventTime, decoderName: String) {
        stats = stats.copy(audioDecoderReleaseCount = stats.audioDecoderReleaseCount + 1)
        record("audio_decoder_released", eventTime, "decoder" to decoderName, "count" to stats.audioDecoderReleaseCount)
    }

    override fun onVideoInputFormatChanged(eventTime: EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
        val video = format.toReportFormat("video", decoderReuseEvaluation, stats.videoFormat?.support)
        stats = stats.copy(videoFormat = video)
        record("video_format", eventTime, *video.details())
    }

    override fun onAudioInputFormatChanged(eventTime: EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
        val audio = format.toReportFormat("audio", decoderReuseEvaluation)
        stats = stats.copy(audioFormat = audio)
        record("audio_format", eventTime, *audio.details())
    }

    override fun onTracksChanged(eventTime: EventTime, tracks: Tracks) {
        val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO && it.length > 0 }
        val group = groups.firstOrNull { it.isSelected } ?: groups.firstOrNull() ?: return
        val index = (0 until group.length).firstOrNull(group::isTrackSelected) ?: 0
        val support = Util.getFormatSupportString(group.getTrackSupport(index))
        val video = group.getTrackFormat(index).toReportFormat("video", null, support)
        stats = stats.copy(videoFormat = video)
        record("video_track_snapshot", eventTime, *video.details(), "support" to support, "selected" to group.isSelected)
    }

    override fun onVideoSizeChanged(eventTime: EventTime, videoSize: VideoSize) {
        record("video_size", eventTime, "width" to videoSize.width, "height" to videoSize.height)
    }

    override fun onDroppedVideoFrames(eventTime: EventTime, droppedFrames: Int, elapsedMs: Long) {
        stats = stats.copy(
            droppedFrames = stats.droppedFrames + droppedFrames.coerceAtLeast(0),
            maxDroppedFramesInEvent = maxOf(stats.maxDroppedFramesInEvent, droppedFrames),
        )
        record("dropped_video_frames", eventTime, "count" to droppedFrames, "total" to stats.droppedFrames,
            "elapsedMs" to elapsedMs.coerceAtLeast(0))
    }

    override fun onVideoFrameProcessingOffset(eventTime: EventTime, totalProcessingOffsetUs: Long, frameCount: Int) {
        if (frameCount <= 0) return
        processingOffsetUs += totalProcessingOffsetUs
        processingFrameCount += frameCount
        record("video_frame_processing_offset", eventTime, "totalUs" to totalProcessingOffsetUs, "frameCount" to frameCount)
    }

    override fun onVideoEnabled(eventTime: EventTime, decoderCounters: DecoderCounters) {
        videoCounters = decoderCounters
    }

    override fun onVideoDisabled(eventTime: EventTime, decoderCounters: DecoderCounters) {
        videoCounters = decoderCounters
        captureDecoderCounters()
        videoCounters = null
        record("video_disabled", eventTime, "renderedOutput" to stats.videoRenderedOutputBuffers,
            "dropped" to stats.videoDroppedBuffers, "maxConsecutiveDropped" to stats.videoMaxConsecutiveDroppedBuffers)
    }

    private fun captureDecoderCounters() {
        val counters = videoCounters ?: return
        counters.ensureUpdated()
        stats = stats.copy(
            videoRenderedOutputBuffers = counters.renderedOutputBufferCount.coerceAtLeast(0),
            videoDroppedBuffers = counters.droppedBufferCount.coerceAtLeast(0),
            videoMaxConsecutiveDroppedBuffers = counters.maxConsecutiveDroppedBufferCount.coerceAtLeast(0),
            videoFrameProcessingOffsetAverageUs = counters.videoFrameProcessingOffsetCount.takeIf { it > 0 }
                ?.let { counters.totalVideoFrameProcessingOffsetUs / it },
        )
    }

    override fun onAudioUnderrun(eventTime: EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
        stats = stats.copy(
            audioUnderrunCount = stats.audioUnderrunCount + 1,
            audioUnderrunBufferSize = bufferSize.takeIf { it >= 0 },
            audioUnderrunBufferSizeMs = bufferSizeMs.takeIf { it >= 0 },
            audioUnderrunElapsedSinceLastFeedMs = elapsedSinceLastFeedMs.takeIf { it >= 0 },
        )
        record("audio_underrun", eventTime, "count" to stats.audioUnderrunCount,
            "bufferSize" to stats.audioUnderrunBufferSize, "bufferSizeMs" to stats.audioUnderrunBufferSizeMs,
            "elapsedSinceLastFeedMs" to stats.audioUnderrunElapsedSinceLastFeedMs)
    }

    override fun onBandwidthEstimate(eventTime: EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) {
        stats = stats.copy(
            bandwidthTransferDurationMs = totalLoadTimeMs.takeIf { it >= 0 },
            bandwidthBytesTransferred = totalBytesLoaded.takeIf { it >= 0 },
            bandwidthEstimateBps = bitrateEstimate.takeIf { it > 0 },
        )
        record("bandwidth_estimate", eventTime, "bitrateBps" to stats.bandwidthEstimateBps,
            "bytes" to stats.bandwidthBytesTransferred, "durationMs" to stats.bandwidthTransferDurationMs)
    }

    override fun onLoadStarted(eventTime: EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData, retryCount: Int) {
        val load = loadEventInfo.toReportLoad(mediaLoadData)
        stats = stats.copy(loadStartedCount = stats.loadStartedCount + 1, lastLoad = load)
        record("load_started", eventTime, *load.details(), "retryCount" to retryCount)
    }

    override fun onLoadCompleted(eventTime: EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) {
        val load = loadEventInfo.toReportLoad(mediaLoadData)
        stats = stats.copy(
            loadCompletedCount = stats.loadCompletedCount + 1,
            totalBytesLoaded = stats.totalBytesLoaded + (load.bytesLoaded ?: 0L),
            lastLoad = load,
        )
        record("load_completed", eventTime, *load.details())
    }

    override fun onLoadCanceled(eventTime: EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) {
        val load = loadEventInfo.toReportLoad(mediaLoadData)
        stats = stats.copy(loadCanceledCount = stats.loadCanceledCount + 1, lastLoad = load)
        record("load_canceled", eventTime, *load.details())
    }

    override fun onLoadError(
        eventTime: EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
        error: IOException,
        wasCanceled: Boolean,
    ) {
        val load = loadEventInfo.toReportLoad(mediaLoadData)
        val failure = PlaybackIssuePlaybackLoadErrorDto(
            host = load.host,
            dataType = load.dataType,
            trackType = load.trackType,
            exceptionClass = error.javaClass.name.reportText(160),
            message = error.message.reportText(500),
            httpStatus = error.findCause<HttpDataSource.InvalidResponseCodeException>()?.responseCode,
            wasCanceled = wasCanceled,
            bytesLoaded = load.bytesLoaded,
            durationMs = load.durationMs,
        )
        stats = stats.copy(loadErrorCount = stats.loadErrorCount + 1, lastLoad = load, lastLoadError = failure)
        record("load_error", eventTime, *load.details(), "exception" to failure.exceptionClass,
            "message" to failure.message, "httpStatus" to failure.httpStatus, "wasCanceled" to wasCanceled)
    }

    override fun onPlayerError(eventTime: EventTime, error: PlaybackException) {
        val failure = PlaybackIssueErrorDto(
            errorCode = error.errorCode,
            errorCodeName = error.errorCodeName.reportText(160),
            exceptionClass = error.javaClass.name.reportText(160),
            causeClass = error.cause?.javaClass?.name.reportText(160),
            causeMessage = error.cause?.message.reportText(500),
            httpStatus = error.findInvalidResponseCodeException()?.responseCode,
        )
        lastPlayerError = failure
        record("player_error", eventTime, "errorCode" to failure.errorCode, "errorCodeName" to failure.errorCodeName,
            "exception" to failure.exceptionClass, "cause" to failure.causeClass, "message" to error.message)
    }

    fun snapshot(): PlaybackIssuePlaybackAnalyticsDto {
        val now = SystemClock.elapsedRealtime()
        captureDecoderCounters()
        sampleHealth(now)
        val recent = events.toList()
        val raw = (lines + connectionEvents.rawLines()).takeLast(220)
        return stats.copy(
            capturedAtMs = System.currentTimeMillis(),
            elapsedMs = now - started,
            initToFirstFrameMs = stats.firstFrameElapsedMs,
            lastEventElapsedMs = events.lastOrNull()?.elapsedMs,
            currentRebufferMs = rebufferStarted?.let { now - it } ?: 0L,
            videoFrameProcessingOffsetAverageUs = stats.videoFrameProcessingOffsetAverageUs
                ?: processingFrameCount.takeIf { it > 0 }?.let { processingOffsetUs / it },
            rawEventLines = raw,
            rawEvents = raw,
            events = recent,
            deepExoEvents = recent,
            exoEvents = recent,
            stutterSignals = recent.filter { it.name in warningEvents }.takeLast(120),
            healthSnapshots = health.toList(),
        )
    }

    private fun sampleHealth(now: Long) {
        val sample = with(stats) {
            PlaybackIssuePlaybackHealthSnapshotDto(
                timeMs = System.currentTimeMillis(),
                elapsedMs = now - started,
                playbackState = playbackStateName,
                playWhenReady = playWhenReady,
                isPlaying = isPlaying,
                isLoading = isLoading,
                playbackSpeed = playbackSpeed,
                playbackPitch = playbackPitch,
                positionMs = positionMs,
                bufferedPositionMs = bufferedPositionMs,
                durationMs = durationMs,
                bufferedPercentage = bufferedPercentage,
                droppedFrames = droppedFrames,
                audioUnderrunCount = audioUnderrunCount,
                rebufferCount = rebufferCount,
                rebufferTotalMs = rebufferTotalMs,
                bandwidthEstimateBps = bandwidthEstimateBps,
                totalBytesLoaded = totalBytesLoaded,
                loadStartedCount = loadStartedCount,
                loadCompletedCount = loadCompletedCount,
                loadCanceledCount = loadCanceledCount,
                loadErrorCount = loadErrorCount,
            )
        }
        if (health.lastOrNull()?.elapsedMs == sample.elapsedMs) health.removeLast()
        health.addLast(sample)
        if (health.size > 80) health.removeFirst()
    }

    private fun record(name: String, time: EventTime?, vararg values: Pair<String, Any?>) {
        val position = time?.currentPlaybackPositionMs?.takeIf { it >= 0 } ?: stats.positionMs
        val buffered = if (time != null && position != null) {
            position + time.totalBufferedDurationMs.coerceIn(0L, Long.MAX_VALUE - position)
        } else stats.bufferedPositionMs
        val event = PlaybackIssuePlaybackEventDto(
            timeMs = System.currentTimeMillis(),
            elapsedMs = SystemClock.elapsedRealtime() - started,
            name = name,
            playbackState = stats.playbackStateName,
            positionMs = position,
            bufferedPositionMs = buffered,
            details = buildMap {
                for ((key, value) in values) {
                    if (value == null) continue
                    val text = if (value is String) value.reportText(240) else value.toString()
                    if (text != null) put(key, text)
                }
            },
        )
        stats = stats.copy(eventCount = stats.eventCount + 1)
        events.addLast(event)
        if (events.size > 140) events.removeFirst()
        // Derive the legacy text trace exclusively from sanitized report fields.
        val details = event.details.entries.joinToString(",") { "${it.key}=${it.value.take(160)}" }
        val line = with(stats) {
            "EXO_EVENT: name=$name elapsedMs=${event.elapsedMs} host=$traceHost engine=ExoPlayer " +
                "state=${playbackStateName ?: "n/a"} playWhenReady=${playWhenReady ?: false} " +
                "isPlaying=${isPlaying ?: false} isLoading=${isLoading ?: false} " +
                "speed=${playbackSpeed ?: -1f} pitch=${playbackPitch ?: -1f} " +
                "positionMs=${position ?: -1L} bufferedMs=${buffered ?: -1L} details=${details.ifEmpty { "n/a" }}"
        }
        lines.addLast(line.take(2000))
        if (lines.size > 220) lines.removeFirst()
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun LoadEventInfo.toReportLoad(media: MediaLoadData) = PlaybackIssuePlaybackLoadDto(
    host = uri.host.reportHost(),
    scheme = uri.scheme.reportText(24),
    dataType = media.dataType.dataTypeName(),
    trackType = media.trackType.trackTypeName(),
    httpMethod = dataSpec.getHttpMethodString(),
    position = dataSpec.position.takeIf { it >= 0 },
    length = dataSpec.length.takeIf { it >= 0 },
    durationMs = loadDurationMs.takeIf { it >= 0 },
    bytesLoaded = bytesLoaded.takeIf { it >= 0 },
    // Some Android data sources include a null key for the HTTP status line.
    responseHeaderNames = responseHeaders.keys.filterNotNull().reportHeaderNames(),
)

private fun PlaybackIssuePlaybackLoadDto.details() = arrayOf(
    "host" to host, "dataType" to dataType, "trackType" to trackType,
    "method" to httpMethod, "position" to position, "length" to length,
    "bytesLoaded" to bytesLoaded, "durationMs" to durationMs,
)

@androidx.annotation.OptIn(UnstableApi::class)
private fun Format.toReportFormat(
    type: String,
    evaluation: DecoderReuseEvaluation?,
    support: String? = null,
) = PlaybackIssuePlaybackFormatDto(
    trackType = type,
    sampleMimeType = sampleMimeType.reportText(120),
    containerMimeType = containerMimeType.reportText(120),
    codecs = codecs.reportText(160),
    id = id.reportText(160),
    label = label.reportText(160),
    language = language.reportText(40),
    width = width.takeIf { it > 0 },
    height = height.takeIf { it > 0 },
    frameRate = frameRate.validSpeed(),
    bitrate = bitrate.takeIf { it > 0 },
    channelCount = channelCount.takeIf { it > 0 },
    sampleRate = sampleRate.takeIf { it > 0 },
    colorTransfer = colorInfo?.colorTransfer?.takeIf { it != C.COLOR_TRANSFER_SDR },
    selectionFlags = selectionFlags.takeIf { it != 0 },
    roleFlags = roleFlags.takeIf { it != 0 },
    support = support,
    decoderReuseResult = evaluation?.result?.decoderReuseResultName(),
    decoderDiscardReasons = evaluation?.discardReasons?.takeIf { it != 0 },
)

private fun PlaybackIssuePlaybackFormatDto.details() = arrayOf(
    "trackType" to trackType, "mime" to sampleMimeType, "container" to containerMimeType,
    "codecs" to codecs, "id" to id, "label" to label, "language" to language,
    "size" to if (width != null && height != null) "${width}x$height" else null,
    "frameRate" to frameRate, "bitrate" to bitrate, "channels" to channelCount, "sampleRate" to sampleRate,
)

private fun Float.validSpeed() = takeIf { it.isFinite() && it > 0f }

internal fun safeBufferedPercentage(bufferedPositionMs: Long, durationMs: Long): Int? {
    if (durationMs == 0L) return 100
    if (durationMs < 0L || bufferedPositionMs < 0L) return null
    if (bufferedPositionMs >= durationMs) return 100
    return ((bufferedPositionMs.toDouble() / durationMs.toDouble()) * 100.0)
        .toInt()
        .coerceIn(0, 100)
}

private fun Int.playbackStateName(): String =
    when (this) {
        Player.STATE_IDLE -> "IDLE"
        Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> "READY"
        Player.STATE_ENDED -> "ENDED"
        else -> "UNKNOWN"
    }

@androidx.annotation.OptIn(UnstableApi::class)
private fun Int.trackTypeName(): String =
    when (this) {
        C.TRACK_TYPE_AUDIO -> "audio"
        C.TRACK_TYPE_VIDEO -> "video"
        C.TRACK_TYPE_TEXT -> "text"
        C.TRACK_TYPE_IMAGE -> "image"
        C.TRACK_TYPE_METADATA -> "metadata"
        C.TRACK_TYPE_CAMERA_MOTION -> "camera_motion"
        C.TRACK_TYPE_NONE -> "none"
        C.TRACK_TYPE_DEFAULT -> "default"
        C.TRACK_TYPE_UNKNOWN -> "unknown"
        else -> "custom_$this"
    }

@androidx.annotation.OptIn(UnstableApi::class)
private fun Int.dataTypeName(): String =
    when (this) {
        C.DATA_TYPE_MEDIA -> "media"
        C.DATA_TYPE_MEDIA_INITIALIZATION -> "media_initialization"
        C.DATA_TYPE_DRM -> "drm"
        C.DATA_TYPE_MANIFEST -> "manifest"
        C.DATA_TYPE_TIME_SYNCHRONIZATION -> "time_synchronization"
        C.DATA_TYPE_AD -> "ad"
        C.DATA_TYPE_MEDIA_PROGRESSIVE_LIVE -> "media_progressive_live"
        C.DATA_TYPE_UNKNOWN -> "unknown"
        else -> "custom_$this"
    }

@androidx.annotation.OptIn(UnstableApi::class)
private fun Int.decoderReuseResultName(): String =
    when (this) {
        DecoderReuseEvaluation.REUSE_RESULT_NO -> "no"
        DecoderReuseEvaluation.REUSE_RESULT_YES_WITH_FLUSH -> "yes_with_flush"
        DecoderReuseEvaluation.REUSE_RESULT_YES_WITH_RECONFIGURATION -> "yes_with_reconfiguration"
        DecoderReuseEvaluation.REUSE_RESULT_YES_WITHOUT_RECONFIGURATION -> "yes_without_reconfiguration"
        else -> "unknown_$this"
    }
