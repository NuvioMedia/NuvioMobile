package com.nuvio.app.features.player

import com.nuvio.app.features.p2p.P2pStreamingState
import com.nuvio.app.isIos
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock

internal fun playbackIssueReason(overlayVisible: Boolean, hasFirstFrame: Boolean, error: String?): String =
    if (overlayVisible && !hasFirstFrame && error == null) "loading_stall" else "playback_error"

private fun trackName(label: String, language: String?): String? =
    listOfNotNull(label, language?.takeIf { it.isNotBlank() }).joinToString(" | ").reportText(160)

private fun PlayerScreenRuntime.reportLoading(
    diagnostics: PlaybackIssueDiagnostics,
    analytics: PlaybackIssuePlaybackAnalyticsDto,
    engine: String,
    source: PlaybackIssueAnalyticsSource?,
): PlaybackIssueLoadingDto {
    val overlay = playerSettingsUiState.showLoadingOverlay && !initialLoadCompleted && errorMessage == null
    val stage = diagnostics.currentStage
    val firstFrame = diagnostics.hasFirstFrame || analytics.firstFrameElapsedMs != null
    val exo = playerController != null && engine == "EXOPLAYER"
    val torrent = p2pStreamingState.takeIf { activeTorrentInfoHash != null }
    val connecting = torrent as? P2pStreamingState.Connecting
    val streaming = torrent as? P2pStreamingState.Streaming
    return PlaybackIssueLoadingDto(
        phase = stage?.phase ?: "unknown",
        message = stage?.message,
        progress = stage?.progress,
        elapsedMs = diagnostics.elapsedMs,
        phaseElapsedMs = diagnostics.phaseElapsedMs,
        reportReason = playbackIssueReason(overlay, firstFrame, errorMessage),
        loadingOverlayVisible = overlay,
        loadingStatusVisible = playerSettingsUiState.showPlayerLoadingStatus,
        hasRenderedFirstFrame = firstFrame,
        exoPlayerCreated = exo,
        exoPlaybackState = analytics.playbackState.takeIf { exo },
        exoPlaybackStateName = analytics.playbackStateName.takeIf { exo },
        exoIsLoading = analytics.isLoading.takeIf { exo },
        exoPlayWhenReady = analytics.playWhenReady.takeIf { exo },
        mpvAttached = playerController != null && engine == "MVP_PLAYER",
        startupRetryCount = sourceFallbackAttempts.coerceAtLeast(0),
        errorRetryCount = (source?.reportRetryCount ?: 0) + if (engineFailoverTriggered) 1 else 0,
        timeoutRecoveryAttempts = sourceTimeoutRecoveryAttempts,
        isLoadingAddonSubtitles = isLoadingAddonSubtitles,
        addonSubtitlesCount = addonSubtitles.size,
        isLoadingSourceStreams = sourceStreamsState.isAnyLoading,
        isLoadingEpisodeStreams = episodeStreamsRepoState.isAnyLoading,
        torrentDownloadSpeed = (streaming?.downloadSpeed ?: connecting?.downloadSpeed ?: 0L).coerceAtLeast(0L),
        torrentPeers = (streaming?.peers ?: connecting?.peers ?: 0).coerceAtLeast(0),
        torrentSeeds = (streaming?.seeds ?: connecting?.seeds ?: 0).coerceAtLeast(0),
        rawEventLines = diagnostics.startupLines,
        events = analytics.startupStages,
    )
}

private fun PlaybackIssuePlaybackAnalyticsDto.withMediaFormats(info: PlayerMediaInfo) = copy(
    videoFormat = videoFormat ?: info.videoCodec?.let {
        PlaybackIssuePlaybackFormatDto(
            trackType = "video", codecs = it.reportText(160), width = info.videoWidth, height = info.videoHeight,
            frameRate = info.videoFrameRate?.takeIf { rate -> rate.isFinite() && rate > 0f },
            bitrate = info.videoBitrate?.takeIf { rate -> rate > 0 },
        )
    },
    audioFormat = audioFormat ?: info.audioCodec?.let {
        PlaybackIssuePlaybackFormatDto(
            trackType = "audio", codecs = it.reportText(160), channelCount = info.audioChannels, sampleRate = info.audioSampleRate,
        )
    },
)

/** Read the engine on its own thread. Only immutable values cross into report assembly. */
internal suspend fun PlayerScreenRuntime.buildPlaybackIssueReport(
    diagnostics: PlaybackIssueDiagnostics,
    resolvedEngine: AndroidPlaybackEngine,
): PlaybackIssueReportRequestDto {
    check(playerSettingsUiState.playbackIssueReportsEnabled)
    val createdAt = Clock.System.now().toEpochMilliseconds()
    val controller = playerController
    val source = controller as? PlaybackIssueAnalyticsSource
    val engine = (controller?.playbackEngine ?: resolvedEngine).reportName()
    val mpv = source?.reportMpvStats
    val snapshot = playbackSnapshot
    val analytics = diagnostics.snapshot(snapshot, shouldPlay, activeInitialPositionMs, source, mpv)
    val loading = reportLoading(diagnostics, analytics, engine, source)
    val settings = reportSettings(engine, source, mpv)
    val error = source?.playbackIssueError() ?: PlaybackIssueErrorDto()
    val reportError = error.copy(
        displayMessage = (errorMessage ?: error.displayMessage).reportText(1000),
        causeMessage = error.causeMessage.reportText(1000),
        httpStatus = error.httpStatus ?: analytics.lastLoadError?.httpStatus?.takeIf { errorMessage != null },
    )
    val content = PlaybackIssueContentDto(
        title = title.reportText(160),
        contentName = (playerMeta?.name ?: title).reportText(160),
        contentId = parentMetaId.reportText(160),
        contentType = (contentType ?: parentMetaType).reportText(60),
        videoId = activeVideoId.reportText(160),
        season = activeSeasonNumber,
        episode = activeEpisodeNumber,
        episodeTitle = activeEpisodeTitle.reportText(160),
        releaseYear = playerMeta?.releaseInfo.reportText(20),
    )
    val player = PlaybackIssuePlayerDto(
        engine = engine,
        positionMs = snapshot.positionMs.takeIf { it > 0 },
        durationMs = snapshot.durationMs.takeIf { it > 0 },
        bufferedPositionMs = snapshot.bufferedPositionMs.takeIf { it > 0 },
        audioTrack = (audioTracks + serverAudioTracks).firstOrNull { it.index == selectedAudioIndex }
            ?.let { trackName(it.label, it.language) },
        subtitleTrack = addonSubtitles.firstOrNull { it.id == selectedAddonSubtitleId }
            ?.let { trackName(it.display, it.language) }
            ?: (subtitleTracks + serverSubtitleTracks).firstOrNull { it.index == selectedSubtitleIndex }
                ?.let { trackName(it.label, it.language) },
        isTorrentStream = activeTorrentInfoHash != null,
    )
    val url = if (player.isTorrentStream) p2pResolvedSourceUrl.orEmpty() else activeSourceUrl
    val mime = activeStreamType ?: analytics.videoFormat?.containerMimeType
    val streamName = activeStreamTitle
    val addon = activeProviderName
    val hash = activeSubtitleExtras?.videoHash ?: activeStream?.behaviorHints?.videoHash
    val size = activeSubtitleExtras?.videoSize ?: activeStream?.behaviorHints?.videoSize
    val requestNames = activeSourceHeaders.keys.toList()
    val responseNames = activeSourceResponseHeaders.keys.toList()
    val appleDevice = if (isIos) playbackIssueDevice() else null
    val media = try {
        withTimeoutOrNull(1_000L) { controller?.getMediaInfo() }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null // Failed or already closed decoders can have no readable formats.
    } ?: PlayerMediaInfo()
    return withContext(Dispatchers.Default) {
        val platform = appleDevice ?: playbackIssueDevice()
        val stream = playbackIssueStream(url, mime, streamName, addon, hash, size, requestNames, responseNames)
        val width = media.videoWidth ?: analytics.videoFormat?.width ?: snapshot.videoWidth
        val height = media.videoHeight ?: analytics.videoFormat?.height ?: snapshot.videoHeight
        val result = when {
            reportError.displayMessage != null -> "Error: ${reportError.displayMessage}".take(1000)
            loading.hasRenderedFirstFrame -> "Played"
            else -> "Pending"
        }
        PlaybackIssueReportRequestDto(
            schemaVersion = 1,
            createdAtMs = createdAt,
            app = platform.app,
            device = platform.device,
            content = content,
            stream = stream,
            player = player,
            loading = loading,
            error = reportError,
            diagnostics = PlaybackIssueDiagnosticsDto(
                timestampMs = createdAt,
                host = stream.host ?: "unknown",
                hdrCapsKnown = platform.hdrCapsKnown,
                displayDv = platform.displayDv,
                displayHdr10 = platform.displayHdr10,
                displayHdr10Plus = platform.displayHdr10Plus,
                codecDv7Supported = platform.codecDv7Supported,
                dv81DecoderName = analytics.videoDecoderName,
                bridgeReady = false,
                dv7ModeRequested = settings.dv7HandlingMode,
                dv7ModeEffective = if (engine == "EXOPLAYER") settings.dv7HandlingMode else "OFF",
                bufferEngineEnabled = settings.bufferEngineEnabled,
                parallelNetworkEnabled = settings.parallelNetworkEnabled,
                firstFrameMs = analytics.initToFirstFrameMs ?: analytics.firstFrameElapsedMs ?: -1L,
                dv7DoviCalls = 0,
                dv7DoviSuccess = 0,
                dv7DoviSignalRewrites = 0,
                dvSourceProfile = mpv?.dvProfile ?: analytics.videoFormat?.codecs?.let { codecs ->
                    Regex("""(?:dvhe|dvh1|dva1|dvav)\.(\d+)""", RegexOption.IGNORE_CASE).find(codecs)?.groupValues?.get(1)
                },
                videoResolution = "${width}x$height".takeIf { width > 0 && height > 0 },
                videoCodec = (media.videoCodec ?: analytics.videoFormat?.codecs).reportText(120),
                videoHdrType = media.hdr.joinToString(", ").reportText(120),
                rebufferCount = analytics.rebufferCount,
                rebufferTotalMs = analytics.rebufferTotalMs,
                result = result,
            ),
            playbackSettings = settings,
            playbackAnalytics = analytics.withMediaFormats(media),
        )
    }
}
