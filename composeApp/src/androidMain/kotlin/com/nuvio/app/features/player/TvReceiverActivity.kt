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
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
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
    private var syncCounter = 0
    private var syncRequest = 0
    private var syncMode = 0
    private val smartAvailable get() = queue?.episodes?.firstOrNull()?.id == "sync1-0"
    private val firstTrack get() = if (smartAvailable) 6 else 2
    private var selectedText = -1
    private var embedded = false
    private var autoText = false
    private val textDelays = mutableMapOf<Int, Int>()
    private var confirmEnd = false
    private var endSelected = false
    private var retry: Job? = null
    private var retries = 0
    private var hide: Job? = null
    private var menu = -1
    private var tone = 0
    private var lobbyFocus = -1
    private var serverPort = 0
    private var netCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private var reAdvertiseJob: Job? = null
    private var seekJob: Job? = null
    private var subtitleStatus = ""
    private val arabic get() = resources.configuration.locales[0].language == "ar"
    private fun tr(ar: String, en: String) = if (arabic) ar else en
    private val identity by lazy { TvIdentity(applicationContext, "receiver") }
    private var keys: java.security.KeyPair? = null
    private var decoderName: String? = null
    @Volatile private var decoderMime: String? = null
    private var appliedAudio = false
    private var manualAudio: TvAudioPreference? = null
    private var seekPreview: Long? = null
    private var hud = false
    private var rail = false
    private var railIndex = 0
    private var infoVisible = false
    private var returnMenu = -1
    private val noto by lazy { runCatching { Typeface.createFromAsset(assets, "fonts/NotoSansArabic.ttf") }.getOrDefault(Typeface.SANS_SERIF) }
    private val notoBold by lazy {
        if (android.os.Build.VERSION.SDK_INT >= 28) Typeface.create(noto, 700, false)
        else Typeface.create(noto, Typeface.BOLD)
    }
    private var waitingForPlay = false
    private var reconnectHoldJob: Job? = null
    private var holdingReconnect = false
    private var heldPosMs = 0L
    private var stoppedBySender = false
    private var device = "Nuvio • ${android.os.Build.MODEL.take(30)}"

    private fun showLobby(notice: String = "") {
        panel.lobby(
            device = device,
            notice = notice,
            canOpenFullApp = true,
            hasTrusted = identity.hasTrusted(),
            lobbyFocus = lobbyFocus,
        )
    }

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
        tone = prefs.getInt("tone", 0).coerceIn(0, 2)
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> style(); fit() }
    }

    private fun show(message: String, permanent: Boolean = false) {
        if (confirmEnd && !permanent) return
        if (permanent) confirmEnd = false
        hide?.cancel()
        if (queue == null) {
            showLobby(notice = message)
            return
        }
        if (picker != null || menu >= 0) {
            if (!permanent) return
            menu = -1
            picker = null
        }
        hud = false
        rail = false
        infoVisible = false
        seekPreview = null
        panel.banner(message)
        if (!permanent) hide = scope.launch { delay(4000); panel.visibility = View.GONE }
    }

    private fun transport() {
        if (confirmEnd || picker != null || menu >= 0 || infoVisible || waitingForPlay) return
        val exo = player ?: return
        val title = queue?.episodes?.getOrNull(episode)?.title ?: return
        hide?.cancel()
        hud = true
        hide = scope.launch {
            var elapsed = 0
            while (isActive && hud) {
                val state = when {
                    seekPreview != null -> tr("اختيار الموضع", "Seek")
                    exo.playerError != null -> tr("تعذّر التشغيل", "Playback error")
                    exo.playbackState == Player.STATE_BUFFERING -> tr("جارٍ التحميل", "Buffering")
                    exo.isPlaying -> tr("قيد التشغيل", "Playing")
                    else -> tr("متوقف مؤقتًا", "Paused")
                }
                panel.playback(title, state, exo.currentPosition, exo.duration,
                    !exo.playWhenReady, seekPreview, if (rail) railIndex else -1, (queue?.episodes?.size ?: 0) > 1, exo.bufferedPosition)
                delay(1000)
                if (++elapsed >= 4 && exo.isPlaying && !rail && seekPreview == null) break
                if (elapsed >= 15 && !rail && seekPreview == null) break
            }
            hud = false
            panel.visibility = View.GONE
        }
    }

    private fun closeTransport() {
        hide?.cancel()
        seekJob?.cancel()
        seekPreview = null
        hud = false
        rail = false
        panel.visibility = View.GONE
    }

    private fun commitSeek() {
        val target = seekPreview ?: return
        seekJob?.cancel()
        seekPreview = null
        player?.seekTo(target)
        transport()
    }

    private fun openControls(index: Int) {
        rail = true
        railIndex = index
        transport()
    }

    private fun operateControls(key: Int, ok: Boolean): Boolean {
        val count = if ((queue?.episodes?.size ?: 0) > 1) 5 else 4
        when {
            key == KeyEvent.KEYCODE_BACK -> { closeTransport(); return true }
            key == KeyEvent.KEYCODE_DPAD_UP -> rail = false
            key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val step = if ((key == KeyEvent.KEYCODE_DPAD_RIGHT) != arabic) 1 else -1
                railIndex = (railIndex + step + count) % count
            }
            ok -> {
                rail = false
                hud = false
                hide?.cancel()
                when (railIndex) {
                    0 -> command(TvCommand.TOGGLE)
                    1 -> openText()
                    2 -> command(TvCommand.AUDIO)
                    3 -> command(TvCommand.INFO)
                    4 -> command(TvCommand.EPISODE)
                }
                return true
            }
            else -> return false
        }
        transport()
        return true
    }

    override fun onStart() {
        super.onStart()
        scope = MainScope()
        lobbyFocus = -1
        showLobby()
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        if (cm != null) {
            val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) = scheduleReAdvertise()
                override fun onLinkPropertiesChanged(network: android.net.Network, linkProperties: android.net.LinkProperties) = scheduleReAdvertise()
                override fun onLost(network: android.net.Network) {
                    runOnUiThread {
                        if (link == null && queue == null) {
                            showLobby(tr("انقطعت شبكة التلفزيون — بانتظار عودتها…", "TV network disconnected — waiting…"))
                        }
                    }
                }
            }
            if (runCatching { cm.registerDefaultNetworkCallback(cb); true }.getOrDefault(false)) {
                netCallback = cb
            }
        }
        scope.launch {
            try {
                val server = withContext(Dispatchers.IO) { ServerSocket(0, 2).also { listener = it } }
                serverPort = server.localPort
                keys = withContext(Dispatchers.IO) { identity.keys() }
                advertise(server.localPort)
                while (isActive) {
                    val socket = withContext(Dispatchers.IO) { server.accept() }
                    link = socket
                    var notice = ""
                    stoppedBySender = false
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
                            val shouldHold = !stoppedBySender && player != null && queue != null && !waitingForPlay
                            if (shouldHold) {
                                holdingReconnect = true
                                heldPosMs = player?.currentPosition ?: heldPosMs
                                player?.pause()
                                show(tr("انقطع الاتصال بجهاز الإرسال — بانتظار إعادة الاتصال… (رجوع للخروج)",
                                    "Sender disconnected — waiting to reconnect… (Back to exit)"), true)
                                reconnectHoldJob?.cancel()
                                reconnectHoldJob = scope.launch {
                                    delay(30_000L)
                                    if (holdingReconnect && link == null) {
                                        holdingReconnect = false
                                        resetSession()
                                        showLobby(notice)
                                    }
                                }
                            } else {
                                holdingReconnect = false
                                reconnectHoldJob?.cancel()
                                resetSession()
                                showLobby(notice)
                            }
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { show(tr("تعذّر فتح الاتصال. أعد فتح التطبيق", "Could not listen. Reopen the app."), true) }
        }
    }

    private fun scheduleReAdvertise() {
        val port = serverPort
        if (port <= 0) return
        reAdvertiseJob?.cancel()
        reAdvertiseJob = scope.launch {
            delay(350)
            if (!isActive || listener?.isClosed != false) return@launch
            registration?.let { runCatching { nsd.unregisterService(it) } }
            registration = null
            advertise(port)
        }
    }

    private fun advertise(port: Int) {
        val callback = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                runOnUiThread {
                    if (registration === this) {
                        device = info.serviceName
                        if (link == null && queue == null) showLobby()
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
            it.setAttribute("queue4", "1")
            it.setAttribute("subs1", "1")
            it.setAttribute("sync1", "1")
            it.setAttribute("ux1", "1")
            if (keys != null) it.setAttribute("remember", "1")
            it.port = port
        }, NsdManager.PROTOCOL_DNS_SD, callback)
    }

    private suspend fun session(socket: Socket) {
        val input = DataInputStream(socket.getInputStream().buffered())
        val output = DataOutputStream(socket.getOutputStream().buffered())
        var modern = false
        var extended = false
        var uxPeer = false
        var peerProof: TvPeer? = null
        val code = withContext(Dispatchers.IO) {
            socket.soTimeout = 5000
            val hello = input.readUTF()
            uxPeer = hello == QueueUxHello || hello == QueueUxPinHello
            extended = uxPeer || hello == QueueHello || hello == QueuePinHello
            modern = extended || hello == ReceiverControlsHello || hello == RememberHello
            if (hello == RememberHello || hello == QueueHello || hello == QueueUxHello) {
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
        var startEpisode = 0
        var startPositionMs = 0L
        val list = withContext(Dispatchers.IO) {
            socket.soTimeout = 45000
            output.writeBoolean(true)
            output.flush()
            TvQueue.read(input, extended).also { q ->
                if (uxPeer) {
                    startEpisode = input.readInt().coerceIn(0, q.episodes.lastIndex)
                    startPositionMs = input.readLong().coerceIn(0L, 604800000L)
                }
            }
        }
        peerProof?.let { identity.remember(it) }
        reconnectHoldJob?.cancel()
        val resumedFromHold = holdingReconnect
        holdingReconnect = false
        val savedAudio = if (resumedFromHold) manualAudio else null
        if (resumedFromHold) resetSession()
        manualAudio = savedAudio
        val resumePositionMs = startPositionMs.takeIf { it > 0L } ?: if (resumedFromHold) heldPosMs else 0L
        queue = list
        panel.accent(list.accent)
        waitingForPlay = false
        val renderers = object : DefaultRenderersFactory(this) {
            override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory {
                val delegate = super.getCodecAdapterFactory()
                return MediaCodecAdapter.Factory { config ->
                    val adapter = delegate.createAdapter(config)
                    if (config.codecInfo.mimeType.startsWith("video/")) decoderMime = config.codecInfo.mimeType
                    adapter
                }
            }
        }.setEnableDecoderFallback(true)
        player = ExoPlayer.Builder(this, renderers)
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
                    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                        updateCue()
                    }
                    override fun onTracksChanged(tracks: Tracks) {
                        if (autoText && !tracks.isEmpty) restoreEmbedded()
                        if (picker == TvCommand.CAPTIONS) displayPicker()
                        if (appliedAudio || waitingForPlay || player == null) return
                        val choices = audioChoices()
                        if (choices.isEmpty()) return
                        appliedAudio = true
                        val pref = manualAudio ?: queue?.audio ?: return
                        val index = pref.choose(choices.map { it.sound }) ?: return
                        val selected = choices[index]
                        if (!selected.group.isTrackSelected(selected.track)) selectAudio(index, false)
                    }
                    override fun onVideoSizeChanged(videoSize: VideoSize) = fit()
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) retries = 0
                        if (playbackState == Player.STATE_ENDED) {
                            if (episode < (queue?.episodes?.lastIndex ?: 0)) play(episode + 1)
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
        play(startEpisode, resumePositionMs.takeIf { it > 0L })
        val timer = scope.launch { while (isActive) { updateCue(); delay(if (player?.isPlaying == true && captions) 32L else 100L) } }
        try {
            socket.soTimeout = 10000
            while (true) {
                val action = withContext(Dispatchers.IO) { TvAction.read(input) }
                when (action.type) {
                    TvCommand.SYNCED, TvCommand.NO_FIT, TvCommand.ALIGNED -> {
                        if (smartAvailable && syncRequest > 0 && action.index == syncRequest && action.episode == episode) {
                            syncRequest = 0
                            if (action.type == TvCommand.SYNCED) {
                                if (syncMode == 3) textDelays.remove(selectedText)
                                else textDelays[selectedText] = 0
                                selectText(selectedText)
                            }
                            val message = when (action.type) {
                                TvCommand.NO_FIT -> tr("لم تتوفر مطابقة موثوقة، بقي التوقيت كما هو", "No reliable match. Timing unchanged.")
                                TvCommand.ALIGNED -> tr("توقيت الأصل متوافق", "Original timing matches")
                                else -> if (syncMode == 3) tr("استُعيد الأصل", "Original restored") else tr("تمت المزامنة", "Subtitles synced")
                            }
                            if (picker == TvCommand.CAPTIONS) displayPicker() else if (!infoVisible) show(message)
                        }
                    }
                    TvCommand.STOP -> {
                        stoppedBySender = true
                        return
                    }
                    TvCommand.REPLACE -> {
                        require(extended)
                        val replacement = withContext(Dispatchers.IO) { TvQueue.read(input, true) }
                        queue = replacement
                        panel.accent(replacement.accent)
                        manualAudio = null
                        play(0)
                    }
                    TvCommand.POLL -> Unit
                    TvCommand.AUDIO -> if (modern && action.episode == episode) selectAudio(action.index)
                    TvCommand.EPISODE -> if (modern && action.episode == episode && action.index != episode) {
                        if (waitingForPlay) {
                            queue?.episodes?.getOrNull(action.index)?.let {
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
                val request = syncRequest
                val textTrack = selectedText
                val mode = syncMode
                val smart = smartAvailable
                val uxState = if (uxPeer) TvSubtitleState(
                    sizePercent = (look.size * 100 + 23) / 46,
                    positionPercent = look.bottom,
                    brightnessPercent = look.light,
                    delayMs = offset,
                    outlineLevel = look.outline,
                    boxPercent = look.box * 25,
                    shadowLevel = look.shadow,
                    fontIndex = look.font,
                    toneIndex = tone,
                    captionsEnabled = captions,
                ) else null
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
                        if (smart) {
                            output.writeInt(request)
                            output.writeInt(textTrack)
                            output.writeInt(mode)
                        }
                    }
                    uxState?.write(output)
                    output.flush()
                }
            }
        } finally { timer.cancel() }
    }

    private fun play(index: Int, startPositionMs: Long? = null) {
        val list = queue ?: return
        val peer = link?.inetAddress ?: return
        val item = list.episodes.getOrNull(index) ?: return
        waitingForPlay = false
        retry?.cancel()
        subtitleJob?.cancel()
        retries = 0
        episode = index
        confirmEnd = false
        embedded = false
        autoText = false
        textDelays.clear()
        selectedText = -1
        syncRequest = 0
        captions = true
        hud = false
        rail = false
        railIndex = 0
        infoVisible = false
        seekPreview = null
        returnMenu = -1
        appliedAudio = true
        picker = null
        menu = -1
        cues = TvCueTimeline(emptyList())
        offset = 0
        subtitleStatus = if (item.subtitle.isEmpty()) tr("بلا ملف ترجمة", "No subtitle file") else "…"
        caption.text = ""
        caption.visibility = View.INVISIBLE
        player?.apply {
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .setPreferredAudioLanguages(*(manualAudio ?: list.audio).languages.toTypedArray())
                .build()
            setMediaItem(MediaItem.fromUri(list.url(peer, item.video)), (startPositionMs ?: item.resume).coerceAtLeast(0L))
            appliedAudio = false
            prepare()
            playWhenReady = true
        }
        transport()
        val tracks = item.tracks
        autoText = tracks != null && (tracks.embeddedLanguage.isNotBlank() || tracks.embeddedName.isNotBlank())
        if (autoText) restoreEmbedded()
        else selectText(tracks?.selected ?: if (item.subtitle.isNotEmpty()) 0 else -1)
    }

    private data class Embedded(val group: Tracks.Group, val index: Int, val name: String, val lang: String)

    private fun embeddedChoices(): List<Embedded> = buildList {
        for (group in player?.currentTracks?.groups ?: return@buildList) {
            if (group.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val format = group.getTrackFormat(i)
                if (format.sampleMimeType in listOf("application/pgs", "application/dvbsubs", "application/vobsub")) continue
                add(Embedded(group, i, format.label.orEmpty(), format.language.orEmpty()))
                if (size >= 64) return@buildList
            }
        }
    }

    private fun externalNames(): List<String> {
        val item = queue?.episodes?.getOrNull(episode) ?: return emptyList()
        return item.tracks?.names ?: listOf(item.subtitle).filter { it.isNotBlank() }
    }

    private fun restoreEmbedded() {
        val tracks = queue?.episodes?.getOrNull(episode)?.tracks ?: return
        val rows = embeddedChoices()
        if (rows.isEmpty()) return
        val sameLanguage = rows.indices.filter { languageMatchesPreference(rows[it].lang, tracks.embeddedLanguage) }
        val exact = rows.indices.firstOrNull { tracks.embeddedName.isNotBlank() && rows[it].name == tracks.embeddedName &&
            (tracks.embeddedLanguage.isBlank() || it in sameLanguage) }
        val idx = exact ?: sameLanguage.firstOrNull() ?: return
        selectText(externalNames().size + idx)
    }

    private fun selectText(index: Int) {
        val list = queue ?: return
        val item = list.episodes.getOrNull(episode) ?: return
        val peer = link?.inetAddress ?: return
        val exo = player ?: return
        val files = externalNames()
        val track = if (index >= files.size) embeddedChoices().getOrNull(index - files.size) ?: return else null
        autoText = false
        subtitleJob?.cancel()
        if (selectedText >= 0 && selectedText != index && !embedded) textDelays[selectedText] = offset
        syncRequest = 0
        selectedText = index
        embedded = track != null
        captions = index >= 0
        offset = textDelays[index] ?: item.tracks?.takeIf { it.selected == index && index >= 0 }?.delayMs ?: 0
        cues = TvCueTimeline(emptyList())
        caption.text = ""
        caption.visibility = View.INVISIBLE
        val parameters = exo.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !embedded)
        if (track != null) parameters.setOverrideForType(TrackSelectionOverride(track.group.mediaTrackGroup, listOf(track.index)))
        exo.trackSelectionParameters = parameters.build()
        if (embedded || !captions) {
            subtitleStatus = if (embedded) tr("مدمجة", "Embedded") else tr("متوقفة", "Off")
            return
        }
        val path = if (item.tracks == null) item.subtitle else tvSubtitlePath(episode, index)
        subtitleStatus = "…"
        subtitleJob = scope.launch {
            val (loaded, serverDelay) = withContext(Dispatchers.IO) {
                runCatching {
                    val request = Request.Builder().url(list.url(peer, path)).build()
                    client.newCall(request).execute().use { response ->
                        check(response.isSuccessful)
                        val body = requireNotNull(response.body)
                        require(body.contentLength() in 1L..10_485_760L)
                        val parsed = PlayerSubtitleCueParser.parse(body.string(), "track.srt")
                        val headerDelay = response.header("X-Nuvio-Delay")?.toIntOrNull()
                        parsed to headerDelay
                    }
                }.getOrDefault(emptyList<SubtitleSyncCue>() to null)
            }
            val timeline = withContext(Dispatchers.Default) { TvCueTimeline(loaded) }
            if (!isActive || queue !== list || list.episodes.getOrNull(episode) !== item || selectedText != index) return@launch
            if (!textDelays.containsKey(index) && serverDelay != null) {
                offset = serverDelay.coerceIn(-60000, 60000)
            }
            cues = timeline
            subtitleStatus = if (loaded.isEmpty()) tr("تعذّر تحميل الترجمة", "Subtitle unavailable") else "SRT"
            updateCue()
            if (loaded.isEmpty() && !confirmEnd) show(subtitleStatus)
        }
    }

    private fun openText() {
        hide?.cancel()
        returnMenu = -1
        menu = -1
        railIndex = 1
        rail = false
        hud = false
        picker = TvCommand.CAPTIONS
        choice = if (captions) selectedText + firstTrack else 1
        displayPicker()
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
        val factor = look.light.coerceIn(10, 100) / 100f
        val (baseR, baseG, baseB) = when (tone) {
            1 -> Triple(255, 244, 224)
            2 -> Triple(255, 220, 105)
            else -> Triple(255, 255, 255)
        }
        caption.setTextColor(Color.rgb((baseR * factor).toInt(), (baseG * factor).toInt(), (baseB * factor).toInt()))
        caption.setTextSize(TypedValue.COMPLEX_UNIT_PX, root.height * look.size / 1000f)
        caption.typeface = when (look.font) {
            1 -> Typeface.SERIF
            2 -> Typeface.DEFAULT_BOLD
            3 -> customFont ?: Typeface.DEFAULT
            4 -> noto
            5 -> notoBold
            else -> Typeface.SANS_SERIF
        }
        val scale = root.height / 1080f
        caption.outlinePx = look.outline * scale
        caption.setBackgroundColor(Color.argb((look.box * 255 + 2) / 4, 0, 0, 0))
        caption.setShadowLayer(4f * scale * look.shadow, 0f, 2f * scale * look.shadow, Color.BLACK)
        caption.invalidate()
        val params = caption.layoutParams as FrameLayout.LayoutParams
        val margin = root.height * maxOf(look.bottom, if (hud) 36 else 0) / 100
        if (params.bottomMargin != margin) { params.bottomMargin = margin; caption.layoutParams = params }
    }

    private fun updateCue() {
        if (waitingForPlay) return
        if ((caption.layoutParams as FrameLayout.LayoutParams).bottomMargin !=
            root.height * maxOf(look.bottom, if (hud) 36 else 0) / 100) style()
        val time = player?.currentPosition ?: return
        val value = if (!captions) "" else if (embedded) {
            player?.currentCues?.cues.orEmpty().mapNotNull { it.text?.toString() }.joinToString("\n")
        } else cues.atPlayback(time, offset).ifEmpty {
            if (menu >= 0) tr("مثال للترجمة العربية\nعلى شاشة التلفزيون", "Arabic subtitle preview\nSecond line on TV") else ""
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

    private data class AudioChoice(val group: Tracks.Group, val track: Int, val name: String, val sound: TvSound)

    private fun audioChoices(): List<AudioChoice> = buildList {
        val groups = player?.currentTracks?.groups ?: return@buildList
        for (group in groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val format = group.getTrackFormat(i)
                val language = normalizeLanguageCode(format.language).orEmpty()
                val flags = format.roleFlags
                val alternate = flags and (C.ROLE_FLAG_COMMENTARY or C.ROLE_FLAG_DESCRIBES_VIDEO) != 0
                val sound = TvSound(language, format.label.orEmpty(),
                    flags and C.ROLE_FLAG_MAIN != 0 || format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0, alternate, flags and C.ROLE_FLAG_DUB != 0)
                val locale = java.util.Locale.forLanguageTag(language)
                val name = locale.getDisplayLanguage(resources.configuration.locales[0])
                    .takeUnless { language.isBlank() || language == "und" || it.isBlank() } ?: tr("مسار", "Track") + " ${size + 1}"
                val formatName = format.sampleMimeType?.removePrefix("audio/")?.uppercase()?.removePrefix("VND.")
                val label = listOfNotNull(name, formatName, format.channelCount.takeIf { it > 0 }?.let { "${it} ch" },
                    format.label?.substringBefore(" / ")?.trim()?.take(38)?.takeIf { it.isNotBlank() && !name.equals(it, true) })
                    .distinct().joinToString("  ·  ") { tvIsolate(it) }
                val mark = if (group.isTrackSelected(i)) "✓  " else ""
                add(AudioChoice(group, i, "$mark$label".take(150), sound))
                if (size == TvAudioLimit) return@buildList
            }
        }
    }

    private fun selectAudio(index: Int, manual: Boolean = true) {
        val exo = player ?: return
        val selected = audioChoices().getOrNull(index) ?: return
        appliedAudio = true
        if (manual) {
            val sound = selected.sound
            manualAudio = TvAudioPreference(listOf(sound.language).filter { it.isNotBlank() }, false,
                sound.label.take(160), sound.language.take(32))
        }
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(selected.group.mediaTrackGroup, listOf(selected.track))).build()
    }

    private fun labels() = when (picker) {
        TvCommand.AUDIO -> audioChoices().map { it.name }
        TvCommand.CAPTIONS -> run {
            val names = externalNames() + embeddedChoices().mapIndexed { n, t ->
                tr("مدمجة", "Embedded") + " ${n + 1} · " + tvIsolate("${t.lang} ${t.name}".trim())
            }
            val sync = if (smartAvailable) listOf(
                if (syncRequest > 0) tr("إلغاء المزامنة…", "Cancel sync…") else tr("مزامنة ذكية", "Smart sync"),
                tr("مزامنة مع الصوت", "Sync with audio"), tr("مزامنة مع ترجمة أخرى", "Sync with subtitles"),
                tr("استعادة توقيت الأصل", "Restore original timing")) else emptyList()
            listOf(tr("إعدادات الترجمة", "Subtitle settings"), tr("إيقاف", "Off")) + sync + names
        }.mapIndexed { i, name -> if (i == (if (captions) selectedText + firstTrack else 1)) "✓  $name" else name }
        else -> queue?.episodes.orEmpty().mapIndexed { i, item -> if (i == episode) "✓  " + item.title else item.title }
    }

    private fun displayPicker() {
        val rows = labels()
        if (rows.isEmpty()) {
            picker = null
            show(tr("لا توجد مسارات متاحة", "No available tracks"))
            return
        }
        choice = choice.coerceIn(rows.indices)
        hide?.cancel()
        val heading = if (picker == TvCommand.CAPTIONS) tr("الترجمة", "Subtitles") else if (picker == TvCommand.AUDIO) tr("الصوت", "Audio") else tr("الحلقات", "Episodes")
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
        val state = if (exo.playerError != null) exo.playerError?.errorCodeName else if (exo.isPlaying) "▶" else "Ⅱ"
        val path = when (decoderMime) {
            MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
            MimeTypes.VIDEO_H265 -> "HEVC"
            else -> decoderMime?.removePrefix("video/").orEmpty()
        }
        val source = tvIsolate("${video?.height ?: 0}p $range")
        val audioName = tvIsolate(listOfNotNull(audio?.language, audio?.sampleMimeType?.removePrefix("audio/")).joinToString(" "))
        val sizeText = tvIsolate("${(look.size * 100 + 23) / 46}%")
        val boxText = tvIsolate("${look.box * 25}%")
        val effect = tr("الحدود", "Outline") + "  " + tvIsolate(outlineName()) + "   •   " +
            tr("الخلفية", "Box") + "  " + boxText + "   •   " + shadowName()
        return ("$state  " + tvIsolate(tvTime(exo.currentPosition)) + "   ·   $subtitleStatus\n" +
            tr("المصدر", "Source") + "  $source   ·   " + tr("المفكّك", "Decoder") + "  " + tvIsolate(path) + "   ·   $audioName\n" +
            tvIsolate(fontName()) + "   " + sizeText + "   " + tvIsolate("↑${look.bottom}%") + "   " +
            tvIsolate("☀ ${look.light}%") + "   " + tvIsolate("${offset}ms") + "\n" + effect).take(400)
    }

    @Suppress("DEPRECATION")
    private fun technicalInfo() {
        val exo = player ?: return
        val format = exo.videoFormat
        val dv = format?.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION || tvDolbyVision(format?.codecs)
        val displayDv = windowManager.defaultDisplay.hdrCapabilities?.supportedHdrTypes
            ?.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) == true
        val fps = format?.frameRate?.takeIf { it > 0 }?.let { " · ${String.format(java.util.Locale.US, "%.3f", it).trimEnd('0').trimEnd('.')} fps" }.orEmpty()
        val mbps = format?.bitrate?.takeIf { it > 0 }?.let { " · ${String.format(java.util.Locale.US, "%.1f Mbps", it / 1_000_000.0)}" }.orEmpty()
        val dvProfile = tvDolbyVisionProfile(format?.codecs)
        val bitDepth = format?.colorInfo?.lumaBitdepth?.takeIf { it > 0 }?.let { " · ${it}-bit" }.orEmpty()
        val sourceColor = dvProfile ?: when (format?.colorInfo?.colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> "HDR10 (PQ)"
            C.COLOR_TRANSFER_HLG -> "HLG"
            else -> format?.sampleMimeType?.removePrefix("video/")?.uppercase().orEmpty().ifBlank { "SDR" }
        }
        val codecTag = format?.codecs?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        val capability = if (displayDv) tr("معلن", "Reported") else tr("غير معلن", "Not reported")
        val path = when (decoderMime) {
            MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
            MimeTypes.VIDEO_H265 -> when {
                dv -> "HDR10 / HEVC (${tr("طبقة الأساس", "Base layer")})"
                format?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR10 (HEVC)"
                else -> "HEVC"
            }
            else -> decoderMime?.removePrefix("video/")?.uppercase() ?: "—"
        }
        val audioFmt = exo.audioFormat
        val audioCodec = when (audioFmt?.sampleMimeType) {
            MimeTypes.AUDIO_TRUEHD -> "TrueHD"
            MimeTypes.AUDIO_E_AC3_JOC -> "E-AC3 Atmos"
            MimeTypes.AUDIO_E_AC3 -> "E-AC3"
            MimeTypes.AUDIO_AC3 -> "AC3"
            MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
            MimeTypes.AUDIO_DTS -> "DTS"
            MimeTypes.AUDIO_AAC -> "AAC"
            else -> audioFmt?.sampleMimeType?.removePrefix("audio/")?.uppercase()
        }
        val audioCh = when (val ch = audioFmt?.channelCount ?: -1) {
            8 -> "7.1"
            6 -> "5.1"
            2 -> "2.0"
            else -> if (ch > 0) "${ch} ch" else null
        }
        val audioText = listOfNotNull(
            audioFmt?.language?.takeIf { it.isNotBlank() && it != "und" },
            audioCodec,
            audioCh,
        ).joinToString(" · ").ifBlank { "—" }
        hide?.cancel()
        infoVisible = true
        railIndex = 3
        hud = false
        panel.details(listOf(
            tr("المصدر", "Source") to "${format?.width ?: 0} × ${format?.height ?: 0}$fps$mbps",
            tr("اللون والترميز", "Color & Codec") to "$sourceColor$bitDepth$codecTag",
            tr("التشغيل الفعلي", "Output") to (decoderName?.let { "$path · $it" } ?: path),
            "Dolby Vision" to (tr("دعم الشاشة", "Display support") + " · " + capability),
            tr("الصوت", "Audio") to audioText,
            tr("البث", "Streaming") to tr("بث مباشر أصلي · لا إعادة ترميز", "Direct Play · No transcoding"),
            tr("التخزين المؤقت", "Buffered") to tvTime(exo.totalBufferedDuration)
        ))
    }

    private fun fontName() = listOf("Sans", "Serif", "Bold", customName, "Noto Arabic", "Noto Bold")[look.font]
    private fun toneName() = (if (arabic) listOf("أبيض", "أبيض دافئ", "أصفر سينمائي")
        else listOf("White", "Warm white", "Cinema yellow"))[tone.coerceIn(0, 2)]
    private val options = listOf(
        TvCommand.SMALLER to TvCommand.BIGGER, TvCommand.LOWER to TvCommand.HIGHER,
        TvCommand.DIMMER to TvCommand.LIGHTER, TvCommand.TONE to TvCommand.TONE,
        TvCommand.FONT to TvCommand.FONT, TvCommand.EARLIER to TvCommand.LATER,
        TvCommand.CAPTIONS to TvCommand.CAPTIONS, TvCommand.THINNER to TvCommand.THICKER,
        TvCommand.BOX to TvCommand.BOX, TvCommand.SHADOW to TvCommand.SHADOW,
        TvCommand.RESET to TvCommand.RESET,
    )
    private fun outlineName() = (if (arabic) listOf("0 · بلا حدود", "1 · رفيعة جدًا", "2 · رفيعة", "3 · متوسطة", "4 · سميكة", "5 · عريضة", "6 · عريضة جدًا")
        else listOf("0 · Off", "1 · Hairline", "2 · Thin", "3 · Medium", "4 · Thick", "5 · Wide", "6 · Extra wide"))[look.outline]
    private fun shadowName() = (if (arabic) listOf("0 · بلا ظل", "1 · خفيف", "2 · متوسط", "3 · قوي")
        else listOf("0 · Off", "1 · Soft", "2 · Medium", "3 · Strong"))[look.shadow]
    private fun displayMenu() {
        val names = if (arabic) listOf("الحجم", "الارتفاع", "السطوع", "لون النص", "الخط", "التوقيت", "إظهار الترجمة", "الحدود", "الخلفية", "الظل", "إعادة ضبط")
            else listOf("Size", "Position", "Brightness", "Text color", "Font", "Delay", "Show captions", "Outline", "Background", "Shadow", "Reset")
        val delayText = if (embedded) "—" else tvIsolate("${offset / 1000.0} ") + tr("ث", "s")
        val values = listOf(
            tvIsolate("${(look.size * 100 + 23) / 46}%"),
            tvIsolate("${look.bottom}%"),
            tvIsolate("${look.light}%"),
            toneName(),
            fontName(),
            delayText,
            if (captions) tr("نعم", "On") else tr("لا", "Off"),
            tvIsolate(outlineName()),
            if (look.box == 0) tr("شفافة", "Clear") else tvIsolate("${look.box * 25}%"),
            tvIsolate(shadowName()),
            "OK",
        )
        hide?.cancel()
        panel.choices(tr("الترجمة", "Subtitles"), names, menu, values)
    }

    private fun command(cmd: TvCommand) {
        if (confirmEnd) { confirmEnd = false; closeTransport() }
        val exo = player ?: return
        if (waitingForPlay) {
            if (cmd == TvCommand.TOGGLE) play(episode)
            return
        }
        if (cmd == TvCommand.EARLIER || cmd == TvCommand.LATER || cmd == TvCommand.RESET || cmd == TvCommand.CAPTIONS) syncRequest = 0
        if (cmd != TvCommand.INFO) infoVisible = false
        when (cmd) {
            TvCommand.EPISODE, TvCommand.AUDIO -> {
                returnMenu = menu
                menu = -1
                hud = false
                rail = false
                railIndex = if (cmd == TvCommand.AUDIO) 2 else 4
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
            TvCommand.CAPTIONS -> if (selectedText >= 0) captions = !captions else if (externalNames().isNotEmpty()) selectText(0) else { openText(); return }
            TvCommand.LATER -> if (!embedded) offset = minOf(offset + 100, 60000)
            TvCommand.EARLIER -> if (!embedded) offset = maxOf(offset - 100, -60000)
            TvCommand.RETRY -> play(episode)
            TvCommand.INFO -> { technicalInfo(); return }
            TvCommand.TONE -> {
                tone = (tone + 1) % 3
                prefs.edit().putInt("tone", tone).apply()
                style()
            }
            else -> {
                if (cmd == TvCommand.RESET) { offset = 0; captions = selectedText >= 0; tone = 0 }
                look = if (cmd == TvCommand.FONT) {
                    val fonts = if (customFont == null) listOf(0, 2, 4, 5, 1) else listOf(0, 2, 4, 5, 1, 3)
                    look.copy(font = fonts[(fonts.indexOf(look.font) + 1) % fonts.size])
                }
                    else look.change(cmd)
                prefs.edit().putInt("size", look.size).putInt("bottom", look.bottom)
                    .putInt("light", look.light).putInt("outline", look.outline)
                    .putInt("box", look.box).putInt("shadow", look.shadow).putInt("tone", tone)
                    .also { if (look.font != 3) it.putInt("font", look.font) }.apply()
                style()
            }
        }
        when {
            menu >= 0 -> displayMenu()
            cmd == TvCommand.NEXT || cmd == TvCommand.PREVIOUS -> Unit
            cmd == TvCommand.TOGGLE || cmd == TvCommand.FORWARD || cmd == TvCommand.BACKWARD -> transport()
            else -> show(summary().substringAfter('\n').substringAfter('\n'))
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val ok = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_BUTTON_A
        accept?.let { pending ->
            if (ok || keyCode == KeyEvent.KEYCODE_BACK) { pending.complete(ok); return true }
        }
        if (event.repeatCount > 0 && (ok || keyCode == KeyEvent.KEYCODE_BACK)) return true
        if (confirmEnd) {
            when {
                keyCode == KeyEvent.KEYCODE_BACK || (ok && !endSelected) -> { confirmEnd = false; transport() }
                ok -> { confirmEnd = false; link?.close() }
                keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    endSelected = (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) != arabic
                    panel.confirmEnd(endSelected)
                }
            }
            return true
        }
        if (queue == null && link != null && keyCode == KeyEvent.KEYCODE_BACK) {
            runCatching { link?.close() }
            return true
        }
        if (queue == null && link == null) {
            val actionCount = if (identity.hasTrusted()) 2 else 1
            when {
                keyCode == KeyEvent.KEYCODE_MENU -> {
                    identity.forget()
                    lobbyFocus = -1
                    showLobby(tr("تم نسيان الأجهزة المحفوظة", "Saved devices forgotten"))
                    return true
                }
                keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> {
                    lobbyFocus = if (lobbyFocus < 0) 0 else -1
                    showLobby()
                    return true
                }
                keyCode == KeyEvent.KEYCODE_DPAD_UP && lobbyFocus >= 0 -> {
                    lobbyFocus = -1
                    showLobby()
                    return true
                }
                lobbyFocus >= 0 && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) -> {
                    val step = if ((keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) != arabic) 1 else -1
                    lobbyFocus = (lobbyFocus + step + actionCount) % actionCount
                    showLobby()
                    return true
                }
                lobbyFocus == 0 && ok -> {
                    startActivity(android.content.Intent(this, com.nuvio.app.MainActivity::class.java)
                        .putExtra(com.nuvio.app.EXTRA_OPEN_FULL_APP, true))
                    finish()
                    return true
                }
                lobbyFocus == 1 && ok -> {
                    identity.forget()
                    lobbyFocus = -1
                    showLobby(tr("تم نسيان الأجهزة المحفوظة", "Saved devices forgotten"))
                    return true
                }
            }
        }
        if (queue == null) return super.onKeyDown(keyCode, event)
        if (event.repeatCount > 0 && keyCode == KeyEvent.KEYCODE_BACK) return true
        if (holdingReconnect) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                reconnectHoldJob?.cancel()
                holdingReconnect = false
                resetSession()
                showLobby("")
            }
            return true
        }
        if (waitingForPlay) {
            when {
                ok || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> play(episode)
                keyCode == KeyEvent.KEYCODE_BACK -> link?.close()
                else -> return super.onKeyDown(keyCode, event)
            }
            return true
        }
        if (infoVisible) {
            infoVisible = false
            if (ok || keyCode == KeyEvent.KEYCODE_BACK) {
                panel.visibility = View.GONE
                return true
            }
            closeTransport()
        }
        picker?.let { type ->
            when (if (ok) KeyEvent.KEYCODE_DPAD_CENTER else keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> choice--
                KeyEvent.KEYCODE_DPAD_DOWN -> choice++
                KeyEvent.KEYCODE_DPAD_LEFT -> choice -= 5
                KeyEvent.KEYCODE_DPAD_RIGHT -> choice += 5
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    picker = null
                    if (!ok) {
                        panel.visibility = View.GONE
                        return true
                    }
                    if (type == TvCommand.CAPTIONS && choice == 0) {
                        menu = 0
                        displayMenu()
                        return true
                    }
                    if (type == TvCommand.CAPTIONS && choice in 2 until firstTrack) {
                        when {
                            selectedText !in externalNames().indices || !captions || embedded ->
                                show(tr("اختر ملف ترجمة أولًا", "Select an external subtitle first"))
                            choice == 2 && syncRequest > 0 -> { syncRequest = 0; panel.visibility = View.GONE }
                            else -> {
                                syncMode = choice - 2
                                syncRequest = ++syncCounter
                                show(tr("جارٍ ضبط التوقيت على جهاز الإرسال…", "Checking timing on sender…"))
                            }
                        }
                        return true
                    }
                    if (type == TvCommand.CAPTIONS) selectText(if (choice == 1) -1 else choice - firstTrack)
                    if (type == TvCommand.EPISODE && choice != episode) {
                        play(choice)
                    } else {
                        if (type == TvCommand.AUDIO) selectAudio(choice)
                        if (returnMenu >= 0) { menu = returnMenu; displayMenu() }
                        else panel.visibility = View.GONE
                    }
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
                    menu = -1
                    panel.visibility = View.GONE
                    return true
                }
                else -> return super.onKeyDown(keyCode, event)
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) displayMenu()
            return true
        }
        if (rail && operateControls(keyCode, ok)) return true
        if (seekPreview != null) {
            when {
                ok -> {
                    commitSeek()
                    return true
                }
                keyCode == KeyEvent.KEYCODE_BACK -> { closeTransport(); return true }
                keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> return true
            }
        }
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> openControls(0)
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val exo = player ?: return true
                if (exo.isCurrentMediaItemSeekable) {
                    seekPreview = tvSeekTarget(seekPreview ?: exo.currentPosition, exo.duration,
                        keyCode == KeyEvent.KEYCODE_DPAD_RIGHT, event.repeatCount)
                    seekJob?.cancel()
                    seekJob = scope.launch {
                        delay(550)
                        commitSeek()
                    }
                }
                transport()
            }
            KeyEvent.KEYCODE_MENU -> command(TvCommand.EPISODE)
            KeyEvent.KEYCODE_CAPTIONS -> openText()
            KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> command(TvCommand.AUDIO)
            KeyEvent.KEYCODE_MEDIA_NEXT -> command(TvCommand.NEXT)
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> command(TvCommand.PREVIOUS)
            KeyEvent.KEYCODE_MEDIA_PLAY -> { player?.play(); transport() }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { player?.pause(); transport() }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_NUMPAD_ENTER -> command(TvCommand.TOGGLE)
            KeyEvent.KEYCODE_BACK -> if (hud) closeTransport() else {
                hide?.cancel()
                confirmEnd = true
                endSelected = false
                panel.confirmEnd(false)
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    private fun resetSession() {
        hide?.cancel()
        seekJob?.cancel()
        accept = null
        queue = null
        waitingForPlay = false
        decoderName = null
        picker = null
        manualAudio = null
        confirmEnd = false
        autoText = false
        seekPreview = null
        infoVisible = false
        hud = false
        rail = false
        returnMenu = -1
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
        reconnectHoldJob?.cancel()
        holdingReconnect = false
        reAdvertiseJob?.cancel()
        seekJob?.cancel()
        netCallback?.let { cb ->
            runCatching { getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        }
        netCallback = null
        serverPort = 0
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
