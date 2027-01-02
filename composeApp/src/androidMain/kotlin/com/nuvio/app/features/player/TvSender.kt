package com.nuvio.app.features.player

import com.nuvio.app.core.ui.NuvioMediaDialog
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.shape.RoundedCornerShape
import coil3.compose.AsyncImage
import com.nuvio.app.features.downloads.sortedForSeriesDownloads
import com.nuvio.app.core.ui.nuvio
import kotlin.math.roundToInt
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

    private fun actionIntent(action: String, code: Int) = PendingIntent.getService(
        this,
        code,
        Intent(this, TvPlaybackService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE,
    )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (android.os.Build.VERSION.SDK_INT < 26) { stopSelf(); return START_NOT_STICKY }
        val channel = "nuvio_tv"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel, "Nuvio TV", NotificationManager.IMPORTANCE_LOW))
        val ar = resources.configuration.locales[0].language == "ar"
        val live = TvSession.current
        val isPaused = live?.isPlayingNow == false
        val title = live?.server?.entries?.getOrNull(live.episode)?.title?.take(60) ?: "Nuvio TV"
        val toggleLabel = if (isPaused) {
            if (ar) "تشغيل" else "Play"
        } else {
            if (ar) "إيقاف" else "Pause"
        }
        val notification = Notification.Builder(this, channel)
            .setContentTitle(title)
            .setContentText(if (ar) "البث على Google TV" else "Casting on Google TV")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "−10s", actionIntent("back", 1)).build())
            .addAction(Notification.Action.Builder(null, toggleLabel, actionIntent("toggle", 2)).build())
            .addAction(Notification.Action.Builder(null, "+10s", actionIntent("forward", 3)).build())
            .addAction(Notification.Action.Builder(null, if (ar) "إنهاء" else "Stop", actionIntent("stop", 0)).build())
            .build()
        val fgsType = if (android.os.Build.VERSION.SDK_INT >= 29) {
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else 0
        androidx.core.app.ServiceCompat.startForeground(this, 7626, notification, fgsType)
        when (intent?.action) {
            "stop" -> {
                live?.end(byUser = true)
                stopSelf()
            }
            "toggle" -> live?.send(TvCommand.TOGGLE)
            "back" -> live?.send(TvCommand.BACKWARD)
            "forward" -> live?.send(TvCommand.FORWARD)
            else -> if (live == null) {
                stopSelf()
            } else {
                owner = live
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
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        runCatching { wifiLock?.let { if (it.isHeld) it.release() } }
        val bound = owner
        owner = null
        if (bound != null && TvSession.current === bound) bound.end(byUser = true)
        super.onDestroy()
    }
}

@Suppress("DEPRECATION")
private suspend fun resolveTv(manager: NsdManager, service: NsdServiceInfo): NsdServiceInfo? {
    val result = CompletableDeferred<NsdServiceInfo?>()
    val callback = object : NsdManager.ResolveListener {
        override fun onResolveFailed(info: NsdServiceInfo, error: Int) { result.complete(null) }
        override fun onServiceResolved(info: NsdServiceInfo) { result.complete(info) }
    }
    return try {
        manager.resolveService(service, callback)
        withTimeoutOrNull(4500L) { result.await() }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: RuntimeException) {
        null
    } finally {
        if (!result.isCompleted && android.os.Build.VERSION.SDK_INT >= 34) {
            runCatching { manager.stopServiceResolution(callback) }
        }
    }
}

@Suppress("DEPRECATION")
private fun NsdServiceInfo.privateHosts(): List<java.net.InetAddress> {
    if (port !in 1024..65535) return emptyList()
    val hosts = if (android.os.Build.VERSION.SDK_INT >= 34) hostAddresses else listOfNotNull(host)
    return hosts.filter { it.isTvLanAddress() }.distinct().take(3)
}

private suspend fun connectTv(
    info: NsdServiceInfo, pending: java.util.concurrent.atomic.AtomicReference<Socket?>,
): Socket? = withContext(Dispatchers.IO) {
    for (address in info.privateHosts()) {
        ensureActive()
        val socket = Socket()
        pending.set(socket)
        try {
            ensureActive()
            if (android.os.Build.VERSION.SDK_INT >= 33) info.network?.bindSocket(socket)
            socket.connect(InetSocketAddress(address, info.port), 3000)
            ensureActive()
            return@withContext socket
        } catch (error: Exception) {
            runCatching { socket.close() }
            if (error is CancellationException) throw error
        }
    }
    null
}

@Suppress("DEPRECATION")
@Composable
internal fun ReceiverControls(
    server: TvLanServer,
    items: List<DownloadItem>,
    initialEpisode: Int = 0,
    initialPositionMs: Long = 0L,
    streamRequest: TvCastStreamRequest? = null,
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
    val pendingSocket = remember(peer) { java.util.concurrent.atomic.AtomicReference<Socket?>() }
    var direct by remember { mutableStateOf(false) }
    var endpoint by remember { mutableStateOf("") }
    val destination = peer
    if (destination == null) {
        TextButton(onClick = { direct = !direct; failure = "" }) {
            Text(if (direct) tr("البحث التلقائي", "Automatic discovery") else tr("اتصال مباشر", "Direct connection"))
        }
        if (direct) {
            val address = tvDirectEndpoint(endpoint)
            OutlinedTextField(value = endpoint, onValueChange = { endpoint = it.take(24) },
                singleLine = true, label = { Text(tr("العنوان الظاهر على التلفزيون", "Address shown on TV")) },
                placeholder = { Text("192.168.1.20:45678") })
            if (failure.isNotBlank()) Text(failure, color = MaterialTheme.colorScheme.error)
            Button(enabled = address != null, onClick = {
                if (address != null) {
                    failure = ""
                    peer = NsdServiceInfo().apply {
                        serviceName = "Nuvio Plus TV"
                        serviceType = ReceiverServiceType
                        host = address.address
                        port = address.port
                        for (flag in listOf("controls", "queue4", "ux2", "subs1", "sync1", "replace1", "adjust1")) setAttribute(flag, "1")
                    }
                }
            }) { Text(tr("اتصال ومطابقة الرمز", "Connect and match code")) }
            return
        }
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
    DisposableEffect(pendingSocket) {
        onDispose {
            pending.cancel()
            pendingSocket.getAndSet(null)?.let { socket ->
                if (TvSession.current?.phone !== socket) runCatching { socket.close() }
            }
        }
    }
    LaunchedEffect(pendingSocket) {
        var stage = tr("تعذّر جلب عنوان التلفزيون. جرّب الاتصال المباشر.", "Could not resolve the TV address. Try direct connection.")
        try {
            val info = if (direct) destination else resolveTv(manager, destination) ?: run {
                delay(400)
                resolveTv(manager, destination) ?: error("Discovery timeout")
            }
            stage = tr("لم يظهر عنوان محلي صالح للتلفزيون. جرّب الاتصال المباشر.", "No local IPv4 address found. Try direct connection.")
            check(info.privateHosts().isNotEmpty())
            stage = tr("تعذّر فتح الاتصال. تحقق أن الجهازين على الشبكة المنزلية نفسها وأن العنوان حديث.",
                "TV unreachable. Check the home network and the address on the TV.")
            val phone = connectTv(info, pendingSocket) ?: error("TV unavailable")
            stage = tr("التلفزيون لم يكمل التحقق. أغلق أي جلسة سابقة على التلفزيون ثم أعد المحاولة.",
                "TV handshake failed. Close any previous TV session and retry.")
            val modern = info.attributes.containsKey("controls")
            val extended = modern && info.attributes.containsKey("queue4")
            withContext(Dispatchers.IO) {
                val ux1 = extended && info.attributes.containsKey("ux2")
                val ws1 = ux1 && info.attributes.containsKey("ws1")
                val keys = if (modern && info.attributes.containsKey("remember")) identity.keys() else null
                phone.soTimeout = 6000
                val input = DataInputStream(phone.getInputStream().buffered())
                val output = DataOutputStream(phone.getOutputStream().buffered())
                output.writeUTF(when {
                    ws1 -> if (keys != null) QueueWsHello else QueueWsPinHello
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
                    val session = TvSession(
                        app = context.applicationContext,
                        initialServer = server,
                        items = items,
                        phone = phone,
                        profile = profile,
                        modern = modern,
                        extended = extended,
                        multiSubtitles = extended && info.attributes.containsKey("subs1"),
                        smart = extended && info.attributes.containsKey("subs1") && info.attributes.containsKey("sync1"),
                        ux1 = ux1,
                        ws1 = ws1,
                        initialEpisode = initialEpisode,
                        initialPositionMs = initialPositionMs,
                        replaceAt = ux1 && info.attributes.containsKey("replace1"),
                        absoluteAdjust = ux1 && info.attributes.containsKey("adjust1"),
                        receiverFingerprint = verified?.fingerprint,
                        serviceName = destination.serviceName,
                        streamRequest = streamRequest,
                    )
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
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.nuvio.colors.surfaceCard, contentColor = MaterialTheme.nuvio.colors.textPrimary) {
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

// Only held in memory for an interrupted connection. Never reapply a numeric track
// index to a rebuilt list: the user's chosen file can move or disappear.
internal data class TvReconnectText(
    val profile: Int, val peer: String, val id: String, val videoUri: String,
    val source: String?, val delayMs: Int,
) {
    fun restore(owner: Int, fingerprint: String, entry: TvServedEntry): TvServedEntry {
        if (owner != profile || peer != fingerprint || entry.id != id || entry.videoUri != videoUri) return entry
        val index = if (source == null) -1 else entry.sources.indices.singleOrNull {
            it in entry.tracks.names.indices && entry.sources[it].url == source
        } ?: return entry
        return entry.copy(tracks = TvSubtitles(entry.tracks.names, index, if (index < 0) 0 else delayMs))
    }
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
    val smart: Boolean = false,
    val ux1: Boolean = false,
    val ws1: Boolean = false,
    private val initialEpisode: Int = 0,
    private val initialPositionMs: Long = 0L,
    val serviceName: String = "",
    private var streamRequest: TvCastStreamRequest? = null,
    private val receiverFingerprint: String? = null,
    private val replaceAt: Boolean = false,
    val absoluteAdjust: Boolean = false,
) {
    var server by mutableStateOf(initialServer)
        private set
    private data class Change(
        val server: TvLanServer,
        val items: List<DownloadItem>,
        val queue: TvQueue,
        val startEpisode: Int = 0,
        val startPositionMs: Long = 0L,
        val streamRequest: TvCastStreamRequest? = null,
    )
    private data class QueuedCommand(
        val action: TvAction,
        val font: SubtitleFont? = null,
        val fontHash: String = "",
    )
    private var pending: Change? = null
    var changing by mutableStateOf(false)
        private set
    var structuredPlaying by mutableStateOf<Boolean?>(null)
        private set
    var structuredBuffering by mutableStateOf(false)
        private set
    var structuredError by mutableStateOf(false)
        private set
    var structuredWaitingForPlay by mutableStateOf<Boolean?>(null)
        private set
    val isPlayingNow: Boolean
        get() = structuredPlaying ?: status.startsWith("▶")
    val isWaitingForPlay: Boolean
        get() = structuredWaitingForPlay ?: status.startsWith("OK ")

    private fun playlist(
        source: TvLanServer,
        downloads: List<DownloadItem>,
        stream: TvCastStreamRequest? = streamRequest,
    ): TvQueue {
        check(profile == ProfileRepository.activeProfileId)
        if (downloads.isNotEmpty()) {
            check(downloads.map { it.id } == source.entries.map { it.id })
        }
        val settings = PlayerSettingsRepository.uiState.value
        val firstDownload = downloads.firstOrNull()
        val metaId = firstDownload?.parentMetaId ?: stream?.parentMetaId.orEmpty()
        val metaType = firstDownload?.parentMetaType ?: stream?.parentMetaType.orEmpty()
        val saved = if (metaId.isNotBlank()) PlayerTrackPreferenceStorage.load(metaId) else null
        val original = settings.preferredAudioLanguage == AudioLanguageOption.ORIGINAL
        val originalCode = if ((original || settings.secondaryPreferredAudioLanguage == AudioLanguageOption.ORIGINAL) &&
            metaType.isNotBlank() && metaId.isNotBlank()
        ) {
            val meta = com.nuvio.app.features.details.MetaDetailsRepository.peek(metaType, metaId)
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
            val item = downloads.getOrNull(i)
            val resume = if (item != null) {
                WatchProgressRepository.progressForVideo(item.videoId, item.parentMetaId,
                    item.seasonNumber, item.episodeNumber)?.takeUnless { it.isEffectivelyCompleted }
                    ?.lastPositionMs?.coerceIn(0L, 604800000L) ?: 0L
            } else entry.resumeMs.coerceIn(0L, 604800000L)
            TvEpisode(if (smart) "sync1-$i" else i.toString(), entry.title.take(512), entry.videoFileName,
                if (entry.subtitleText.isNullOrBlank()) "" else entry.srtFileName, resume,
                if (multiSubtitles) entry.tracks else null)
        }, audio, palette.secondary.toArgb())
    }

    fun replace(downloads: List<DownloadItem>, startEpisode: Int = 0) {
        if (changing || current !== this || downloads.isEmpty()) return
        expanded = true
        if (streamRequest == null && items.map { it.id } == downloads.map { it.id }) {
            if (startEpisode in items.indices && startEpisode != episode) {
                send(TvCommand.EPISODE, startEpisode)
            }
            return
        }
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
                val safeEp = startEpisode.coerceIn(0, (downloads.size - 1).coerceAtLeast(0))
                pending = Change(replacement, downloads, playlist(replacement, downloads, null), startEpisode = safeEp)
                check(commands.trySend(QueuedCommand(TvAction(TvCommand.REPLACE))).isSuccess)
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

    fun replaceStream(request: TvCastStreamRequest) {
        if (changing || current !== this) return
        expanded = true
        if (!extended) {
            val ar = app.resources.configuration.locales[0].language == "ar"
            android.widget.Toast.makeText(app,
                if (ar) "حدّث تطبيق التلفزيون لتبديل الفيديو" else "Update the TV app to switch videos",
                android.widget.Toast.LENGTH_LONG).show()
            return
        }
        changing = true
        scope.launch {
            var prepared: TvLanServer? = null
            try {
                check(profile == ProfileRepository.activeProfileId)
                val entry = withContext(Dispatchers.IO) { prepareTvServedEntryForStream(app, request) }
                check(profile == ProfileRepository.activeProfileId && current === this@TvSession)
                val fontNames = withContext(Dispatchers.IO) { SubtitleFonts.installed().associate { it.id to it.name } }
                val replacement = TvLanServer(app, listOf(entry), { PlayerSettingsRepository.uiState.value.subtitleStyle },
                    fontNameProvider = { fontId -> fontNames[fontId] },
                    hostAddress = phone.localAddress.hostAddress)
                prepared = replacement
                replacement.onlyPeer = phone.inetAddress
                pending = Change(
                    server = replacement,
                    items = emptyList(),
                    queue = playlist(replacement, emptyList(), request),
                    startEpisode = 0,
                    startPositionMs = request.initialPositionMs,
                    streamRequest = request,
                )
                check(commands.trySend(QueuedCommand(TvAction(TvCommand.REPLACE))).isSuccess)
                prepared = null
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                pending = null
                changing = false
                android.widget.Toast.makeText(app, if (app.resources.configuration.locales[0].language == "ar")
                    "تعذّر تجهيز البث الجديد" else "Could not prepare the new stream", android.widget.Toast.LENGTH_LONG).show()
            } finally { prepared?.close() }
        }
    }

    companion object {
        var current by mutableStateOf<TvSession?>(null)
            private set
        var reconnectText: TvReconnectText? = null
        var disconnectedOffer by mutableStateOf<List<DownloadItem>?>(null)
        var disconnectedStream by mutableStateOf<TvCastStreamRequest?>(null)
        var disconnectedEpisode by mutableIntStateOf(0)
        var disconnectedPositionMs by mutableLongStateOf(0L)
        var disconnectedServiceName by mutableStateOf<String?>(null)
    }

    private val scope = MainScope()
    private val commands = Channel<QueuedCommand>(32)
    private val stopDispatched = CompletableDeferred<Unit>()
    private val service = Intent(app, TvPlaybackService::class.java)
    @Volatile private var endedByUser = false
    var expanded by mutableStateOf(true)
    var status by mutableStateOf("")
    var positionMs by mutableLongStateOf(initialPositionMs)
    var durationMs by mutableLongStateOf(-1L)
    var episode by mutableIntStateOf(initialEpisode)
    var audio by mutableStateOf(emptyList<String>())
    var subtitleState by mutableStateOf(TvSubtitleState())
    var pendingSeekMs by mutableLongStateOf(-1L)
        private set
    private var pendingSeekSentAtMs = 0L

    private var syncJob: Job? = null
    private var requestId = 0
    private var lastSyncMode = -1
    @Volatile private var pendingCustomFont: SubtitleFont? = null
    @Volatile private var fontUploadTriggered = false

    private fun syncRequest(id: Int, track: Int, mode: Int) {
        if (id <= 0) {
            syncJob?.cancel()
            return
        }
        if (changing || requestId == id) return
        requestId = id
        lastSyncMode = mode
        syncJob?.cancel()
        val currentServer = server
        val index = episode
        val entry = server.entries.getOrNull(index) ?: return
        val item = items.getOrNull(index)
        val activeStream = streamRequest
        val selected = entry.sources.getOrNull(track)
        val target = entry.timingTarget
        if (selected == null || target == null) {
            scope.launch { commands.send(QueuedCommand(TvAction(TvCommand.NO_FIT, id, index))) }
            return
        }
        val priorDelay = if (ux1 && subtitleState.selectedSubtitleTrack == track) subtitleState.delayMs else null
        val device = DeviceSubtitleStorage.requireStore()
        val epoch = device.generation(profile)
        fun valid() = current === this && currentServer === server && !changing && requestId == id &&
            episode == index && ProfileRepository.activeProfileId == profile && device.generation(profile) == epoch
        syncJob = scope.launch {
            val reply = try {
                val metaType = item?.parentMetaType ?: activeStream?.parentMetaType.orEmpty()
                val metaId = item?.parentMetaId ?: activeStream?.parentMetaId.orEmpty()
                val language = if (metaType.isNotBlank() && metaId.isNotBlank()) {
                    com.nuvio.app.features.details.MetaDetailsRepository.peek(metaType, metaId)?.language
                } else null
                withContext(Dispatchers.IO) {
                    val cache = timingFiles(target, entry.videoUri, selected.url)
                    if (mode == 3) {
                        val prior = if (valid()) cache.undo() else null
                        if (prior != null && valid()) {
                            withContext(Dispatchers.Main) {
                                if (valid()) {
                                    val key = tvTrackDelayKey(target, selected.url)
                                    PlayerTrackPreferenceStorage.saveSubtitleDelayMs(key, prior)
                                }
                            }
                        }
                        TvCommand.SYNCED
                    } else {
                        val (raw, outcome) = SmartSync.analyzeFile(
                            app, SmartSource(entry.videoUri, entry.sourceHeaders, original = language),
                            SmartText(selected.url, selected.headers, selected.language), entry.sources.map { SmartText(it.url, it.headers, it.language) },
                            SmartMode.entries[mode],
                        )
                        val output = outcome.output
                        ensureActive()
                        when {
                            output == null -> TvCommand.NO_FIT
                            !output.changed -> TvCommand.ALIGNED
                            else -> {
                                val initialDelay = priorDelay
                                    ?: PlayerTrackPreferenceStorage.loadSubtitleDelayMs(tvTrackDelayKey(target, selected.url))
                                    ?: if (entry.tracks.selected == track) entry.tracks.delayMs else 0
                                synchronized(device) { if (valid()) cache.save(requireNotNull(raw), output, initialDelay) }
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
            if (valid()) commands.send(QueuedCommand(TvAction(reply, id, index)))
        }
    }

    private fun persistTvSubtitleDelay(episodeIndex: Int, trackIndex: Int, delayMs: Int) {
        val entry = server.entries.getOrNull(episodeIndex) ?: return
        val selected = entry.sources.getOrNull(trackIndex) ?: return
        val target = entry.timingTarget ?: return
        val key = tvTrackDelayKey(target, selected.url)
        PlayerTrackPreferenceStorage.saveSubtitleDelayMs(key, delayMs)
    }

    val currentPoster: String? get() = items.getOrNull(episode)?.poster ?: streamRequest?.poster

    fun adjustText(command: TvCommand, value: Int, videoIndex: Int, track: Int) {
        if (absoluteAdjust && !changing && videoIndex == episode && command.isAdjustment) {
            commands.trySend(QueuedCommand(TvAction(command, track, videoIndex, value.toLong())))
        }
    }

    fun send(cmd: TvCommand, index: Int = -1, font: SubtitleFont? = null) {
        if (!changing) commands.trySend(QueuedCommand(TvAction(cmd, index, episode), font))
    }

    fun seekTo(targetMs: Long) {
        if (changing || current !== this || !ux1) return
        val clamped = targetMs.coerceIn(0L, durationMs.takeIf { it > 0L } ?: 604800000L)
        pendingSeekMs = clamped
        pendingSeekSentAtMs = android.os.SystemClock.elapsedRealtime()
        commands.trySend(QueuedCommand(TvAction(TvCommand.SEEK_TO, episode = episode, value = clamped)))
    }

    fun switchEngine(mode: TvEnginePreference, preset: TvMpvPreset? = null) {
        if (changing || current !== this || !ux1) return
        val presetCode = preset?.code ?: subtitleState.mpvPreset
        commands.trySend(QueuedCommand(TvAction(TvCommand.SWITCH_ENGINE, mode.mode, presetCode)))
    }

    fun selectBuiltinFont(fontIndex: Int) {
        if (changing || current !== this || !ux1) return
        commands.trySend(QueuedCommand(TvAction(TvCommand.BUILTIN_FONT, fontIndex.coerceIn(0, 7), episode)))
    }

    fun sendCustomFontWithCheck(font: SubtitleFont) {
        if (changing || current !== this) return
        if (!ux1) {
            send(TvCommand.CUSTOM_FONT, font = font)
            return
        }
        scope.launch {
            val bytes = withContext(Dispatchers.IO) { SubtitleFontStorage.read(font.id) }
            if (bytes == null || !isSupportedSubtitleFont("font.ttf", bytes)) return@launch
            val hash = tvFontFingerprint(bytes)
            pendingCustomFont = font
            fontUploadTriggered = false
            commands.trySend(QueuedCommand(TvAction(TvCommand.FONT_CHECK), font, hash))
        }
    }

    fun resumeOnTablet() {
        val currentItem = items.getOrNull(episode)
        val currentStream = streamRequest
        val pos = positionMs.coerceAtLeast(0L)
        end(byUser = true)
        TvResumeBridge.requestResume(
            TvResumeOnTabletRequest(
                downloadItem = currentItem,
                streamRequest = currentStream,
                positionMs = pos,
            ),
        )
    }

    fun end(byUser: Boolean = true) {
        if (current !== this) return
        if (byUser) {
            endedByUser = true
            reconnectText = null
            disconnectedOffer = null
            disconnectedStream = null
            disconnectedEpisode = 0
            disconnectedPositionMs = 0L
            disconnectedServiceName = null
        }
        current = null
        val dyingPhone = phone
        val dyingPending = pending?.server
        val dyingServer = server
        if (byUser) {
            val queued = commands.trySend(QueuedCommand(TvAction(TvCommand.STOP))).isSuccess
            if (queued) {
                CoroutineScope(Dispatchers.IO).launch {
                    withTimeoutOrNull(180L) { stopDispatched.await() }
                    runCatching { dyingPhone.close() }
                    runCatching { dyingPending?.close() }
                    runCatching { dyingServer.close() }
                    withContext(Dispatchers.Main) {
                        commands.close()
                        scope.cancel()
                        if (current == null) app.stopService(service)
                    }
                }
                return
            }
        }
        commands.close()
        scope.cancel()
        if (current == null) app.stopService(service)
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { dyingPhone.close() }
            runCatching { dyingPending?.close() }
            runCatching { dyingServer.close() }
        }
    }

    fun start(input: DataInputStream, output: DataOutputStream, pairing: TvPairing) {
        check(current == null && profile == ProfileRepository.activeProfileId)
        reconnectText = null
        disconnectedOffer = null
        disconnectedStream = null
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
                    val queue = withContext(Dispatchers.Main) { playlist(server, items, streamRequest) }
                    pairing.start(queue, output, extended, ux = ux1, startEpisode = initialEpisode, startPositionMs = initialPositionMs)
                    if (!ux1 && initialEpisode > 0) commands.trySend(QueuedCommand(TvAction(TvCommand.EPISODE, initialEpisode, 0)))
                    if (ux1) {
                        val preferredFontId = PlayerSettingsRepository.uiState.value.subtitleStyle.appearance.fontId
                        when (preferredFontId) {
                            "noto_arabic" -> commands.trySend(QueuedCommand(TvAction(TvCommand.BUILTIN_FONT, 4)))
                            "cairo" -> commands.trySend(QueuedCommand(TvAction(TvCommand.BUILTIN_FONT, 6)))
                            else -> {
                                val installed = SubtitleFonts.installed().firstOrNull { it.id == preferredFontId }
                                val bytes = installed?.let { SubtitleFontStorage.read(it.id) }
                                if (installed != null && bytes != null && isSupportedSubtitleFont("font.ttf", bytes)) {
                                    val hash = tvFontFingerprint(bytes)
                                    pendingCustomFont = installed
                                    fontUploadTriggered = false
                                    commands.trySend(QueuedCommand(TvAction(TvCommand.FONT_CHECK), installed, hash))
                                }
                            }
                        }
                    }
                    if (ws1) {
                        phone.soTimeout = TvWsReadTimeoutMs
                        val ws = TvWebSocketChannel(input, output, isClient = true)
                        var lastIndex = -1
                        var lastPosition = 0L
                        var lastObservedEp = -1
                        var lastObservedTrack = -1
                        var lastObservedDelay = Int.MIN_VALUE
                        var lastSentType = TvCommand.POLL
                        coroutineScope {
                            val pinger = launch(Dispatchers.IO) {
                                while (isActive) {
                                    delay(TvWsPingIntervalMs)
                                    ws.sendPing()
                                }
                            }
                            val writer = launch(Dispatchers.IO) {
                                var seq = 0L
                                for (next in commands) {
                                    var action = next.action
                                    val font = next.font
                                    withContext(Dispatchers.Main) { check(profile == ProfileRepository.activeProfileId) }
                                    val bytes = font?.let { SubtitleFontStorage.read(it.id) }
                                    if (action.type == TvCommand.CUSTOM_FONT && font != null && (bytes == null || !isSupportedSubtitleFont("font.ttf", bytes))) {
                                        continue
                                    }
                                    if (action.type == TvCommand.FONT_CHECK && (font == null || next.fontHash.isBlank())) {
                                        continue
                                    }
                                    var replacementQueue: TvQueue? = null
                                    if (action.type == TvCommand.REPLACE || action.type == TvCommand.REPLACE_AT) {
                                        val change = withContext(Dispatchers.Main) { requireNotNull(pending) }
                                        if (action.type == TvCommand.REPLACE && replaceAt) {
                                            action = TvAction(TvCommand.REPLACE_AT, episode = change.startEpisode, value = change.startPositionMs)
                                        }
                                        replacementQueue = change.queue
                                    }
                                    val cmd = TvWsCommand(
                                        seq = ++seq,
                                        action = action,
                                        fontHash = if (action.type == TvCommand.FONT_CHECK) next.fontHash.take(64) else null,
                                        fontLabel = if (action.type == TvCommand.FONT_CHECK || action.type == TvCommand.CUSTOM_FONT) font?.name?.take(80) else null,
                                        fontBytes = if (action.type == TvCommand.CUSTOM_FONT) bytes else null,
                                        queue = replacementQueue,
                                    )
                                    lastSentType = action.type
                                    ws.sendText(cmd.toJson())
                                    if (action.type == TvCommand.REPLACE || action.type == TvCommand.REPLACE_AT) {
                                        withContext(Dispatchers.Main) {
                                            val pendingChange = pending
                                            if (pendingChange != null) {
                                                val previous = server
                                                server = pendingChange.server
                                                items = pendingChange.items
                                                streamRequest = pendingChange.streamRequest
                                                pending = null
                                                changing = false
                                                lastIndex = -1
                                                lastPosition = 0L
                                                lastObservedEp = -1
                                                lastObservedTrack = -1
                                                lastObservedDelay = Int.MIN_VALUE
                                                previous.close()
                                                if (action.type == TvCommand.REPLACE && pendingChange.startEpisode in pendingChange.server.entries.indices && pendingChange.startEpisode > 0) {
                                                    commands.trySend(QueuedCommand(TvAction(TvCommand.EPISODE, pendingChange.startEpisode, 0)))
                                                }
                                            }
                                        }
                                    }
                                    if (action.type == TvCommand.STOP) {
                                        stopDispatched.complete(Unit)
                                        ws.sendClose()
                                        break
                                    }
                                }
                            }
                            try {
                                while (isActive) {
                                    val rawState = ws.readTextMessage() ?: break
                                    val state = TvWsState.fromJson(rawState)
                                    val index = state.episode
                                    val position = state.positionMs
                                    val duration = state.durationMs
                                    val subState = state.subtitle
                                    withContext(Dispatchers.Main) {
                                        check(profile == ProfileRepository.activeProfileId)
                                        if (index !in server.entries.indices) return@withContext
                                        episode = index
                                        if (subState != null) subtitleState = subState
                                        if (smart) syncRequest(state.syncId, state.syncTrack, state.syncMode)
                                        audio = state.audio
                                        status = state.report
                                        structuredPlaying = state.isPlaying
                                        structuredBuffering = state.isBuffering
                                        structuredError = state.hasError
                                        structuredWaitingForPlay = state.waitingForPlay
                                        if (subState?.playbackReady == true && !changing) {
                                            val resume = TvHandoff.confirm(server.entries[index].videoUri)
                                            if (resume != null && duration > 0 && kotlin.math.abs(resume - position) > 1200L) {
                                                durationMs = duration
                                                seekTo(resume)
                                            }
                                        }
                                        positionMs = position
                                        durationMs = duration
                                        if (pendingSeekMs >= 0L) {
                                            val elapsed = android.os.SystemClock.elapsedRealtime() - pendingSeekSentAtMs
                                            if (kotlin.math.abs(position - pendingSeekMs) <= 2500L || elapsed >= 2500L) {
                                                pendingSeekMs = -1L
                                            }
                                        }
                                        if (subState != null) {
                                            if (subState.needsCustomFont && !fontUploadTriggered) {
                                                pendingCustomFont?.let { font ->
                                                    fontUploadTriggered = true
                                                    commands.trySend(QueuedCommand(TvAction(TvCommand.CUSTOM_FONT), font))
                                                }
                                            }
                                            if (smart && state.syncTrack >= 0 && lastObservedEp == index && lastObservedTrack == state.syncTrack &&
                                                lastObservedDelay != Int.MIN_VALUE && subState.delayMs != lastObservedDelay && !changing &&
                                                !(lastSentType == TvCommand.SYNCED && lastSyncMode == 3)) {
                                                persistTvSubtitleDelay(index, state.syncTrack, subState.delayMs)
                                            }
                                            if (state.syncTrack >= 0) {
                                                lastObservedEp = index
                                                lastObservedTrack = state.syncTrack
                                                lastObservedDelay = subState.delayMs
                                            } else {
                                                lastObservedTrack = -1
                                                lastObservedDelay = Int.MIN_VALUE
                                            }
                                        }
                                        if (duration in 1L..604800000L && position in 1L..duration &&
                                            (index != lastIndex || kotlin.math.abs(lastPosition - position) >= 10_000L ||
                                                ((changing || lastSentType != TvCommand.POLL) && position != lastPosition))) {
                                            val item = items.getOrNull(index)
                                            val playback = if (item != null) {
                                                check(item.id == server.entries[index].id)
                                                WatchProgressPlaybackSession(profile, item.contentType, item.parentMetaId,
                                                    item.parentMetaType, item.videoId, item.title, item.logo, item.poster, item.background,
                                                    item.seasonNumber, item.episodeNumber, item.episodeTitle, item.episodeThumbnail)
                                            } else streamRequest?.takeIf { it.videoId.isNotBlank() && it.parentMetaId.isNotBlank() }?.let { s ->
                                                WatchProgressPlaybackSession(profile, s.contentType.orEmpty(), s.parentMetaId,
                                                    s.parentMetaType, s.videoId, s.title, s.logo, s.poster, s.background,
                                                    s.seasonNumber, s.episodeNumber, s.episodeTitle, null)
                                            }
                                            if (playback != null) {
                                                WatchProgressRepository.upsertPlaybackProgress(playback, PlayerPlaybackSnapshot(
                                                    isLoading = false, durationMs = duration, positionMs = position), syncRemote = false)
                                            }
                                            lastIndex = index
                                            lastPosition = position
                                        }
                                    }
                                }
                            } finally {
                                pinger.cancel()
                                writer.cancel()
                            }
                        }
                        return@withContext
                    }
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
                            if (action.type == TvCommand.REPLACE || action.type == TvCommand.REPLACE_AT) {
                                val next = requireNotNull(pending)
                                val previous = server
                                server = next.server
                                items = next.items
                                streamRequest = next.streamRequest
                                pending = null
                                changing = false
                                lastIndex = -1
                                lastPosition = 0L
                                lastObservedEp = -1
                                lastObservedTrack = -1
                                lastObservedDelay = Int.MIN_VALUE
                                previous.close()
                                if (action.type == TvCommand.REPLACE && next.startEpisode in next.server.entries.indices && next.startEpisode > 0) {
                                    commands.trySend(QueuedCommand(TvAction(TvCommand.EPISODE, next.startEpisode, 0)))
                                }
                            }
                            require(index in server.entries.indices)
                            episode = index
                            if (subState != null) subtitleState = subState
                            if (smart) syncRequest(syncId, syncTrack, syncMode)
                            audio = choices
                            status = report
                            if (subState?.playbackReady == true && !changing) {
                                val resume = TvHandoff.confirm(server.entries[index].videoUri)
                                if (resume != null && duration > 0 && kotlin.math.abs(resume - position) > 1200L) {
                                    durationMs = duration
                                    seekTo(resume)
                                }
                            }
                            positionMs = position
                            durationMs = duration
                            if (pendingSeekMs >= 0L) {
                                val elapsed = android.os.SystemClock.elapsedRealtime() - pendingSeekSentAtMs
                                if (kotlin.math.abs(position - pendingSeekMs) <= 2500L || elapsed >= 2500L) {
                                    pendingSeekMs = -1L
                                }
                            }
                            if (subState != null) {
                                if (subState.needsCustomFont && !fontUploadTriggered) {
                                    pendingCustomFont?.let { font ->
                                        fontUploadTriggered = true
                                        commands.trySend(QueuedCommand(TvAction(TvCommand.CUSTOM_FONT), font))
                                    }
                                }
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
                            if (duration in 1L..604800000L && position in 1L..duration &&
                                (index != lastIndex || kotlin.math.abs(lastPosition - position) >= 10_000L ||
                                    ((changing || action.type != TvCommand.POLL) && position != lastPosition))) {
                                val item = items.getOrNull(index)
                                val playback = if (item != null) {
                                    check(item.id == server.entries[index].id)
                                    WatchProgressPlaybackSession(profile, item.contentType, item.parentMetaId,
                                        item.parentMetaType, item.videoId, item.title, item.logo, item.poster, item.background,
                                        item.seasonNumber, item.episodeNumber, item.episodeTitle, item.episodeThumbnail)
                                } else streamRequest?.takeIf { it.videoId.isNotBlank() && it.parentMetaId.isNotBlank() }?.let { s ->
                                    WatchProgressPlaybackSession(profile, s.contentType.orEmpty(), s.parentMetaId,
                                        s.parentMetaType, s.videoId, s.title, s.logo, s.poster, s.background,
                                        s.seasonNumber, s.episodeNumber, s.episodeTitle, null)
                                }
                                if (playback != null) {
                                    WatchProgressRepository.upsertPlaybackProgress(playback, PlayerPlaybackSnapshot(
                                        isLoading = false, durationMs = duration, positionMs = position), syncRemote = false)
                                }
                                lastIndex = index
                                lastPosition = position
                            }
                        }
                        val next = withTimeoutOrNull(650) { commands.receive() }
                        action = next?.action ?: TvAction(TvCommand.POLL)
                        val font = next?.font
                        withContext(Dispatchers.Main) { check(profile == ProfileRepository.activeProfileId) }
                        val bytes = font?.let { SubtitleFontStorage.read(it.id) }
                        if (action.type == TvCommand.CUSTOM_FONT && font != null && (bytes == null || !isSupportedSubtitleFont("font.ttf", bytes))) {
                            action = TvAction(TvCommand.POLL)
                        }
                        if (action.type == TvCommand.FONT_CHECK && (font == null || next?.fontHash.isNullOrBlank())) {
                            action = TvAction(TvCommand.POLL)
                        }
                        if (action.type == TvCommand.REPLACE && replaceAt) {
                            val change = withContext(Dispatchers.Main) { requireNotNull(pending) }
                            action = TvAction(TvCommand.REPLACE_AT, episode = change.startEpisode, value = change.startPositionMs)
                        }
                        action.write(output)
                        if (action.type == TvCommand.REPLACE || action.type == TvCommand.REPLACE_AT) {
                            withContext(Dispatchers.Main) { requireNotNull(pending).queue }.write(output, true)
                        }
                        if (action.type == TvCommand.FONT_CHECK && font != null && !next?.fontHash.isNullOrBlank()) {
                            output.writeUTF(requireNotNull(next).fontHash.take(64))
                            output.writeUTF(font.name.take(80))
                        }
                        if (action.type == TvCommand.CUSTOM_FONT && font != null && bytes != null) {
                            output.writeUTF(font.name.take(80))
                            output.writeInt(bytes.size)
                            output.write(bytes)
                        }
                        output.flush()
                        if (action.type == TvCommand.STOP) {
                            stopDispatched.complete(Unit)
                            break
                        }
                    }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                if (!endedByUser && ProfileRepository.activeProfileId == profile) {
                    val idx = episode
                    val pos = positionMs
                    val dur = durationMs
                    if (dur in 1L..604800000L && pos in 1L..dur) {
                        val item = items.getOrNull(idx)
                        val playback = if (item != null) {
                            WatchProgressPlaybackSession(profile, item.contentType, item.parentMetaId,
                                item.parentMetaType, item.videoId, item.title, item.logo, item.poster, item.background,
                                item.seasonNumber, item.episodeNumber, item.episodeTitle, item.episodeThumbnail)
                        } else streamRequest?.takeIf { it.videoId.isNotBlank() && it.parentMetaId.isNotBlank() }?.let { s ->
                            WatchProgressPlaybackSession(profile, s.contentType.orEmpty(), s.parentMetaId,
                                s.parentMetaType, s.videoId, s.title, s.logo, s.poster, s.background,
                                s.seasonNumber, s.episodeNumber, s.episodeTitle, null)
                        }
                        if (playback != null) {
                            WatchProgressRepository.upsertPlaybackProgress(playback, PlayerPlaybackSnapshot(
                                isLoading = false, durationMs = dur, positionMs = pos), syncRemote = false)
                        }
                    }
                    val entry = server.entries.getOrNull(idx)
                    val text = subtitleState
                    val source = entry?.sources?.getOrNull(text.selectedSubtitleTrack)
                    reconnectText = if (ux1 && !changing && entry != null && receiverFingerprint != null &&
                        text.playbackReady && (!text.captionsEnabled || source != null)) {
                        TvReconnectText(profile, receiverFingerprint, entry.id, entry.videoUri,
                            if (text.captionsEnabled) source?.url else null, text.delayMs.coerceIn(-60000, 60000))
                    } else null
                    disconnectedEpisode = idx.coerceIn(0, (server.entries.size - 1).coerceAtLeast(0))
                    disconnectedPositionMs = pos.coerceAtLeast(0L)
                    disconnectedServiceName = serviceName.takeIf { it.isNotBlank() }
                    disconnectedOffer = items.takeIf { it.isNotEmpty() }
                    disconnectedStream = streamRequest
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
    streamRequest: TvCastStreamRequest? = null,
): Boolean {
    val manager = context.getSystemService(NsdManager::class.java) ?: return false
    val profile = ProfileRepository.activeProfileId
    val savedText = TvSession.reconnectText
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
                    if (tvServiceMatches(info.serviceType, info.serviceName, targetServiceName)) {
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
                val info = resolveTv(manager, service)
                if (info != null && info.attributes.containsKey("controls") && info.attributes.containsKey("remember")) {
                    val extended = info.attributes.containsKey("queue4")
                    val ux1 = extended && info.attributes.containsKey("ux2")
                    val ws1 = ux1 && info.attributes.containsKey("ws1")
                    val pendingSocket = java.util.concurrent.atomic.AtomicReference<Socket?>()
                    val socket = try {
                        connectTv(info, pendingSocket)
                    } catch (cancel: CancellationException) {
                        runCatching { pendingSocket.get()?.close() }
                        throw cancel
                    }
                    if (socket != null) {
                        var server: TvLanServer? = null
                        var handedOff = false
                        try {
                            val (input, output, verified, pairing) = withContext(Dispatchers.IO) {
                                socket.soTimeout = 5000
                                val input = DataInputStream(socket.getInputStream().buffered())
                                val output = DataOutputStream(socket.getOutputStream().buffered())
                                output.writeUTF(when {
                                    ws1 -> QueueWsHello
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
                                val entries = if (streamRequest != null) {
                                    listOf(prepareTvServedEntryForStream(context, streamRequest.copy(initialPositionMs = initialPositionMs)))
                                } else {
                                    prepareTvServedEntries(context, items)
                                }
                                check(entries.isNotEmpty())
                                val fontNames = SubtitleFonts.installed().associate { it.id to it.name }
                                val localHost = socket.localAddress?.hostAddress
                                    ?.takeIf { it.isNotBlank() && it != "0.0.0.0" && !it.startsWith("127.") && !it.contains(':') }
                                server = TvLanServer(
                                    context = context.applicationContext,
                                    entries = entries.mapIndexed { index, entry ->
                                        if (ux1 && index == initialEpisode && savedText != null)
                                            savedText.restore(profile, verified.fingerprint, entry) else entry
                                    },
                                    styleProvider = { PlayerSettingsRepository.uiState.value.subtitleStyle },
                                    fontNameProvider = { fontId -> fontNames[fontId] },
                                    hostAddress = localHost,
                                )
                                listOf(input, output, verified, pairing)
                            }
                            @Suppress("UNCHECKED_CAST")
                            withContext(Dispatchers.Main) {
                                check(TvSession.current == null && ProfileRepository.activeProfileId == profile)
                                val session = TvSession(
                                    app = context.applicationContext,
                                    initialServer = requireNotNull(server),
                                    items = items,
                                    phone = socket,
                                    profile = profile,
                                    modern = true,
                                    extended = extended,
                                    multiSubtitles = extended && info.attributes.containsKey("subs1"),
                                    smart = extended && info.attributes.containsKey("subs1") && info.attributes.containsKey("sync1"),
                                    ux1 = ux1,
                                    ws1 = ws1,
                                    initialEpisode = initialEpisode,
                                    initialPositionMs = initialPositionMs,
                                    replaceAt = ux1 && info.attributes.containsKey("replace1"),
                                    absoluteAdjust = ux1 && info.attributes.containsKey("adjust1"),
                                    receiverFingerprint = (verified as TvPeer).fingerprint,
                                    serviceName = targetServiceName,
                                    streamRequest = streamRequest,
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

private data class TvReconnectTarget(
    val items: List<DownloadItem>,
    val episode: Int,
    val positionMs: Long,
    val stream: TvCastStreamRequest? = null,
)

@Composable
internal fun TvSessionHost() {
    val session = TvSession.current
    val retryItems = TvSession.disconnectedOffer
    val retryStream = TvSession.disconnectedStream
    var reconnectDialog by remember { mutableStateOf<TvReconnectTarget?>(null) }
    val context = LocalContext.current
    val theme by ThemeSettingsRepository.selectedTheme.collectAsStateWithLifecycle()
    val amoled by ThemeSettingsRepository.amoledEnabled.collectAsStateWithLifecycle()
    val custom by ThemeSettingsRepository.customThemeColors.collectAsStateWithLifecycle()
    val hasRetryTarget = !retryItems.isNullOrEmpty() || retryStream != null
    var autoReconnecting by remember(retryItems, retryStream) {
        mutableStateOf(hasRetryTarget && TvSession.disconnectedServiceName != null)
    }
    LaunchedEffect(retryItems, retryStream, autoReconnecting) {
        val targetItems = retryItems.orEmpty()
        val targetStream = retryStream
        val targetService = TvSession.disconnectedServiceName
        if (session == null && autoReconnecting && (targetItems.isNotEmpty() || targetStream != null) && targetService != null) {
            val reconnected = trySilentTvReconnect(
                context = context,
                items = targetItems,
                targetServiceName = targetService,
                initialEpisode = TvSession.disconnectedEpisode,
                initialPositionMs = TvSession.disconnectedPositionMs,
                streamRequest = targetStream,
            )
            if (!reconnected) autoReconnecting = false
        } else if (targetItems.isEmpty() && targetStream == null || targetService == null) {
            autoReconnecting = false
        }
    }
    NuvioTheme(appTheme = theme, amoled = amoled, customThemeColors = custom) {
        if (session != null) {
            TvRemote(session)
        } else if (reconnectDialog != null) {
            val target = requireNotNull(reconnectDialog)
            TvCastDialog(
                items = target.items,
                onDismiss = { reconnectDialog = null },
                initialEpisode = target.episode,
                initialPositionMs = target.positionMs,
                streamRequest = target.stream,
            )
        } else if (hasRetryTarget) {
            val ar = context.resources.configuration.locales[0].language == "ar"
            val ep = TvSession.disconnectedEpisode
            val pos = TvSession.disconnectedPositionMs
            val svc = TvSession.disconnectedServiceName
            val itemsSnapshot = retryItems.orEmpty()
            if (autoReconnecting && svc != null) {
                NuvioMediaDialog(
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
                            autoReconnecting = false
                            TvSession.disconnectedOffer = null
                            TvSession.disconnectedStream = null
                            reconnectDialog = TvReconnectTarget(itemsSnapshot, ep, pos, retryStream)
                        }) {
                            Text(if (ar) "اختيار جهاز" else "Choose device")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = {
                            autoReconnecting = false
                            TvSession.disconnectedOffer = null
                            TvSession.disconnectedStream = null
                        }) {
                            Text(if (ar) "إغلاق" else "Close")
                        }
                    },
                )
            } else {
                NuvioMediaDialog(
                    onDismissRequest = {
                        TvSession.disconnectedOffer = null
                        TvSession.disconnectedStream = null
                    },
                    title = { Text(if (ar) "انقطع الاتصال بالتلفزيون" else "Disconnected from TV") },
                    text = {
                        Text(if (ar) "توقف الاتصال بالشبكة المحلية. تم حفظ موضع المشاهدة ويمكنك إعادة الربط الآن."
                        else "The local network link dropped. Playback progress was saved and you can reconnect now.")
                    },
                    confirmButton = {
                        Button(onClick = {
                            TvSession.disconnectedOffer = null
                            TvSession.disconnectedStream = null
                            reconnectDialog = TvReconnectTarget(itemsSnapshot, ep, pos, retryStream)
                        }) {
                            Text(if (ar) "إعادة الاتصال" else "Reconnect")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = {
                            TvSession.disconnectedOffer = null
                            TvSession.disconnectedStream = null
                        }) {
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
        Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.navigationBarsPadding()) {
                if (session.durationMs > 0L) {
                    com.nuvio.app.core.ui.NuvioProgressBar(
                        progress = session.positionMs.toFloat() / session.durationMs,
                        height = 3.dp,
                    )
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { session.expanded = true }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Tv, tr("تحكم بالبث", "TV remote"))
                        Spacer(Modifier.width(8.dp))
                        Text(session.server.entries.getOrNull(session.episode)?.title.orEmpty(),
                            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { session.send(TvCommand.TOGGLE) }) {
                        Text(if (session.isPlayingNow) tr("إيقاف مؤقت", "Pause") else tr("تشغيل", "Play"))
                    }
                }
            }
        }
        return
    }
    var page by remember(session, session.server) { mutableIntStateOf(0) }
    var subtitleTab by remember(session, session.server) { mutableIntStateOf(0) }
    var confirmStop by remember(session) { mutableStateOf(false) }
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
    val sub = session.subtitleState
    val currentTitle = server.entries.getOrNull(session.episode)?.title.orEmpty()
    fun hide() { session.expanded = false }
    if (confirmStop) {
        NuvioMediaDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text(tr("إنهاء البث؟", "End this stream?")) },
            text = { Text(currentTitle) },
            confirmButton = { TextButton(onClick = session::end) {
                Text(tr("إنهاء البث", "End stream"), color = MaterialTheme.colorScheme.error)
            } },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text(tr("إلغاء", "Cancel")) } },
        )
        return
    }
    NuvioMediaDialog(
        onDismissRequest = { if (page == 0) hide() else page = if (page == 3) 4 else 0 },
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = when (page) {
                        1 -> tr("الحلقات", "Episodes")
                        2 -> tr("الصوت", "Audio")
                        3 -> tr("خط مخصص", "Custom font")
                        4 -> tr("إعدادات الترجمة", "Subtitle controls")
                        5 -> tr("تغيير الفيديو", "Change video")
                        6 -> tr("المحرك والجودة", "Engine & quality")
                        else -> session.serviceName.ifBlank { "Google TV" }
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (page == 0) Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    session.currentPoster?.let { poster ->
                        AsyncImage(model = poster, contentDescription = null, contentScale = ContentScale.Crop,
                            modifier = Modifier.size(54.dp, 80.dp).clip(RoundedCornerShape(9.dp)))
                    }
                    Column(Modifier.weight(1f)) {
                        val parts = currentTitle.split(" - ", limit = 3)
                        Text(parts.first(), style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (parts.size > 1) Text(parts.drop(1).joinToString(" · ") { tvIsolate(it) },
                            style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (page == 0 && sub.mediaBadges.isNotBlank()) {
                    Text(
                        text = sub.mediaBadges,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { hide() }) { Text(tr("إخفاء", "Hide")) } },
        dismissButton = { if (page == 0) TextButton(onClick = { confirmStop = true }) { Text(tr("إنهاء البث", "End stream"), color = MaterialTheme.colorScheme.error) } },
        text = {
            if (session.changing) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(tr("جارٍ تبديل الفيديو…", "Switching video…"))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            } else key(page) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (page != 0) TextButton(onClick = { page = if (page == 3) 4 else 0 }) { Text(tr("رجوع", "Back")) }
                    if (page == 0) {
                        if (session.isWaitingForPlay) {
                            Text(
                                tr("تم الاقتران. اضغط OK بالريموت أو تشغيل هنا.", "Paired. Press OK on the TV or Play here."),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        } else if (session.status.isNotBlank()) {
                            var dragging by remember(session.episode, server) { mutableStateOf(false) }
                            var previewMs by remember(session.episode, server) { mutableLongStateOf(0L) }
                            val duration = session.durationMs
                            val livePos = if (session.pendingSeekMs >= 0L) session.pendingSeekMs else session.positionMs
                            val shownPos = if (dragging) previewMs else livePos.coerceAtLeast(0L)
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                if (duration > 0L) {
                                    if (session.ux1) {
                                        Slider(
                                            value = shownPos.toFloat().coerceIn(0f, duration.toFloat()),
                                            onValueChange = {
                                                dragging = true
                                                previewMs = it.toLong()
                                            },
                                            onValueChangeFinished = {
                                                val target = previewMs
                                                dragging = false
                                                session.seekTo(target)
                                            },
                                            valueRange = 0f..duration.toFloat().coerceAtLeast(1f),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    } else {
                                        LinearProgressIndicator(
                                            progress = { (shownPos.toFloat() / duration).coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("${tvTime(shownPos)}  /  ${tvTime(duration)}", style = MaterialTheme.typography.bodySmall)
                                    val stateLabel = when {
                                        session.structuredError -> tr("خطأ في التشغيل", "Playback error")
                                        session.structuredBuffering -> tr("جارٍ التحميل…", "Buffering…")
                                        session.ux1 && sub.bufferedMs >= 1000L ->
                                            if (ar) "مخزّن ${sub.bufferedMs / 1000} ث" else "${sub.bufferedMs / 1000}s buf"
                                        else -> null
                                    }
                                    if (stateLabel != null) {
                                        CompositionLocalProvider(
                                            LocalLayoutDirection provides if (ar) LayoutDirection.Rtl else LayoutDirection.Ltr,
                                        ) {
                                            Text(
                                                text = stateLabel,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (session.structuredError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    when (page) {
                        5 -> {
                            val downloads by DownloadsRepository.uiState.collectAsStateWithLifecycle()
                            val available = downloads.completedItems.filter { it.isPlayable }
                            if (available.isEmpty()) Text(tr("لا توجد تنزيلات جاهزة", "No downloads ready"))
                            available.forEach { video ->
                                val name = if (video.isEpisode) video.title + "  " +
                                    tvIsolate("S${video.seasonNumber}E${video.episodeNumber}") + "  " + video.episodeTitle.orEmpty() else video.title
                                TextButton(onClick = {
                                    val playlist = if (video.isEpisode) available.filter {
                                        it.isEpisode && it.parentMetaId == video.parentMetaId && it.parentMetaType == video.parentMetaType
                                    }.sortedForSeriesDownloads() else listOf(video)
                                    session.replace(playlist, playlist.indexOfFirst { it.id == video.id }.coerceAtLeast(0))
                                    page = 0
                                }, modifier = Modifier.fillMaxWidth()) {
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
                            Text(tr("استورد ملفًا مرخّصًا مثل Arial أو Arial Bold ثم اضغط اسمه. يتم التحقق تلقائيًا لتجنب إعادة الإرسال.",
                                "Import a licensed font such as Arial or Arial Bold, then tap it. TV caches fonts automatically by checksum."))
                            OutlinedButton(onClick = importFont) { Text(tr("استيراد خط من الجهاز", "Import font from device")) }
                            if (fontError) Text(tr("تعذّر فتح الخط", "Unable to load font"), color = MaterialTheme.colorScheme.error)
                            fonts.forEach { font ->
                                TextButton(onClick = { session.sendCustomFontWithCheck(font); page = 4 }) { Text(font.name) }
                            }
                        }
                        6 -> {
                            val activeEngine = TvEngineType.fromCode(sub.engineCode)
                            val activeMode = TvEnginePreference.fromMode(sub.engineMode)
                            val activePreset = TvMpvPreset.fromCode(sub.mpvPreset)
                            Text(
                                text = tr("المحرك الفعلي الحالي: ", "Active engine: ") +
                                    if (activeEngine == TvEngineType.MPV) "MPV" else "ExoPlayer",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            if (sub.mediaBadges.isNotBlank()) {
                                Text(sub.mediaBadges, style = MaterialTheme.typography.bodySmall)
                            }
                            Text(tr("اختيار المحرك", "Engine selection"), style = MaterialTheme.typography.labelLarge)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(
                                    TvEnginePreference.AUTO to tr("تلقائي", "Auto"),
                                    TvEnginePreference.EXO to "ExoPlayer",
                                    TvEnginePreference.MPV to "MPV",
                                ).forEach { (mode, label) ->
                                    FilterChip(
                                        selected = activeMode == mode,
                                        onClick = { session.switchEngine(mode, activePreset) },
                                        label = { Text(label) },
                                    )
                                }
                            }
                            if (activeMode == TvEnginePreference.MPV || activeEngine == TvEngineType.MPV) {
                                Text(tr("إعدادات MPV", "MPV profile"), style = MaterialTheme.typography.labelLarge)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(
                                        TvMpvPreset.AUTO to tr("تلقائي", "Auto"),
                                        TvMpvPreset.CINEMA to tr("سينمائي", "Cinema"),
                                        TvMpvPreset.REMUX to "Remux",
                                        TvMpvPreset.COMPAT to tr("توافق", "Compat"),
                                    ).forEach { (preset, label) ->
                                        FilterChip(
                                            selected = activePreset == preset,
                                            onClick = { session.switchEngine(activeMode, preset) },
                                            label = { Text(label) },
                                        )
                                    }
                                }
                            }
                        }
                        else -> {
                            @Composable fun control(label: String, cmd: TvCommand) {
                                OutlinedButton(onClick = { session.send(cmd) }) { Text(label) }
                            }
                            @Composable fun adjust(label: String, value: String, less: TvCommand, more: TvCommand) {
                                val command = when (more) {
                                    TvCommand.BIGGER -> TvCommand.SET_SIZE
                                    TvCommand.HIGHER -> TvCommand.SET_POSITION
                                    TvCommand.LIGHTER -> TvCommand.SET_LIGHT
                                    TvCommand.LATER -> TvCommand.SET_DELAY
                                    else -> null
                                }
                                val video = session.episode
                                val track = sub.selectedSubtitleTrack
                                var drag by remember(video, track, more) { mutableStateOf<Float?>(null) }
                                val level = when (command) {
                                    TvCommand.SET_SIZE -> sub.sizePercent * 46 / 100f
                                    TvCommand.SET_POSITION -> sub.positionPercent.toFloat()
                                    TvCommand.SET_LIGHT -> sub.brightnessPercent.toFloat()
                                    else -> sub.delayMs / 100f
                                }
                                val range = when (command) {
                                    TvCommand.SET_SIZE -> 22f..86f
                                    TvCommand.SET_POSITION -> 1f..75f
                                    TvCommand.SET_LIGHT -> 10f..100f
                                    else -> -600f..600f
                                }
                                val shown = drag?.let {
                                    when (command) {
                                        TvCommand.SET_SIZE -> "${(it * 100 / 46).roundToInt()}%"
                                        TvCommand.SET_DELAY -> "${it.roundToInt() / 10.0} s"
                                        else -> "${it.roundToInt()}%"
                                    }
                                } ?: value
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                        IconButton(onClick = { session.send(less) }) { Text("−", style = MaterialTheme.typography.titleLarge) }
                                        Text(shown, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                        IconButton(onClick = { session.send(more) }) { Text("+", style = MaterialTheme.typography.titleLarge) }
                                    }
                                }
                                if (session.absoluteAdjust && command != null) {
                                    Slider(value = (drag ?: level).coerceIn(range), valueRange = range,
                                        onValueChange = { drag = it },
                                        onValueChangeFinished = {
                                            drag?.let { session.adjustText(command,
                                                it.roundToInt() * if (command == TvCommand.SET_DELAY) 100 else 1, video, track) }
                                            drag = null
                                        })
                                    if (command == TvCommand.SET_DELAY) TextButton(onClick = {
                                        session.adjustText(command, 0, video, track)
                                    }) { Text(tr("تصفير التوقيت", "Reset timing")) }
                                }
                            }
                            if (session.status.isBlank()) {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Text(tr("بانتظار رد التلفزيون…", "Waiting for TV…"))
                            } else if (session.isWaitingForPlay) {
                                Button(onClick = { session.send(TvCommand.TOGGLE) }, modifier = Modifier.fillMaxWidth()) {
                                    Text(tr("بدء العرض", "Start playback"))
                                }
                                if (server.entries.size > 1 && session.modern) {
                                    OutlinedButton(onClick = { page = 1 }) { Text(tr("الحلقات", "Episodes")) }
                                }
                            } else if (page == 0) {
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                                        if (server.entries.size > 1) {
                                            IconButton(onClick = { session.send(TvCommand.PREVIOUS) }, enabled = session.episode > 0) { Icon(Icons.Rounded.SkipPrevious, tr("السابقة", "Previous")) }
                                        }
                                        IconButton(onClick = { session.send(TvCommand.BACKWARD) }) { Text("−10s") }
                                        FilledIconButton(onClick = { session.send(TvCommand.TOGGLE) }, modifier = Modifier.size(56.dp)) {
                                            val playing = session.isPlayingNow
                                            Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                                if (playing) tr("إيقاف مؤقت", "Pause") else tr("تشغيل", "Play"), Modifier.size(32.dp))
                                        }
                                        IconButton(onClick = { session.send(TvCommand.FORWARD) }) { Text("+10s") }
                                        if (server.entries.size > 1) {
                                            IconButton(onClick = { session.send(TvCommand.NEXT) }, enabled = session.episode < server.entries.lastIndex) { Icon(Icons.Rounded.SkipNext, tr("التالية", "Next")) }
                                        }
                                    }
                                }
                                var showSessionOptions by remember(session) { mutableStateOf(false) }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    FilledTonalButton(onClick = { page = 4 }) { Text(tr("الترجمة", "Subtitles")) }
                                    if (session.modern) OutlinedButton(onClick = { page = 2 }) { Text(tr("الصوت", "Audio")) }
                                    if (server.entries.size > 1 && session.modern) {
                                        OutlinedButton(onClick = { page = 1 }) { Text(tr("الحلقات", "Episodes")) }
                                    }
                                }
                                if (session.ux1) {
                                    FilledTonalButton(
                                        onClick = session::resumeOnTablet,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(tr("متابعة على هذا الجهاز", "Continue on this device"))
                                    }
                                }
                                if (!session.ux1) Text(
                                    tr("تحكم أساسي. حدّث التطبيق على الجهازين لاختيار المسارات والسحب.",
                                        "Basic controls. Update both devices for track selection and seeking."),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                TextButton(onClick = { showSessionOptions = !showSessionOptions }) {
                                    Text(if (showSessionOptions) tr("إعدادات الجلسة ▴", "Session options ▴") else tr("إعدادات الجلسة ▾", "Session options ▾"))
                                }
                                if (showSessionOptions) {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (session.ux1) OutlinedButton(onClick = { page = 6 }) { Text(tr("المحرك", "Engine")) }
                                        if (session.extended) OutlinedButton(onClick = { page = 5 }) { Text(tr("تغيير الفيديو", "Change video")) }
                                        OutlinedButton(onClick = { session.send(TvCommand.INFO) }) { Text(tr("معلومات التشغيل على التلفزيون", "Playback info on TV")) }
                                    }
                                }
                            } else {
                                val tabs = listOf(tr("المسارات", "Tracks"), tr("المظهر", "Style"), tr("التوقيت والمزامنة", "Timing & sync"))
                                if (session.ux1) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    tabs.forEachIndexed { i, name ->
                                        FilterChip(selected = i == subtitleTab, onClick = { subtitleTab = i }, label = { Text(name) })
                                    }
                                }
                                if (session.ux1 && subtitleTab == 0) {
                                    Text(tr("مسار الترجمة", "Subtitle track"), style = MaterialTheme.typography.labelLarge)
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        FilterChip(
                                            selected = !sub.captionsEnabled || sub.selectedSubtitleTrack < 0,
                                            onClick = { session.send(TvCommand.SUBTITLE_TRACK, -1) },
                                            label = { Text(tr("إيقاف", "Off")) },
                                        )
                                        sub.subtitleNames.forEachIndexed { idx, trackName ->
                                            FilterChip(
                                                selected = sub.captionsEnabled && sub.selectedSubtitleTrack == idx,
                                                onClick = { session.send(TvCommand.SUBTITLE_TRACK, idx) },
                                                label = { Text(trackName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                            )
                                        }
                                    }
                                }
                                if (!session.ux1 || subtitleTab == 2) {
                                    val delay = if (session.ux1) "${sub.delayMs / 1000.0} s" else session.status.lines().getOrNull(2)?.substringAfterLast("  ").orEmpty()
                                    if (!session.ux1 || sub.captionsEnabled && sub.selectedSubtitleTrack >= 0) {
                                        adjust(tr("التوقيت  0.1 ث", "Delay  0.1 s"), delay, TvCommand.EARLIER, TvCommand.LATER)
                                    } else Text(tr("اختر ترجمة أولًا", "Select a subtitle first"))
                                }
                                if (subtitleTab == 2 && session.ux1) {
                                    Text(tr("مزامنة الترجمة", "Subtitle sync"), style = MaterialTheme.typography.labelLarge)
                                    val unavailable = when {
                                        !session.smart -> tr("حدّث مستقبل التلفزيون لاستخدام المزامنة", "Update the TV receiver to use sync")
                                        !sub.captionsEnabled || sub.selectedSubtitleTrack < 0 ->
                                            tr("اختر ترجمة من المسارات", "Choose a subtitle in Tracks")
                                        sub.selectedSubtitleTrack !in server.entries.getOrNull(session.episode)?.sources.orEmpty().indices ->
                                            tr("اختر ملف ترجمة خارجيًا للمزامنة", "Select an external subtitle file to sync")
                                        else -> null
                                    }
                                    if (unavailable != null) Text(unavailable, style = MaterialTheme.typography.bodySmall)
                                    else {
                                        var showAdvancedTvSync by remember(session.episode, sub.selectedSubtitleTrack) { mutableStateOf(false) }
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            OutlinedButton(onClick = { session.send(TvCommand.SMART_SYNC, 0) }) { Text(tr("مزامنة تلقائية", "Auto sync")) }
                                            OutlinedButton(onClick = { session.send(TvCommand.SMART_SYNC, 3) }) { Text(tr("استعادة الأصل", "Restore")) }
                                            TextButton(onClick = { showAdvancedTvSync = !showAdvancedTvSync }) {
                                                Text(if (showAdvancedTvSync) tr("خيارات متقدمة ▴", "Advanced ▴") else tr("خيارات متقدمة ▾", "Advanced ▾"))
                                            }
                                        }
                                        if (showAdvancedTvSync) {
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                OutlinedButton(onClick = { session.send(TvCommand.SMART_SYNC, 1) }) { Text(tr("الصوت فقط", "Audio only")) }
                                                OutlinedButton(onClick = { session.send(TvCommand.SMART_SYNC, 2) }) { Text(tr("المراجع فقط", "References only")) }
                                            }
                                        }
                                    }
                                }
                                if (!session.ux1 || subtitleTab == 1) {
                                val summaryLines = if (session.ux1) emptyList() else session.status.lines()
                                val subTokens = if (session.ux1) emptyList() else summaryLines.getOrNull(2).orEmpty()
                                    .replace("\u2068", "").replace("\u2069", "")
                                    .split(Regex("\\s{2,}"))
                                val sizeVal = if (session.ux1) "${sub.sizePercent}%" else subTokens.getOrNull(1).orEmpty()
                                val posVal = if (session.ux1) "${sub.positionPercent}%" else subTokens.getOrNull(2).orEmpty().removePrefix("↑")
                                val lightVal = if (session.ux1) "${sub.brightnessPercent}%" else subTokens.getOrNull(3).orEmpty().removePrefix("☀").trim()
                                val outlineVal = if (session.ux1) sub.outlineLevel.toString() else summaryLines.getOrNull(3).orEmpty()
                                    .replace("\u2068", "").replace("\u2069", "")
                                    .substringBefore("•").trim()
                                    .removePrefix(tr("الحدود", "Outline")).trim()
                                var showStyleDetails by remember(session) { mutableStateOf(false) }
                                adjust(tr("الحجم", "Size"), sizeVal, TvCommand.SMALLER, TvCommand.BIGGER)
                                adjust(tr("الارتفاع", "Position"), posVal, TvCommand.LOWER, TvCommand.HIGHER)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    control(tr("إظهار أو إخفاء", "Toggle captions"), TvCommand.CAPTIONS)
                                    TextButton(onClick = { showStyleDetails = !showStyleDetails }) {
                                        Text(if (showStyleDetails) tr("الخط والسطوع والحدود ▴", "Font, brightness & outline ▴") else tr("الخط والسطوع والحدود ▾", "Font, brightness & outline ▾"))
                                    }
                                }
                                if (showStyleDetails) {
                                    adjust(tr("السطوع", "Brightness"), lightVal, TvCommand.DIMMER, TvCommand.LIGHTER)
                                    if (session.modern) adjust(tr("الحدود", "Outline"), outlineVal, TvCommand.THINNER, TvCommand.THICKER)
                                    if (session.ux1) {
                                        Text(tr("الخط العربي والنظام", "Fonts"), style = MaterialTheme.typography.labelLarge)
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            listOf(
                                                4 to "Noto Arabic",
                                                5 to "Noto Bold",
                                                6 to "Cairo",
                                                7 to "Cairo Bold",
                                                0 to tr("الافتراضي", "Sans"),
                                            ).forEach { (idx, label) ->
                                                FilterChip(
                                                    selected = sub.fontIndex == idx,
                                                    onClick = { session.selectBuiltinFont(idx) },
                                                    label = { Text(label) },
                                                )
                                            }
                                        }
                                    }
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        control(tr("الخط", "Font"), TvCommand.FONT)
                                        if (session.ux1) control(tr("لون النص", "Color"), TvCommand.TONE)
                                        if (session.modern) {
                                            OutlinedButton(onClick = { page = 3 }) { Text(tr("خط مخصص", "Send font")) }
                                            control(tr("الخلفية", "Box"), TvCommand.BOX)
                                            control(tr("الظل", "Shadow"), TvCommand.SHADOW)
                                        }
                                        control(tr("ضبط المظهر", "Reset style"), TvCommand.RESET)
                                    }
                                }
                                }
                            }
                        }
                    }
                }
            }
        },
    )
}
