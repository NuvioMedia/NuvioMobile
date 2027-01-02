package com.nuvio.app.features.player

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.*
import android.widget.FrameLayout
import android.widget.TextView
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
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
    private val videoHost by lazy { FrameLayout(this) }
    private val caption by lazy { TvCaption(this) }
    private var customFont: Typeface? = null
    private var customName = ""
    private var picker: TvCommand? = null
    private var choice = 0
    private val panel by lazy { TvOverlay(this, arabic) }
    private val prefs by lazy { getSharedPreferences("tv-look", MODE_PRIVATE) }
    private val savedFontsDir by lazy { File(filesDir, "tv-fonts") }
    private val nsd by lazy { getSystemService(NsdManager::class.java) }
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    private var scope = MainScope()
    private var engine: TvPlaybackEngine? = null
    private var registration: NsdManager.RegistrationListener? = null
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var link: Socket? = null
    private var accept: CompletableDeferred<Boolean>? = null
    private val wsStateWake = Channel<Unit>(Channel.CONFLATED)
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
    private var manualAudio: TvAudioPreference? = null
    private var seekPreview: Long? = null
    private var quickSeek = false
    private var seekOrigin = 0L
    private var lastSeekKey = -1
    private var lastSeekTime = 0L
    private var hud = false
    private var rail = false
    private var railIndex = 0
    private var infoVisible = false
    private var returnMenu = -1
    private var engineMode = TvEnginePreference.AUTO
    private var mpvPreset = TvMpvPreset.AUTO
    private var switchingEngine = false
    private var engineSwitchJob: Job? = null
    private var previousEngineForFallback: TvEngineType? = null
    private var firstFrameRendered = false
    private var failedOnExo = false
    private var failedOnMpv = false
    private var needsCustomFont = false
    private val noto by lazy { runCatching { Typeface.createFromAsset(assets, "fonts/NotoSansArabic.ttf") }.getOrDefault(Typeface.SANS_SERIF) }
    private val notoBold by lazy {
        if (Build.VERSION.SDK_INT >= 28) Typeface.create(noto, 700, false) else Typeface.create(noto, Typeface.BOLD)
    }
    private val cairo by lazy { runCatching { Typeface.createFromAsset(assets, "fonts/Cairo.ttf") }.getOrDefault(noto) }
    private val cairoBold by lazy {
        if (Build.VERSION.SDK_INT >= 28) Typeface.create(cairo, 700, false) else Typeface.create(cairo, Typeface.BOLD)
    }
    private var waitingForPlay = false
    private var reconnectHoldJob: Job? = null
    private var holdingReconnect = false
    private var heldPosMs = 0L
    private var stoppedBySender = false
    private var device = "Nuvio • ${Build.MODEL.take(30)}"

    private fun showLobby(notice: String = "") {
        panel.lobby(
            device = device,
            notice = notice,
            canOpenFullApp = true,
            hasTrusted = identity.hasTrusted(),
            lobbyFocus = lobbyFocus,
            endpoint = if (serverPort > 0 && listener?.isClosed == false) runCatching {
                val cm = getSystemService(android.net.ConnectivityManager::class.java)
                val network = cm?.activeNetwork ?: return@runCatching null
                val address = cm.getLinkProperties(network)?.linkAddresses
                    ?.firstOrNull { it.address.isTvLanAddress() }?.address ?: return@runCatching null
                "${address.hostAddress}:$serverPort"
            }.getOrNull() else null,
        )
    }

    private fun loadSavedCustomFont() {
        val hash = prefs.getString("customFontHash", null)?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return
        val name = prefs.getString("customFontName", "").orEmpty()
        val file = File(savedFontsDir, "$hash.ttf")
        if (!file.isFile) return
        val face = runCatching {
            if (Build.VERSION.SDK_INT >= 26) Typeface.Builder(file).build() else Typeface.createFromFile(file)
        }.getOrNull() ?: return
        customFont = face
        customName = name
    }

    @Suppress("DEPRECATION")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        root.setBackgroundColor(Color.BLACK)
        root.addView(videoHost, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        caption.gravity = Gravity.CENTER
        caption.visibility = View.INVISIBLE
        caption.setPadding(24, 8, 24, 8)
        root.addView(caption, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        root.addView(panel, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        loadSavedCustomFont()
        look = TvLook(
            size = prefs.getInt("size", 46),
            bottom = prefs.getInt("bottom", 9),
            light = prefs.getInt("light", 65),
            font = prefs.getInt("font", 0).coerceIn(0, 7).let { if (it == 3 && customFont == null) 0 else it },
            outline = prefs.getInt("outline", 2),
            box = prefs.getInt("box", 0),
            shadow = prefs.getInt("shadow", 1),
        )
        tone = prefs.getInt("tone", 0).coerceIn(0, 2)
        engineMode = TvEnginePreference.fromMode(prefs.getInt("engineMode", 0))
        mpvPreset = TvMpvPreset.fromCode(prefs.getInt("mpvPreset", 0))
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            style()
            (engine as? TvExoEngine)?.fitSurface()
        }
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

    private fun showSeek(target: Long, from: Long) {
        if (confirmEnd || picker != null || menu >= 0 || infoVisible || waitingForPlay) return
        val active = engine ?: return
        hide?.cancel()
        rail = false
        hud = true
        quickSeek = true
        panel.playback("", "", from, active.durationMs, preview = target,
            buffered = active.currentPositionMs + active.bufferedDurationMs)
        style()
        if (seekPreview == null) hide = scope.launch {
            delay(1500)
            if (quickSeek && hud) closeTransport()
        }
    }

    private fun directSeek(target: Long) {
        val active = engine ?: return
        if (!active.isSeekable) return
        val from = active.currentPositionMs
        val to = target.coerceIn(0L, active.durationMs.takeIf { it > 0 } ?: 604800000L)
        seekJob?.cancel()
        seekPreview = null
        active.seekTo(to)
        showSeek(to, from)
    }

    private fun transport() {
        wsStateWake.trySend(Unit)
        if (confirmEnd || picker != null || menu >= 0 || infoVisible || waitingForPlay) return
        if (seekPreview != null) { seekJob?.cancel(); seekPreview = null }
        val active = engine ?: return
        val title = queue?.episodes?.getOrNull(episode)?.title ?: return
        hide?.cancel()
        hud = true
        quickSeek = false
        style()
        hide = scope.launch {
            var elapsed = 0
            while (isActive && hud) {
                val state = when {
                    seekPreview != null -> tr("اختيار الموضع", "Seek")
                    active.errorCodeName != null -> tr("تعذّر التشغيل", "Playback error")
                    active.isBuffering -> tr("جارٍ التحميل", "Buffering")
                    active.isPlaying -> tr("قيد التشغيل", "Playing")
                    else -> tr("متوقف مؤقتًا", "Paused")
                }
                panel.playback(
                    title,
                    state,
                    active.currentPositionMs,
                    active.durationMs,
                    !active.playWhenReady,
                    seekPreview,
                    if (rail) railIndex else -1,
                    (queue?.episodes?.size ?: 0) > 1,
                    active.currentPositionMs + active.bufferedDurationMs,
                )
                delay(1000)
                if (++elapsed >= 4 && active.isPlaying && !rail && seekPreview == null) break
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
        engine?.seekTo(target)
        showSeek(target, seekOrigin)
    }

    private fun openControls(index: Int) {
        rail = true
        railIndex = index
        transport()
    }

    private fun operateControls(key: Int, ok: Boolean): Boolean {
        val count = if ((queue?.episodes?.size ?: 0) > 1) 6 else 5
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
                    4 -> {
                        picker = TvCommand.SWITCH_ENGINE
                        choice = engineMode.mode
                        displayPicker()
                    }
                    5 -> command(TvCommand.EPISODE)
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
                showLobby()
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
                            engine == null -> tr("تعذر بدء المشغل.", "Could not start player.")
                            else -> tr("انتهى الاتصال بجهاز الإرسال.", "Sender connection ended.")
                        }
                        android.util.Log.w("NuvioTV", "Session ended: ${failure.javaClass.simpleName}")
                    }
                    finally {
                        runCatching { socket.close() }
                        if (link === socket) {
                            link = null
                            val shouldHold = !stoppedBySender && engine != null && queue != null && !waitingForPlay
                            if (shouldHold) {
                                val wasFirstHold = !holdingReconnect
                                holdingReconnect = true
                                if (wasFirstHold) {
                                    heldPosMs = engine?.currentPositionMs ?: heldPosMs
                                    engine?.pause()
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
                runOnUiThread { if (registration === this && link == null) showLobby(tr("تعذّر الاكتشاف. استخدم الاتصال المباشر", "Discovery unavailable. Use direct connection.")) }
            }
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) = Unit
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
        }
        registration = callback
        val service = NsdServiceInfo().also {
            it.serviceName = "Nuvio • ${Build.MODEL.take(30)}"
            it.serviceType = ReceiverServiceType
            it.setAttribute("controls", "2")
            it.setAttribute("queue4", "1")
            it.setAttribute("subs1", "1")
            it.setAttribute("sync1", "1")
            it.setAttribute("ux2", "1")
            it.setAttribute("replace1", "1")
            it.setAttribute("adjust1", "1")
            it.setAttribute("ws1", "1")
            if (keys != null) it.setAttribute("remember", "1")
            it.port = port
        }
        try {
            nsd.registerService(service, NsdManager.PROTOCOL_DNS_SD, callback)
        } catch (_: RuntimeException) {
            registration = null
            if (link == null) showLobby(tr("استخدم الاتصال المباشر", "Use direct connection"))
        }
    }

    @Suppress("DEPRECATION")
    private fun displaySupportsDv(): Boolean = if (Build.VERSION.SDK_INT >= 24) {
        windowManager.defaultDisplay.hdrCapabilities?.supportedHdrTypes
            ?.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) == true
    } else false

    private var engineGeneration = 0L
    private var pendingText: TvEmbeddedTextOption? = null

    private fun detectedProfile(): TvMediaProfile {
        val selected = if (embedded) embeddedChoices().getOrNull(selectedText - externalNames().size) else null
        return engine?.telemetry()?.mediaProfile(selected, failedOnExo, failedOnMpv) ?: TvMediaProfile()
    }

    private fun createEngine(type: TvEngineType): TvPlaybackEngine {
        val generation = ++engineGeneration
        val callbacks = object : TvPlaybackCallbacks {
            override fun onStateChanged() {
                if (generation != engineGeneration) return
                wsStateWake.trySend(Unit)
                updateCue()
            }

            override fun onTracksChanged() {
                if (generation != engineGeneration) return
                wsStateWake.trySend(Unit)
                if (autoText && engine?.embeddedTextTracks().orEmpty().isNotEmpty()) restoreEmbedded()
                if (picker == TvCommand.CAPTIONS) displayPicker()
            }

            override fun onVideoSizeChanged(width: Int, height: Int, pixelRatio: Float) = Unit

            override fun onCueTextChanged(text: String) {
                if (generation == engineGeneration && embedded) updateCue()
            }

            override fun onFirstFrameRendered() {
                if (generation != engineGeneration) return
                retries = 0
                firstFrameRendered = true
                wsStateWake.trySend(Unit)
                switchingEngine = false
                previousEngineForFallback = null
                if (engineMode == TvEnginePreference.AUTO && engine?.type == TvEngineType.EXO &&
                    !failedOnMpv && embedded && detectedProfile().hasComplexAss) {
                    switchEngine(TvEngineType.MPV)
                }
            }

            override fun onEnded() {
                if (generation != engineGeneration) return
                if (episode < (queue?.episodes?.lastIndex ?: 0)) play(episode + 1)
                else show(tr("انتهى العرض · رجوع لإنهاء الجلسة", "Finished · Back to disconnect"), true)
            }

            override fun onError(codeName: String, recoverable: Boolean) {
                if (generation != engineGeneration) return
                val activeType = engine?.type ?: return
                if (!firstFrameRendered) {
                    if (activeType == TvEngineType.EXO) failedOnExo = true else failedOnMpv = true
                    val revert = previousEngineForFallback
                    if (revert != null && revert != activeType &&
                        !(if (revert == TvEngineType.EXO) failedOnExo else failedOnMpv)) {
                        previousEngineForFallback = null
                        switchingEngine = false
                        switchEngine(revert, showNotice = false)
                        return
                    }
                    if (engineMode == TvEnginePreference.AUTO) {
                        if (activeType == TvEngineType.EXO && !failedOnMpv) {
                            failedOnExo = true
                            switchingEngine = false
                            switchEngine(TvEngineType.MPV, showNotice = true)
                            return
                        } else if (activeType == TvEngineType.MPV && !failedOnExo) {
                            failedOnMpv = true
                            switchingEngine = false
                            switchEngine(TvEngineType.EXO, showNotice = true)
                            return
                        }
                    }
                }
                if (recoverable && retries < 3 && activeType == TvEngineType.EXO) {
                    retries++
                    val url = queue?.episodes?.getOrNull(episode)?.let { item ->
                        link?.inetAddress?.let { queue?.url(it, item.video) }
                    }
                    val pos = engine?.currentPositionMs ?: 0L
                    if (url != null) {
                        retry = scope.launch {
                            delay(1500L * retries)
                            val player = engine ?: return@launch
                            if (captions && embedded) {
                                pendingText = embeddedChoices().getOrNull(selectedText - externalNames().size)
                                autoText = pendingText != null
                            }
                            player.prepare(url, pos, manualAudio ?: queue?.audio ?: TvAudioPreference(), player.playWhenReady)
                        }
                        return
                    }
                }
                if (engineMode == TvEnginePreference.AUTO && activeType == TvEngineType.EXO && !failedOnMpv) {
                    failedOnExo = true
                    switchingEngine = false
                    switchEngine(TvEngineType.MPV, showNotice = true)
                    return
                }
                switchingEngine = false
                show(codeName + tr(" · اضغط موافق للمحاولة", " · Press OK to retry"), true)
            }
        }
        if (type == TvEngineType.MPV) {
            try {
                return TvMpvEngine(this, videoHost, windowManager, mpvPreset, callbacks, scope, arabic)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: LinkageError) {
                failedOnMpv = true
            } catch (_: Exception) {
                failedOnMpv = true
            }
            show(tr("تعذّر بدء MPV، جارٍ استخدام ExoPlayer", "MPV unavailable, using ExoPlayer"))
        }
        return TvExoEngine(this, videoHost, client, windowManager, callbacks, arabic)
    }

    private fun switchEngine(targetType: TvEngineType, showNotice: Boolean = true, retryPlayback: Boolean = false) {
        val list = queue ?: return
        val peer = link?.inetAddress ?: return
        val item = list.episodes.getOrNull(episode) ?: return
        val reload = targetType == TvEngineType.MPV && (engine as? TvMpvEngine)?.preset != mpvPreset
        if (switchingEngine || (engine?.type == targetType && !reload && !retryPlayback)) return
        retry?.cancel()
        subtitleJob?.cancel()
        val restoreTrack = if (!captions) null else pendingText ?: if (embedded) embeddedChoices().getOrNull(selectedText - externalNames().size) else null
        val prevEngine = engine
        seekJob?.cancel()
        seekPreview = null
        val snap = TvPlaybackSnapshot(
            episodeIndex = episode,
            positionMs = prevEngine?.currentPositionMs ?: 0L,
            isPlaying = retryPlayback || prevEngine?.playWhenReady != false,
            audioLanguage = prevEngine?.audioTracks()?.firstOrNull { it.selected }?.sound?.language,
            audioLabel = prevEngine?.audioTracks()?.firstOrNull { it.selected }?.sound?.label,
            subtitleTrack = if (captions) selectedText else -1,
            subtitleDelayMs = offset,
        )
        previousEngineForFallback = prevEngine?.type
        switchingEngine = true
        firstFrameRendered = false
        if (showNotice) {
            show(tr(
                "جارٍ التبديل إلى ${if (targetType == TvEngineType.MPV) "MPV" else "ExoPlayer"}…",
                "Switching to ${if (targetType == TvEngineType.MPV) "MPV" else "ExoPlayer"}…",
            ))
        }
        engineSwitchJob?.cancel()
        engineSwitchJob = scope.launch {
            try {
                engineGeneration++
                prevEngine?.release()
                engine = null
                delay(80L)
                if (!isActive || queue !== list) return@launch
                val next = createEngine(targetType)
                engine = next
                val audioPref = if (!snap.audioLanguage.isNullOrBlank() || !snap.audioLabel.isNullOrBlank()) {
                    TvAudioPreference(
                        languages = listOfNotNull(snap.audioLanguage?.takeIf { it.isNotBlank() }),
                        track = snap.audioLabel.orEmpty(),
                        language = snap.audioLanguage.orEmpty(),
                    )
                } else manualAudio ?: list.audio
                next.prepare(list.url(peer, item.video), snap.positionMs, audioPref, snap.isPlaying)
                if (snap.subtitleTrack >= 0) textDelays[snap.subtitleTrack] = snap.subtitleDelayMs
                if (restoreTrack != null) {
                    pendingText = restoreTrack
                    autoText = true
                    restoreEmbedded()
                } else {
                    selectText(snap.subtitleTrack)
                }
                offset = snap.subtitleDelayMs
                next.setSubtitleDelayMs(offset)
                transport()
            } finally {
                switchingEngine = false
            }
        }
    }

    private suspend fun session(socket: Socket) {
        val input = DataInputStream(socket.getInputStream().buffered())
        val output = DataOutputStream(socket.getOutputStream().buffered())
        var modern = false
        var extended = false
        var uxPeer = false
        var wsPeer = false
        var peerProof: TvPeer? = null
        val code = withContext(Dispatchers.IO) {
            socket.soTimeout = 5000
            val hello = input.readUTF()
            wsPeer = hello == QueueWsHello || hello == QueueWsPinHello
            uxPeer = wsPeer || hello == QueueUxHello || hello == QueueUxPinHello
            extended = uxPeer || hello == QueueHello || hello == QueuePinHello
            modern = extended || hello == ReceiverControlsHello || hello == RememberHello
            if (hello == RememberHello || hello == QueueHello || hello == QueueUxHello || hello == QueueWsHello) {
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
            // No queue bytes are legal before the receiver ACK. Detect a closed sender while
            // the PIN is visible so an abandoned attempt cannot occupy the only listener for 45s.
            val approved = try {
                withTimeoutOrNull(45000) {
                    withContext(Dispatchers.IO) {
                        socket.soTimeout = 350
                        while (!confirmation.isCompleted) {
                            ensureActive()
                            try {
                                input.read()
                                return@withContext false
                            } catch (_: java.net.SocketTimeoutException) {
                                // The sender is still waiting for the remote control.
                            }
                        }
                        confirmation.await()
                    }
                } == true
            } finally {
                accept = null
            }
            if (!approved) {
                withContext(Dispatchers.IO) { output.writeBoolean(false); output.flush() }
                return
            }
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
        needsCustomFont = false
        play(startEpisode, resumePositionMs.takeIf { it > 0L })
        val timer = scope.launch { while (isActive) { updateCue(); delay(if (engine?.isPlaying == true && captions) 32L else 100L) } }
        try {
            if (wsPeer) {
                runWebSocketSession(socket, input, output, modern, extended, uxPeer)
                return
            }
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
                    TvCommand.REPLACE, TvCommand.REPLACE_AT -> {
                        require(extended)
                        val replacement = withContext(Dispatchers.IO) { TvQueue.read(input, true) }
                        val start = if (action.type == TvCommand.REPLACE_AT) {
                            require(uxPeer && action.episode in replacement.episodes.indices)
                            action.episode
                        } else 0
                        queue = replacement
                        panel.accent(replacement.accent)
                        manualAudio = null
                        play(start, action.value.takeIf { it in 1L..604800000L })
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
                    TvCommand.SEEK_TO -> if (uxPeer && action.episode == episode && !waitingForPlay && !switchingEngine) {
                        directSeek(action.value)
                    }
                    TvCommand.SET_SIZE, TvCommand.SET_POSITION, TvCommand.SET_LIGHT, TvCommand.SET_DELAY -> {
                        if (uxPeer && action.episode == episode && !switchingEngine) {
                            when (action.type) {
                                TvCommand.SET_SIZE -> look = look.copy(size = action.value.coerceIn(22, 86).toInt())
                                TvCommand.SET_POSITION -> look = look.copy(bottom = action.value.coerceIn(1, 75).toInt())
                                TvCommand.SET_LIGHT -> look = look.copy(light = action.value.coerceIn(10, 100).toInt())
                                else -> if (action.index == selectedText && selectedText >= 0 && captions &&
                                    (!embedded || engine?.type == TvEngineType.MPV)) {
                                    syncRequest = 0
                                    offset = action.value.coerceIn(-60000, 60000).toInt()
                                    if (embedded) engine?.setSubtitleDelayMs(offset) else textDelays[selectedText] = offset
                                }
                            }
                            if (action.type != TvCommand.SET_DELAY) {
                                prefs.edit().putInt("size", look.size).putInt("bottom", look.bottom).putInt("light", look.light).apply()
                                style()
                            }
                            if (menu >= 0) displayMenu()
                        }
                    }
                    TvCommand.SUBTITLE_TRACK -> if (uxPeer && action.episode == episode) {
                        selectText(action.index)
                        if (picker == TvCommand.CAPTIONS) displayPicker()
                    }
                    TvCommand.SMART_SYNC -> if (uxPeer && smartAvailable && action.episode == episode &&
                        selectedText in externalNames().indices && captions && !embedded) {
                        syncMode = action.index.coerceIn(0, 3)
                        syncRequest = ++syncCounter
                        show(tr("جارٍ ضبط التوقيت على جهاز الإرسال…", "Checking timing on sender…"))
                    }
                    TvCommand.SWITCH_ENGINE -> if (uxPeer) {
                        setEngineMode(
                            TvEnginePreference.fromMode(action.index),
                            action.episode.takeIf { it in 0..3 }?.let { TvMpvPreset.fromCode(it) },
                            reportStatus = true,
                        )
                    }
                    TvCommand.FONT_CHECK -> {
                        require(modern)
                        val (hash, fontLabel) = withContext(Dispatchers.IO) {
                            input.readUTF().take(64) to input.readUTF().take(80).filterNot { it.isISOControl() }
                        }
                        val cachedFile = if (hash.matches(Regex("[a-f0-9]{64}"))) File(savedFontsDir, "$hash.ttf") else null
                        val loadedFace = if (cachedFile?.isFile == true) {
                            runCatching {
                                if (Build.VERSION.SDK_INT >= 26) Typeface.Builder(cachedFile).build()
                                else Typeface.createFromFile(cachedFile)
                            }.getOrNull()
                        } else null
                        if (loadedFace != null) {
                            customFont = loadedFace
                            customName = fontLabel
                            needsCustomFont = false
                            prefs.edit().putString("customFontHash", hash).putString("customFontName", fontLabel).putInt("font", 3).apply()
                            look = look.copy(font = 3)
                            style()
                        } else {
                            needsCustomFont = true
                        }
                    }
                    TvCommand.BUILTIN_FONT -> if (uxPeer) {
                        val idx = action.index.coerceIn(0, 7)
                        if (idx != 3 || customFont != null) {
                            look = look.copy(font = idx)
                            if (idx != 3) prefs.edit().putInt("font", idx).apply()
                            style()
                        }
                    }
                    TvCommand.CUSTOM_FONT -> {
                        require(modern)
                        val received = withContext(Dispatchers.IO) { receiveAndPersistFont(input) }
                        if (received != null) {
                            customFont = received.first
                            customName = received.second
                            needsCustomFont = false
                            look = look.copy(font = 3)
                            prefs.edit().putInt("font", 3).apply()
                            style()
                            show(tr("تم حفظ الخط: ", "Font saved: ") + customName)
                        } else {
                            needsCustomFont = false
                            show(tr("تعذّر استخدام الخط", "Unsupported font"))
                        }
                    }
                    else -> command(action.type)
                }
                val audio = if (modern) audioChoices().map { it.name } else emptyList()
                val request = syncRequest
                val textTrack = selectedText
                val mode = syncMode
                val smart = smartAvailable
                val activeEngine = engine
                val subNames = if (uxPeer) {
                    externalNames() + embeddedChoices().mapIndexed { n, t ->
                        tr("مدمجة", "Embedded") + " ${n + 1} · " + tvIsolate("${t.language} ${t.name}".trim())
                    }
                } else emptyList()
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
                    selectedSubtitleTrack = if (captions) selectedText else -1,
                    engineCode = (activeEngine?.type ?: TvEngineType.EXO).code,
                    engineMode = engineMode.mode,
                    mpvPreset = mpvPreset.code,
                    needsCustomFont = needsCustomFont,
                    bufferedMs = activeEngine?.bufferedDurationMs ?: 0L,
                    subtitleNames = subNames,
                    mediaBadges = activeEngine?.telemetry()?.mediaBadges().orEmpty(),
                    playbackReady = firstFrameRendered && activeEngine?.errorCodeName == null,
                ) else null
                val status = summary()
                val index = episode
                val position = activeEngine?.currentPositionMs ?: 0L
                val duration = activeEngine?.durationMs ?: 0L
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
        seekJob?.cancel()
        seekPreview = null
        subtitleJob?.cancel()
        engineSwitchJob?.cancel()
        retries = 0
        pendingText = null
        failedOnExo = false
        failedOnMpv = false
        previousEngineForFallback = null
        switchingEngine = false
        firstFrameRendered = false
        episode = index
        confirmEnd = false
        embedded = false
        autoText = false
        textDelays.clear()
        selectedText = -1
        syncRequest = 0
        captions = true
        hud = false
        quickSeek = false
        picker = null
        menu = -1
        rail = false
        railIndex = 0
        infoVisible = false
        seekPreview = null
        returnMenu = -1
        cues = TvCueTimeline(emptyList())
        offset = 0
        subtitleStatus = if (item.subtitle.isEmpty()) tr("بلا ملف ترجمة", "No subtitle file") else "…"
        caption.text = ""
        caption.visibility = View.INVISIBLE

        val desiredType = TvEngineSelector.selectEngine(
            TvMediaProfile(),
            TvDeviceCapabilities(supportsDolbyVision = displaySupportsDv()),
            engineMode,
        ) ?: TvEngineType.EXO

        val active = if (engine?.type == desiredType && engine != null) {
            engine!!
        } else {
            engine?.release()
            createEngine(desiredType).also { engine = it }
        }

        val startPos = (startPositionMs ?: item.resume).coerceAtLeast(0L)
        active.prepare(list.url(peer, item.video), startPos, manualAudio ?: list.audio, true)
        transport()
        val tracks = item.tracks
        autoText = tracks != null && (tracks.embeddedLanguage.isNotBlank() || tracks.embeddedName.isNotBlank())
        if (autoText) restoreEmbedded()
        else selectText(tracks?.selected ?: if (item.subtitle.isNotEmpty()) 0 else -1)
    }

    private fun embeddedChoices(): List<TvEmbeddedTextOption> = engine?.embeddedTextTracks().orEmpty()

    private fun externalNames(): List<String> {
        val item = queue?.episodes?.getOrNull(episode) ?: return emptyList()
        return item.tracks?.names ?: listOf(item.subtitle).filter { it.isNotBlank() }
    }

    private fun restoreEmbedded() {
        val tracks = queue?.episodes?.getOrNull(episode)?.tracks
        if (pendingText == null && tracks == null) return
        val rows = embeddedChoices()
        if (rows.isEmpty()) return
        val language = pendingText?.language ?: tracks?.embeddedLanguage.orEmpty()
        val label = pendingText?.name ?: tracks?.embeddedName.orEmpty()
        val sameLanguage = rows.indices.filter { language.isNotBlank() && languageMatchesPreference(rows[it].language, language) }
        val exact = rows.indices.firstOrNull { label.isNotBlank() && rows[it].name == label &&
            (language.isBlank() || it in sameLanguage) }
        val idx = exact ?: sameLanguage.firstOrNull() ?: return
        selectText(externalNames().size + idx)
    }

    private fun selectText(index: Int) {
        val list = queue ?: return
        val item = list.episodes.getOrNull(episode) ?: return
        val peer = link?.inetAddress ?: return
        val active = engine ?: return
        val files = externalNames()
        val track = if (index >= files.size) embeddedChoices().getOrNull(index - files.size) ?: return else null
        pendingText = null
        autoText = false
        subtitleJob?.cancel()
        if (selectedText >= 0 && selectedText != index) textDelays[selectedText] = offset
        syncRequest = 0
        selectedText = index
        embedded = track != null
        captions = index >= 0
        offset = textDelays[index] ?: item.tracks?.takeIf { it.selected == index && index >= 0 }?.delayMs ?: 0
        cues = TvCueTimeline(emptyList())
        caption.text = ""
        caption.visibility = View.INVISIBLE
        if (track != null && engineMode == TvEnginePreference.AUTO && active.type == TvEngineType.EXO &&
            !failedOnMpv && firstFrameRendered && detectedProfile().hasComplexAss && !switchingEngine) {
            switchEngine(TvEngineType.MPV)
            return
        }
        active.selectEmbeddedText(track)
        if (track != null) active.setSubtitleDelayMs(offset)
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
                        val declared = body.contentLength()
                        require(declared == -1L || declared in 1L..10_485_760L)
                        val rawBytes = body.byteStream().use { input ->
                            val out = java.io.ByteArrayOutputStream()
                            val buf = ByteArray(8192)
                            var total = 0
                            while (true) {
                                val read = input.read(buf)
                                if (read < 0) break
                                total += read
                                require(total <= 10_485_760)
                                out.write(buf, 0, read)
                            }
                            require(total > 0)
                            out.toByteArray()
                        }
                        val parsed = PlayerSubtitleCueParser.parse(rawBytes.decodeToString(), "track.srt")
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
            6 -> cairo
            7 -> cairoBold
            else -> Typeface.SANS_SERIF
        }
        val scale = root.height / 1080f
        caption.outlinePx = look.outline * scale
        caption.setBackgroundColor(Color.argb((look.box * 255 + 2) / 4, 0, 0, 0))
        caption.setShadowLayer(4f * scale * look.shadow, 0f, 2f * scale * look.shadow, Color.BLACK)
        caption.invalidate()
        val params = caption.layoutParams as FrameLayout.LayoutParams
        val margin = captionInset()
        if (params.bottomMargin != margin) {
            val previous = params.bottomMargin
            params.bottomMargin = margin
            caption.layoutParams = params
            caption.animate().cancel()
            if (menu < 0 && caption.visibility == View.VISIBLE && previous > margin) {
                caption.translationY = (margin - previous).toFloat()
                caption.animate().translationY(0f).setDuration(160L).start()
            } else caption.translationY = 0f
        }
    }

    private fun captionInset() = tvCaptionInset(root.height, root.width, look.bottom, when {
        !hud -> null
        quickSeek -> 588
        else -> 492
    })

    private fun updateCue() {
        if (waitingForPlay) return
        if ((caption.layoutParams as FrameLayout.LayoutParams).bottomMargin != captionInset()) style()
        val editingStyle = when (options.getOrNull(menu)?.first) {
            null, TvCommand.EARLIER, TvCommand.CAPTIONS -> false
            else -> true
        }
        val besidePanel = picker != null || infoVisible
        val gap = root.width / 40
        val limit = if (besidePanel) {
            (root.width * (if (infoVisible) 0.39f else 0.52f)).toInt()
        } else (root.width - gap * 2).coerceAtLeast(0)
        if (limit > 0 && caption.maxWidth != limit) caption.maxWidth = limit
        val placement = caption.layoutParams as FrameLayout.LayoutParams
        val gravity = Gravity.BOTTOM or if (besidePanel) {
            if (arabic == (root.layoutDirection == View.LAYOUT_DIRECTION_RTL)) Gravity.END else Gravity.START
        } else Gravity.CENTER_HORIZONTAL
        if (placement.gravity != gravity || placement.leftMargin != gap || placement.rightMargin != gap) {
            placement.gravity = gravity
            placement.leftMargin = gap
            placement.rightMargin = gap
            caption.layoutParams = placement
        }
        val active = engine ?: return
        val dialogue = when {
            !captions -> ""
            embedded -> active.currentCueText()
            else -> cues.atPlayback(active.currentPositionMs, offset)
        }
        val value = if (editingStyle && dialogue.isBlank() && !embedded) {
            "مثال للترجمة العربية\nعلى شاشة التلفزيون"
        } else dialogue
        if (!android.text.TextUtils.equals(caption.text, value)) {
            caption.textDirection = if (needsArabicDirection(value)) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_FIRST_STRONG_LTR
            caption.text = value
            caption.visibility = if (value.isEmpty()) View.INVISIBLE else View.VISIBLE
        }
    }

    private fun receiveAndPersistFont(input: DataInputStream): Pair<Typeface, String>? {
        val name = input.readUTF().take(80).filterNot { it.isISOControl() }
        val size = input.readInt()
        require(size in 12..MaxSubtitleFontBytes)
        val bytes = ByteArray(size).also { input.readFully(it) }
        return persistFontBytes(name, bytes)
    }

    private fun persistFontBytes(rawName: String, bytes: ByteArray): Pair<Typeface, String>? {
        val name = rawName.take(80).filterNot { it.isISOControl() }
        if (bytes.size !in 12..MaxSubtitleFontBytes || !isSupportedSubtitleFont("font.ttf", bytes)) return null
        return runCatching {
            if (!savedFontsDir.isDirectory) savedFontsDir.mkdirs()
            val hash = tvFontFingerprint(bytes)
            val target = File(savedFontsDir, "$hash.ttf")
            val tmp = File(savedFontsDir, "$hash.ttf.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.delete()
                check(tmp.renameTo(target))
            }
            // Keep at most 5 saved custom fonts on TV storage
            savedFontsDir.listFiles { f -> f.isFile && f.extension == "ttf" }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(5)
                ?.forEach { it.delete() }
            val face = if (Build.VERSION.SDK_INT >= 26) Typeface.Builder(target).build() else Typeface.createFromFile(target)
            prefs.edit().putString("customFontHash", hash).putString("customFontName", name).apply()
            face?.let { it to name }
        }.getOrNull()
    }

    private fun snapshotWsState(modern: Boolean, uxPeer: Boolean): TvWsState {
        val activeEngine = engine
        val audio = if (modern) audioChoices().map { it.name } else emptyList()
        val subNames = if (uxPeer) {
            externalNames() + embeddedChoices().mapIndexed { n, t ->
                tr("مدمجة", "Embedded") + " ${n + 1} · " + tvIsolate("${t.language} ${t.name}".trim())
            }
        } else emptyList()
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
            selectedSubtitleTrack = if (captions) selectedText else -1,
            engineCode = (activeEngine?.type ?: TvEngineType.EXO).code,
            engineMode = engineMode.mode,
            mpvPreset = mpvPreset.code,
            needsCustomFont = needsCustomFont,
            bufferedMs = activeEngine?.bufferedDurationMs ?: 0L,
            subtitleNames = subNames,
            mediaBadges = activeEngine?.telemetry()?.mediaBadges().orEmpty(),
            playbackReady = firstFrameRendered && activeEngine?.errorCodeName == null,
        ) else null
        return TvWsState(
            report = summary(),
            isPlaying = activeEngine?.isPlaying == true,
            isBuffering = activeEngine?.isBuffering == true,
            hasError = activeEngine?.errorCodeName != null,
            waitingForPlay = waitingForPlay,
            episode = episode,
            positionMs = activeEngine?.currentPositionMs ?: 0L,
            durationMs = activeEngine?.durationMs ?: 0L,
            audio = audio,
            syncId = syncRequest,
            syncTrack = selectedText,
            syncMode = syncMode,
            subtitle = uxState,
        )
    }

    private suspend fun runWebSocketSession(
        socket: Socket,
        input: DataInputStream,
        output: DataOutputStream,
        modern: Boolean,
        extended: Boolean,
        uxPeer: Boolean,
    ) = coroutineScope {
        socket.soTimeout = TvWsReadTimeoutMs
        val ws = TvWebSocketChannel(input, output, isClient = false)
        val pusher = launch {
            while (isActive) {
                val stateJson = snapshotWsState(modern, uxPeer).toJson()
                withContext(Dispatchers.IO) { ws.sendText(stateJson) }
                withTimeoutOrNull(800L) { wsStateWake.receive() }
            }
        }
        val pinger = launch(Dispatchers.IO) {
            while (isActive) {
                delay(TvWsPingIntervalMs)
                ws.sendPing()
            }
        }
        try {
            while (isActive) {
                val frame = withContext(Dispatchers.IO) { ws.readTextMessage() } ?: break
                val cmd = TvWsCommand.fromJson(frame) ?: continue
                val action = cmd.action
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
                        withContext(Dispatchers.IO) { ws.sendClose() }
                        return@coroutineScope
                    }
                    TvCommand.REPLACE, TvCommand.REPLACE_AT -> {
                        require(extended)
                        val replacement = requireNotNull(cmd.queue)
                        val start = if (action.type == TvCommand.REPLACE_AT) {
                            require(uxPeer && action.episode in replacement.episodes.indices)
                            action.episode
                        } else 0
                        queue = replacement
                        panel.accent(replacement.accent)
                        manualAudio = null
                        play(start, action.value.takeIf { it in 1L..604800000L })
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
                    TvCommand.SEEK_TO -> if (uxPeer && action.episode == episode && !waitingForPlay && !switchingEngine) {
                        directSeek(action.value)
                    }
                    TvCommand.SET_SIZE, TvCommand.SET_POSITION, TvCommand.SET_LIGHT, TvCommand.SET_DELAY -> {
                        if (uxPeer && action.episode == episode && !switchingEngine) {
                            when (action.type) {
                                TvCommand.SET_SIZE -> look = look.copy(size = action.value.coerceIn(22, 86).toInt())
                                TvCommand.SET_POSITION -> look = look.copy(bottom = action.value.coerceIn(1, 75).toInt())
                                TvCommand.SET_LIGHT -> look = look.copy(light = action.value.coerceIn(10, 100).toInt())
                                else -> if (action.index == selectedText && selectedText >= 0 && captions &&
                                    (!embedded || engine?.type == TvEngineType.MPV)) {
                                    syncRequest = 0
                                    offset = action.value.coerceIn(-60000, 60000).toInt()
                                    if (embedded) engine?.setSubtitleDelayMs(offset) else textDelays[selectedText] = offset
                                }
                            }
                            if (action.type != TvCommand.SET_DELAY) {
                                prefs.edit().putInt("size", look.size).putInt("bottom", look.bottom).putInt("light", look.light).apply()
                                style()
                            }
                            if (menu >= 0) displayMenu()
                        }
                    }
                    TvCommand.SUBTITLE_TRACK -> if (uxPeer && action.episode == episode) {
                        selectText(action.index)
                        if (picker == TvCommand.CAPTIONS) displayPicker()
                    }
                    TvCommand.SMART_SYNC -> if (uxPeer && smartAvailable && action.episode == episode &&
                        selectedText in externalNames().indices && captions && !embedded) {
                        syncMode = action.index.coerceIn(0, 3)
                        syncRequest = ++syncCounter
                        show(tr("جارٍ ضبط التوقيت على جهاز الإرسال…", "Checking timing on sender…"))
                    }
                    TvCommand.SWITCH_ENGINE -> if (uxPeer) {
                        setEngineMode(
                            TvEnginePreference.fromMode(action.index),
                            action.episode.takeIf { it in 0..3 }?.let { TvMpvPreset.fromCode(it) },
                            reportStatus = true,
                        )
                    }
                    TvCommand.FONT_CHECK -> {
                        require(modern)
                        val hash = cmd.fontHash.orEmpty()
                        val fontLabel = cmd.fontLabel.orEmpty()
                        val cachedFile = if (hash.matches(Regex("[a-f0-9]{64}"))) File(savedFontsDir, "$hash.ttf") else null
                        val loadedFace = if (cachedFile?.isFile == true) {
                            runCatching {
                                if (Build.VERSION.SDK_INT >= 26) Typeface.Builder(cachedFile).build()
                                else Typeface.createFromFile(cachedFile)
                            }.getOrNull()
                        } else null
                        if (loadedFace != null) {
                            customFont = loadedFace
                            customName = fontLabel
                            needsCustomFont = false
                            prefs.edit().putString("customFontHash", hash).putString("customFontName", fontLabel).putInt("font", 3).apply()
                            look = look.copy(font = 3)
                            style()
                        } else {
                            needsCustomFont = true
                        }
                    }
                    TvCommand.BUILTIN_FONT -> if (uxPeer) {
                        val idx = action.index.coerceIn(0, 7)
                        if (idx != 3 || customFont != null) {
                            look = look.copy(font = idx)
                            if (idx != 3) prefs.edit().putInt("font", idx).apply()
                            style()
                        }
                    }
                    TvCommand.CUSTOM_FONT -> {
                        require(modern)
                        val fontBytes = cmd.fontBytes
                        val received = if (fontBytes != null) {
                            withContext(Dispatchers.IO) { persistFontBytes(cmd.fontLabel.orEmpty(), fontBytes) }
                        } else null
                        if (received != null) {
                            customFont = received.first
                            customName = received.second
                            needsCustomFont = false
                            look = look.copy(font = 3)
                            prefs.edit().putInt("font", 3).apply()
                            style()
                            show(tr("تم حفظ الخط: ", "Font saved: ") + customName)
                        } else {
                            needsCustomFont = false
                            show(tr("تعذّر استخدام الخط", "Unsupported font"))
                        }
                    }
                    else -> command(action.type)
                }
                wsStateWake.trySend(Unit)
            }
        } finally {
            pusher.cancel()
            pinger.cancel()
        }
    }

    private fun audioChoices(): List<TvAudioOption> = engine?.audioTracks().orEmpty()

    private fun selectAudio(index: Int, manual: Boolean = true) {
        val selected = audioChoices().getOrNull(index) ?: return
        if (manual) {
            val sound = selected.sound
            manualAudio = TvAudioPreference(
                listOf(sound.language).filter { it.isNotBlank() },
                false,
                sound.label.take(160),
                sound.language.take(32),
            )
        }
        engine?.selectAudio(index)
    }

    private fun labels() = when (picker) {
        TvCommand.AUDIO -> audioChoices().map { it.name }
        TvCommand.SWITCH_ENGINE -> listOf(
            tr("تلقائي", "Automatic"),
            if (detectedProfile().dolbyVisionProfile == 7) tr("ExoPlayer · موصى به لـ DV7", "ExoPlayer · Recommended for DV7") else "ExoPlayer",
            "MPV",
        ).mapIndexed { index, name ->
            if (engineMode.mode == index) "✓  $name" else name
        }
        TvCommand.CAPTIONS -> run {
            val names = externalNames() + embeddedChoices().mapIndexed { n, t ->
                tr("مدمجة", "Embedded") + " ${n + 1} · " + tvIsolate("${t.language} ${t.name}".trim())
            }
            val sync = if (smartAvailable) listOf(
                if (syncRequest > 0) tr("إلغاء المزامنة…", "Cancel sync…") else tr("مزامنة ذكية", "Smart sync"),
                tr("مزامنة مع الصوت", "Sync with audio"),
                tr("مزامنة مع ترجمة أخرى", "Sync with subtitles"),
                tr("استعادة توقيت الأصل", "Restore original timing"),
            ) else emptyList()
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
        val heading = when (picker) {
            TvCommand.CAPTIONS -> tr("الترجمة", "Subtitles")
            TvCommand.AUDIO -> tr("الصوت", "Audio")
            TvCommand.SWITCH_ENGINE -> tr("محرك التشغيل", "Playback engine")
            else -> tr("الحلقات", "Episodes")
        }
        panel.choices(heading, rows, choice)
    }

    private fun summary(): String {
        val active = engine ?: return ""
        if (waitingForPlay) return "OK " + tr("لبدء العرض", "to start")
        val t = active.telemetry()
        val state = if (active.errorCodeName != null) active.errorCodeName else if (active.isPlaying) "▶" else "Ⅱ"
        val source = tvIsolate("${t.height}p ${t.colorSource}")
        val audioName = tvIsolate(listOfNotNull(t.audioLanguage.takeIf { it.isNotBlank() }, t.audioCodec.takeIf { it.isNotBlank() }).joinToString(" "))
        val sizeText = tvIsolate("${(look.size * 100 + 23) / 46}%")
        val boxText = tvIsolate("${look.box * 25}%")
        val effect = tr("الحدود", "Outline") + "  " + tvIsolate(outlineName()) + "   •   " +
            tr("الخلفية", "Box") + "  " + boxText + "   •   " + shadowName()
        return ("$state  " + tvIsolate(tvTime(active.currentPositionMs)) + "   ·   $subtitleStatus\n" +
            tr("المصدر", "Source") + "  $source   ·   " + tr("المفكّك", "Decoder") + "  " + tvIsolate(t.outputPath) + "   ·   $audioName\n" +
            tvIsolate(fontName()) + "   " + sizeText + "   " + tvIsolate("↑${look.bottom}%") + "   " +
            tvIsolate("☀ ${look.light}%") + "   " + tvIsolate("${offset}ms") + "\n" + effect).take(400)
    }

    private fun technicalInfo() {
        val active = engine ?: return
        hide?.cancel()
        infoVisible = true
        railIndex = 3
        hud = false
        hide = scope.launch {
            while (isActive && infoVisible && engine === active) {
                renderTechnicalInfo(active)
                delay(1000)
            }
        }
    }

    private fun renderTechnicalInfo(active: TvPlaybackEngine) {
        val t = active.telemetry()
        val fps = t.formatFps().takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        val mbps = t.formatMbps().takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        val bitDepth = t.bitDepth.takeIf { it > 0 }?.let { " · ${it}-bit" }.orEmpty()
        val codecTag = t.codecs.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        val capability = if (t.displayDolbyVision) tr("معلن", "Reported") else tr("غير معلن", "Not reported")
        val audioCh = when (t.audioChannels) {
            8 -> "7.1"
            6 -> "5.1"
            2 -> "2.0"
            else -> if (t.audioChannels > 0) "${t.audioChannels} ch" else null
        }
        val audioText = listOfNotNull(
            t.audioLanguage.takeIf { it.isNotBlank() },
            t.audioCodec.takeIf { it.isNotBlank() },
            audioCh,
        ).joinToString(" · ").ifBlank { "—" }
        panel.details(listOf(
            tr("المصدر", "Source") to "${t.width} × ${t.height}$fps$mbps",
            tr("اللون والترميز", "Color & Codec") to "${t.colorSource}$bitDepth$codecTag",
            tr("مسار فك الترميز", "Decoder path") to (t.decoderName.takeIf { it.isNotBlank() && it != t.outputPath }?.let { "${t.outputPath} · $it" } ?: t.outputPath),
            "Dolby Vision" to (tr("دعم الشاشة", "Display support") + " · " + capability),
            tr("الصوت", "Audio") to audioText,
            tr("البث", "Streaming") to if (t.engineType == TvEngineType.EXO) {
                tr("توقفات ${t.rebufferCount} · إطارات فائتة ${t.droppedVideoFrames}", "${t.rebufferCount} stalls · ${t.droppedVideoFrames} dropped frames")
            } else tr("بث مباشر أصلي", "Direct Play"),
            tr("التخزين المؤقت", "Buffer") to buildString {
                append(tvTime(t.bufferedMs))
                if (active.isBuffering) append(" · " + tr("انتظار البيانات", "Buffering"))
            },
        ))
    }

    private fun fontName() = listOf("Sans", "Serif", "Bold", customName.ifBlank { tr("مخصص", "Custom") }, "Noto Arabic", "Noto Bold", "Cairo", "Cairo Bold")[look.font.coerceIn(0, 7)]
    private fun toneName() = (if (arabic) listOf("أبيض", "أبيض دافئ", "أصفر سينمائي")
        else listOf("White", "Warm white", "Cinema yellow"))[tone.coerceIn(0, 2)]
    private fun setEngineMode(
        mode: TvEnginePreference,
        preset: TvMpvPreset? = null,
        reportStatus: Boolean = false,
    ) {
        val profile = detectedProfile()
        val desired = TvEngineSelector.selectEngine(
            profile, TvDeviceCapabilities(supportsDolbyVision = displaySupportsDv()), mode,
        ) ?: TvEngineType.EXO
        engineMode = mode
        if (preset != null) mpvPreset = preset
        prefs.edit().putInt("engineMode", mode.mode).putInt("mpvPreset", mpvPreset.code).apply()
        if (engine?.type != desired || (engine as? TvMpvEngine)?.preset?.let { it != mpvPreset } == true) {
            switchEngine(desired)
        } else if (reportStatus) show(summary())
    }

    private val options = listOf(
        TvCommand.SMALLER to TvCommand.BIGGER,
        TvCommand.LOWER to TvCommand.HIGHER,
        TvCommand.DIMMER to TvCommand.LIGHTER,
        TvCommand.TONE to TvCommand.TONE,
        TvCommand.FONT to TvCommand.FONT,
        TvCommand.EARLIER to TvCommand.LATER,
        TvCommand.CAPTIONS to TvCommand.CAPTIONS,
        TvCommand.THINNER to TvCommand.THICKER,
        TvCommand.BOX to TvCommand.BOX,
        TvCommand.SHADOW to TvCommand.SHADOW,
        TvCommand.RESET to TvCommand.RESET,
    )
    private fun outlineName() = (if (arabic) listOf("0 · بلا حدود", "1 · رفيعة جدًا", "2 · رفيعة", "3 · متوسطة", "4 · سميكة", "5 · عريضة", "6 · عريضة جدًا")
        else listOf("0 · Off", "1 · Hairline", "2 · Thin", "3 · Medium", "4 · Thick", "5 · Wide", "6 · Extra wide"))[look.outline]
    private fun shadowName() = (if (arabic) listOf("0 · بلا ظل", "1 · خفيف", "2 · متوسط", "3 · قوي")
        else listOf("0 · Off", "1 · Soft", "2 · Medium", "3 · Strong"))[look.shadow]

    private fun displayMenu() {
        val names = if (arabic) {
            listOf("الحجم", "الارتفاع", "السطوع", "لون النص", "الخط", "التوقيت", "إظهار الترجمة", "الحدود", "الخلفية", "الظل", "ضبط المظهر")
        } else {
            listOf("Size", "Position", "Brightness", "Text color", "Font", "Delay", "Show captions", "Outline", "Background", "Shadow", "Reset style")
        }
        val delayText = if (embedded && engine?.type == TvEngineType.EXO) "—" else tvIsolate("${offset / 1000.0} ") + tr("ث", "s")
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
        panel.subtitleSettings(tr("إعدادات الترجمة", "Subtitle settings"), names, menu, values, look.bottom)
    }

    private fun command(cmd: TvCommand) {
        if (confirmEnd) { confirmEnd = false; closeTransport() }
        val active = engine ?: return
        if (embedded && active.type == TvEngineType.EXO && (cmd == TvCommand.LATER || cmd == TvCommand.EARLIER)) return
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
                railIndex = if (cmd == TvCommand.AUDIO) 2 else 5
                picker = cmd
                choice = if (cmd == TvCommand.EPISODE) episode else audioChoices().indexOfFirst { it.selected }
                displayPicker()
                return
            }
            TvCommand.TOGGLE -> when {
                active.errorCodeName != null -> switchEngine(active.type, showNotice = false, retryPlayback = true)
                active.isPlaying || active.playWhenReady -> active.pause()
                else -> active.play()
            }
            TvCommand.BACKWARD -> return directSeek(active.currentPositionMs - 10000L)
            TvCommand.FORWARD -> return directSeek(active.currentPositionMs + 10000L)
            TvCommand.NEXT -> play(episode + 1)
            TvCommand.PREVIOUS -> play(episode - 1)
            TvCommand.CAPTIONS -> if (selectedText >= 0) {
                if (captions) {
                    captions = false
                    active.selectEmbeddedText(null)
                } else selectText(selectedText)
            } else if (externalNames().isNotEmpty()) selectText(0) else { openText(); return }
            TvCommand.LATER -> {
                offset = minOf(offset + 100, 60000)
                if (!embedded && selectedText >= 0) textDelays[selectedText] = offset
                if (embedded) active.setSubtitleDelayMs(offset)
            }
            TvCommand.EARLIER -> {
                offset = maxOf(offset - 100, -60000)
                if (!embedded && selectedText >= 0) textDelays[selectedText] = offset
                if (embedded) active.setSubtitleDelayMs(offset)
            }
            TvCommand.RETRY -> switchEngine(active.type, showNotice = false, retryPlayback = true)
            TvCommand.INFO -> { technicalInfo(); return }
            TvCommand.TONE -> {
                tone = (tone + 1) % 3
                prefs.edit().putInt("tone", tone).apply()
                style()
            }
            TvCommand.SWITCH_ENGINE -> return
            else -> {
                if (cmd == TvCommand.RESET) tone = 0
                look = if (cmd == TvCommand.FONT) {
                    val fonts = if (customFont == null) listOf(0, 2, 4, 5, 6, 7, 1) else listOf(0, 2, 4, 5, 6, 7, 1, 3)
                    look.copy(font = fonts[(fonts.indexOf(look.font) + 1) % fonts.size])
                } else look.change(cmd)
                prefs.edit().putInt("size", look.size).putInt("bottom", look.bottom)
                    .putInt("light", look.light).putInt("outline", look.outline)
                    .putInt("box", look.box).putInt("shadow", look.shadow).putInt("tone", tone)
                    .putInt("font", look.font).apply()
                style()
            }
        }
        when {
            menu >= 0 -> displayMenu()
            cmd == TvCommand.NEXT || cmd == TvCommand.PREVIOUS -> Unit
            cmd == TvCommand.TOGGLE -> transport()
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
                ok -> { confirmEnd = false; closeLinkAsync() }
                keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    endSelected = (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) != arabic
                    panel.confirmEnd(endSelected)
                }
            }
            return true
        }
        if (queue == null && link != null && keyCode == KeyEvent.KEYCODE_BACK) {
            closeLinkAsync()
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
                keyCode == KeyEvent.KEYCODE_BACK -> closeLinkAsync()
                else -> return super.onKeyDown(keyCode, event)
            }
            return true
        }
        if (infoVisible) {
            infoVisible = false
            if (ok || keyCode == KeyEvent.KEYCODE_BACK) {
                openControls(3)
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
                        openControls(railIndex)
                        return true
                    }
                    if (type == TvCommand.SWITCH_ENGINE) {
                        panel.visibility = View.GONE
                        setEngineMode(TvEnginePreference.fromMode(choice))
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
                    openText()
                    choice = 0
                    displayPicker()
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
            KeyEvent.KEYCODE_DPAD_UP -> technicalInfo()
            KeyEvent.KEYCODE_DPAD_DOWN -> openControls(0)
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val active = engine ?: return true
                if (active.isSeekable) {
                    val repeating = event.repeatCount > 0 && lastSeekKey == keyCode && seekPreview != null
                    if (repeating && event.eventTime - lastSeekTime < 150L) return true
                    if (seekPreview == null) seekOrigin = active.currentPositionMs
                    lastSeekKey = keyCode
                    lastSeekTime = event.eventTime
                    val step = tvHeldStepMs(if (repeating) event.eventTime - event.downTime else 0)
                    val delta = if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) step else -step
                    val target = ((seekPreview ?: seekOrigin) + delta)
                        .coerceIn(0L, active.durationMs.takeIf { it > 0L } ?: 604800000L)
                    seekPreview = target
                    seekJob?.cancel()
                    showSeek(target, seekOrigin)
                    seekJob = scope.launch {
                        delay(550)
                        commitSeek()
                    }
                }
            }
            KeyEvent.KEYCODE_MENU -> command(TvCommand.EPISODE)
            KeyEvent.KEYCODE_CAPTIONS -> openText()
            KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> command(TvCommand.AUDIO)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> command(TvCommand.FORWARD)
            KeyEvent.KEYCODE_MEDIA_REWIND -> command(TvCommand.BACKWARD)
            KeyEvent.KEYCODE_MEDIA_NEXT -> command(TvCommand.NEXT)
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> command(TvCommand.PREVIOUS)
            KeyEvent.KEYCODE_MEDIA_PLAY -> { engine?.play(); transport() }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { engine?.pause(); transport() }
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
        engineGeneration++
        pendingText = null
        hide?.cancel()
        seekJob?.cancel()
        engineSwitchJob?.cancel()
        accept = null
        queue = null
        waitingForPlay = false
        switchingEngine = false
        previousEngineForFallback = null
        needsCustomFont = false
        picker = null
        manualAudio = null
        confirmEnd = false
        autoText = false
        seekPreview = null
        infoVisible = false
        hud = false
        rail = false
        returnMenu = -1
        loadSavedCustomFont()
        look = look.copy(font = prefs.getInt("font", 0).coerceIn(0, 7).let { if (it == 3 && customFont == null) 0 else it })
        style()
        retry?.cancel()
        subtitleJob?.cancel()
        engine?.release()
        engine = null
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
        engineSwitchJob?.cancel()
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

    private fun closeLinkAsync() {
        val socket = link
        scope.launch(Dispatchers.IO) { runCatching { socket?.close() } }
    }

    override fun onDestroy() {
        client.connectionPool.evictAll()
        super.onDestroy()
    }
}

private class TvCaption(context: android.content.Context) : TextView(context) {
    var outlinePx = 0f
    private val original = android.text.TextPaint()

    override fun onDraw(canvas: android.graphics.Canvas) {
        if (outlinePx > 0 && text.isNotEmpty()) {
            val saved = canvas.save()
            original.set(paint)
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
