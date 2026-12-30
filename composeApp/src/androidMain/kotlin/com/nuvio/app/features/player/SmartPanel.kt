package com.nuvio.app.features.player

import android.content.Context
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.autosync.AutoSyncPlayerController
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.*

private fun PlayerScreenRuntime.smartTrack(sub: AddonSubtitle) = SmartText(sub.url,
    externalSubtitles.firstOrNull { it.url == sub.url }?.headers.orEmpty(), sub.language)

private fun PlayerScreenRuntime.applySmart(url: String) {
    (playerController as? AutoSyncPlayerController)?.cancelForManualSubtitleDelay()
    playerController?.setSubtitleUri(url)
    applySubtitleDelayToController(force = true)
}

@Composable
internal fun RestoreSmart(player: PlayerScreenRuntime) {
    val context = LocalContext.current.applicationContext
    val selected = player.selectedAddonSubtitle ?: return
    val controller = player.playerController ?: return
    val target = player.localSubtitleTarget
    val source = player.activeSourceUrl
    val track = player.smartTrack(selected)
    LaunchedEffect(target, source, track.url, controller, player.useCustomSubtitles) {
        if (!player.useCustomSubtitles || target.profileId != ProfileRepository.activeProfileId) return@LaunchedEffect
        val delay = player.subtitleDelayMs
        val file = withContext(Dispatchers.IO) {
            runCatching {
                val cache = timingFiles(target, source, track.url)
                if (cache.hasCopy()) SmartSync.body(context, track)?.let(cache::find) else null
            }.getOrNull()
        } ?: return@LaunchedEffect
        ensureActive()
        if (target.profileId == ProfileRepository.activeProfileId && player.playerController === controller &&
            player.activeSourceUrl == source && player.selectedAddonSubtitle?.url == track.url &&
            player.localSubtitleTarget == target && player.subtitleDelayMs == delay && player.useCustomSubtitles)
        {
            if (delay != 0 && file.savedSmartDelay() == delay) player.setSubtitleDelay(0)
            player.applySmart(Uri.fromFile(file).toString())
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SmartPanel(player: PlayerScreenRuntime?, video: LibraryVideo, download: DownloadItem?, items: List<DownloadItem>) {
    val context = LocalContext.current.applicationContext
    val ar = LocalContext.current.resources.configuration.locales[0].language == "ar"
    fun tr(a: String, e: String) = if (ar) a else e
    val target = video.target
    val scope = rememberCoroutineScope()
    val selected = player?.selectedAddonSubtitle
    val sourceUrl = player?.activeSourceUrl ?: download?.localFileUri
    var expanded by remember(target) { mutableStateOf(false) }
    var message by remember(target, selected?.url, sourceUrl) { mutableStateOf("") }
    var task by remember(target, selected?.url, sourceUrl) { mutableStateOf<Job?>(null) }
    var auto by remember(target.profileId) { mutableStateOf(autoSmart(context, target.profileId)) }
    val downloadedRefs by produceState<List<TvLocalTrack>>(emptyList(), expanded, download) {
        if (expanded && player == null && download != null) value = withContext(Dispatchers.IO) {
            runCatching {
                val entry = prepareTvServedEntries(context, listOf(download)).single()
                entry.sources.filterIndexed { i, _ -> i != entry.tracks.selected }
            }.getOrDefault(emptyList())
        }
    }
    val references = (player?.addonSubtitles.orEmpty() + player?.deviceSubtitles.orEmpty())
        .filter { it.url != selected?.url }.distinctBy { it.url }
    var choosing by remember(target) { mutableStateOf(false) }
    DisposableEffect(target, selected?.url, sourceUrl) { onDispose { task?.cancel() } }
    fun run(mode: SmartMode, undo: Boolean = false, manual: SmartText? = null) {
        if (sourceUrl == null || (player != null && selected == null)) {
            message = tr("اختر ملف ترجمة أولًا", "Select an external subtitle first")
            return
        }
        expanded = false
        val store = DeviceSubtitleStorage.requireStore()
        val epoch = store.generation(target.profileId)
        val controller = player?.playerController
        val previousDelay = player?.subtitleDelayMs
        val identity = player?.activePlaybackIdentity
        fun current() = ProfileRepository.activeProfileId == target.profileId && epoch == store.generation(target.profileId) &&
            (player == null || (player.activePlaybackIdentity == identity && player.localSubtitleTarget == target &&
                controller === player.playerController && player.selectedAddonSubtitle?.url == selected?.url &&
                player.subtitleDelayMs == previousDelay && player.useCustomSubtitles))
        val headers = player?.activeSourceHeaders.orEmpty()
        val audio = player?.activeSourceAudioUrl?.takeIf { it.isNotBlank() } ?: sourceUrl
        val live = if (player != null && selected != null) player.smartTrack(selected) else null
        val candidates = player?.let { p -> references.map { p.smartTrack(it) } }.orEmpty()
        val chosen = manual
        val original = MetaDetailsRepository.peek(player?.parentMetaType ?: download?.parentMetaType.orEmpty(), target.parentMetaId)?.language
        val noFit = tr("لم تتوفر مطابقة موثوقة. بقي التوقيت كما هو.", "No reliable match. Timing unchanged.")
        message = tr("جارٍ التحليل، أبقِ المكتبة مفتوحة…", "Checking timing… Keep the library open.")
        task = scope.launch {
            try {
                val entry = if (player == null && download != null) withContext(Dispatchers.IO) {
                    prepareTvServedEntries(context, listOf(download)).singleOrNull()
                } else null
                val track = live ?: entry?.sources?.getOrNull(entry.tracks.selected)?.let { SmartText(it.url) }
                if (track == null || !current()) {
                    message = tr("اختر ترجمة متاحة أولًا", "Select an available subtitle first")
                    return@launch
                }
                val cache = withContext(Dispatchers.IO) { timingFiles(target, sourceUrl, track.url) }
                if (undo) {
                    if (current()) {
                        val prior = withContext(Dispatchers.IO) { cache.undo() }
                        if (!current()) return@launch
                        if (prior != null) {
                            if (player != null) player.setSubtitleDelay(prior)
                            else {
                                val delayKey = if (track.url.contains("/personal-subtitles/")) {
                                    "personal/" + target.preferenceKey + "/" + track.url.substringAfterLast('/')
                                } else target.preferenceKey
                                PlayerTrackPreferenceStorage.saveSubtitleDelayMs(delayKey, prior)
                            }
                        }
                        player?.applySmart(track.url)
                        message = tr("استُعيد الملف الأصلي", "Original restored")
                    }
                    return@launch
                }
                val raw = withContext(Dispatchers.IO) { SmartSync.body(context, track) } ?: error("No track")
                val alternatives = entry?.sources?.map { SmartText(it.url, language = it.language) } ?: candidates
                val result = SmartSync.run(context, SmartSource(sourceUrl, headers, original, audio), track, raw, alternatives, mode, chosen)
                ensureActive()
                if (result == null || !current()) { message = noFit; return@launch }
                if (!result.changed) {
                    message = tr("توقيت الأصل متوافق مع المرجع", "Original timing matches the reference")
                    return@launch
                }
                val file = withContext(Dispatchers.IO) {
                    synchronized(store) { check(current()); cache.save(raw, result, previousDelay ?: entry?.tracks?.delayMs ?: 0) }
                }
                if (current()) {
                    if (player != null) {
                        player.setSubtitleDelay(0)
                        player.applySmart(Uri.fromFile(file).toString())
                    } else {
                        val delayKey = if (track.url.contains("/personal-subtitles/")) {
                            "personal/" + target.preferenceKey + "/" + track.url.substringAfterLast('/')
                        } else target.preferenceKey
                        PlayerTrackPreferenceStorage.saveSubtitleDelayMs(delayKey, 0)
                    }
                    message = tr("تم حفظ نسخة متزامنة. الأصل محفوظ.", "Synced copy saved. Original retained.")
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { message = noFit }
            finally { task = null }
        }
    }
    if (sourceUrl != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(enabled = task == null, onClick = { run(SmartMode.AUTO) }) {
                Text(tr("مزامنة ذكية", "Smart sync"))
            }
            TextButton(onClick = { expanded = !expanded }) { Text(tr("خيارات المزامنة", "Sync options")) }
        }
        if (task != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = { task?.cancel(); message = "" }) { Text(tr("إلغاء", "Cancel")) }
        }
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
    }
    if (expanded && task == null) AlertDialog(
        onDismissRequest = { expanded = false },
        title = { Text(tr("خيارات المزامنة", "Sync options")) },
        confirmButton = { TextButton(onClick = { expanded = false }) { Text(tr("إغلاق", "Close")) } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
                if (isRemoteAutoSyncSubtitle(sourceUrl.orEmpty())) {
                    Text(tr("يقرأ التحليل عينات من المصدر وقد يستهلك بيانات.", "Analysis samples the stream and may use data."),
                        style = MaterialTheme.typography.bodySmall)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { run(SmartMode.AUDIO) }) { Text(tr("مع الصوت", "With audio")) }
                    TextButton(onClick = { run(SmartMode.REFERENCE) }) { Text(tr("مع ترجمة أخرى", "With subtitles")) }
                    if (references.isNotEmpty() || downloadedRefs.isNotEmpty()) TextButton(onClick = { choosing = !choosing }) {
                        Text(tr("تحديد مرجع", "Choose reference"))
                    }
                    TextButton(onClick = { run(SmartMode.AUTO, undo = true) }) { Text(tr("استعادة الأصل", "Restore original")) }
                }
                if (choosing) references.take(20).forEach { ref ->
                    TextButton(onClick = { choosing = false; run(SmartMode.REFERENCE, manual = player?.smartTrack(ref)) }) {
                        Text(ref.display + " · " + ref.language, maxLines = 2)
                    }
                }
                if (choosing) downloadedRefs.forEach { ref ->
                    TextButton(onClick = {
                        choosing = false
                        run(SmartMode.REFERENCE, manual = SmartText(ref.url, language = ref.language))
                    }) { Text(ref.name + " · " + ref.language, maxLines = 2) }
                }
                val episodes = items.filter { it.isPlayable && video.season != null && it.seasonNumber == video.season &&
                    it.parentMetaId == target.parentMetaId && it.isEpisode }
                if (episodes.isNotEmpty()) OutlinedButton(onClick = {
                    episodes.forEach { scheduleSmart(context, it, false, target.profileId) }
                    expanded = false
                    message = tr("أُضيفت ${episodes.size} حلقة للتحليل في الخلفية", "Queued ${episodes.size} downloaded episodes")
                }) { Text(tr("مزامنة الموسم المحمّل", "Sync downloaded season")) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("مزامنة بعد التنزيل", "Sync after download"), Modifier.weight(1f))
                    Switch(checked = auto, onCheckedChange = {
                        context.getSharedPreferences("smart-subtitles", Context.MODE_PRIVATE).edit()
                            .putBoolean("auto-${target.profileId}", it).apply()
                        auto = it
                    })
                }
            }
        }
    )
}
