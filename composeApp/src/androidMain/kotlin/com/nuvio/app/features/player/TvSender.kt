package com.nuvio.app.features.player

import android.app.*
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
    private var wake: PowerManager.WakeLock? = null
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
        if (intent?.action == "stop" || active == null) {
            active?.close()
            stopSelf()
        } else {
            wake?.let { if (it.isHeld) it.release() }
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Nuvio:TvPlayback").apply { acquire(6 * 60 * 60 * 1000L) }
        }
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
    companion object {
        @Volatile internal var active: Socket? = null
    }
}

@Suppress("DEPRECATION")
@Composable
internal fun ReceiverControls(server: TvLanServer, items: List<DownloadItem>) {
    val context = LocalContext.current
    val ar = context.resources.configuration.locales[0].language == "ar"
    fun tr(a: String, en: String) = if (ar) a else en
    val devices = remember { mutableStateMapOf<String, NsdServiceInfo>() }
    var peer by remember { mutableStateOf<NsdServiceInfo?>(null) }
    var code by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf(false) }
    var scan by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val manager = remember { context.getSystemService(NsdManager::class.java) }
    val pending = remember(peer) { CompletableDeferred<Boolean>() }
    val commands = remember(peer) { Channel<TvCommand>(16) }
    val profile = remember(server) { ProfileRepository.activeProfileId }
    val phone = remember(peer) { Socket() }
    val service = remember { Intent(context, TvPlaybackService::class.java) }
    val destination = peer
    if (destination == null) {
        DisposableEffect(scan) {
            devices.clear()
            val callback = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(type: String) = Unit
                override fun onDiscoveryStopped(type: String) = Unit
                override fun onStartDiscoveryFailed(type: String, error: Int) { scope.launch { problem = true } }
                override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
                override fun onServiceFound(info: NsdServiceInfo) {
                    scope.launch { if (devices.size < 20) devices[info.serviceName] = info }
                }
                override fun onServiceLost(info: NsdServiceInfo) { scope.launch { devices.remove(info.serviceName) } }
            }
            runCatching { manager.discoverServices(ReceiverServiceType, NsdManager.PROTOCOL_DNS_SD, callback) }
                .onFailure { problem = true }
            onDispose { runCatching { manager.stopServiceDiscovery(callback) } }
        }
        Text(tr("افتح Nuvio Plus على التلفزيون", "Open Nuvio Plus on your TV"), style = MaterialTheme.typography.titleMedium)
        if (problem) Text(tr("انقطع الاتصال. تحقق من الشبكة ثم أعد المحاولة", "Connection ended. Check the network and retry."))
        if (devices.isEmpty()) Text(tr("أبحث عن تلفزيون على الشبكة المحلية…", "Finding TVs on this network…"))
        devices.values.toList().forEach { device ->
            Button(onClick = { problem = false; peer = device }, modifier = Modifier.fillMaxWidth()) {
                Text(device.serviceName.take(60))
            }
        }
        TextButton(onClick = { problem = false; scan++ }) { Text(tr("إعادة البحث", "Scan again")) }
        return
    }
    DisposableEffect(phone) {
        onDispose {
            pending.cancel()
            runCatching { phone.close() }
            if (TvPlaybackService.active === phone) {
                TvPlaybackService.active = null
                context.stopService(service)
            }
            server.onlyPeer = null
        }
    }
    LaunchedEffect(phone) {
        try {
            val resolved = CompletableDeferred<NsdServiceInfo>()
            manager.resolveService(destination, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, error: Int) {
                    resolved.completeExceptionally(IllegalStateException("NSD $error"))
                }
                override fun onServiceResolved(info: NsdServiceInfo) { resolved.complete(info) }
            })
            val info = withTimeoutOrNull(8000) { resolved.await() } ?: error("Discovery timeout")
            val address = if (android.os.Build.VERSION.SDK_INT >= 34) {
                info.hostAddresses.firstOrNull { it.isTvLanAddress() } ?: error("No private IPv4")
            } else requireNotNull(info.host)
            require(address.isTvLanAddress() && info.port in 1024..65535)
            withContext(Dispatchers.IO) {
                phone.connect(InetSocketAddress(address, info.port), 5000)
                phone.soTimeout = 6000
                val input = DataInputStream(phone.getInputStream().buffered())
                val output = DataOutputStream(phone.getOutputStream().buffered())
                output.writeUTF(ReceiverHello)
                output.flush()
                val pin = input.readUTF()
                require(pin.matches(Regex("[0-9]{6}")))
                withContext(Dispatchers.Main) { code = pin }
                check(withTimeoutOrNull(45000) { pending.await() } == true)
                phone.soTimeout = 45000
                check(input.readBoolean())
                phone.soTimeout = 10000
                withContext(Dispatchers.Main) {
                    check(profile == ProfileRepository.activeProfileId)
                    server.onlyPeer = address
                    TvPlaybackService.active = phone
                    androidx.core.content.ContextCompat.startForegroundService(context, service)
                }
                val resume = withContext(Dispatchers.Main) {
                    items.map { item ->
                        WatchProgressRepository.progressForVideo(item.videoId, item.parentMetaId,
                            item.seasonNumber, item.episodeNumber)?.takeUnless { it.isEffectivelyCompleted }
                            ?.lastPositionMs?.coerceIn(0L, 604800000L) ?: 0L
                    }
                }
                TvQueue(server.port, server.token, server.entries.mapIndexed { i, entry ->
                    TvEpisode(i.toString(), entry.title.take(512), entry.videoFileName,
                        if (entry.subtitleText.isNullOrBlank()) "" else entry.srtFileName, resume[i])
                }).write(output)
                var lastIndex = -1
                var lastPosition = 0L
                while (isActive) {
                    val action = withTimeoutOrNull(900) { commands.receive() } ?: TvCommand.POLL
                    withContext(Dispatchers.Main) { check(profile == ProfileRepository.activeProfileId) }
                    output.writeUTF(action.name)
                    output.flush()
                    val report = input.readUTF()
                    require(report.length <= 400)
                    val index = input.readInt()
                    val position = input.readLong()
                    val duration = input.readLong()
                    withContext(Dispatchers.Main) {
                        check(profile == ProfileRepository.activeProfileId)
                        status = report
                        if (index in items.indices && duration in 1L..604800000L && position in 1L..duration &&
                            (index != lastIndex || kotlin.math.abs(lastPosition - position) >= 10_000L ||
                                (action != TvCommand.POLL && position != lastPosition))) {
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
                }
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { problem = true }
        finally {
            if (peer === destination) { peer = null; status = ""; code = "" }
        }
    }
    Text(destination.serviceName, style = MaterialTheme.typography.titleMedium)
    if (status.isEmpty()) {
        if (code.isBlank()) LinearProgressIndicator() else {
            Text(code, style = MaterialTheme.typography.headlineLarge)
            Text(tr("تأكد من تطابق الرمز واضغط موافق بالريموت ثم أكّد هنا", "Match the code. Press OK on your TV and confirm here."))
            Button(onClick = { pending.complete(true); code = "" }) { Text(tr("الرمز مطابق", "Codes match")) }
        }
    } else {
        Text(status)
        Text(tr("يمكن إطفاء الشاشة. إغلاق النافذة يوقف البث.", "Screen off is supported. Closing this dialog ends playback."),
            style = MaterialTheme.typography.bodySmall)
        @Composable fun control(label: String, cmd: TvCommand) {
            OutlinedButton(onClick = { commands.trySend(cmd) }) { Text(label) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            control("−10s", TvCommand.BACKWARD)
            control("▶ / Ⅱ", TvCommand.TOGGLE)
            control("+10s", TvCommand.FORWARD)
            if (server.entries.size > 1) {
                control(tr("السابقة", "Previous"), TvCommand.PREVIOUS)
                control(tr("التالية", "Next"), TvCommand.NEXT)
            }
            control(tr("الترجمة", "Captions"), TvCommand.CAPTIONS)
            control(tr("الخط", "Font"), TvCommand.FONT)
            control("A−", TvCommand.SMALLER)
            control("A+", TvCommand.BIGGER)
            control("↓", TvCommand.LOWER)
            control("↑", TvCommand.HIGHER)
            control("☀−", TvCommand.DIMMER)
            control("☀+", TvCommand.LIGHTER)
            control("−0.1s", TvCommand.EARLIER)
            control("+0.1s", TvCommand.LATER)
            control(tr("إعادة ضبط", "Reset"), TvCommand.RESET)
            control(tr("التفاصيل", "Info"), TvCommand.INFO)
        }
    }
    TextButton(onClick = { peer = null; code = ""; status = "" }) {
        Text(tr("قطع الاتصال", "Disconnect"))
    }
}
