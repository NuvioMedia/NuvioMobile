package com.nuvio.app.features.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.PendingIntent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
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
            TvSession.current?.end()
            stopSelf()
        } else {
            owner = TvSession.current
            wake?.let { if (it.isHeld) it.release() }
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Nuvio:TvPlayback").apply { acquire(6 * 60 * 60 * 1000L) }
        }
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        owner?.end()
        super.onDestroy()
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
        if (devices.isEmpty() && !problem) {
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
        TextButton(onClick = { problem = false; scan++ }) { Text(tr("إعادة البحث", "Scan again")) }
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
            val address = if (android.os.Build.VERSION.SDK_INT >= 34) {
                info.hostAddresses.firstOrNull { it.isTvLanAddress() } ?: error("No private IPv4")
            } else requireNotNull(info.host)
            require(address.isTvLanAddress() && info.port in 1024..65535)
            withContext(Dispatchers.IO) {
                val keys = if (modern && info.attributes.containsKey("remember")) identity.keys() else null
                phone.connect(InetSocketAddress(address, info.port), 5000)
                phone.soTimeout = 6000
                val input = DataInputStream(phone.getInputStream().buffered())
                val output = DataOutputStream(phone.getOutputStream().buffered())
                output.writeUTF(if (keys != null) RememberHello else if (modern) ReceiverControlsHello else ReceiverHello)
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
                phone.soTimeout = 20000
                withContext(Dispatchers.Main) {
                    check(profile == ProfileRepository.activeProfileId)
                    val session = TvSession(context.applicationContext, server, items, phone, profile, modern)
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
    val server: TvLanServer,
    private val items: List<DownloadItem>,
    val phone: Socket,
    private val profile: Int,
    val modern: Boolean,
) {
    companion object {
        var current by mutableStateOf<TvSession?>(null)
            private set
    }

    private val scope = MainScope()
    private val commands = Channel<Pair<TvAction, SubtitleFont?>>(24)
    private val service = Intent(app, TvPlaybackService::class.java)
    var expanded by mutableStateOf(true)
    var status by mutableStateOf("")
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(-1L)
    var episode by mutableIntStateOf(0)
    var audio by mutableStateOf(emptyList<String>())

    fun send(cmd: TvCommand, index: Int = -1, font: SubtitleFont? = null) {
        commands.trySend(TvAction(cmd, index, episode) to font)
    }

    fun end() {
        if (current !== this) return
        current = null
        commands.close()
        runCatching { phone.close() }
        server.close()
        scope.cancel()
        app.stopService(service)
    }

    fun start(input: DataInputStream, output: DataOutputStream, pairing: TvPairing) {
        check(current == null && profile == ProfileRepository.activeProfileId)
        server.onlyPeer = phone.inetAddress
        current = this
        try {
            androidx.core.content.ContextCompat.startForegroundService(app, service)
        } catch (e: Exception) {
            end()
            throw e
        }
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val resume = withContext(Dispatchers.Main) {
                        items.map { item ->
                            WatchProgressRepository.progressForVideo(item.videoId, item.parentMetaId,
                                item.seasonNumber, item.episodeNumber)?.takeUnless { it.isEffectivelyCompleted }
                                ?.lastPositionMs?.coerceIn(0L, 604800000L) ?: 0L
                        }
                    }
                    val queue = TvQueue(server.port, server.token, server.entries.mapIndexed { i, entry ->
                        TvEpisode(i.toString(), entry.title.take(512), entry.videoFileName,
                            if (entry.subtitleText.isNullOrBlank()) "" else entry.srtFileName, resume[i])
                    })
                    withContext(Dispatchers.Main) { check(profile == ProfileRepository.activeProfileId) }
                    pairing.start(queue, output)
                    var lastIndex = -1
                    var lastPosition = 0L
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
                        withContext(Dispatchers.Main) {
                            check(profile == ProfileRepository.activeProfileId)
                            require(index in items.indices)
                            episode = index
                            audio = choices
                            status = report
                            positionMs = position
                            durationMs = duration
                            if (index in items.indices && duration in 1L..604800000L && position in 1L..duration &&
                                (index != lastIndex || kotlin.math.abs(lastPosition - position) >= 10_000L ||
                                    (action.type != TvCommand.POLL && position != lastPosition))) {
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
                android.widget.Toast.makeText(app, "Nuvio TV · " +
                    if (app.resources.configuration.locales[0].language == "ar") "انقطع الاتصال" else "Disconnected",
                    android.widget.Toast.LENGTH_SHORT).show()
            } finally { end() }
        }
    }
}

@Composable
internal fun TvSessionHost() {
    val session = TvSession.current ?: return
    MaterialTheme(colorScheme = darkColorScheme(
        primary = androidx.compose.ui.graphics.Color(0xFF76EFCC),
        onPrimary = androidx.compose.ui.graphics.Color(0xFF071722),
        surfaceContainerHigh = androidx.compose.ui.graphics.Color(0xFF102332),
        secondaryContainer = androidx.compose.ui.graphics.Color(0xFF1B4249),
        onSecondaryContainer = androidx.compose.ui.graphics.Color.White,
    )) { TvRemote(session) }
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
    var page by remember(session) { mutableIntStateOf(0) }
    val fonts by produceState(emptyList<SubtitleFont>(), session) {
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
                    else -> "Google TV"
                }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(server.entries[session.episode].title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        },
        confirmButton = { Button(onClick = { hide() }) { Text(tr("إخفاء", "Hide")) } },
        dismissButton = { TextButton(onClick = session::end) { Text(tr("إنهاء البث", "End stream")) } },
        text = {
            key(page) {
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
                    when (page) {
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
                            Text(tr("أرسل خطًا موثوقًا تملك إذن مشاركته. يُستخدم لهذه الجلسة فقط.",
                                "Send a trusted font you may share. Used for this session only."))
                            if (fonts.isEmpty()) Text(tr("أضف الخط من إعدادات الترجمة أولًا", "Import a font in subtitle settings first"))
                            fonts.forEach { font ->
                                TextButton(onClick = { session.send(TvCommand.CUSTOM_FONT, font = font); page = 0 }) { Text(font.name) }
                            }
                        }
                        else -> {
                            @Composable fun control(label: String, cmd: TvCommand) {
                                OutlinedButton(onClick = { session.send(cmd) }) { Text(label) }
                            }
                            @Composable fun adjust(label: String, less: TvCommand, more: TvCommand) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(label, Modifier.weight(1f))
                                    control("−", less)
                                    Spacer(Modifier.width(6.dp))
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
                                adjust(tr("الحجم", "Size"), TvCommand.SMALLER, TvCommand.BIGGER)
                                adjust(tr("الارتفاع", "Position"), TvCommand.LOWER, TvCommand.HIGHER)
                                adjust(tr("السطوع", "Brightness"), TvCommand.DIMMER, TvCommand.LIGHTER)
                                adjust(tr("التوقيت  0.1 ث", "Delay  0.1 s"), TvCommand.EARLIER, TvCommand.LATER)
                                if (session.modern) adjust(tr("الحدود", "Outline"), TvCommand.THINNER, TvCommand.THICKER)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    control(tr("إظهار أو إخفاء", "Toggle captions"), TvCommand.CAPTIONS)
                                    control(tr("الخط", "Font"), TvCommand.FONT)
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
