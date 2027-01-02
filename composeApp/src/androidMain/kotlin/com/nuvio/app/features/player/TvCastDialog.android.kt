package com.nuvio.app.features.player

import com.nuvio.app.core.ui.NuvioMediaDialog
import com.nuvio.app.core.ui.nuvio
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.downloads.DownloadItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_close
import nuvio.composeapp.generated.resources.tv_cast_ass_desc
import nuvio.composeapp.generated.resources.tv_cast_ass_mode
import nuvio.composeapp.generated.resources.tv_cast_copied
import nuvio.composeapp.generated.resources.tv_cast_copy_m3u
import nuvio.composeapp.generated.resources.tv_cast_copy_url
import nuvio.composeapp.generated.resources.tv_cast_episodes_ready
import nuvio.composeapp.generated.resources.tv_cast_m3u_label
import nuvio.composeapp.generated.resources.tv_cast_no_wifi
import nuvio.composeapp.generated.resources.tv_cast_open_external
import nuvio.composeapp.generated.resources.tv_cast_srt_desc
import nuvio.composeapp.generated.resources.tv_cast_srt_mode
import nuvio.composeapp.generated.resources.tv_cast_steps_body
import nuvio.composeapp.generated.resources.tv_cast_steps_title
import nuvio.composeapp.generated.resources.tv_cast_style_summary
import nuvio.composeapp.generated.resources.tv_cast_sub_found
import nuvio.composeapp.generated.resources.tv_cast_sub_missing
import nuvio.composeapp.generated.resources.tv_cast_title
import nuvio.composeapp.generated.resources.tv_cast_url_label
import nuvio.composeapp.generated.resources.tv_cast_zero_loss_note
import org.jetbrains.compose.resources.stringResource

@Composable
internal actual fun rememberTvCastOpener(): ((List<DownloadItem>) -> Unit)? {
    val opener = rememberTvSeasonCastOpener() ?: return null
    return { items -> opener(items, 0) }
}

@Composable
internal actual fun rememberTvSeasonCastOpener(): ((List<DownloadItem>, Int) -> Unit)? {
    var active by remember { mutableStateOf<Pair<List<DownloadItem>, Int>?>(null) }
    val session = TvSession.current
    LaunchedEffect(session) { if (session != null) active = null }
    if (session == null) active?.let { (items, startEpisode) ->
        TvCastDialog(items = items, onDismiss = { TvHandoff.cancel(); active = null }, initialEpisode = startEpisode)
    }
    return { items, initialEpisode ->
        val playable = items.filter { it.isPlayable }.sortedWith(compareBy({ it.seasonNumber }, { it.episodeNumber }))
        val safeStart = initialEpisode.coerceIn(0, (playable.size - 1).coerceAtLeast(0))
        val live = TvSession.current
        if (live != null) live.replace(playable, safeStart)
        else if (playable.isNotEmpty()) active = playable to safeStart
    }
}

@Composable
internal actual fun rememberTvCastStreamOpener(): ((TvCastStreamRequest) -> Unit)? {
    var activeStream by remember { mutableStateOf<TvCastStreamRequest?>(null) }
    val session = TvSession.current
    LaunchedEffect(session) { if (session != null) activeStream = null }
    if (session == null) activeStream?.let { req ->
        TvCastDialog(
            items = emptyList(),
            onDismiss = { TvHandoff.cancel(); activeStream = null },
            initialEpisode = 0,
            initialPositionMs = req.initialPositionMs,
            streamRequest = req,
        )
    }
    return { req ->
        val live = TvSession.current
        if (live != null) live.replaceStream(req)
        else activeStream = req
    }
}

@Composable
internal actual fun rememberTvReceiverLauncher(): (() -> Unit)? {
    val context = LocalContext.current
    return {
        runCatching {
            context.startActivity(Intent(context, TvReceiverActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

@Composable
internal fun TvCastDialog(
    items: List<DownloadItem>,
    onDismiss: () -> Unit,
    initialEpisode: Int = 0,
    initialPositionMs: Long = 0L,
    streamRequest: TvCastStreamRequest? = null,
) {
    val context = LocalContext.current
    val playerSettings by PlayerSettingsRepository.uiState.collectAsStateWithLifecycle()
    val currentStyle = playerSettings.subtitleStyle
    var advanced by remember { mutableStateOf(false) }
    var preferAss by remember { mutableStateOf(true) }
    var server by remember { mutableStateOf<TvLanServer?>(null) }
    var copiedMessage by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var networkTick by remember { androidx.compose.runtime.mutableIntStateOf(0) }

    DisposableEffect(context) {
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) { mainHandler.post { networkTick++ } }
            override fun onLost(network: android.net.Network) { mainHandler.post { networkTick++ } }
            override fun onLinkPropertiesChanged(network: android.net.Network, linkProperties: android.net.LinkProperties) {
                mainHandler.post { networkTick++ }
            }
        }
        val registered = cm != null && runCatching { cm.registerDefaultNetworkCallback(callback); true }.getOrDefault(false)
        onDispose { if (registered) runCatching { cm?.unregisterNetworkCallback(callback) } }
    }

    LaunchedEffect(items, streamRequest, networkTick) {
        if (server != null && TvSession.current?.server === server) return@LaunchedEffect
        if (server != null && server?.host != "127.0.0.1") {
            val freshHost = withContext(Dispatchers.IO) { findPreferredLanHost() }
            if (freshHost == null || freshHost == server?.host) return@LaunchedEffect
        }
        val oldServer = server
        server = null
        if (oldServer != null && TvSession.current?.server !== oldServer) {
            withContext(Dispatchers.IO) { runCatching { oldServer.close() } }
        }
        failed = false
        val created = withContext(Dispatchers.IO) {
            runCatching {
                val entries = if (streamRequest != null) {
                    listOf(prepareTvServedEntryForStream(context, streamRequest))
                } else {
                    prepareTvServedEntries(context, items)
                }
                if (entries.isEmpty()) return@runCatching null
                val fontNames = SubtitleFonts.installed().associate { it.id to it.name }
                TvLanServer(
                    context = context.applicationContext,
                    entries = entries,
                    styleProvider = { PlayerSettingsRepository.uiState.value.subtitleStyle },
                    fontNameProvider = { fontId -> fontNames[fontId] },
                )
            }.getOrNull()
        }
        if (created == null) failed = true
        else {
            created.preferAss = preferAss
            server = created
        }
    }

    LaunchedEffect(preferAss, server) {
        server?.preferAss = preferAss
    }

    DisposableEffect(Unit) {
        onDispose {
            val dying = server
            if (dying != null && TvSession.current?.server !== dying) {
                CoroutineScope(Dispatchers.IO).launch { runCatching { dying.close() } }
            }
        }
    }

    val copiedText = stringResource(Res.string.tv_cast_copied)
    fun copy(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        copiedMessage = copiedText
    }

    NuvioMediaDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.Tv, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(Res.string.tv_cast_title))
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(Res.string.tv_cast_zero_loss_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val activeServer = server
                if (activeServer == null && !failed) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else if (activeServer == null) {
                    Text(
                        text = stringResource(Res.string.tv_cast_no_wifi),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    val hasSub = activeServer.entries.any { !it.subtitleText.isNullOrBlank() }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(Res.string.tv_cast_episodes_ready, activeServer.entries.size) +
                                " · " +
                                stringResource(if (hasSub) Res.string.tv_cast_sub_found else Res.string.tv_cast_sub_missing),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    if (activeServer.host == "127.0.0.1") {
                        Text(
                            text = stringResource(Res.string.tv_cast_no_wifi),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    ReceiverControls(activeServer, items, initialEpisode, initialPositionMs, streamRequest)
                    if (streamRequest == null) TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "−  Kodi / VLC" else "+  Kodi / VLC") }
                    if (advanced && streamRequest == null) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = preferAss,
                                onClick = { preferAss = true },
                                label = { Text(stringResource(Res.string.tv_cast_ass_mode)) },
                            )
                            FilterChip(
                                selected = !preferAss,
                                onClick = { preferAss = false },
                                label = { Text(stringResource(Res.string.tv_cast_srt_mode)) },
                            )
                        }
                        Text(
                            text = if (preferAss) {
                                stringResource(Res.string.tv_cast_ass_desc, currentStyle.appearance.brightness)
                            } else {
                                stringResource(Res.string.tv_cast_srt_desc)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (preferAss) {
                            Text(
                                text = stringResource(
                                    Res.string.tv_cast_style_summary,
                                    currentStyle.fontSizeSp,
                                    currentStyle.appearance.brightness,
                                    currentStyle.bottomOffset,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        val rootDirUrl = "${activeServer.baseUrl}/"
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.nuvio.colors.surfaceCard,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = stringResource(Res.string.tv_cast_url_label),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = rootDirUrl,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                )
                                Text(
                                    text = stringResource(Res.string.tv_cast_m3u_label),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                                Text(
                                    text = activeServer.playlistUrl,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                )
                            }
                        }
                        if (copiedMessage.isNotBlank()) {
                            Text(
                                text = copiedMessage,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            OutlinedButton(onClick = { copy("Kodi", rootDirUrl) }) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(Res.string.tv_cast_copy_url))
                            }
                            OutlinedButton(onClick = { copy("M3U", activeServer.playlistUrl) }) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(Res.string.tv_cast_copy_m3u))
                            }
                        }
                        val first = activeServer.entries.first()
                        TextButton(
                            onClick = {
                                val subUrl = activeServer.primarySubtitleUrl(first)
                                val request = ExternalPlayerPlaybackRequest(
                                    sourceUrl = activeServer.videoUrl(first),
                                    title = first.title,
                                    subtitles = subUrl?.let {
                                        val subLang = first.sources.getOrNull(first.tracks.selected)?.language
                                            ?.takeIf { l -> l.isNotBlank() } ?: "ar"
                                        listOf(
                                            SubtitleInput(
                                                url = it,
                                                name = if (preferAss) first.assFileName else first.srtFileName,
                                                lang = subLang,
                                            ),
                                        )
                                    },
                                )
                                when (val res = ExternalPlayerPlatform.buildIntent(request, null)) {
                                    is ExternalPlayerIntentResult.Success -> {
                                        val intent = (res.intent as Intent)
                                        runCatching { context.startActivity(Intent.createChooser(intent, null)) }
                                    }
                                    else -> Unit
                                }
                            },
                        ) {
                            Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(Res.string.tv_cast_open_external))
                        }
                        Text(
                            text = stringResource(Res.string.tv_cast_steps_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = stringResource(Res.string.tv_cast_steps_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_close)) }
        },
    )
}
