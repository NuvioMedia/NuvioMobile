package com.nuvio.app.features.player

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.util.TypedValue
import android.view.*
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.common.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.*
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/** Leanback-only entry. No intent extras, account, cookies or external playlist URLs are trusted. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class TvReceiverActivity : Activity() {
    private val root by lazy { FrameLayout(this) }
    private val surface by lazy { SurfaceView(this) }
    private val caption by lazy { TvCaption(this) }
    private var customFont: Typeface? = null
    private var customName = ""
    private var picker: TvCommand? = null
    private var choice = 0
    private val panel by lazy { TvOverlay(this, arabic) }
    private val prefs by lazy { getSharedPreferences("tv-look", MODE_PRIVATE) }
    private val nsd by lazy { getSystemService(NsdManager::class.java) }
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    private var scope = MainScope()
    private var player: ExoPlayer? = null
    private var registration: NsdManager.RegistrationListener? = null
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var link: Socket? = null
    private var accept: CompletableDeferred<Boolean>? = null
    private var queue: TvQueue? = null
    private var episode = 0
    private var captions = true
    private var look = TvLook()
    private var offset = 0
    private var cues = TvCueTimeline(emptyList())
    private var subtitleJob: Job? = null
    private var retry: Job? = null
    private var retries = 0
    private var hide: Job? = null
    private var menu = -1
    private var subtitleStatus = ""
    private val arabic get() = resources.configuration.locales[0].language == "ar"
    private fun tr(ar: String, en: String) = if (arabic) ar else en
    private val identity by lazy { TvIdentity(applicationContext, "receiver") }
    private var keys: java.security.KeyPair? = null
    private var decoderName: String? = null
    private var waitingForPlay = false
    private var device = "Nuvio • ${android.os.Build.MODEL.take(30)}"

    @Suppress("DEPRECATION")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        root.setBackgroundColor(Color.BLACK)
        root.addView(surface, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        caption.gravity = Gravity.CENTER
        caption.visibility = View.INVISIBLE
        caption.setPadding(24, 8, 24, 8)
        root.addView(caption, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        root.addView(panel, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        look = TvLook(prefs.getInt("size", 46), prefs.getInt("bottom", 9),
            prefs.getInt("light", 65), prefs.getInt("font", 0),
            prefs.getInt("outline", 2), prefs.getInt("box", 0), prefs.getInt("shadow", 1))
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> style(); fit() }
    }

    private fun show(message: String, permanent: Boolean = false) {
        hide?.cancel()
        if (queue == null) {
            panel.lobby(device, notice = message)
            return
        }
        if (picker != null || menu >= 0) {
            if (!permanent) return
            menu = -1
            picker = null
        }
        panel.banner(message)
        if (!permanent) hide = scope.launch { delay(4000); panel.visibility = View.GONE }
    }

    private fun transport() {
        if (picker != null || menu >= 0) return
        val exo = player ?: return
        val title = queue?.episodes?.getOrNull(episode)?.title ?: return
        hide?.cancel()
        hide = scope.launch {
            repeat(8) {
                val state = when {
                    exo.playerError != null -> tr("تعذّر التشغيل", "Playback error")
                    exo.playbackState == Player.STATE_BUFFERING -> tr("جارٍ التحميل", "Buffering")
                    exo.isPlaying -> tr("قيد التشغيل", "Playing")
                    else -> tr("متوقف مؤقتًا", "Paused")
                }
                panel.playback(title, state, exo.currentPosition, exo.duration)
                delay(500)
            }
            panel.visibility = View.GONE
        }
    }

    override fun onStart() {
        super.onStart()
        scope = MainScope()
        show("", true)
        scope.launch {
            try {
                val server = withContext(Dispatchers.IO) { ServerSocket(0, 2).also { listener = it } }
                keys = withContext(Dispatchers.IO) { identity.keys() }
                advertise(server.localPort)
                while (isActive) {
                    val socket = withContext(Dispatchers.IO) { server.accept() }
                    link = socket
                    var notice = ""
                    try {
                        if (socket.inetAddress.isTvLanAddress()) session(socket)
                    } catch (e: CancellationException) { throw e }
                    catch (failure: Exception) {
                        notice = when {
                            queue == null -> tr("لم يكتمل الاقتران. أعد المحاولة من جهاز الإرسال.", "Pairing interrupted. Retry from the sender.")
                            player == null -> tr("تعذر بدء المشغل.", "Could not start player.")
                            else -> tr("انتهى الاتصال بجهاز الإرسال.", "Sender connection ended.")
                        }
                        android.util.Log.w("NuvioTV", "Session ended: ${failure.javaClass.simpleName}")
                    }
                    finally {
                        runCatching { socket.close() }
                        if (link === socket) {
                            link = null
                            resetSession()
                            show(notice, true)
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { show(tr("تعذّر فتح الاتصال. أعد فتح التطبيق", "Could not listen. Reopen the app."), true) }
        }
    }

    private fun advertise(port: Int) {
        val callback = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                runOnUiThread {
                    if (registration === this) {
                        device = info.serviceName
                        if (link == null) panel.lobby(device)
                    }
                }
            }
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) {
                runOnUiThread { if (registration === this && link == null) show(tr("تعذّر الاكتشاف. تحقق من الشبكة", "Discovery unavailable. Check network."), true) }
            }
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) = Unit
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
        }
        registration = callback
        nsd.registerService(NsdServiceInfo().also {
            it.serviceName = "Nuvio • ${android.os.Build.MODEL.take(30)}"
            it.serviceType = ReceiverServiceType
            it.setAttribute("controls", "2")
            if (keys != null) it.setAttribute("remember", "1")
            it.port = port
        }, NsdManager.PROTOCOL_DNS_SD, callback)
    }

    private suspend fun session(socket: Socket) {
        val input = DataInputStream(socket.getInputStream().buffered())
        val output = DataOutputStream(socket.getOutputStream().buffered())
        var modern = false
        var peerProof: TvPeer? = null
        val code = withContext(Dispatchers.IO) {
            socket.soTimeout = 5000
            val hello = input.readUTF()
            modern = hello == ReceiverControlsHello || hello == RememberHello
            if (hello == RememberHello) {
                val peer = identifyTvPeer(requireNotNull(keys), true, input, output, identity::known)
                peerProof = peer
                return@withContext peer.code
            }
            require(modern || hello == ReceiverHello)
            val pin = (SecureRandom().nextInt(900000) + 100000).toString()
            output.writeUTF(pin)
            output.flush()
            pin
        }
        if (peerProof?.remembered != true) {
            val confirmation = CompletableDeferred<Boolean>()
            accept = confirmation
            panel.lobby(device, code)
            val approved = withTimeoutOrNull(45000) { confirmation.await() } == true
            if (!approved) {
                withContext(Dispatchers.IO) { output.writeBoolean(false); output.flush() }
                return
            }
            accept = null
            panel.lobby(device, code, confirmed = true)
        }
        val list = withContext(Dispatchers.IO) {
            socket.soTimeout = 45000
            output.writeBoolean(true)
            output.flush()
            TvQueue.read(input)
        }
        peerProof?.let { identity.remember(it) }
        queue = list
        waitingForPlay = modern
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(client)))
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .build().apply {
                setVideoSurfaceView(surface)
                addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                    override fun onVideoDecoderInitialized(
                        eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                        decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long,
                    ) {
                        this@TvReceiverActivity.decoderName = decoderName
                    }
                })
                addListener(object : Player.Listener {
                    override fun onVideoSizeChanged(videoSize: VideoSize) = fit()
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) retries = 0
                        if (playbackState == Player.STATE_ENDED) {
                            if (episode < list.episodes.lastIndex) play(episode + 1)
                            else show(tr("انتهى العرض · رجوع لإنهاء الجلسة", "Finished · Back to disconnect"), true)
                        }
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        if (error.errorCode in 2000..2999 && retries < 3) {
                            retries++
                            retry = scope.launch { delay(1500L * retries); player?.prepare() }
                        } else show(error.errorCodeName + tr(" · اضغط موافق للمحاولة", " · Press OK to retry"), true)
                    }
                })
            }
        if (waitingForPlay) panel.ready(list.episodes.first().title, list.episodes.first().resume)
        else play(0)
        val timer = scope.launch { while (isActive) { updateCue(); delay(80) } }
        try {
            socket.soTimeout = 20000
            while (true) {
                val action = withContext(Dispatchers.IO) { TvAction.read(input) }
                when (action.type) {
                    TvCommand.STOP -> return
                    TvCommand.POLL -> Unit
                    TvCommand.AUDIO -> if (modern && action.episode == episode) selectAudio(action.index)
                    TvCommand.EPISODE -> if (modern && action.episode == episode && action.index != episode) {
                        if (waitingForPlay) {
                            list.episodes.getOrNull(action.index)?.let {
                                episode = action.index
                                panel.ready(it.title, it.resume)
                            }
                        } else play(action.index)
                    }
                    TvCommand.CUSTOM_FONT -> {
                        require(modern)
                        val received = withContext(Dispatchers.IO) { receiveFont(input) }
                        if (received != null) {
                            customFont = received.first
                            customName = received.second
                            look = look.copy(font = 3)
                            style()
                            show(summary())
                        } else show(tr("تعذّر استخدام الخط", "Unsupported font"))
                    }
                    else -> command(action.type)
                }
                val audio = if (modern) audioChoices().map { it.name } else emptyList()
                val status = summary()
                val index = episode
                val position = player?.currentPosition ?: 0
                val duration = player?.duration ?: 0
                withContext(Dispatchers.IO) {
                    output.writeUTF(status)
                    output.writeInt(index)
                    output.writeLong(position)
                    output.writeLong(duration)
                    if (modern) {
                        output.writeInt(audio.size)
                        audio.forEach { output.writeUTF(it) }
                    }
                    output.flush()
                }
            }
        } finally { timer.cancel() }
    }

    private fun play(index: Int) {
        val list = queue ?: return
        val peer = link?.inetAddress ?: return
        val item = list.episodes.getOrNull(index) ?: return
        waitingForPlay = false
        retry?.cancel()
        subtitleJob?.cancel()
        retries = 0
        episode = index
        picker = null
        menu = -1
        cues = TvCueTimeline(emptyList())
        offset = 0
        subtitleStatus = if (item.subtitle.isEmpty()) tr("بلا ملف ترجمة", "No subtitle file") else "…"
        caption.text = ""
        caption.visibility = View.INVISIBLE
        player?.apply {
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO).build()
            setMediaItem(MediaItem.fromUri(list.url(peer, item.video)), item.resume)
            prepare()
            playWhenReady = true
        }
        transport()
        if (item.subtitle.isEmpty()) return
        subtitleJob = scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val request = Request.Builder().url(list.url(peer, item.subtitle)).build()
                    client.newCall(request).execute().use { response ->
                        check(response.isSuccessful)
                        val body = requireNotNull(response.body)
                        require(body.contentLength() in 1L..10_485_760L)
                        PlayerSubtitleCueParser.parse(body.string(), "track.srt")
                    }
                }.getOrDefault(emptyList())
            }
            cues = withContext(Dispatchers.Default) { TvCueTimeline(loaded) }
            subtitleStatus = if (loaded.isEmpty()) tr("تعذّر تحميل الترجمة", "Subtitle unavailable") else "SRT"
            if (loaded.isEmpty()) show(subtitleStatus)
        }
    }

    private fun fit() {
        val video = player?.videoSize ?: return
        if (video.height <= 0 || video.width <= 0 || root.width == 0 || root.height == 0) return
        val aspect = video.width * video.pixelWidthHeightRatio / video.height
        val width = minOf(root.width, (root.height * aspect).toInt())
        val height = (width / aspect).toInt()
        if (surface.layoutParams.width != width || surface.layoutParams.height != height)
            surface.layoutParams = FrameLayout.LayoutParams(width, height, Gravity.CENTER)
    }

    private fun style() {
        if (root.height <= 0) return
        val gray = (look.light * 255 / 100).coerceIn(0, 255)
        caption.setTextColor(Color.rgb(gray, gray, gray))
        caption.setTextSize(TypedValue.COMPLEX_UNIT_PX, root.height * look.size / 1000f)
        caption.typeface = when (look.font) {
            1 -> Typeface.SERIF
            2 -> Typeface.DEFAULT_BOLD
            3 -> customFont ?: Typeface.DEFAULT
            else -> Typeface.SANS_SERIF
        }
        val scale = root.height / 1080f
        caption.outlinePx = look.outline * scale
        caption.setBackgroundColor(Color.argb(look.box * 50, 0, 0, 0))
        caption.setShadowLayer(4f * scale * look.shadow, 0f, 2f * scale * look.shadow, Color.BLACK)
        caption.invalidate()
        val params = caption.layoutParams as FrameLayout.LayoutParams
        val margin = root.height * look.bottom / 100
        if (params.bottomMargin != margin) { params.bottomMargin = margin; caption.layoutParams = params }
    }

    private fun updateCue() {
        if (waitingForPlay) return
        val time = (player?.currentPosition ?: return) - offset
        val value = if (!captions) "" else cues.at(time).ifEmpty {
            if (menu >= 2) "مثال على الترجمة العربية" else ""
        }
        if (caption.text.toString() != value) {
            caption.textDirection = if (needsArabicDirection(value)) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_FIRST_STRONG_LTR
            caption.text = value
            caption.visibility = if (value.isEmpty()) View.INVISIBLE else View.VISIBLE
        }
    }

    private fun receiveFont(input: DataInputStream): Pair<Typeface, String>? {
        val name = input.readUTF().take(80).filterNot { it.isISOControl() }
        val size = input.readInt()
        require(size in 12..MaxSubtitleFontBytes)
        val bytes = ByteArray(size).also { input.readFully(it) }
        if (!isSupportedSubtitleFont("font.ttf", bytes)) return null
        return runCatching {
            val file = File.createTempFile("tv-font-", ".ttf", cacheDir)
            try {
                file.writeBytes(bytes)
                val face = if (android.os.Build.VERSION.SDK_INT >= 26) Typeface.Builder(file).build() else Typeface.createFromFile(file)
                face?.let { it to name }
            } finally { file.delete() }
        }.getOrNull()
    }

    private data class AudioChoice(val group: Tracks.Group, val track: Int, val name: String)

    private fun audioChoices(): List<AudioChoice> = buildList {
        val groups = player?.currentTracks?.groups ?: return@buildList
        for (group in groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val format = group.getTrackFormat(i)
                val label = listOfNotNull(format.language, format.label, format.sampleMimeType?.removePrefix("audio/"),
                    format.channelCount.takeIf { it > 0 }?.let { "${it}ch" }).distinct().joinToString(" · ")
                val mark = if (group.isTrackSelected(i)) "✓ " else ""
                add(AudioChoice(group, i, "$mark${size + 1}  $label".take(150)))
                if (size == TvAudioLimit) return@buildList
            }
        }
    }

    private fun selectAudio(index: Int) {
        val exo = player ?: return
        val selected = audioChoices().getOrNull(index) ?: return
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(selected.group.mediaTrackGroup, listOf(selected.track))).build()
    }

    private fun labels() = if (picker == TvCommand.AUDIO) audioChoices().map { it.name }
        else queue?.episodes.orEmpty().map { it.title }

    private fun displayPicker() {
        val rows = labels()
        if (rows.isEmpty()) {
            picker = null
            show(tr("لا توجد مسارات متاحة", "No available tracks"))
            return
        }
        choice = choice.coerceIn(rows.indices)
        hide?.cancel()
        val heading = if (picker == TvCommand.AUDIO) tr("الصوت", "Audio") else tr("الحلقات", "Episodes")
        panel.choices(heading, rows, choice)
    }

    private fun summary(): String {
        val exo = player ?: return ""
        if (waitingForPlay) return "OK " + tr("لبدء العرض", "to start")
        val video = exo.videoFormat
        val audio = exo.audioFormat
        val range = when {
            video?.sampleMimeType == "video/dolby-vision" || tvDolbyVision(video?.codecs) -> "Dolby Vision"
            video?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR PQ"
            video?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
            else -> video?.sampleMimeType.orEmpty()
        }
        val seconds = exo.currentPosition / 1000
        val state = if (exo.playerError != null) exo.playerError?.errorCodeName else if (exo.isPlaying) "▶" else "Ⅱ"
        return "$state  ${episode + 1}/${queue?.episodes?.size}   ${seconds / 60}:${(seconds % 60).toString().padStart(2,'0')}  ·  $subtitleStatus\n" +
            tr("المصدر", "Source") + "   ${video?.height ?: 0}p $range   ${audio?.sampleMimeType ?: "—"}\n" +
            "${look.size}‰   ↑${look.bottom}%   ☀ ${look.light}%   ${fontName()}   ${offset}ms\n" +
            tr("حدود ${look.outline} · خلفية ${look.box} · ظل ${look.shadow}", "Outline ${look.outline} · Box ${look.box} · Shadow ${look.shadow}")
    }

    @Suppress("DEPRECATION")
    private fun technicalInfo(): String {
        val exo = player ?: return ""
        val format = exo.videoFormat
        val displayDv = windowManager.defaultDisplay.hdrCapabilities?.supportedHdrTypes
            ?.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) == true
        val fps = format?.frameRate?.takeIf { it > 0 }?.let { "${it} fps" }.orEmpty()
        val buffered = tvTime(exo.totalBufferedDuration)
        val capability = if (displayDv) tr("معلن", "reported") else tr("غير معلن", "not reported")
        return summary().lineSequence().drop(1).firstOrNull().orEmpty() + "\n" +
            listOfNotNull(format?.codecs?.take(48), fps, decoderName?.take(60)).joinToString("   ·   ") +
            "\n" + tr("دعم الشاشة لـ Dolby Vision", "Dolby Vision display support") + "   $capability" +
            "\n" + tr("نقل مباشر   •   المخزون المؤقت", "Direct stream   •   Buffered") + "   $buffered"
    }

    private fun fontName() = listOf("Sans", "Serif", "Bold", customName)[look.font]
    private val options = listOf(
        TvCommand.EPISODE to TvCommand.EPISODE, TvCommand.AUDIO to TvCommand.AUDIO,
        TvCommand.SMALLER to TvCommand.BIGGER, TvCommand.LOWER to TvCommand.HIGHER,
        TvCommand.DIMMER to TvCommand.LIGHTER, TvCommand.FONT to TvCommand.FONT,
        TvCommand.EARLIER to TvCommand.LATER, TvCommand.CAPTIONS to TvCommand.CAPTIONS,
        TvCommand.THINNER to TvCommand.THICKER, TvCommand.BOX to TvCommand.BOX,
        TvCommand.SHADOW to TvCommand.SHADOW, TvCommand.RESET to TvCommand.RESET,
    )
    private fun displayMenu() {
        val names = if (arabic) listOf("الحلقات", "الصوت", "الحجم", "الارتفاع", "السطوع", "الخط", "التوقيت", "الترجمة", "الحدود", "الخلفية", "الظل", "إعادة ضبط")
            else listOf("Episodes", "Audio", "Size", "Position", "Brightness", "Font", "Delay", "Captions", "Outline", "Box", "Shadow", "Reset")
        val values = listOf("${episode + 1} / ${queue?.episodes?.size}", player?.audioFormat?.language ?: tr("اختيار", "Select"),
            "${look.size}‰", "${look.bottom}%", "${look.light}%", fontName(), "${offset} ms",
            if (captions) tr("مفعّلة", "On") else tr("متوقفة", "Off"), "${look.outline} / 6", "${look.box} / 4", "${look.shadow} / 3", "OK")
        hide?.cancel()
        panel.choices(tr("خيارات العرض", "Playback options"), names, menu, values)
    }

    private fun command(cmd: TvCommand) {
        val exo = player ?: return
        if (waitingForPlay) {
            if (cmd == TvCommand.TOGGLE) play(episode)
            return
        }
        when (cmd) {
            TvCommand.EPISODE, TvCommand.AUDIO -> {
                menu = -1
                picker = cmd
                choice = if (cmd == TvCommand.EPISODE) episode else audioChoices().indexOfFirst { it.group.isTrackSelected(it.track) }
                displayPicker()
                return
            }
            TvCommand.TOGGLE -> when {
                exo.playerError != null -> exo.prepare()
                exo.playbackState == Player.STATE_ENDED -> { exo.seekTo(0); exo.play() }
                exo.isPlaying || exo.playWhenReady -> exo.pause()
                else -> exo.play()
            }
            TvCommand.BACKWARD -> exo.seekTo(maxOf(exo.currentPosition - 10000, 0))
            TvCommand.FORWARD -> exo.seekTo(exo.currentPosition + 10000)
            TvCommand.NEXT -> play(episode + 1)
            TvCommand.PREVIOUS -> play(episode - 1)
            TvCommand.CAPTIONS -> captions = !captions
            TvCommand.LATER -> offset = minOf(offset + 100, 60000)
            TvCommand.EARLIER -> offset = maxOf(offset - 100, -60000)
            TvCommand.RETRY -> play(episode)
            TvCommand.INFO -> { show(technicalInfo()); return }
            else -> {
                if (cmd == TvCommand.RESET) { offset = 0; captions = true }
                look = if (cmd == TvCommand.FONT && customFont != null) look.copy(font = (look.font + 1) % 4)
                    else look.change(cmd)
                prefs.edit().putInt("size", look.size).putInt("bottom", look.bottom)
                    .putInt("light", look.light).putInt("outline", look.outline)
                    .putInt("box", look.box).putInt("shadow", look.shadow)
                    .also { if (look.font != 3) it.putInt("font", look.font) }.apply()
                style()
            }
        }
        when {
            menu >= 0 -> displayMenu()
            cmd == TvCommand.NEXT || cmd == TvCommand.PREVIOUS -> Unit
            cmd == TvCommand.TOGGLE || cmd == TvCommand.FORWARD || cmd == TvCommand.BACKWARD -> transport()
            else -> show(summary())
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val ok = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_BUTTON_A
        accept?.let { pending ->
            if (ok || keyCode == KeyEvent.KEYCODE_BACK) { pending.complete(ok); return true }
        }
        if (event.repeatCount > 0 && ok) return true
        if (queue == null && link != null && keyCode == KeyEvent.KEYCODE_BACK) {
            runCatching { link?.close() }
            return true
        }
        if (queue == null && keyCode == KeyEvent.KEYCODE_MENU && link == null) {
            identity.forget()
            panel.lobby(device, notice = tr("تم نسيان جهاز الإرسال", "Sender forgotten"))
            return true
        }
        if (queue == null) return super.onKeyDown(keyCode, event)
        if (waitingForPlay) {
            when {
                ok || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> play(episode)
                keyCode == KeyEvent.KEYCODE_BACK -> link?.close()
                else -> return super.onKeyDown(keyCode, event)
            }
            return true
        }
        picker?.let { type ->
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> choice--
                KeyEvent.KEYCODE_DPAD_DOWN -> choice++
                KeyEvent.KEYCODE_DPAD_LEFT -> choice -= 5
                KeyEvent.KEYCODE_DPAD_RIGHT -> choice += 5
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    picker = null
                    panel.visibility = View.GONE
                    if (ok && type == TvCommand.AUDIO) selectAudio(choice)
                    else if (ok && choice != episode) play(choice)
                    return true
                }
                else -> return super.onKeyDown(keyCode, event)
            }
            displayPicker()
            return true
        }
        if (menu >= 0) {
            if (ok) {
                command(options[menu].second)
                return true
            }
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> menu = (menu + options.lastIndex) % options.size
                KeyEvent.KEYCODE_DPAD_DOWN -> menu = (menu + 1) % options.size
                KeyEvent.KEYCODE_DPAD_LEFT -> if (options[menu].first != TvCommand.RESET) command(options[menu].first)
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (options[menu].second != TvCommand.RESET) command(options[menu].second)
                KeyEvent.KEYCODE_BACK -> {
                    menu = -1; panel.visibility = View.GONE; return true
                }
                else -> return super.onKeyDown(keyCode, event)
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) displayMenu()
            return true
        }
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> { menu = if (queue?.episodes?.size == 1) 1 else 0; displayMenu() }
            KeyEvent.KEYCODE_DPAD_DOWN -> command(TvCommand.INFO)
            KeyEvent.KEYCODE_DPAD_LEFT -> command(TvCommand.BACKWARD)
            KeyEvent.KEYCODE_DPAD_RIGHT -> command(TvCommand.FORWARD)
            KeyEvent.KEYCODE_MENU -> command(TvCommand.EPISODE)
            KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> command(TvCommand.AUDIO)
            KeyEvent.KEYCODE_MEDIA_NEXT -> command(TvCommand.NEXT)
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> command(TvCommand.PREVIOUS)
            KeyEvent.KEYCODE_MEDIA_PLAY -> { player?.play(); transport() }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { player?.pause(); transport() }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> command(TvCommand.TOGGLE)
            KeyEvent.KEYCODE_BACK -> link?.close()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    private fun resetSession() {
        hide?.cancel()
        accept = null
        queue = null
        waitingForPlay = false
        decoderName = null
        picker = null
        customFont = null
        customName = ""
        look = look.copy(font = prefs.getInt("font", 0))
        style()
        retry?.cancel()
        subtitleJob?.cancel()
        player?.release()
        player = null
        caption.text = ""
        caption.visibility = View.INVISIBLE
        cues = TvCueTimeline(emptyList())
        menu = -1
        captions = true
    }

    override fun onStop() {
        scope.cancel()
        registration?.let { runCatching { nsd.unregisterService(it) } }
        registration = null
        runCatching { listener?.close() }
        runCatching { link?.close() }
        link = null
        resetSession()
        client.dispatcher.cancelAll()
        super.onStop()
    }
}

private class TvCaption(context: android.content.Context) : TextView(context) {
    var outlinePx = 0f

    override fun onDraw(canvas: android.graphics.Canvas) {
        if (outlinePx > 0 && text.isNotEmpty()) {
            val saved = canvas.save()
            val original = android.text.TextPaint(paint)
            try {
                canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeJoin = android.graphics.Paint.Join.ROUND
                paint.strokeWidth = 2f * outlinePx
                paint.color = Color.BLACK
                layout?.draw(canvas)
            } finally {
                paint.set(original)
                canvas.restoreToCount(saved)
            }
        }
        super.onDraw(canvas)
    }
}
