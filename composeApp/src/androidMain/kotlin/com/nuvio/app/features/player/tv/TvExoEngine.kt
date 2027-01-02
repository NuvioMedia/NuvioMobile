package com.nuvio.app.features.player

import android.content.Context
import android.os.Build
import android.view.Display
import android.view.Gravity
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import android.os.Looper
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.text.TextOutput
import okhttp3.OkHttpClient
import java.util.Locale

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class TvExoEngine(
    private val context: Context,
    private val videoHost: FrameLayout,
    private val client: OkHttpClient,
    private val windowManager: WindowManager,
    private val callbacks: TvPlaybackCallbacks,
    private val arabic: Boolean,
) : TvPlaybackEngine {
    override val type: TvEngineType = TvEngineType.EXO

    private val surface = SurfaceView(context)
    private var player: ExoPlayer? = null
    @Volatile private var decoderMime: String? = null
    @Volatile private var decoderName: String? = null
    @Volatile private var firstFrameSent = false
    private var lastError: String? = null
    private var lastUrl: String? = null
    private var lastAudioPref = TvAudioPreference()
    private var appliedAudio = false
    private var seeking = false
    @Volatile private var subtitleDelayMs = 0
    @Volatile private var rebufferCount = 0
    @Volatile private var droppedVideoFrames = 0

    init {
        videoHost.removeAllViews()
        videoHost.addView(surface, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        val renderers = object : DefaultRenderersFactory(context) {
            override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory {
                val delegate = super.getCodecAdapterFactory()
                return MediaCodecAdapter.Factory { config ->
                    val adapter = delegate.createAdapter(config)
                    if (config.codecInfo.mimeType.startsWith("video/")) decoderMime = config.codecInfo.mimeType
                    adapter
                }
            }

            override fun buildTextRenderers(
                context: Context,
                output: TextOutput,
                outputLooper: Looper,
                extensionRendererMode: Int,
                out: ArrayList<Renderer>,
            ) {
                val startIndex = out.size
                super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, out)
                for (i in startIndex until out.size) {
                    val base = out[i]
                    out[i] = object : ForwardingRenderer(base) {
                        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                            val adjusted = (positionUs - subtitleDelayMs.toLong() * 1000L).coerceAtLeast(0L)
                            super.render(adjusted, elapsedRealtimeUs)
                        }
                    }
                }
            }
        }.setEnableDecoderFallback(true)
            .setMapDV7ToHevc(
                if (Build.VERSION.SDK_INT >= 24) {
                    @Suppress("DEPRECATION")
                    windowManager.defaultDisplay.hdrCapabilities?.supportedHdrTypes
                        ?.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) != true
                } else true,
            )
        player = ExoPlayer.Builder(context, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(client.newBuilder()
                .followRedirects(true).followSslRedirects(true)
                .addNetworkInterceptor { chain ->
                    val request = chain.request()
                    val response = chain.proceed(request)
                    val target = response.header("Location")?.let(request.url::resolve)
                    if (response.isRedirect && target != null && request.url.isHttps && !target.isHttps) {
                        response.close()
                        throw java.io.IOException("Insecure video redirect")
                    }
                    response
                }.build())))
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(50_000, 65_000, 2_000, 5_000)
                    .setTargetBufferBytes(tvExoBufferTargetBytes(Runtime.getRuntime().maxMemory()))
                    .build(),
            )
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .build().apply {
                setVideoSurfaceView(surface)
                addAnalyticsListener(object : AnalyticsListener {
                    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                        droppedVideoFrames += droppedFrames
                    }

                    override fun onVideoDecoderInitialized(
                        eventTime: AnalyticsListener.EventTime,
                        decoderName: String,
                        initializedTimestampMs: Long,
                        initializationDurationMs: Long,
                    ) {
                        this@TvExoEngine.decoderName = decoderName
                    }
                })
                addListener(object : Player.Listener {
                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int,
                    ) = callbacks.onStateChanged()

                    override fun onTracksChanged(tracks: Tracks) {
                        if (!appliedAudio) {
                            val choices = audioTracks()
                            if (choices.isNotEmpty()) {
                                val idx = lastAudioPref.choose(choices.map { it.sound })
                                if (idx != null) {
                                    appliedAudio = true
                                    if (!choices[idx].selected) selectAudio(idx)
                                }
                            }
                        }
                        callbacks.onTracksChanged()
                    }

                    override fun onCues(cueGroup: CueGroup) {
                        callbacks.onCueTextChanged(formatCues(cueGroup))
                    }

                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        fitSurface(videoSize)
                        callbacks.onVideoSizeChanged(videoSize.width, videoSize.height, videoSize.pixelWidthHeightRatio)
                    }

                    override fun onRenderedFirstFrame() {
                        firstFrameSent = true
                        callbacks.onFirstFrameRendered()
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            seeking = false
                            lastError = null
                        }
                        if (playbackState == Player.STATE_BUFFERING && firstFrameSent && !seeking && playWhenReady) rebufferCount++
                        callbacks.onStateChanged()
                        if (playbackState == Player.STATE_ENDED) callbacks.onEnded()
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) = callbacks.onStateChanged()

                    override fun onPlayerError(error: PlaybackException) {
                        lastError = error.errorCodeName
                        val httpStatus = (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
                        val terminalHttp = httpStatus in setOf(401, 403, 404, 410)
                        val recoverable = error.errorCode in 2000..2999 && !terminalHttp
                        callbacks.onError(error.errorCodeName, recoverable)
                    }
                })
            }
    }

    fun fitSurface(size: VideoSize? = player?.videoSize) {
        val video = size ?: return
        if (video.height <= 0 || video.width <= 0 || videoHost.width == 0 || videoHost.height == 0) return
        val par = video.pixelWidthHeightRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
        val aspect = video.width * par / video.height
        if (!aspect.isFinite() || aspect <= 0f) return
        val width = minOf(videoHost.width, (videoHost.height * aspect).toInt()).coerceAtLeast(1)
        val height = minOf(videoHost.height, (width / aspect).toInt()).coerceAtLeast(1)
        if (surface.layoutParams.width != width || surface.layoutParams.height != height) {
            surface.layoutParams = FrameLayout.LayoutParams(width, height, Gravity.CENTER)
        }
    }

    override val isPlaying: Boolean get() = player?.isPlaying == true
    override val isBuffering: Boolean get() = player?.playbackState == Player.STATE_BUFFERING
    override val playWhenReady: Boolean get() = player?.playWhenReady == true
    override val currentPositionMs: Long get() = player?.currentPosition ?: 0L
    override val durationMs: Long get() = (player?.duration ?: 0L).coerceAtLeast(0L)
    override val bufferedDurationMs: Long get() = player?.totalBufferedDuration ?: 0L
    override val isSeekable: Boolean get() = player?.isCurrentMediaItemSeekable == true
    override val errorCodeName: String? get() = lastError

    override fun prepare(
        url: String,
        startPositionMs: Long,
        preferredAudio: TvAudioPreference,
        playWhenReady: Boolean,
    ) {
        val exo = player ?: return
        lastUrl = url
        lastAudioPref = preferredAudio
        appliedAudio = false
        firstFrameSent = false
        seeking = false
        rebufferCount = 0
        droppedVideoFrames = 0
        lastError = null
        decoderName = null
        decoderMime = null
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setPreferredAudioLanguages(*preferredAudio.languages.toTypedArray())
            .build()
        exo.setMediaItem(MediaItem.fromUri(url), startPositionMs.coerceAtLeast(0L))
        exo.prepare()
        exo.playWhenReady = playWhenReady
    }

    override fun play() { player?.play() }
    override fun pause() { player?.pause() }
    override fun seekTo(positionMs: Long) {
        val active = player ?: return
        seeking = true
        active.seekTo(positionMs.coerceAtLeast(0L))
        if (active.playbackState != Player.STATE_BUFFERING) seeking = false
    }
    override fun setPlaybackSpeed(speed: Float) {
        player?.playbackParameters = PlaybackParameters(speed.coerceIn(0.25f, 3.0f))
    }

    private fun audioGroups(): List<Triple<Tracks.Group, Int, TvAudioOption>> = buildList {
        val groups = player?.currentTracks?.groups ?: return@buildList
        val uiLocale = context.resources.configuration.locales[0]
        for (group in groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val format = group.getTrackFormat(i)
                val language = normalizeLanguageCode(format.language).orEmpty()
                val flags = format.roleFlags
                val alternate = flags and (C.ROLE_FLAG_COMMENTARY or C.ROLE_FLAG_DESCRIBES_VIDEO) != 0
                val sound = TvSound(
                    language,
                    format.label.orEmpty(),
                    flags and C.ROLE_FLAG_MAIN != 0 || format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0,
                    alternate,
                    flags and C.ROLE_FLAG_DUB != 0,
                )
                val locale = Locale.forLanguageTag(language)
                val langLabel = locale.getDisplayLanguage(uiLocale)
                    .takeUnless { language.isBlank() || language == "und" || it.isBlank() }
                    ?: (if (arabic) "مسار" else "Track") + " ${size + 1}"
                val formatName = format.sampleMimeType?.removePrefix("audio/")?.uppercase()?.removePrefix("VND.")
                val label = listOfNotNull(
                    langLabel,
                    formatName,
                    format.channelCount.takeIf { it > 0 }?.let { "${it} ch" },
                    format.label?.substringBefore(" / ")?.trim()?.take(38)?.takeIf { it.isNotBlank() && !langLabel.equals(it, true) },
                ).distinct().joinToString("  ·  ") { tvIsolate(it) }
                val selected = group.isTrackSelected(i)
                val mark = if (selected) "✓  " else ""
                add(Triple(group, i, TvAudioOption(size, "$mark$label".take(150), sound, selected)))
                if (size == TvAudioLimit) return@buildList
            }
        }
    }

    override fun audioTracks(): List<TvAudioOption> = audioGroups().map { it.third }

    override fun selectAudio(index: Int) {
        val exo = player ?: return
        val selected = audioGroups().getOrNull(index) ?: return
        appliedAudio = true
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(selected.first.mediaTrackGroup, listOf(selected.second)))
            .build()
    }

    private fun textGroups(): List<Triple<Tracks.Group, Int, TvEmbeddedTextOption>> = buildList {
        val groups = player?.currentTracks?.groups ?: return@buildList
        for (group in groups) {
            if (group.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val format = group.getTrackFormat(i)
                val mime = format.sampleMimeType.orEmpty()
                if (mime in listOf("application/pgs", "application/dvbsubs", "application/vobsub")) continue
                add(Triple(group, i, TvEmbeddedTextOption(size, format.label.orEmpty(), format.language.orEmpty(), mime)))
                if (size >= 64) return@buildList
            }
        }
    }

    override fun embeddedTextTracks(): List<TvEmbeddedTextOption> = textGroups().map { it.third }

    override fun selectEmbeddedText(track: TvEmbeddedTextOption?) {
        val exo = player ?: return
        val builder = exo.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
        if (track == null) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            val match = textGroups().getOrNull(track.index)
            if (match != null) {
                builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(TrackSelectionOverride(match.first.mediaTrackGroup, listOf(match.second)))
            }
        }
        exo.trackSelectionParameters = builder.build()
    }

    override fun setSubtitleDelayMs(delayMs: Int) {
        subtitleDelayMs = delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS)
    }

    private fun formatCues(group: CueGroup?): String =
        group?.cues.orEmpty()
            .mapNotNull { cue -> PlayerSubtitleRtlFix.fixCueText(cue, isBuiltInSubtitle = true).text?.toString() }
            .joinToString("\n")

    override fun currentCueText(): String = formatCues(player?.currentCues)

    @Suppress("DEPRECATION")
    override fun telemetry(): TvVideoTelemetry {
        val exo = player
        val format = exo?.videoFormat
        val audio = exo?.audioFormat
        val dv = format?.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION || tvDolbyVision(format?.codecs)
        val displayDv = if (Build.VERSION.SDK_INT >= 24) {
            windowManager.defaultDisplay.hdrCapabilities?.supportedHdrTypes
                ?.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) == true
        } else false
        val dvProfile = tvDolbyVisionProfile(format?.codecs)
        val colorSource = dvProfile ?: when (format?.colorInfo?.colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> "HDR10 (PQ)"
            C.COLOR_TRANSFER_HLG -> "HLG"
            else -> format?.sampleMimeType?.removePrefix("video/")?.uppercase().orEmpty().ifBlank { "SDR" }
        }
        val path = when (decoderMime) {
            MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
            MimeTypes.VIDEO_H265 -> when {
                dv -> if (arabic) "HEVC (طبقة الأساس، الإخراج غير مؤكد)" else "HEVC (base layer, output unconfirmed)"
                format?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR10 (HEVC)"
                else -> "HEVC"
            }
            else -> decoderMime?.removePrefix("video/")?.uppercase() ?: "ExoPlayer"
        }
        val audioCodec = when (audio?.sampleMimeType) {
            MimeTypes.AUDIO_TRUEHD -> "TrueHD"
            MimeTypes.AUDIO_E_AC3_JOC -> "E-AC3 Atmos"
            MimeTypes.AUDIO_E_AC3 -> "E-AC3"
            MimeTypes.AUDIO_AC3 -> "AC3"
            MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
            MimeTypes.AUDIO_DTS -> "DTS"
            MimeTypes.AUDIO_AAC -> "AAC"
            else -> audio?.sampleMimeType?.removePrefix("audio/")?.uppercase().orEmpty()
        }
        return TvVideoTelemetry(
            dolbyVision = dv,
            hdr = format?.colorInfo?.colorTransfer in listOf(C.COLOR_TRANSFER_ST2084, C.COLOR_TRANSFER_HLG),
            verifiedSdr = !dv && format?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_SDR,
            width = format?.width ?: 0,
            height = format?.height ?: 0,
            fps = format?.frameRate ?: 0f,
            bitrateBps = format?.bitrate?.toLong() ?: 0L,
            codecs = format?.codecs.orEmpty(),
            colorSource = colorSource,
            bitDepth = format?.colorInfo?.lumaBitdepth ?: 0,
            outputPath = path,
            decoderName = decoderName.orEmpty(),
            displayDolbyVision = displayDv,
            audioLanguage = audio?.language?.takeIf { it != "und" }.orEmpty(),
            audioCodec = audioCodec,
            audioChannels = audio?.channelCount ?: -1,
            bufferedMs = exo?.totalBufferedDuration ?: 0L,
            engineType = TvEngineType.EXO,
            rebufferCount = rebufferCount,
            droppedVideoFrames = droppedVideoFrames,
        )
    }

    override fun release() {
        player?.release()
        player = null
        videoHost.removeAllViews()
    }
}
