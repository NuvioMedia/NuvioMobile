package com.nuvio.app.features.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.PendingIntent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.settings.ThemeSettingsRepository
import com.nuvio.app.core.ui.ThemeColors
import com.nuvio.app.core.ui.NuvioTheme
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tv
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.watchprogress.WatchProgressPlaybackSession
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket

/** Keeps only the active, paired playback session awake. Never restarted after process death. */
class TvPlaybackService : Service() {
    private var owner: TvSession? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (android.os.Build.VERSION.SDK_INT < 26) { stopSelf(); return START_NOT_STICKY }
        val channel = "nuvio_tv"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel, "Nuvio TV", NotificationManager.IMPORTANCE_LOW))
        val ar = resources.configuration.locales[0].language == "ar"
        val action = PendingIntent.getService(this, 0, Intent(this, TvPlaybackService::class.java)
            .setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        startForeground(7626, Notification.Builder(this, channel)
            .setContentTitle("Nuvio TV")
            .setContentText(if (ar) "البث على الشبكة المنزلية" else "Streaming on your home network")
            .setSmallIcon(android.R.drawable.ic_media_play).setOngoing(true)
            .addAction(Notification.Action.Builder(null, if (ar) "قطع الاتصال" else "Disconnect", action).build())
            .build())
        if (intent?.action == "stop" || TvSession.current == null) {
            TvSession.current?.end(byUser = true)
            stopSelf()
        } else {
            owner = TvSession.current
            wake?.let { if (it.isHeld) it.release() }
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Nuvio:TvPlayback").apply { acquire(6 * 60 * 60 * 1000L) }
            runCatching {
                wifiLock?.let { if (it.isHeld) it.release() }
                val wm = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
                val mode = if (android.os.Build.VERSION.SDK_INT >= 29) {
                    android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "Nuvio:TvWifi")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        }
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        runCatching { wifiLock?.let { if (it.isHeld) it.release() } }
        owner?.end(byUser = true)
        super.onDestroy()
    }

}

@Suppress("DEPRECATION")
@Composable
internal fun ReceiverControls(
    server: TvLanServer,
    items: List<DownloadItem>,
    initialEpisode: Int = 0,
    initialPositionMs: Long = 0L,
) {
    val context = LocalContext.current
    val ar = context.resources.configuration.locales[0].language == "ar"
    fun tr(a: String, en: String) = if (ar) a else en
    val devices = remember { mutableStateMapOf<String, NsdServiceInfo>() }
    var peer by remember { mutableStateOf<NsdServiceInfo?>(null) }
    var code by remember(peer) { mutableStateOf("") }
    var localConfirmed by remember(peer) { mutableStateOf(false) }
    var remoteConfirmed by remember(peer) { mutableStateOf(false) }
    var failure by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf(false) }
    var scan by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val manager = remember { context.getSystemService(NsdManager::class.java) }
    val pending = remember(peer) { CompletableDeferred<Boolean>() }
    val profile = remember(server) { ProfileRepository.activeProfileId }
    val identity = remember(profile) { TvIdentity(context.applicationContext, "sender.$profile") }
    var canRemember by remember(peer) { mutableStateOf(false) }
    var remembered by remember(peer) { mutableStateOf(false) }
    var forgotten by remember { mutableStateOf(false) }
    val pairing = remember(peer) { TvPairing() }
    val phone = remember(peer) { Socket() }
    val destination = peer
    if (destination == null) {
        if (failure.isNotBlank()) {
            Text(failure, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { failure = ""; problem = false; scan++ }) {
                Text(tr("إعادة البحث", "Scan again"))
            }
            return
        }
        var discoveryError by remember { mutableStateOf(false) }
        DisposableEffect(Unit) {
            val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
            var activeNet = cm?.activeNetwork
            var awaitingReconnect = activeNet == null
            val netCallback = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    val changed = awaitingReconnect || (activeNet != null && activeNet != network)
                    activeNet = network
                    awaitingReconnect = false
                    if (changed) scope.launch { scan++ }
                }

                override fun onLost(network: android.net.Network) {
                    if (activeNet == network) {
                        activeNet = null
                        awaitingReconnect = true
                    }
                }
            }
            val netRegistered = cm != null && runCatching { cm.registerDefaultNetworkCallback(netCallback); true }.getOrDefault(false)
            onDispose { if (netRegistered) runCatching { cm?.unregisterNetworkCallback(netCallback) } }
        }
        DisposableEffect(scan) {
            devices.clear()
            discoveryError = false
            val callback = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(type: String) = Unit
                override fun onDiscoveryStopped(type: String) = Unit
                override fun onStartDiscoveryFailed(type: String, error: Int) { scope.launch { discoveryError = true } }
                override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
                override fun onServiceFound(info: NsdServiceInfo) {
                    scope.launch { if (devices.size < 20) devices[info.serviceName] = info }
                }
                override fun onServiceLost(info: NsdServiceInfo) { scope.launch { devices.remove(info.serviceName) } }
            }
            runCatching { manager.discoverServices(ReceiverServiceType, NsdManager.PROTOCOL_DNS_SD, callback) }
                .onFailure { discoveryError = true }
            onDispose {
                runCatching { manager.stopServiceDiscovery(callback) }
            }
        }
        Text(tr("افتح Nuvio Plus على التلفزيون", "Open Nuvio Plus on your TV"), style = MaterialTheme.typography.titleMedium)
        if (discoveryError) Text(tr("تعذّر بدء البحث على الشبكة المنزلية. تأكد من الواي فاي ثم أعد المحاولة.", "Could not start local discovery. Check Wi-Fi and try again."), color = MaterialTheme.colorScheme.error)
        else if (problem) Text(tr("انقطع الاتصال. تحقق من الشبكة ثم أعد المحاولة", "Connection ended. Check the network and retry."))
        if (devices.isEmpty() && !problem && !discoveryError) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(tr("جارٍ البحث على الشبكة المنزلية…", "Finding TVs on this network…"))
        }
        devices.values.toList().forEach { device ->
            Button(onClick = { problem = false; peer = device }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Tv, null)
                Spacer(Modifier.width(12.dp))
                Text(device.serviceName.take(60))
            }
        }
        TextButton(onClick = { problem = false; discoveryError = false; scan++ }) { Text(tr("إعادة البحث", "Scan again")) }
        TextButton(onClick = { identity.forget(); forgotten = true }, enabled = !forgotten) {
            Text(if (forgotten) tr("تم نسيان التلفزيون", "TV forgotten") else tr("نسيان التلفزيون المحفوظ", "Forget saved TV"))
        }
        return
    }
    DisposableEffect(phone) {
        onDispose {
            pending.cancel()
            if (TvSession.current?.phone !== phone) runCatching { phone.close() }
        }
    }
    LaunchedEffect(phone) {
        var stage = tr("تعذر الاتصال بالتلفزيون. افتح Nuvio على الجهازين وأعد البحث.",
            "Cannot reach the TV. Open Nuvio on both devices and scan again.")
        try {
            val resolved = CompletableDeferred<NsdServiceInfo>()
            manager.resolveService(destination, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, error: Int) {
                    resolved.completeExceptionally(IllegalStateException("NSD $error"))
                }
                override fun onServiceResolved(info: NsdServiceInfo) { resolved.complete(info) }
            })
            val info = withTimeoutOrNull(8000) { resolved.await() } ?: error("Discovery timeout")
            val modern = info.attributes.containsKey("controls")
            val extended = modern && info.attributes.containsKey("queue4")
            val address = if (android.os.Build.VERSION.SDK_INT >= 34) {
                info.hostAddresses.firstOrNull { it.isTvLanAddress() } ?: error("No private IPv4")
            } else requireNotNull(info.host)
            require(address.isTvLanAddress() && info.port in 1024..65535)
            withContext(Dispatchers.IO) {
                val ux1 = extended && info.attributes.containsKey("ux1")
                val keys = if (modern && info.attributes.containsKey("remember")) identity.keys() else null
                phone.connect(InetSocketAddress(address, info.port), 5000)
                phone.soTimeout = 6000
                val input = DataInputStream(phone.getInputStream().buffered())
                val output = DataOutputStream(phone.getOutputStream().buffered())
                output.writeUTF(when {
                    ux1 -> if (keys != null) QueueUxHello else QueueUxPinHello
                    extended -> if (keys != null) QueueHello else QueuePinHello
                    keys != null -> RememberHello
                    modern -> ReceiverControlsHello
                    else -> ReceiverHello
                })
                output.flush()
                val verified = keys?.let { identifyTvPeer(it, false, input, output, identity::known) }
                val pin = verified?.code ?: input.readUTF()
                require(pin.matches(Regex("[0-9]{6}")))
                stage = tr("لم يكتمل تأكيد التلفزيون. طابق الرمز ثم اضغط OK بالريموت.",
                    "TV confirmation failed or expired. Match the code and press OK on the remote.")
                phone.soTimeout = 50000
                withContext(Dispatchers.Main) {
                    canRemember = verified != null
                    code = pin
                    if (verified?.remembered == true) {
                        remembered = true
                        pairing.confirmLocal()
                        localConfirmed = true
                        pending.complete(true)
                    }
                }
                // Read the TV acknowledgement immediately. A refusal or timeout must not
                // leave the tablet waiting for a local tap on an already closed connection.
                pairing.readRemote(input)
                stage = tr("انتهت مهلة تأكيد الرمز على جهاز الإرسال.", "Sender confirmation timed out.")
                withContext(Dispatchers.Main) { remoteConfirmed = true }
                check(withTimeoutOrNull(40000) { pending.await() } == true)
                stage = tr("تعذر بدء خدمة البث. أبق التطبيق مفتوحًا وأعد المحاولة.",
                    "Could not start streaming. Keep the app open and retry.")
                phone.soTimeout = 10000
                withContext(Dispatchers.Main) {
                    check(profile == ProfileRepository.activeProfileId)
                    val session = TvSession(context.applicationContext, server, items, phone, profile, modern, extended, extended && info.attributes.containsKey("subs1"),
                        extended && info.attributes.containsKey("subs1") && info.attributes.containsKey("sync1"),
                        ux1, initialEpisode, initialPositionMs, destination.serviceName)
                    session.start(input, output, pairing)
                    if (verified != null) identity.remember(verified)
                }
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) {
            if (isActive && peer === destination) {
                failure = stage
                peer = null
            }
        }
    }
    Text(destination.serviceName, style = MaterialTheme.typography.titleMedium)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (remembered) Text(tr("جارٍ الاتصال بالتلفزيون المحفوظ…", "Connecting to saved TV…"))
        else if (code.isBlank()) LinearProgressIndicator() else {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer) {
                Text(code, Modifier.padding(horizontal = 24.dp, vertical = 10.dp), style = MaterialTheme.typography.displaySmall)
            }
            Text(if (remoteConfirmed) tr("✓ وافق التلفزيون", "✓ TV confirmed") else tr("١  •  التلفزيون", "1  •  TV"),
                style = MaterialTheme.typography.labelLarge)
            Text(when {
                !remoteConfirmed -> tr("طابق الرمز ثم اضغط OK بريموت التلفزيون", "Match the code and press OK on the TV remote")
                !localConfirmed -> tr("وافق التلفزيون. أكّد تطابق الرمز هنا", "TV confirmed. Confirm the matching code here")
                else -> tr("جارٍ فتح الفيديو…", "Opening video…")
            })
            if (!localConfirmed) {
                Button(modifier = Modifier.fillMaxWidth(), onClick = { pairing.confirmLocal(); localConfirmed = true; pending.complete(true) }) {
                    Text(if (canRemember) tr("تأكيد وحفظ التلفزيون", "Confirm and remember TV") else tr("الرمز مطابق", "Codes match"))
                }
            }
        }
    }
    TextButton(onClick = { peer = null; code = "" }) { Text(tr("إلغاء", "Cancel")) }
}

internal class TvSession(
    private val app: Context,
    initialServer: TvLanServer,
    private var items: List<DownloadItem>,
    val phone: Socket,
    private val profile: Int,
    val modern: Boolean,
    val extended: Boolean,
    private val multiSubtitles: Boolean = false,
    private val smart: Boolean = false,
    val ux1: Boolean = false,
    private val initialEpisode: Int = 0,
    private val initialPositionMs: Long = 0L,
    val serviceName: String = "",
) {
    var server by mutableStateOf(initialServer)
        private set
    private data class Change(val server: TvLanServer, val items: List<DownloadItem>, val queue: TvQueue)
    private var pending: Change? = null
    var changing by mutableStateOf(false)
        private set

    private fun playlist(source: TvLanServer, downloads: List<DownloadItem>): TvQueue {
        check(profile == ProfileRepository.activeProfileId && downloads.map { it.id } == source.entries.map { it.id })
        val settings = PlayerSettingsRepository.uiState.value
        val saved = PlayerTrackPreferenceStorage.load(downloads.first().parentMetaId)
        val title = downloads.first()
        val original = settings.preferredAudioLanguage == AudioLanguageOption.ORIGINAL
        val originalCode = if (original || settings.secondaryPreferredAudioLanguage == AudioLanguageOption.ORIGINAL) {
            val meta = com.nuvio.app.features.details.MetaDetailsRepository.peek(title.parentMetaType, title.parentMetaId)
            normalizeLanguageCode(meta?.language)
        } else null
        val useFlags = original && originalCode == null
        val targets = resolvePreferredAudioLanguageTargets(
            if (useFlags) AudioLanguageOption.DEFAULT else settings.preferredAudioLanguage,
            settings.secondaryPreferredAudioLanguage, DeviceLanguagePreferences.preferredLanguageCodes(), originalCode)
        val audio = TvAudioPreference(targets.take(12).map { it.take(32) }, useFlags,
            saved?.audioName.orEmpty().take(160), normalizeLanguageCode(saved?.audioLanguage).orEmpty().take(32))
        val palette = ThemeColors.getColorPalette(ThemeSettingsRepository.selectedTheme.value,
            ThemeSettingsRepository.customThemeColors.value)
        return TvQueue(source.port, source.token, source.entries.mapIndexed { i, entry ->
            val item = downloads[i]
            val resume = WatchProgressRepository.progressForVideo(item.videoId, item.parentMetaId,
                item.seasonNumber, item.episodeNumber)?.takeUnless { it.isEffectivelyCompleted }
                ?.lastPositionMs?.coerceIn(0L, 604800000L) ?: 0L
            TvEpisode(if (smart) "sync1-$i" else i.toString(), entry.title.take(512), entry.videoFileName,
                if (entry.subtitleText.isNullOrBlank()) "" else entry.srtFileName, resume,
                if (multiSubtitles) entry.tracks else null)
        }, audio, palette.secondary.toArgb())
    }

    fun replace(downloads: List<DownloadItem>) {
        if (changing || current !== this || downloads.isEmpty()) return
        expanded = true
        if (items.map { it.id } == downloads.map { it.id }) return
        if (!extended || downloads.size > ReceiverLimit) {
            val ar = app.resources.configuration.locales[0].language == "ar"
            android.widget.Toast.makeText(app, if (!extended) {
                if (ar) "حدّث تطبيق التلفزيون لتبديل الفيديو" else "Update the TV app to switch videos"
            } else if (ar) "اختر حلقات أقل" else "Select fewer episodes", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        changing = true
        scope.launch {
            var prepared: TvLanServer? = null
            try {
                check(profile == ProfileRepository.activeProfileId)
                val entries = withContext(Dispatchers.IO) { prepareTvServedEntries(app, downloads) }
                check(profile == ProfileRepository.activeProfileId && current === this@TvSession)
                val fontNames = withContext(Dispatchers.IO) { SubtitleFonts.installed().associate { it.id to it.name } }
                val replacement = TvLanServer(app, entries, { PlayerSettingsRepository.uiState.value.subtitleStyle },
                    fontNameProvider = { fontId -> fontNames[fontId] },
                    hostAddress = phone.localAddress.hostAddress)
                prepared = replacement
                replacement.onlyPeer = phone.inetAddress
                pending = Change(replacement, downloads, playlist(replacement, downloads))
                check(commands.trySend(TvAction(TvCommand.REPLACE) to null).isSuccess)
                prepared = null
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                pending = null
                changing = false
                android.widget.Toast.makeText(app, if (app.resources.configuration.locales[0].language == "ar")
                    "تعذّر تجهيز الفيديو الجديد" else "Could not prepare the new video", android.widget.Toast.LENGTH_LONG).show()
            } finally { prepared?.close() }
        }
    }

    companion object {
        var current by mutableStateOf<TvSession?>(null)
            private set
        var disconnectedOffer by mutableStateOf<List<DownloadItem>?>(null)
        var disconnectedEpisode by mutableIntStateOf(0)
        var disconnectedPositionMs by mutableLongStateOf(0L)
        var disconnectedServiceName by mutableStateOf<String?>(null)
    }

    private val scope = MainScope()
    private val commands = Channel<Pair<TvAction, SubtitleFont?>>(24)
    private val service = Intent(app, TvPlaybackService::class.java)
    @Volatile private var endedByUser = false
    var expanded by mutableStateOf(true)
    var status by mutableStateOf("")
    var positionMs by mutableLongStateOf(initialPositionMs)
    var durationMs by mutableLongStateOf(-1L)
    var episode by mutableIntStateOf(initialEpisode)
    var audio by mutableStateOf(emptyList<String>())
    var subtitleState by mutableStateOf(TvSubtitleState())

    private var syncJob: Job? = null
    private var requestId = 0
    private var lastSyncMode = -1

    private fun syncRequest(id: Int, track: Int, mode: Int) {
        if (requestId == id) return
        requestId = id
        lastSyncMode = mode
        syncJob?.cancel()
        if (id <= 0 || changing) return
        val currentServer = server
        val index = episode
        val item = items[index]
        val entry = server.entries[index]
        val selected = entry.sources.getOrNull(track) ?: return
        val target = entry.timingTarget ?: return
        val device = DeviceSubtitleStorage.requireStore()
        val epoch = device.generation(profile)
        fun valid() = current === this && currentServer === server && !changing && requestId == id &&
            episode == index && ProfileRepository.activeProfileId == profile && device.generation(profile) == epoch
        syncJob = scope.launch {
            val reply = try {
                val language = com.nuvio.app.features.details.MetaDetailsRepository.peek(item.parentMetaType, item.parentMetaId)?.language
                withContext(Dispatchers.IO) {
                    val cache = timingFiles(target, entry.videoUri, selected.url)
                    if (mode == 3) {
                        val prior = if (valid()) cache.undo() else null
                        if (prior != null && valid()) {
                            withContext(Dispatchers.Main) {
                                if (valid()) {
                                    val key = if (selected.url.contains("/personal-subtitles/")) {
                                        "personal/" + target.preferenceKey + "/" + selected.url.substringAfterLast('/')
                                    } else target.preferenceKey
                                    PlayerTrackPreferenceStorage.saveSubtitleDelayMs(key, prior)
                                }
                            }
                        }
                        TvCommand.SYNCED
                    } else {
                        val raw = requireNotNull(readLocalSubtitleText(selected.url, app))
                        val output = SmartSync.run(app, SmartSource(entry.videoUri, original = language),
                            SmartText(selected.url), raw, entry.sources.map { SmartText(it.url, language = it.language) },
                            SmartMode.entries[mode])
                        ensureActive()
                        when {
                            output == null -> TvCommand.NO_FIT
                            !output.changed -> TvCommand.ALIGNED
                            else -> {
                                val initialDelay = if (entry.tracks.selected == entry.sources.indexOf(selected)) entry.tracks.delayMs else 0
                                synchronized(device) { if (valid()) cache.save(raw, output, initialDelay) }
                                withContext(Dispatchers.Main) {
                                    if (valid()) persistTvSubtitleDelay(index, track, 0)
                                }
                                TvCommand.SYNCED
                            }
                        }
                    }
                }
            } catch (cancel: CancellationException) { throw cancel }
              catch (_: Exception) { TvCommand.NO_FIT }
            if (valid()) commands.send(TvAction(reply, id, index) to null)
        }
    }

    private fun persistTvSubtitleDelay(episodeIndex: Int, trackIndex: Int, delayMs: Int) {
        val entry = server.entries.getOrNull(episodeIndex) ?: return
        val selected = entry.sources.getOrNull(trackIndex) ?: return
        val target = entry.timingTarget ?: return
        val key = if (selected.url.contains("/personal-subtitles/")) {
            "personal/" + target.preferenceKey + "/" + selected.url.substringAfterLast('/')
        } else target.preferenceKey
        PlayerTrackPreferenceStorage.saveSubtitleDelayMs(key, delayMs)
    }

    fun send(cmd: TvCommand, index: Int = -1, font: SubtitleFont? = null) {
        if (!changing) commands.trySend(TvAction(cmd, index, episode) to font)
    }

    fun end(byUser: Boolean = true) {
        if (current !== this) return
        if (byUser) {
            endedByUser = true
            disconnectedOffer = null
            disconnectedEpisode = 0
            disconnectedPositionMs = 0L
            disconnectedServiceName = null
        }
        current = null
        commands.close()
        runCatching { phone.close() }
        pending?.server?.close()
        server.close()
        scope.cancel()
        app.stopService(service)
    }

    fun start(input: DataInputStream, output: DataOutputStream, pairing: TvPairing) {
        check(current == null && profile == ProfileRepository.activeProfileId)
        disconnectedOffer = null
        disconnectedEpisode = 0
        disconnectedPositionMs = 0L
        disconnectedServiceName = null
        endedByUser = false
        server.onlyPeer = phone.inetAddress
        current = this
        try {
            androidx.core.content.ContextCompat.startForegroundService(app, service)
        } catch (e: Exception) {
            end(byUser = true)
            throw e
        }
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val queue = withContext(Dispatchers.Main) { playlist(server, items) }
                    pairing.start(queue, output, extended, ux = ux1, startEpisode = initialEpisode, startPositionMs = initialPositionMs)
                    if (!ux1 && initialEpisode > 0) commands.trySend(TvAction(TvCommand.EPISODE, initialEpisode, 0) to null)
                    var lastIndex = -1
                    var lastPosition = 0L
                    var lastObservedEp = -1
                    var lastObservedTrack = -1
                    var lastObservedDelay = Int.MIN_VALUE
                    var action = TvAction(TvCommand.POLL)
                    while (isActive) {
                        val report = input.readUTF()
                        require(report.length <= 400)
                        val index = input.readInt()
                        val position = input.readLong()
                        val duration = input.readLong()
                        val choices = if (modern) {
                            val count = input.readInt()
                            require(count in 0..TvAudioLimit)
                            List(count) { input.readUTF().also { require(it.length <= 160) } }
                        } else emptyList()
                        val syncId = if (smart) input.readInt() else 0
                        val syncTrack = if (smart) input.readInt() else -1
                        val syncMode = if (smart) input.readInt() else -1
                        val subState = if (ux1) TvSubtitleState.read(input) else null
                        withContext(Dispatchers.Main) {
                            check(profile == ProfileRepository.activeProfileId)
                            if (action.type == TvCommand.REPLACE) {
                                val next = requireNotNull(pending)
                                val previous = server
                                server = next.server
                                items = next.items
                                pending = null
                                changing = false
                                lastIndex = -1
                                lastPosition = 0L
                                lastObservedEp = -1
                                lastObservedTrack = -1
                                lastObservedDelay = Int.MIN_VALUE
                                previous.close()
                            }
                            require(index in items.indices)
                            episode = index
                            if (smart) syncRequest(syncId, syncTrack, syncMode)
                            audio = choices
                            status = report
                            positionMs = position
                            durationMs = duration
                            if (subState != null) {
                                subtitleState = subState
                                if (smart && syncTrack >= 0 && lastObservedEp == index && lastObservedTrack == syncTrack &&
                                    lastObservedDelay != Int.MIN_VALUE && subState.delayMs != lastObservedDelay && !changing &&
                                    !(action.type == TvCommand.SYNCED && lastSyncMode == 3)) {
                                    persistTvSubtitleDelay(index, syncTrack, subState.delayMs)
                                }
                                if (syncTrack >= 0) {
                                    lastObservedEp = index
                                    lastObservedTrack = syncTrack
                                    lastObservedDelay = subState.delayMs
                                } else {
                                    lastObservedTrack = -1
                                    lastObservedDelay = Int.MIN_VALUE
                                }
                            }
                            if (index in items.indices && duration in 1L..604800000L && position in 1L..duration &&
                                (index != lastIndex || kotlin.math.abs(lastPosition - position) >= 10_000L ||
                                    ((changing || action.type != TvCommand.POLL) && position != lastPosition))) {
                                val item = items[index]
                                check(item.id == server.entries[index].id)
                                val playback = WatchProgressPlaybackSession(profile, item.contentType, item.parentMetaId,
                                    item.parentMetaType, item.videoId, item.title, item.logo, item.poster, item.background,
                                    item.seasonNumber, item.episodeNumber, item.episodeTitle, item.episodeThumbnail)
                                WatchProgressRepository.upsertPlaybackProgress(playback, PlayerPlaybackSnapshot(
                                    isLoading = false, durationMs = duration, positionMs = position), syncRemote = false)
                                lastIndex = index
                                lastPosition = position
                            }
                        }
                        val next = withTimeoutOrNull(650) { commands.receive() }
                        action = next?.first ?: TvAction(TvCommand.POLL)
                        val font = next?.second
                        withContext(Dispatchers.Main) { check(profile == ProfileRepository.activeProfileId) }
                        val bytes = font?.let { SubtitleFontStorage.read(it.id) }
                        if (font != null && (bytes == null || !isSupportedSubtitleFont("font.ttf", bytes))) {
                            action = TvAction(TvCommand.POLL)
                        }
                        action.write(output)
                        if (action.type == TvCommand.REPLACE) {
                            withContext(Dispatchers.Main) { requireNotNull(pending).queue }.write(output, true)
                        }
                        if (action.type == TvCommand.CUSTOM_FONT && font != null && bytes != null) {
                            output.writeUTF(font.name.take(80))
                            output.writeInt(bytes.size)
                            output.write(bytes)
                        }
                        output.flush()
                    }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                if (!endedByUser && ProfileRepository.activeProfileId == profile) {
                    val idx = episode
                    val pos = positionMs
                    val dur = durationMs
                    if (idx in items.indices && dur in 1L..604800000L && pos in 1L..dur) {
                        val item = items[idx]
                        val playback = WatchProgressPlaybackSession(profile, item.contentType, item.parentMetaId,
                            item.parentMetaType, item.videoId, item.title, item.logo, item.poster, item.background,
                            item.seasonNumber, item.episodeNumber, item.episodeTitle, item.episodeThumbnail)
                        WatchProgressRepository.upsertPlaybackProgress(playback, PlayerPlaybackSnapshot(
                            isLoading = false, durationMs = dur, positionMs = pos), syncRemote = false)
                    }
                    disconnectedEpisode = idx.coerceIn(0, items.lastIndex)
                    disconnectedPositionMs = pos.coerceAtLeast(0L)
                    disconnectedServiceName = serviceName.takeIf { it.isNotBlank() }
                    disconnectedOffer = items
                }
            } finally { end(byUser = false) }
        }
    }
}

@Suppress("DEPRECATION")
private suspend fun trySilentTvReconnect(
    context: Context,
    items: List<DownloadItem>,
    targetServiceName: String,
    initialEpisode: Int,
    initialPositionMs: Long,
): Boolean {
    val manager = context.getSystemService(NsdManager::class.java) ?: return false
    val profile = ProfileRepository.activeProfileId
    val identity = TvIdentity(context.applicationContext, "sender.$profile")
    if (!identity.hasTrusted()) return false
    val keys = withContext(Dispatchers.IO) { identity.keys() } ?: return false
    return withTimeoutOrNull(18_000L) {
        while (isActive) {
            val found = CompletableDeferred<NsdServiceInfo?>()
            val discovery = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(type: String) = Unit
                override fun onDiscoveryStopped(type: String) { found.complete(null) }
                override fun onStartDiscoveryFailed(type: String, error: Int) { found.complete(null) }
                override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
                override fun onServiceLost(info: NsdServiceInfo) = Unit
                override fun onServiceFound(info: NsdServiceInfo) {
                    if (info.serviceType == ReceiverServiceType && info.serviceName == targetServiceName) {
                        found.complete(info)
                    }
                }
            }
            val started = runCatching {
                manager.discoverServices(ReceiverServiceType, NsdManager.PROTOCOL_DNS_SD, discovery)
                true
            }.getOrDefault(false)
            val service = try {
                if (started) withTimeoutOrNull(4_000L) { found.await() } else null
            } finally {
                if (started) runCatching { manager.stopServiceDiscovery(discovery) }
            }
            if (service != null) {
                val resolved = CompletableDeferred<NsdServiceInfo?>()
                manager.resolveService(service, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, error: Int) { resolved.complete(null) }
                    override fun onServiceResolved(info: NsdServiceInfo) { resolved.complete(info) }
                })
                val info = withTimeoutOrNull(4_000L) { resolved.await() }
                if (info != null && info.attributes.containsKey("controls") && info.attributes.containsKey("remember")) {
                    val extended = info.attributes.containsKey("queue4")
                    val ux1 = extended && info.attributes.containsKey("ux1")
                    val address = if (android.os.Build.VERSION.SDK_INT >= 34) {
                        info.hostAddresses.firstOrNull { it.isTvLanAddress() }
                    } else info.host?.takeIf { it.isTvLanAddress() }
                    if (address != null && info.port in 1024..65535) {
                        val socket = Socket()
                        var server: TvLanServer? = null
                        var handedOff = false
                        try {
                            val (input, output, verified, pairing) = withContext(Dispatchers.IO) {
                                socket.connect(InetSocketAddress(address, info.port), 3500)
                                socket.soTimeout = 5000
                                val input = DataInputStream(socket.getInputStream().buffered())
                                val output = DataOutputStream(socket.getOutputStream().buffered())
                                output.writeUTF(when {
                                    ux1 -> QueueUxHello
                                    extended -> QueueHello
                                    else -> RememberHello
                                })
                                output.flush()
                                val verified = identifyTvPeer(keys, false, input, output, identity::known)
                                check(verified.remembered)
                                val pairing = TvPairing()
                                pairing.confirmLocal()
                                pairing.readRemote(input)
                                socket.soTimeout = 10000
                                val entries = prepareTvServedEntries(context, items)
                                check(entries.isNotEmpty())
                                val fontNames = SubtitleFonts.installed().associate { it.id to it.name }
                                server = TvLanServer(
                                    context = context.applicationContext,
                                    entries = entries,
                                    styleProvider = { PlayerSettingsRepository.uiState.value.subtitleStyle },
                                    fontNameProvider = { fontId -> fontNames[fontId] },
                                )
                                listOf(input, output, verified, pairing)
                            }
                            @Suppress("UNCHECKED_CAST")
                            withContext(Dispatchers.Main) {
                                check(TvSession.current == null && ProfileRepository.activeProfileId == profile)
                                val session = TvSession(
                                    context.applicationContext,
                                    requireNotNull(server),
                                    items,
                                    socket,
                                    profile,
                                    true,
                                    extended,
                                    extended && info.attributes.containsKey("subs1"),
                                    extended && info.attributes.containsKey("subs1") && info.attributes.containsKey("sync1"),
                                    ux1,
                                    initialEpisode,
                                    initialPositionMs,
                                    targetServiceName,
                                )
                                session.start(input as DataInputStream, output as DataOutputStream, pairing as TvPairing)
                                identity.remember(verified as TvPeer)
                                handedOff = true
                            }
                            return@withTimeoutOrNull true
                        } catch (cancel: CancellationException) {
                            if (!handedOff) {
                                runCatching { socket.close() }
                                runCatching { server?.close() }
                            }
                            throw cancel
                        } catch (_: Exception) {
                            if (!handedOff) {
                                runCatching { socket.close() }
                                runCatching { server?.close() }
                            }
                        }
                    }
                }
            }
            delay(1_200L)
        }
        false
    } == true
}

@Composable
internal fun TvSessionHost() {
    val session = TvSession.current
    val retryItems = TvSession.disconnectedOffer
    var reconnectDialog by remember { mutableStateOf<Triple<List<DownloadItem>, Int, Long>?>(null) }
    val context = LocalContext.current
    val theme by ThemeSettingsRepository.selectedTheme.collectAsStateWithLifecycle()
    val amoled by ThemeSettingsRepository.amoledEnabled.collectAsStateWithLifecycle()
    val custom by ThemeSettingsRepository.customThemeColors.collectAsStateWithLifecycle()
    var autoReconnecting by remember(retryItems) {
        mutableStateOf(!retryItems.isNullOrEmpty() && TvSession.disconnectedServiceName != null)
    }
    LaunchedEffect(retryItems, autoReconnecting) {
        val targetItems = retryItems
        val targetService = TvSession.disconnectedServiceName
        if (session == null && autoReconnecting && !targetItems.isNullOrEmpty() && targetService != null) {
            val reconnected = trySilentTvReconnect(
                context = context,
                items = targetItems,
                targetServiceName = targetService,
                initialEpisode = TvSession.disconnectedEpisode,
                initialPositionMs = TvSession.disconnectedPositionMs,
            )
            if (!reconnected) autoReconnecting = false
        } else if (targetItems.isNullOrEmpty() || targetService == null) {
            autoReconnecting = false
        }
    }
    NuvioTheme(appTheme = theme, amoled = amoled, customThemeColors = custom) {
        if (session != null) {
            TvRemote(session)
        } else if (reconnectDialog != null) {
            val (items, ep, pos) = requireNotNull(reconnectDialog)
            TvCastDialog(
                items = items,
                onDismiss = { reconnectDialog = null },
                initialEpisode = ep,
                initialPositionMs = pos,
            )
        } else if (!retryItems.isNullOrEmpty()) {
            val ar = context.resources.configuration.locales[0].language == "ar"
            val ep = TvSession.disconnectedEpisode
            val pos = TvSession.disconnectedPositionMs
            val svc = TvSession.disconnectedServiceName
            if (autoReconnecting && svc != null) {
                AlertDialog(
                    onDismissRequest = { autoReconnecting = false },
                    title = { Text(if (ar) "جارٍ إعادة الاتصال بالتلفزيون…" else "Reconnecting to TV…") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text(if (ar) "انقطع الاتصال بـ $svc. نحاول استعادة الجلسة تلقائيًا عند نفس الموضع…"
                            else "Link to $svc dropped. Reconnecting automatically at your saved position…")
                        }
                    },
                    confirmButton = {
                        Button(onClick = {
                            val target = retryItems
                            autoReconnecting = false
                            TvSession.disconnectedOffer = null
                            reconnectDialog = Triple(target, ep, pos)
                        }) {
                            Text(if (ar) "اختيار جهاز" else "Choose device")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = {
                            autoReconnecting = false
                            TvSession.disconnectedOffer = null
                        }) {
                            Text(if (ar) "إغلاق" else "Close")
                        }
                    },
                )
            } else {
                AlertDialog(
                    onDismissRequest = { TvSession.disconnectedOffer = null },
                    title = { Text(if (ar) "انقطع الاتصال بالتلفزيون" else "Disconnected from TV") },
                    text = {
                        Text(if (ar) "توقف الاتصال بالشبكة المحلية. تم حفظ موضع المشاهدة ويمكنك إعادة الربط الآن."
                        else "The local network link dropped. Playback progress was saved and you can reconnect now.")
                    },
                    confirmButton = {
                        Button(onClick = {
                            val target = retryItems
                            TvSession.disconnectedOffer = null
                            reconnectDialog = Triple(target, ep, pos)
                        }) {
                            Text(if (ar) "إعادة الاتصال" else "Reconnect")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { TvSession.disconnectedOffer = null }) {
                            Text(if (ar) "إغلاق" else "Close")
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun TvRemote(session: TvSession) {
    val ar = LocalContext.current.resources.configuration.locales[0].language == "ar"
    fun tr(a: String, en: String) = if (ar) a else en
    if (!session.expanded) {
        Box(Modifier.fillMaxSize().systemBarsPadding().padding(end = 12.dp, bottom = 88.dp), contentAlignment = Alignment.BottomEnd) {
            FilledTonalButton(onClick = { session.expanded = true }) {
                Icon(Icons.Rounded.Tv, null)
                Spacer(Modifier.width(8.dp))
                Text(tr("تحكم بالبث", "TV remote"))
            }
        }
        return
    }
    var page by remember(session, session.server) { mutableIntStateOf(0) }
    var fontRefresh by remember { mutableIntStateOf(0) }
    var fontError by remember { mutableStateOf(false) }
    val importFont = rememberSubtitleFontImporter { result ->
        fontError = result.isFailure
        if (result.isSuccess) fontRefresh++
    }
    val fonts by produceState(emptyList<SubtitleFont>(), session, fontRefresh) {
        value = withContext(Dispatchers.IO) { SubtitleFonts.installed() }
    }
    val server = session.server
    fun hide() { session.expanded = false }
    AlertDialog(onDismissRequest = { if (page == 0) hide() else page = if (page == 3) 4 else 0 },
        title = {
            Column {
                Text(when (page) {
                    1 -> tr("الحلقات", "Episodes")
                    2 -> tr("الصوت", "Audio")
                    3 -> tr("خط مخصص", "Custom font")
                    4 -> tr("إعدادات الترجمة", "Subtitle controls")
                    5 -> tr("تغيير الفيديو", "Change video")
                    else -> "Google TV"
                }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(server.entries[session.episode].title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        },
        confirmButton = { Button(onClick = { hide() }) { Text(tr("إخفاء", "Hide")) } },
        dismissButton = { TextButton(onClick = session::end) { Text(tr("إنهاء البث", "End stream")) } },
        text = {
            if (session.changing) Column {
                Text(tr("جارٍ تبديل الفيديو…", "Switching video…"))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else key(page) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (page != 0) TextButton(onClick = { page = if (page == 3) 4 else 0 }) { Text(tr("رجوع", "Back")) }
                    if (page == 0) {
                        if (session.status.startsWith("OK ")) Text(tr("تم الاقتران. اضغط OK بالريموت أو تشغيل هنا.",
                            "Paired. Press OK on the TV or Play here."), color = MaterialTheme.colorScheme.primary)
                        else if (session.status.isNotBlank()) CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            if (session.durationMs > 0) LinearProgressIndicator(
                                progress = { (session.positionMs.toFloat() / session.durationMs).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text("${tvTime(session.positionMs)}   /   ${tvTime(session.durationMs)}", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (page == 4) Text(session.status.substringAfter('\n').substringAfter('\n'), style = MaterialTheme.typography.bodyMedium)
                    if (page == 0 && session.extended) {
                        FilledTonalButton(onClick = { page = 5 }, modifier = Modifier.fillMaxWidth()) { Text(tr("تغيير الفيديو", "Change video")) }
                    }
                    when (page) {
                        5 -> {
                            val downloads by DownloadsRepository.uiState.collectAsStateWithLifecycle()
                            val available = downloads.completedItems.filter { it.isPlayable }
                            if (available.isEmpty()) Text(tr("لا توجد تنزيلات جاهزة", "No downloads ready"))
                            available.forEach { video ->
                                val name = if (video.isEpisode) video.title + "  " +
                                    tvIsolate("S${video.seasonNumber}E${video.episodeNumber}") + "  " + video.episodeTitle.orEmpty() else video.title
                                TextButton(onClick = { session.replace(listOf(video)); page = 0 }, modifier = Modifier.fillMaxWidth()) {
                                    Text(name, modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                        1 -> server.entries.forEachIndexed { index, item ->
                            TextButton(onClick = { session.send(TvCommand.EPISODE, index); page = 0 }) {
                                Text((if (index == session.episode) "▶  " else "") + item.title)
                            }
                        }
                        2 -> {
                            if (session.audio.isEmpty()) Text(tr("لا توجد مسارات صوتية متاحة", "No available audio tracks"))
                            session.audio.forEachIndexed { index, name ->
                                TextButton(onClick = { session.send(TvCommand.AUDIO, index); page = 0 }) { Text(name) }
                            }
                        }
                        3 -> {
                            Text(tr("استورد ملفًا مرخّصًا مثل Arial أو Arial Bold ثم اضغط اسمه لإرساله لهذه الجلسة.",
                                "Import a licensed font such as Arial or Arial Bold. Tap its name to send it for this session."))
                            OutlinedButton(onClick = importFont) { Text(tr("استيراد خط من الجهاز", "Import font from device")) }
                            if (fontError) Text(tr("تعذّر فتح الخط", "Unable to load font"), color = MaterialTheme.colorScheme.error)
                            fonts.forEach { font ->
                                TextButton(onClick = { session.send(TvCommand.CUSTOM_FONT, font = font); page = 0 }) { Text(font.name) }
                            }
                        }
                        else -> {
                            @Composable fun control(label: String, cmd: TvCommand) {
                                OutlinedButton(onClick = { session.send(cmd) }) { Text(label) }
                            }
                            @Composable fun adjust(label: String, value: String, less: TvCommand, more: TvCommand) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(label, Modifier.weight(1f))
                                    control("−", less)
                                    if (value.isNotBlank()) {
                                        Text(
                                            text = value,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.padding(horizontal = 8.dp),
                                        )
                                    } else {
                                        Spacer(Modifier.width(6.dp))
                                    }
                                    control("+", more)
                                }
                            }
                            if (session.status.isBlank()) {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Text(tr("بانتظار رد التلفزيون…", "Waiting for TV…"))
                            } else if (session.status.startsWith("OK ")) {
                                Button(onClick = { session.send(TvCommand.TOGGLE) }, modifier = Modifier.fillMaxWidth()) {
                                    Text(tr("بدء العرض", "Start playback"))
                                }
                                if (server.entries.size > 1 && session.modern) {
                                    OutlinedButton(onClick = { page = 1 }) { Text(tr("الحلقات", "Episodes")) }
                                }
                            } else if (page == 0) {
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                        control("−10s", TvCommand.BACKWARD)
                                        Button(onClick = { session.send(TvCommand.TOGGLE) }) {
                                            Text(if (session.status.startsWith("▶")) tr("إيقاف", "Pause") else tr("تشغيل", "Play"))
                                        }
                                        control("+10s", TvCommand.FORWARD)
                                    }
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (server.entries.size > 1) {
                                        if (session.modern) OutlinedButton(onClick = { page = 1 }) { Text(tr("الحلقات", "Episodes")) }
                                        control(tr("السابقة", "Previous"), TvCommand.PREVIOUS)
                                        control(tr("التالية", "Next"), TvCommand.NEXT)
                                    }
                                    if (session.modern) OutlinedButton(onClick = { page = 2 }) { Text(tr("الصوت", "Audio")) }
                                    FilledTonalButton(onClick = { page = 4 }) { Text(tr("الترجمة", "Subtitles")) }
                                }
                                Text(session.status.lineSequence().take(2).joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { session.send(TvCommand.INFO) }) { Text(tr("إظهار التفاصيل على التلفزيون", "Show details on TV")) }
                            } else {
                                val summaryLines = if (session.ux1) emptyList() else session.status.lines()
                                val subTokens = if (session.ux1) emptyList() else summaryLines.getOrNull(2).orEmpty()
                                    .replace("\u2068", "").replace("\u2069", "")
                                    .split(Regex("\\s{2,}"))
                                val sub = session.subtitleState
                                val sizeVal = if (session.ux1) "${sub.sizePercent}%" else subTokens.getOrNull(1).orEmpty()
                                val posVal = if (session.ux1) "${sub.positionPercent}%" else subTokens.getOrNull(2).orEmpty().removePrefix("↑")
                                val lightVal = if (session.ux1) "${sub.brightnessPercent}%" else subTokens.getOrNull(3).orEmpty().removePrefix("☀").trim()
                                val delayVal = if (session.ux1) {
                                    if (sub.delayMs == 0) "0.0 s" else String.format(java.util.Locale.US, "%+.1f s", sub.delayMs / 1000.0)
                                } else subTokens.getOrNull(4).orEmpty()
                                val outlineVal = if (session.ux1) sub.outlineLevel.toString() else summaryLines.getOrNull(3).orEmpty()
                                    .replace("\u2068", "").replace("\u2069", "")
                                    .substringBefore("•").trim()
                                    .removePrefix(tr("الحدود", "Outline")).trim()
                                adjust(tr("الحجم", "Size"), sizeVal, TvCommand.SMALLER, TvCommand.BIGGER)
                                adjust(tr("الارتفاع", "Position"), posVal, TvCommand.LOWER, TvCommand.HIGHER)
                                adjust(tr("السطوع", "Brightness"), lightVal, TvCommand.DIMMER, TvCommand.LIGHTER)
                                adjust(tr("التوقيت  0.1 ث", "Delay  0.1 s"), delayVal, TvCommand.EARLIER, TvCommand.LATER)
                                if (session.modern) adjust(tr("الحدود", "Outline"), outlineVal, TvCommand.THINNER, TvCommand.THICKER)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    control(tr("إظهار أو إخفاء", "Toggle captions"), TvCommand.CAPTIONS)
                                    control(tr("الخط", "Font"), TvCommand.FONT)
                                    if (session.ux1) control(tr("لون النص", "Color"), TvCommand.TONE)
                                    if (session.modern) {
                                        OutlinedButton(onClick = { page = 3 }) { Text(tr("خط مخصص", "Send font")) }
                                        control(tr("الخلفية", "Box"), TvCommand.BOX)
                                        control(tr("الظل", "Shadow"), TvCommand.SHADOW)
                                    }
                                    control(tr("إعادة ضبط", "Reset"), TvCommand.RESET)
                                }
                            }
                        }
                    }
                }
            }
        })
}
