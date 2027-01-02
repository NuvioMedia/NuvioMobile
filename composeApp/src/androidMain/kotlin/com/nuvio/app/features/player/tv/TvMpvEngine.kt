package com.nuvio.app.features.player

import android.app.ActivityManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPVNode
import `is`.xyz.mpv.Utils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Locale

internal class TvMpvEngine(
    private val context: Context,
    private val videoHost: FrameLayout,
    private val windowManager: WindowManager,
    val preset: TvMpvPreset,
    private val callbacks: TvPlaybackCallbacks,
    private val scope: CoroutineScope,
    private val arabic: Boolean,
) : TvPlaybackEngine {
    override val type: TvEngineType = TvEngineType.MPV

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        if (focusChange == AudioManager.AUDIOFOCUS_LOSS || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            pause()
        }
    }
    private val audioFocusRequest: AudioFocusRequest? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            .setOnAudioFocusChangeListener(audioFocusListener)
            .build()
    } else null

    @Suppress("DEPRECATION")
    private fun requestAudioFocus() {
        val manager = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { manager.requestAudioFocus(it) }
            } else {
                manager.requestAudioFocus(audioFocusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun abandonAudioFocus() {
        val manager = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { manager.abandonAudioFocusRequest(it) }
            } else {
                manager.abandonAudioFocus(audioFocusListener)
            }
        }
    }

    @Volatile private var playingState = false
    @Volatile private var bufferingState = true
    @Volatile private var playWhenReadyState = true
    @Volatile private var posMs = 0L
    @Volatile private var durMs = 0L
    @Volatile private var cacheSec = 0.0
    @Volatile private var lastErr: String? = null
    @Volatile private var audioList: List<TvAudioOption> = emptyList()
    @Volatile private var textList: List<TvEmbeddedTextOption> = emptyList()
    @Volatile private var cueText = ""
    @Volatile private var videoW = 0
    @Volatile private var videoH = 0
    @Volatile private var videoFps = 0f
    @Volatile private var videoCodec = ""
    @Volatile private var gammaName = ""
    @Volatile private var hwdecActive = ""
    @Volatile private var audioLang = ""
    @Volatile private var audioCodecName = ""
    @Volatile private var audioChannelCount = -1
    @Volatile private var bitrateEstimateBps = 0L
    @Volatile private var firstFrameSent = false
    @Volatile private var playbackRestarted = false
    @Volatile private var fileLoaded = false
    @Volatile private var videoPar = 1f
    @Volatile private var appliedAudio = false
    @Volatile private var preferredAudio = TvAudioPreference()
    private val mpvAudioIds = mutableListOf<Int>()
    private val mpvTextIds = mutableListOf<Int>()

    private inner class TvMpvView : MpvSurfaceView(context, "gpu") {
        private var adjustedBuffer = false

        override fun initOptions() {
            val am = context.getSystemService(ActivityManager::class.java)
            val memInfo = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
            val bufferBytes = calculateTvBufferBytes(
                bitrateBps = bitrateEstimateBps,
                preset = preset,
                availableMemBytes = memInfo.availMem,
            )
            val caFile = java.io.File(context.filesDir, "cacert.pem")
            val options = buildTvMpvOptions(
                settings = TvMpvSettings.forPreset(preset),
                bufferBytes = bufferBytes,
                caFilePath = if (caFile.isFile) caFile.path else "",
            )
            options.forEach { (k, v) -> mpv.setOptionString(k, v) }
            mpv.setOptionString("user-agent", PlayerPlaybackNetworking.DEFAULT_USER_AGENT)
            mpv.setOptionString("msg-level", "all=warn")
            mpv.setPropertyBoolean("sub-visibility", false)
        }

        override fun observeProperties() {
            val props = mapOf(
                "pause" to MPV.mpvFormat.MPV_FORMAT_FLAG,
                "paused-for-cache" to MPV.mpvFormat.MPV_FORMAT_FLAG,
                "core-idle" to MPV.mpvFormat.MPV_FORMAT_FLAG,
                "eof-reached" to MPV.mpvFormat.MPV_FORMAT_FLAG,
                "duration" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
                "time-pos" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
                "demuxer-cache-duration" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
                "track-list" to MPV.mpvFormat.MPV_FORMAT_NODE,
                "sid" to MPV.mpvFormat.MPV_FORMAT_INT64,
                "sub-text" to MPV.mpvFormat.MPV_FORMAT_STRING,
                "video-params/dw" to MPV.mpvFormat.MPV_FORMAT_INT64,
                "video-params/dh" to MPV.mpvFormat.MPV_FORMAT_INT64,
                "video-params/par" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
                "video-params/gamma" to MPV.mpvFormat.MPV_FORMAT_STRING,
                "hwdec-current" to MPV.mpvFormat.MPV_FORMAT_STRING,
            )
            props.forEach { (name, fmt) -> mpv.observeProperty(name, fmt) }
        }

        fun load(url: String, startPositionMs: Long, playWhenReady: Boolean) {
            scope.launch(Dispatchers.IO) {
                surfaceReady.await()
                executeMpv {
                    fileLoaded = false
                    adjustedBuffer = false
                    bitrateEstimateBps = 0L
                    videoW = 0
                    videoH = 0
                    firstFrameSent = false
                    playbackRestarted = false
                    videoPar = 1f
                    lastErr = null
                    playWhenReadyState = playWhenReady
                    mpv.setPropertyBoolean("pause", !playWhenReady)
                    mpv.setPropertyString("aid", "auto")
                    mpv.setPropertyString("sid", "no")
                    mpv.setPropertyBoolean("sub-visibility", false)
                    if (startPositionMs > 0L) {
                        val opt = String.format(Locale.US, "start=+%.3f", startPositionMs / 1000.0)
                        mpv.command("loadfile", url, "replace", "-1", opt)
                    } else {
                        mpv.command("loadfile", url, "replace")
                    }
                    mpv.setPropertyBoolean("pause", !playWhenReady)
                }
            }
        }

        fun runCommand(block: () -> Unit) = executeMpv(block)

        fun refreshMetadataNow() {
            val paused = mpv.getPropertyBoolean("pause") ?: true
            val pausedCache = mpv.getPropertyBoolean("paused-for-cache") ?: false
            val idle = mpv.getPropertyBoolean("core-idle") ?: false
            val ended = mpv.getPropertyBoolean("eof-reached") ?: false
            durMs = ((mpv.getPropertyDouble("duration") ?: 0.0) * 1000.0).toLong().coerceAtLeast(0L)
            posMs = ((mpv.getPropertyDouble("time-pos") ?: 0.0) * 1000.0).toLong().coerceAtLeast(0L)
            cacheSec = (mpv.getPropertyDouble("demuxer-cache-duration") ?: 0.0).coerceAtLeast(0.0)
            bufferingState = pausedCache || (!paused && !ended && idle && durMs <= 0L)
            playingState = !paused && !bufferingState && !idle && !ended
            playWhenReadyState = !paused
            videoW = mpv.getPropertyInt("video-params/dw") ?: videoW
            videoH = mpv.getPropertyInt("video-params/dh") ?: videoH
            videoFps = mpv.getPropertyDouble("container-fps")?.toFloat() ?: videoFps
            videoCodec = mpv.getPropertyString("video-codec").orEmpty()
            gammaName = mpv.getPropertyString("video-params/gamma").orEmpty()
            hwdecActive = mpv.getPropertyString("hwdec-current").orEmpty()
            bitrateEstimateBps = (mpv.getPropertyDouble("video-bitrate") ?: 0.0).toLong().coerceAtLeast(0L)
            if (fileLoaded && !adjustedBuffer && bitrateEstimateBps > 0) {
                val info = ActivityManager.MemoryInfo()
                context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
                val bytes = calculateTvBufferBytes(bitrateEstimateBps, preset, info.availMem)
                mpv.setPropertyString("demuxer-max-bytes", bytes.toString())
                mpv.setPropertyString("demuxer-max-back-bytes", (bytes / 2).toString())
                adjustedBuffer = true
            }
            audioLang = mpv.getPropertyString("current-tracks/audio/lang").orEmpty()
            audioCodecName = mpv.getPropertyString("current-tracks/audio/codec").orEmpty()
            audioChannelCount = mpv.getPropertyInt("audio-params/channel-count") ?: -1
            cueText = mpv.getPropertyString("sub-text").orEmpty()
        }

        fun refreshTracksNow() {
            val nodes = mpv.getPropertyNode("track-list")?.asArray()?.toList().orEmpty()
            val uiLocale = context.resources.configuration.locales[0]
            val audioOut = mutableListOf<TvAudioOption>()
            val newAudioIds = mutableListOf<Int>()
            val textOut = mutableListOf<TvEmbeddedTextOption>()
            val newTextIds = mutableListOf<Int>()
            val activeSid = mpv.getPropertyInt("sid") ?: -1
            for (node in nodes) {
                val t = runCatching { node["type"]?.asString() }.getOrNull() ?: continue
                val id = runCatching { node["id"]?.asInt()?.toInt() }.getOrNull() ?: continue
                val lang = runCatching { node["lang"]?.asString() }.getOrNull()?.takeIf { it.isNotBlank() }.orEmpty()
                val title = runCatching { node["title"]?.asString() }.getOrNull()?.takeIf { it.isNotBlank() }.orEmpty()
                val codec = runCatching { node["codec"]?.asString() }.getOrNull()?.takeIf { it.isNotBlank() }.orEmpty()
                val sel = runCatching { node["selected"]?.asBoolean() }.getOrNull() == true
                if (t == "audio" && audioOut.size < TvAudioLimit) {
                    val normLang = normalizeLanguageCode(lang).orEmpty()
                    val locale = Locale.forLanguageTag(normLang)
                    val langName = locale.getDisplayLanguage(uiLocale)
                        .takeUnless { normLang.isBlank() || normLang == "und" || it.isBlank() }
                        ?: (if (arabic) "مسار" else "Track") + " ${audioOut.size + 1}"
                    val ch = runCatching { node["demux-channel-count"]?.asInt()?.toInt() }.getOrNull()
                    val labelText = listOfNotNull(
                        langName,
                        codec.uppercase().takeIf { it.isNotBlank() },
                        ch?.takeIf { it > 0 }?.let { "${it} ch" },
                        title.take(38).takeIf { it.isNotBlank() && !langName.equals(it, true) },
                    ).distinct().joinToString("  ·  ") { tvIsolate(it) }
                    val mark = if (sel) "✓  " else ""
                    val isDefault = runCatching { node["default"]?.asBoolean() }.getOrNull() == true
                    val isAlternate = Regex("""(?i)(commentary|description|descriptive|narration|director)""").containsMatchIn(title)
                    val isDub = Regex("""(?i)dub(bed)?""").containsMatchIn(title)
                    val sound = TvSound(normLang, title, isDefault, isAlternate, isDub)
                    audioOut.add(TvAudioOption(audioOut.size, "$mark$labelText".take(150), sound, sel))
                    newAudioIds.add(id)
                } else if (t == "sub" && textOut.size < 64) {
                    textOut.add(TvEmbeddedTextOption(textOut.size, title, lang, codec))
                    newTextIds.add(id)
                }
            }
            synchronized(mpvAudioIds) {
                mpvAudioIds.clear()
                mpvAudioIds.addAll(newAudioIds)
                audioList = audioOut
            }
            synchronized(mpvTextIds) {
                mpvTextIds.clear()
                mpvTextIds.addAll(newTextIds)
                textList = textOut
            }
            if (!appliedAudio && audioOut.isNotEmpty()) {
                val pref = preferredAudio
                val idx = pref.choose(audioOut.map { it.sound })
                if (idx != null) {
                    appliedAudio = true
                    if (!audioOut[idx].selected) {
                        newAudioIds.getOrNull(idx)?.let { mpv.setPropertyInt("aid", it) }
                    }
                }
            }
            if (activeSid > 0) cueText = mpv.getPropertyString("sub-text").orEmpty()
        }
    }

    @Volatile private var nativeCaptions = false
    private val view = TvMpvView()
    private val observer = object : MPV.EventObserver {
        override fun eventProperty(property: String) {
            if (property == "sub-text") {
                cueText = ""
                if (!nativeCaptions) scope.launch(Dispatchers.Main) { callbacks.onCueTextChanged("") }
            }
        }

        override fun eventProperty(property: String, value: Long) {
            when (property) {
                "video-params/dw" -> {
                    videoW = value.toInt().coerceAtLeast(0)
                    scope.launch(Dispatchers.Main) { callbacks.onVideoSizeChanged(videoW, videoH, videoPar) }
                }
                "video-params/dh" -> {
                    videoH = value.toInt().coerceAtLeast(0)
                    scope.launch(Dispatchers.Main) { callbacks.onVideoSizeChanged(videoW, videoH, videoPar) }
                }
                "sid" -> view.runCommand { view.refreshMetadataNow() }
            }
        }

        override fun eventProperty(property: String, value: Boolean) {
            view.runCommand {
                view.refreshMetadataNow()
                scope.launch(Dispatchers.Main) {
                    callbacks.onStateChanged()
                    if (property == "eof-reached" && value) callbacks.onEnded()
                }
            }
        }

        override fun eventProperty(property: String, value: String) {
            when (property) {
                "sub-text" -> {
                    cueText = value
                    if (!nativeCaptions) scope.launch(Dispatchers.Main) { callbacks.onCueTextChanged(value) }
                }
                "video-params/gamma" -> gammaName = value
                "hwdec-current" -> hwdecActive = value
            }
        }

        override fun eventProperty(property: String, value: Double) {
            when (property) {
                "time-pos" -> {
                    posMs = (value * 1000.0).toLong().coerceAtLeast(0L)
                    scope.launch(Dispatchers.Main) { callbacks.onStateChanged() }
                }
                "duration" -> {
                    durMs = (value * 1000.0).toLong().coerceAtLeast(0L)
                    scope.launch(Dispatchers.Main) { callbacks.onStateChanged() }
                }
                "demuxer-cache-duration" -> cacheSec = value.coerceAtLeast(0.0)
                "video-params/par" -> {
                    videoPar = value.toFloat().takeIf { it.isFinite() && it > 0f } ?: 1f
                    if (videoW > 0 && videoH > 0) {
                        scope.launch(Dispatchers.Main) { callbacks.onVideoSizeChanged(videoW, videoH, videoPar) }
                    }
                }
            }
        }

        override fun eventProperty(property: String, value: MPVNode) {
            if (property == "track-list") {
                view.runCommand {
                    view.refreshTracksNow()
                    view.refreshMetadataNow()
                    scope.launch(Dispatchers.Main) { callbacks.onTracksChanged() }
                }
            }
        }

        override fun event(eventId: Int, data: MPVNode) {
            when (eventId) {
                MPV.mpvEvent.MPV_EVENT_FILE_LOADED -> {
                    fileLoaded = true
                    view.runCommand {
                        view.refreshTracksNow()
                        view.refreshMetadataNow()
                        scope.launch(Dispatchers.Main) {
                            callbacks.onTracksChanged()
                            callbacks.onStateChanged()
                        }
                    }
                }
                MPV.mpvEvent.MPV_EVENT_VIDEO_RECONFIG,
                MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                    if (eventId == MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART) playbackRestarted = true
                    view.runCommand {
                        view.refreshMetadataNow()
                        val notifyFrame = playbackRestarted && !firstFrameSent && videoW > 0 && videoH > 0
                        if (notifyFrame) firstFrameSent = true
                        scope.launch(Dispatchers.Main) {
                            if (notifyFrame) callbacks.onFirstFrameRendered()
                            callbacks.onStateChanged()
                        }
                    }
                }
                MPV.mpvEvent.MPV_EVENT_END_FILE -> {
                    val reason = runCatching { data["reason"]?.asString() }.getOrNull()
                    if (reason.equals("error", true)) {
                        val fileError = runCatching { data["file_error"]?.asString() }.getOrNull().orEmpty()
                        val code = if (fileError.isNotBlank()) "MPV_ERROR: $fileError" else "MPV_ERROR"
                        lastErr = code
                        val recoverable = !fileError.contains("unsupported", ignoreCase = true)
                        scope.launch(Dispatchers.Main) { callbacks.onError(code, recoverable) }
                    }
                }
            }
        }
    }

    init {
        videoHost.removeAllViews()
        videoHost.addView(view, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        runCatching { Utils.copyAssets(context) }
        var attached = false
        try {
            view.initialize(context.filesDir.path, context.cacheDir.path)
            view.mpv.addObserver(observer)
            attached = true
        } finally {
            if (!attached) {
                view.releaseMpv()
                videoHost.removeView(view)
            }
        }
    }

    override val isPlaying: Boolean get() = playingState
    override val isBuffering: Boolean get() = bufferingState
    override val playWhenReady: Boolean get() = playWhenReadyState
    override val currentPositionMs: Long get() = posMs
    override val durationMs: Long get() = durMs
    override val bufferedDurationMs: Long get() = (cacheSec * 1000.0).toLong().coerceAtLeast(0L)
    override val isSeekable: Boolean get() = durMs > 0L
    override val errorCodeName: String? get() = lastErr

    override fun prepare(
        url: String,
        startPositionMs: Long,
        preferredAudio: TvAudioPreference,
        playWhenReady: Boolean,
    ) {
        this.preferredAudio = preferredAudio
        nativeCaptions = false
        cueText = ""
        audioList = emptyList()
        textList = emptyList()
        posMs = startPositionMs
        durMs = 0L
        appliedAudio = false
        if (playWhenReady) requestAudioFocus()
        view.load(url, startPositionMs, playWhenReady)
    }

    override fun play() {
        playWhenReadyState = true
        requestAudioFocus()
        view.runCommand { view.mpv.setPropertyBoolean("pause", false) }
    }

    override fun pause() {
        playWhenReadyState = false
        abandonAudioFocus()
        view.runCommand { view.mpv.setPropertyBoolean("pause", true) }
    }

    override fun seekTo(positionMs: Long) {
        val sec = positionMs.coerceAtLeast(0L) / 1000.0
        view.runCommand { view.mpv.command("seek", String.format(Locale.US, "%.3f", sec), "absolute") }
    }

    override fun setPlaybackSpeed(speed: Float) {
        val safe = speed.coerceIn(0.25f, 3.0f).toDouble()
        view.runCommand { view.mpv.setPropertyDouble("speed", safe) }
    }

    override fun audioTracks(): List<TvAudioOption> = audioList

    override fun selectAudio(index: Int) {
        val id = synchronized(mpvAudioIds) { mpvAudioIds.getOrNull(index) } ?: return
        appliedAudio = true
        view.runCommand { view.mpv.setPropertyInt("aid", id) }
    }

    override fun embeddedTextTracks(): List<TvEmbeddedTextOption> = textList

    override fun selectEmbeddedText(track: TvEmbeddedTextOption?) {
        if (track == null) {
            nativeCaptions = false
            cueText = ""
            view.runCommand {
                view.mpv.setPropertyString("sid", "no")
                view.mpv.setPropertyBoolean("sub-visibility", false)
            }
            return
        }
        val id = synchronized(mpvTextIds) { mpvTextIds.getOrNull(track.index) } ?: return
        val nativeGraphicOrAss = track.codec.lowercase() in setOf("ass", "ssa", "hdmv_pgs_subtitle", "dvd_subtitle", "dvb_subtitle")
        nativeCaptions = nativeGraphicOrAss
        cueText = ""
        view.runCommand {
            view.mpv.setPropertyInt("sid", id)
            view.mpv.setPropertyBoolean("sub-visibility", nativeGraphicOrAss)
        }
    }

    override fun setSubtitleDelayMs(delayMs: Int) {
        val sec = delayMs.coerceIn(-60000, 60000) / 1000.0
        view.runCommand { view.mpv.setPropertyDouble("sub-delay", sec) }
    }

    override fun currentCueText(): String = if (nativeCaptions) "" else cueText

    @Suppress("DEPRECATION")
    override fun telemetry(): TvVideoTelemetry {
        val displayDv = if (Build.VERSION.SDK_INT >= 24) {
            windowManager.defaultDisplay.hdrCapabilities?.supportedHdrTypes
                ?.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) == true
        } else false
        val colorSource = when (gammaName.lowercase()) {
            "pq", "st2084" -> "HDR10 (PQ)"
            "hlg" -> "HLG"
            else -> if (videoCodec.isNotBlank()) videoCodec.uppercase() else "MPV"
        }
        val hwLabel = if (hwdecActive.isNotBlank() && hwdecActive != "no") "MPV · $hwdecActive" else "MPV · Software"
        return TvVideoTelemetry(
            hdr = gammaName.lowercase() in setOf("pq", "st2084", "hlg"),
            verifiedSdr = gammaName.lowercase() in setOf("srgb", "bt.1886", "bt.709"),
            width = videoW,
            height = videoH,
            fps = videoFps,
            bitrateBps = bitrateEstimateBps,
            codecs = videoCodec,
            colorSource = colorSource,
            bitDepth = 0,
            outputPath = hwLabel,
            decoderName = hwLabel,
            displayDolbyVision = displayDv,
            audioLanguage = audioLang.takeIf { it != "und" }.orEmpty(),
            audioCodec = audioCodecName.uppercase(),
            audioChannels = audioChannelCount,
            bufferedMs = bufferedDurationMs,
            engineType = TvEngineType.MPV,
        )
    }

    override fun release() {
        abandonAudioFocus()
        runCatching { view.mpv.removeObserver(observer) }
        view.releaseMpv()
        videoHost.removeAllViews()
    }
}
