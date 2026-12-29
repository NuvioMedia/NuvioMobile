package com.nuvio.app.features.player

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
    private val caption by lazy { TextView(this) }
    private val panel by lazy { TextView(this) }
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
    private var cues = emptyList<SubtitleSyncCue>()
    private var subtitleJob: Job? = null
    private var retry: Job? = null
    private var retries = 0
    private var hide: Job? = null
    private var menu = -1
    private var subtitleStatus = ""
    private val arabic get() = resources.configuration.locales[0].language == "ar"
    private fun tr(ar: String, en: String) = if (arabic) ar else en
    private val welcome get() = tr("جاهز للاستقبال\nمن التنزيلات اختر «عرض على Google TV»\nعلى نفس الشبكة المنزلية", "Ready to play\nChoose Watch on Google TV in Downloads\nConnect both devices to your home network")
    private val brand = "NUVIO   +     /     TV"
    private val center = FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)

    @Suppress("DEPRECATION")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        root.setBackgroundColor(Color.BLACK)
        root.addView(surface, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        caption.gravity = Gravity.CENTER
        caption.setShadowLayer(5f, 1f, 2f, Color.BLACK)
        caption.setPadding(40, 0, 40, 0)
        root.addView(caption, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        panel.setTextColor(Color.WHITE)
        panel.gravity = Gravity.CENTER
        panel.setPadding(36, 28, 36, 28)
        panel.setLineSpacing(5f, 1.12f)
        root.addView(panel, center)
        setContentView(root)
        look = TvLook(prefs.getInt("size", 46), prefs.getInt("bottom", 9),
            prefs.getInt("light", 65), prefs.getInt("font", 0))
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> style(); fit() }
    }

    private fun show(message: String, permanent: Boolean = false) {
        hide?.cancel()
        val idle = queue == null
        panel.layoutParams = if (idle) center else FrameLayout.LayoutParams(-1, -2, Gravity.TOP)
        panel.background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            if (idle) intArrayOf(0xff133f4a.toInt(), 0xff181b32.toInt()) else intArrayOf(0xdd0b1d2a.toInt(), 0xaa11131c.toInt()))
        panel.textSize = if (idle) 26f else 18f
        panel.text = if (idle) "$brand\n\n$message" else message
        panel.visibility = View.VISIBLE
        if (!permanent) hide = scope.launch { delay(4000); panel.visibility = View.GONE }
    }

    override fun onStart() {
        super.onStart()
        scope = MainScope()
        show(welcome, true)
        scope.launch {
            try {
                val server = withContext(Dispatchers.IO) { ServerSocket(0, 2).also { listener = it } }
                advertise(server.localPort)
                while (isActive) {
                    val socket = withContext(Dispatchers.IO) { server.accept() }
                    link = socket
                    try {
                        if (socket.inetAddress.isTvLanAddress()) session(socket)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* Unpaired, timed out or peer disconnected. */ }
                    finally {
                        runCatching { socket.close() }
                        if (link === socket) {
                            link = null
                            resetSession()
                            show(welcome, true)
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
                runOnUiThread { if (registration === this && link == null) show("${info.serviceName}\n$welcome", true) }
            }
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) {
                runOnUiThread { if (registration === this) show(tr("تعذّر الاكتشاف. تحقق من الشبكة", "Discovery unavailable. Check network."), true) }
            }
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) = Unit
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
        }
        registration = callback
        nsd.registerService(NsdServiceInfo().also {
            it.serviceName = "Nuvio • ${android.os.Build.MODEL.take(30)}"
            it.serviceType = ReceiverServiceType
            it.port = port
        }, NsdManager.PROTOCOL_DNS_SD, callback)
    }

    private suspend fun session(socket: Socket) {
        val input = DataInputStream(socket.getInputStream().buffered())
        val output = DataOutputStream(socket.getOutputStream().buffered())
        val code = withContext(Dispatchers.IO) {
            socket.soTimeout = 5000
            require(input.readUTF() == ReceiverHello)
            val pin = (SecureRandom().nextInt(900000) + 100000).toString()
            output.writeUTF(pin)
            output.flush()
            pin
        }
        val confirmation = CompletableDeferred<Boolean>()
        accept = confirmation
        show("$code\n" + tr("طابق الرمز ثم اضغط موافق على الجهازين\nرجوع للرفض", "Match the code and confirm on both devices\nBack to decline"), true)
        if (withTimeoutOrNull(45000) { confirmation.await() } != true) return
        accept = null
        show(tr("بانتظار تأكيد الجهاز…", "Waiting for the sender…"), true)
        val list = withContext(Dispatchers.IO) {
            socket.soTimeout = 45000
            output.writeBoolean(true)
            output.flush()
            TvQueue.read(input)
        }
        queue = list
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(client)))
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .build().apply {
                setVideoSurfaceView(surface)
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
        play(0)
        val timer = scope.launch { while (isActive) { updateCue(); delay(80) } }
        try {
            socket.soTimeout = 20000
            while (true) {
                val cmd = withContext(Dispatchers.IO) { TvCommand.valueOf(input.readUTF()) }
                if (cmd == TvCommand.STOP) return
                if (cmd != TvCommand.POLL) command(cmd)
                val status = summary()
                val index = episode
                val position = player?.currentPosition ?: 0
                val duration = player?.duration ?: 0
                withContext(Dispatchers.IO) {
                    output.writeUTF(status)
                    output.writeInt(index)
                    output.writeLong(position)
                    output.writeLong(duration)
                    output.flush()
                }
            }
        } finally { timer.cancel() }
    }

    private fun play(index: Int) {
        val list = queue ?: return
        val peer = link?.inetAddress ?: return
        val item = list.episodes.getOrNull(index) ?: return
        retry?.cancel()
        subtitleJob?.cancel()
        retries = 0
        episode = index
        menu = -1
        cues = emptyList()
        offset = 0
        subtitleStatus = if (item.subtitle.isEmpty()) tr("بلا ملف ترجمة", "No subtitle file") else "…"
        caption.text = ""
        player?.apply {
            setMediaItem(MediaItem.fromUri(list.url(peer, item.video)), item.resume)
            prepare()
            playWhenReady = true
        }
        show(item.title + "\n" + tr("موافق للتشغيل والإيقاف · أعلى للترجمة · أسفل للمعلومات", "OK play/pause · Up subtitles · Down info"))
        if (item.subtitle.isEmpty()) return
        subtitleJob = scope.launch {
            cues = withContext(Dispatchers.IO) {
                runCatching {
                    val request = Request.Builder().url(list.url(peer, item.subtitle)).build()
                    client.newCall(request).execute().use { response ->
                        check(response.isSuccessful)
                        val body = requireNotNull(response.body)
                        require(body.contentLength() in 1L..10_485_760L)
                        PlayerSubtitleCueParser.parse(body.string(), "track.srt").sortedBy { it.startTimeMs }
                    }
                }.getOrDefault(emptyList())
            }
            subtitleStatus = if (cues.isEmpty()) tr("تعذّر تحميل الترجمة", "Subtitle unavailable") else "SRT"
            if (cues.isEmpty()) show(subtitleStatus)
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
            else -> Typeface.SANS_SERIF
        }
        val params = caption.layoutParams as FrameLayout.LayoutParams
        val margin = root.height * look.bottom / 100
        if (params.bottomMargin != margin) { params.bottomMargin = margin; caption.layoutParams = params }
    }

    private fun updateCue() {
        val time = (player?.currentPosition ?: return) - offset
        val pos = cues.binarySearch { it.startTimeMs.compareTo(time) }
        val cue = cues.getOrNull(if (pos >= 0) pos else -pos - 2)
        val value = when {
            !captions -> ""
            cue != null && time < cue.endTimeMs -> cue.text
            menu >= 0 -> "مثال على الترجمة العربية"
            else -> ""
        }
        if (caption.text.toString() != value) caption.text = value
    }

    private fun summary(): String {
        val exo = player ?: return ""
        val video = exo.videoFormat
        val audio = exo.audioFormat
        val range = when {
            video?.sampleMimeType == "video/dolby-vision" -> "Dolby Vision"
            video?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR PQ"
            video?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
            else -> video?.sampleMimeType.orEmpty()
        }
        val seconds = exo.currentPosition / 1000
        val state = if (exo.playerError != null) exo.playerError?.errorCodeName else if (exo.isPlaying) "▶" else "Ⅱ"
        return "$state  ${episode + 1}/${queue?.episodes?.size}   ${seconds / 60}:${(seconds % 60).toString().padStart(2,'0')}  ·  $subtitleStatus\n" +
            "${video?.height ?: 0}p $range   ${audio?.sampleMimeType ?: "—"}\n" +
            "${look.size}‰   ↑${look.bottom}%   ☀ ${look.light}%   ${fontName()}   ${offset}ms"
    }

    private fun fontName() = listOf("Sans", "Serif", "Bold")[look.font]
    private val options = listOf(
        TvCommand.SMALLER to TvCommand.BIGGER, TvCommand.LOWER to TvCommand.HIGHER,
        TvCommand.DIMMER to TvCommand.LIGHTER, TvCommand.FONT to TvCommand.FONT,
        TvCommand.EARLIER to TvCommand.LATER, TvCommand.CAPTIONS to TvCommand.CAPTIONS,
        TvCommand.PREVIOUS to TvCommand.NEXT, TvCommand.RESET to TvCommand.RESET,
    )
    private fun displayMenu() {
        val names = if (arabic) listOf("الحجم", "الارتفاع", "السطوع", "الخط", "التوقيت", "الترجمة", "الحلقة", "إعادة ضبط")
            else listOf("Size", "Position", "Brightness", "Font", "Delay", "Captions", "Episode", "Reset")
        show("◀   ${names[menu]}   ▶     ·     ▲ ▼     ·     OK\n${summary()}", true)
    }

    private fun command(cmd: TvCommand) {
        val exo = player ?: return
        when (cmd) {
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
            TvCommand.INFO -> show(summary())
            else -> {
                if (cmd == TvCommand.RESET) { offset = 0; captions = true }
                look = look.change(cmd)
                prefs.edit().putInt("size", look.size).putInt("bottom", look.bottom)
                    .putInt("light", look.light).putInt("font", look.font).apply()
                style()
            }
        }
        if (menu >= 0) displayMenu() else if (cmd != TvCommand.NEXT && cmd != TvCommand.PREVIOUS) show(summary())
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val ok = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
        accept?.let { pending ->
            if (ok || keyCode == KeyEvent.KEYCODE_BACK) { pending.complete(ok); return true }
        }
        if (queue == null) return super.onKeyDown(keyCode, event)
        if (menu >= 0) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> menu = (menu + options.lastIndex) % options.size
                KeyEvent.KEYCODE_DPAD_DOWN -> menu = (menu + 1) % options.size
                KeyEvent.KEYCODE_DPAD_LEFT -> command(options[menu].first)
                KeyEvent.KEYCODE_DPAD_RIGHT -> command(options[menu].second)
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    menu = -1; panel.visibility = View.GONE; return true
                }
                else -> return super.onKeyDown(keyCode, event)
            }
            if (menu >= 0) displayMenu()
            return true
        }
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> { menu = 0; displayMenu() }
            KeyEvent.KEYCODE_DPAD_DOWN -> command(TvCommand.INFO)
            KeyEvent.KEYCODE_DPAD_LEFT -> command(TvCommand.BACKWARD)
            KeyEvent.KEYCODE_DPAD_RIGHT -> command(TvCommand.FORWARD)
            KeyEvent.KEYCODE_MEDIA_NEXT -> command(TvCommand.NEXT)
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> command(TvCommand.PREVIOUS)
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> command(TvCommand.TOGGLE)
            KeyEvent.KEYCODE_BACK -> link?.close()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    private fun resetSession() {
        accept = null
        queue = null
        retry?.cancel()
        subtitleJob?.cancel()
        player?.release()
        player = null
        caption.text = ""
        cues = emptyList()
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
