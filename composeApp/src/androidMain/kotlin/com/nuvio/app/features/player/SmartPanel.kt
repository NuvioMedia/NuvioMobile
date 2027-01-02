package com.nuvio.app.features.player

import com.nuvio.app.core.ui.nuvio
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private data class SyncedOriginalRef(
    val syncedUri: String,
    val original: AddonSubtitle,
    val fallbackBuiltInIndex: Int,
)

private val activeSyncedRefs = java.util.Collections.synchronizedMap(mutableMapOf<String, SyncedOriginalRef>())

private data class SmartSyncUiState(
    val running: Boolean = false,
    val message: String = "",
    val isError: Boolean = false,
    val copyRevision: Int = 0,
)

private object SmartSyncTaskHost {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Any()
    private const val MAX_STATES = 8
    private val visiblePanels = java.util.concurrent.atomic.AtomicInteger(0)
    private val states = LinkedHashMap<String, MutableStateFlow<SmartSyncUiState>>()
    private val jobs = mutableMapOf<String, Job>()

    fun onPanelShown() { visiblePanels.incrementAndGet() }
    fun onPanelHidden() { visiblePanels.updateAndGet { (it - 1).coerceAtLeast(0) } }
    fun isPanelVisible(): Boolean = visiblePanels.get() > 0

    fun notifyIfHidden(context: Context, message: String) {
        if (!isPanelVisible() && message.isNotBlank()) {
            runCatching { android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show() }
        }
    }

    private fun getOrCreateStateLocked(key: String): MutableStateFlow<SmartSyncUiState> {
        states[key]?.let { return it }
        if (states.size >= MAX_STATES) {
            val evict = states.keys.firstOrNull { k -> k != key && jobs[k]?.isActive != true }
            if (evict != null) states.remove(evict)
        }
        return MutableStateFlow(SmartSyncUiState()).also { states[key] = it }
    }

    fun stateFlow(key: String): StateFlow<SmartSyncUiState> = synchronized(lock) {
        getOrCreateStateLocked(key)
    }

    fun update(key: String, transform: (SmartSyncUiState) -> SmartSyncUiState) {
        val flow = synchronized(lock) { getOrCreateStateLocked(key) }
        flow.value = transform(flow.value)
    }

    fun start(key: String, block: suspend CoroutineScope.(owner: Job) -> Unit) {
        synchronized(lock) {
            jobs.remove(key)?.cancel()
            val job = scope.launch(start = CoroutineStart.LAZY) {
                val owner = coroutineContext.job
                try {
                    block(owner)
                } finally {
                    synchronized(lock) {
                        if (jobs[key] === owner) jobs.remove(key)
                    }
                }
            }
            jobs[key] = job
            job.start()
        }
    }

    fun isOwner(key: String, owner: Job): Boolean = synchronized(lock) { jobs[key] === owner }

    fun cancel(key: String) {
        synchronized(lock) { jobs.remove(key) }?.cancel()
        update(key) { it.copy(running = false, isError = false, message = "") }
    }
}

private fun syncRefKey(target: LocalSubtitleTarget, sourceUrl: String): String =
    "${target.profileId}|${target.preferenceKey}|$sourceUrl"

private fun PlayerScreenRuntime.resolveActiveSyncTarget(): AddonSubtitle? {
    resolveActiveLocalOrAddonSubtitle()?.let { return it }
    if (selectedSubtitleIndex < 0) return null
    val activeBuiltIn = subtitleTracks.firstOrNull { it.index == selectedSubtitleIndex } ?: return null
    val recorded = activeSyncedRefs[syncRefKey(localSubtitleTarget, activeSourceUrl)] ?: return null
    val syncedFileName = Uri.parse(recorded.syncedUri).lastPathSegment
    val matchesSynced = activeBuiltIn.id == recorded.syncedUri ||
        activeBuiltIn.id.contains(recorded.syncedUri) ||
        (!syncedFileName.isNullOrBlank() && activeBuiltIn.label == syncedFileName)
    return if (matchesSynced) recorded.original else null
}

private fun PlayerScreenRuntime.smartTrack(sub: AddonSubtitle) = SmartText(sub.url,
    externalSubtitles.firstOrNull { it.url == sub.url }?.headers.orEmpty(), sub.language)

private fun PlayerScreenRuntime.applySmart(
    url: String,
    original: AddonSubtitle? = null,
    fallbackBuiltInIndex: Int = selectedSubtitleIndex,
) {
    if (original != null && selectedAddonSubtitle == null && fallbackBuiltInIndex >= 0) {
        activeSyncedRefs[syncRefKey(localSubtitleTarget, activeSourceUrl)] = SyncedOriginalRef(
            syncedUri = url,
            original = original,
            fallbackBuiltInIndex = fallbackBuiltInIndex,
        )
    }
    UnifiedSyncCoordinator.takeOwnershipFromUpstream(playerController)
    playerController?.setSubtitleUri(url)
    applySubtitleDelayToController(force = true)
}

private fun PlayerScreenRuntime.restoreSmartOriginal(originalUrl: String, fallbackBuiltInIndex: Int) {
    val recorded = activeSyncedRefs.remove(syncRefKey(localSubtitleTarget, activeSourceUrl))
    val targetIndex = recorded?.fallbackBuiltInIndex ?: fallbackBuiltInIndex
    UnifiedSyncCoordinator.takeOwnershipFromUpstream(playerController)
    if (selectedAddonSubtitle == null && targetIndex >= 0) {
        playerController?.clearExternalSubtitleAndSelect(targetIndex)
    } else {
        playerController?.setSubtitleUri(originalUrl)
    }
    applySubtitleDelayToController(force = true)
}

@Composable
internal fun RestoreSmart(player: PlayerScreenRuntime) {
    val context = LocalContext.current.applicationContext
    val selected = player.resolveActiveSyncTarget() ?: return
    val isAddonSelected = player.selectedAddonSubtitle != null
    val builtInIndex = player.selectedSubtitleIndex
    val controller = player.playerController ?: return
    val target = player.localSubtitleTarget
    val source = player.activeSourceUrl
    val track = player.smartTrack(selected)
    LaunchedEffect(target, source, track.url, controller, player.useCustomSubtitles, isAddonSelected, builtInIndex) {
        if (target.profileId != ProfileRepository.activeProfileId) return@LaunchedEffect
        if (isAddonSelected && !player.useCustomSubtitles) return@LaunchedEffect
        val delay = player.subtitleDelayMs
        val file = withContext(Dispatchers.IO) {
            runCatching {
                val cache = timingFiles(target, source, track.url)
                if (cache.hasCopy()) SmartSync.body(context, track)?.let(cache::find) else null
            }.getOrNull()
        } ?: return@LaunchedEffect
        ensureActive()
        if (target.profileId == ProfileRepository.activeProfileId && player.playerController === controller &&
            player.activeSourceUrl == source && player.resolveActiveSyncTarget()?.url == track.url &&
            player.localSubtitleTarget == target && player.subtitleDelayMs == delay &&
            (!isAddonSelected || player.useCustomSubtitles))
        {
            if (delay != 0 && file.savedSmartDelay() == delay) player.setSubtitleDelay(0)
            player.applySmart(Uri.fromFile(file).toString(), original = selected, fallbackBuiltInIndex = builtInIndex)
        }
    }
}

@Composable
internal actual fun rememberPlayerSmartSyncContent(
    player: PlayerScreenRuntime,
): (@Composable () -> Unit)? = {
    PlayerSmartSyncSection(player)
}

@Composable
internal actual fun DownloadAutoSyncSettingRow() {
    val context = LocalContext.current.applicationContext
    val ar = LocalContext.current.resources.configuration.locales[0].language == "ar"
    val profileId = ProfileRepository.activeProfileId
    var enabled by remember(profileId) {
        mutableStateOf(runCatching { autoSmart(context, profileId) }.getOrDefault(false))
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(
        modifier = Modifier.toggleable(
            value = enabled,
            role = Role.Switch,
            onValueChange = { next ->
                runCatching {
                    context.getSharedPreferences("smart-subtitles", Context.MODE_PRIVATE).edit()
                        .putBoolean("auto-$profileId", next).apply()
                }
                enabled = next
            },
        ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = if (ar) "مزامنة الترجمة تلقائيًا بعد التنزيل" else "Auto-sync subtitles after download",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.nuvio.colors.textPrimary,
            )
            Text(
                text = if (ar) "يفحص توقيت الترجمة المحفوظة تلقائيًا فور اكتمال تنزيل الفيلم أو الحلقة."
                else "Automatically aligns saved subtitles once a download finishes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.nuvio.colors.textSecondary,
            )
        }
        Switch(checked = enabled, onCheckedChange = null)
    }
}

internal fun smartSyncDiagnosticMessage(reason: SmartSyncReason?, ar: Boolean): String = when (reason) {
    SmartSyncReason.UNREADABLE_SUBTITLE ->
        if (ar) "تعذّر قراءة ملف الترجمة. تحقق من الملف أو الاتصال."
        else "Could not read subtitle file. Check the file or connection."
    SmartSyncReason.INVALID_SUBTITLE ->
        if (ar) "ملف الترجمة قصير جدًا أو لا يحتوي سطورًا كافية للتحليل."
        else "Subtitle file has too few lines or invalid duration to analyze."
    SmartSyncReason.UNSUPPORTED_OUTPUT_FORMAT ->
        if (ar) "لا يمكن حفظ توقيت جديد بهذه الصيغة. اختر ملف SRT أو VTT أو ASS للمزامنة."
        else "This format cannot be retimed. Choose an SRT, VTT or ASS subtitle."
    SmartSyncReason.STREAM_NO_RANGE ->
        if (ar) "خادم البث لا يدعم قراءة الصوت (Range). جرّب «مع ترجمة أخرى» أو «تحديد مرجع»."
        else "Stream server does not support Range requests. Try 'With subtitles' or 'Choose reference'."
    SmartSyncReason.NO_AUDIO_OR_SPEECH ->
        if (ar) "تعذّر استخراج حوار واضح من مسار الصوت."
        else "Could not extract enough speech from the audio track."
    SmartSyncReason.REFERENCE_NOT_AVAILABLE ->
        if (ar) "ما فيه ترجمة مرجعية متاحة. حدّد ملفًا لنفس نسخة الفيديو."
        else "No reference subtitles available. Choose a file for this video cut."
    SmartSyncReason.REFERENCE_UNREADABLE ->
        if (ar) "تعذّر فتح ملفات الترجمة المرجعية. اختر ملفًا من الجهاز أو تحقق من الاتصال."
        else "Could not read the reference subtitles. Choose a local file or check the connection."
    SmartSyncReason.REFERENCE_DUPLICATE ->
        if (ar) "المرجع نسخة من الترجمة الحالية. اختر ترجمة مختلفة مضبوطة على الفيديو."
        else "The reference duplicates the current subtitle. Pick a different file timed to this video."
    SmartSyncReason.NO_REFERENCE_MATCH ->
        if (ar) "قُرئ المرجع، لكن توقيته ما طابق الترجمة الحالية بثقة كافية. جرّب ملفًا لنفس نسخة الفيديو."
        else "The reference was read, but its timing did not match confidently. Try a file for this video cut."
    SmartSyncReason.TIMELINE_INCONSISTENT ->
        if (ar) "النتائج غير متطابقة بدقة كافية؛ بقي التوقيت كما هو."
        else "Detected match was inconsistent. Original timing unchanged."
    SmartSyncReason.TIMEOUT ->
        if (ar) "انتهت مهلة التحليل. أعد المحاولة أو اختر مرجعًا نصيًا."
        else "Analysis timed out. Retry or pick a subtitle reference."
    SmartSyncReason.NOT_NEEDED ->
        if (ar) "توقيت الأصل متوافق مع المرجع."
        else "Original timing matches the reference."
    null ->
        if (ar) "لم تتوفر مطابقة موثوقة. بقي التوقيت كما هو."
        else "No reliable match. Timing unchanged."
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlayerSmartSyncSection(player: PlayerScreenRuntime) {
    val context = LocalContext.current.applicationContext
    val ar = LocalContext.current.resources.configuration.locales[0].language == "ar"
    fun tr(a: String, e: String) = if (ar) a else e
    val target = player.localSubtitleTarget
    val selected = player.resolveActiveSyncTarget()
    val isAddonSelected = player.selectedAddonSubtitle != null
    val builtInIndex = player.selectedSubtitleIndex
    val sourceUrl = player.activeSourceUrl
    val taskKey = "${target.profileId}|${target.preferenceKey}|$sourceUrl|${selected?.url.orEmpty()}"
    DisposableEffect(Unit) {
        SmartSyncTaskHost.onPanelShown()
        onDispose { SmartSyncTaskHost.onPanelHidden() }
    }
    val uiState by remember(taskKey) { SmartSyncTaskHost.stateFlow(taskKey) }.collectAsState()
    var showAdvanced by remember(target, selected?.url) { mutableStateOf(false) }
    val hasSyncedCopy by produceState(false, target, selected?.url, sourceUrl, uiState.copyRevision) {
        value = if (selected != null && sourceUrl.isNotBlank()) {
            withContext(Dispatchers.IO) {
                runCatching { timingFiles(target, sourceUrl, selected.url).hasCopy() }.getOrDefault(false)
            }
        } else false
    }
    val originalLang = MetaDetailsRepository.peek(player.parentMetaType, target.parentMetaId)?.language
    val localRefs = player.externalSubtitles.filter { it.url.isLocalSubtitleUri() }.map { it.toAddonSubtitle() }
    val referenceChoices = SyncReferenceRegistry.buildChoices(
        embeddedTracks = player.subtitleTracks,
        addonSubtitles = player.addonSubtitles,
        deviceSubtitles = player.deviceSubtitles,
        localRefs = localRefs,
        selectedUrl = selected?.url,
        originalLanguage = originalLang,
        smartTrackOf = { player.smartTrack(it) },
        embeddedBadge = tr("مدمجة", "Built-in"),
    )
    val groupedReferences = UnifiedSyncCoordinator.groupReferences(referenceChoices)
    val externalReferenceTracks = referenceChoices.filterNot { it.isEmbedded }.map { it.track }

    fun run(mode: SmartMode, undo: Boolean = false, manual: SmartText? = null) {
        if (sourceUrl.isBlank() || selected == null) {
            SmartSyncTaskHost.update(taskKey) {
                it.copy(isError = true, message = tr("اختر ترجمة خارجية أو من الجهاز أولًا", "Select an external or device subtitle first"))
            }
            return
        }
        showAdvanced = false
        val store = DeviceSubtitleStorage.requireStore()
        val epoch = store.generation(target.profileId)
        val controller = player.playerController
        val previousDelay = player.subtitleDelayMs
        val identity = player.activePlaybackIdentity
        fun current() = ProfileRepository.activeProfileId == target.profileId &&
            epoch == store.generation(target.profileId) &&
            player.activePlaybackIdentity == identity &&
            player.localSubtitleTarget == target &&
            controller === player.playerController &&
            player.resolveActiveSyncTarget()?.url == selected.url &&
            player.subtitleDelayMs == previousDelay &&
            (!isAddonSelected || player.useCustomSubtitles)
        val headers = player.activeSourceHeaders
        val mediaUrl = player.p2pResolvedSourceUrl?.takeIf { player.activeTorrentInfoHash != null && it.isNotBlank() } ?: sourceUrl
        val audio = player.activeSourceAudioUrl?.takeIf { it.isNotBlank() } ?: mediaUrl
        val live = player.smartTrack(selected)
        val candidates = externalReferenceTracks
        val original = MetaDetailsRepository.peek(player.parentMetaType, target.parentMetaId)?.language
        val interrupted = tr("تغيّر التشغيل أو التوقيت. أعد المحاولة للترجمة الحالية.", "Playback or timing changed. Retry with the current track.")
        var finished = false
        val initialMessage = if (undo) tr("جارٍ استعادة الأصل…", "Restoring original…") else tr("بانتظار التحليل…", "Waiting for analysis…")
        SmartSyncTaskHost.update(taskKey) { it.copy(running = true, isError = false, message = initialMessage) }
        SmartSyncTaskHost.start(taskKey) { owner ->
            try {
                val cache = withContext(Dispatchers.IO) { timingFiles(target, sourceUrl, selected.url) }
                if (undo) {
                    if (current()) {
                        val prior = withContext(Dispatchers.IO) { cache.undo() }
                        if (!current()) return@start
                        finished = true
                        if (prior != null) {
                            player.setSubtitleDelay(prior)
                            player.restoreSmartOriginal(live.url, builtInIndex)
                            SmartSyncTaskHost.update(taskKey) {
                                it.copy(copyRevision = it.copyRevision + 1, isError = false, message = tr("استُعيد الملف الأصلي", "Original restored"))
                            }
                        } else {
                            SmartSyncTaskHost.update(taskKey) {
                                it.copy(isError = false, message = tr("الترجمة على توقيتها الأصلي بالفعل", "Already on original timing"))
                            }
                        }
                    }
                    return@start
                }
                val (raw, outcome) = SmartSync.analyzeFile(
                    context, SmartSource(mediaUrl, headers, original, audio), live, candidates, mode, manual,
                    progress = { stage ->
                        withContext(Dispatchers.Main.immediate) {
                            if (SmartSyncTaskHost.isOwner(taskKey, owner) && owner.isActive) {
                                val stageMsg = when (stage) {
                                    SyncStage.READING -> tr("قراءة الترجمة…", "Reading subtitles…")
                                    SyncStage.EMBEDDED -> tr("فحص توقيت المسارات المدمجة…", "Checking embedded timings…")
                                    SyncStage.REFERENCES -> tr("مقارنة ملفات الترجمة…", "Comparing subtitles…")
                                    SyncStage.AUDIO -> tr("تحليل عينات الصوت…", "Analyzing speech samples…")
                                    SyncStage.VERIFYING -> tr("التحقق من تطابق التوقيت…", "Verifying timing…")
                                }
                                SmartSyncTaskHost.update(taskKey) { it.copy(message = stageMsg) }
                            }
                        }
                    },
                )
                ensureActive()
                if (!current()) return@start
                val result = outcome.output
                finished = result == null || !result.changed
                if (result == null) {
                    val msg = smartSyncDiagnosticMessage(outcome.reason, ar)
                    SmartSyncTaskHost.update(taskKey) { it.copy(isError = true, message = msg) }
                    SmartSyncTaskHost.notifyIfHidden(context, msg)
                    return@start
                }
                if (!result.changed) {
                    val msg = smartSyncDiagnosticMessage(SmartSyncReason.NOT_NEEDED, ar)
                    SmartSyncTaskHost.update(taskKey) { it.copy(isError = false, message = msg) }
                    SmartSyncTaskHost.notifyIfHidden(context, msg)
                    return@start
                }
                val file = withContext(Dispatchers.IO) {
                    synchronized(store) {
                        check(current())
                        cache.save(requireNotNull(raw), result, previousDelay)
                    }
                }
                if (current()) {
                    player.setSubtitleDelay(0)
                    player.applySmart(Uri.fromFile(file).toString(), original = selected, fallbackBuiltInIndex = builtInIndex)
                    finished = true
                    val msg = tr("تم حفظ نسخة متزامنة. الأصل محفوظ.", "Synced copy saved. Original retained.")
                    SmartSyncTaskHost.update(taskKey) {
                        it.copy(copyRevision = it.copyRevision + 1, isError = false, message = msg)
                    }
                    SmartSyncTaskHost.notifyIfHidden(context, tr("تمت مزامنة الترجمة تلقائيًا", "Subtitle synced automatically"))
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                finished = true
                SmartSyncTaskHost.update(taskKey) {
                    it.copy(isError = true, message = smartSyncDiagnosticMessage(null, ar))
                }
            } finally {
                if (SmartSyncTaskHost.isOwner(taskKey, owner)) {
                    SmartSyncTaskHost.update(taskKey) { state ->
                        if (!finished) state.copy(running = false, isError = true, message = interrupted)
                        else state.copy(running = false)
                    }
                }
            }
        }
    }

    val referencePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !uiState.running) run(SmartMode.REFERENCE, manual = SmartText(uri.toString()))
    }

    SubtitleStyleSection(title = tr("مزامنة الترجمة", "Subtitle sync")) {
        if (hasSyncedCopy) {
            Text(
                text = tr("✓  توجد نسخة متزامنة محفوظة", "✓  Synced copy saved"),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        val canSync = !uiState.running && selected != null && sourceUrl.isNotBlank()
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SubtitleTextAction(
                label = tr("مزامنة تلقائية", "Auto sync"),
                enabled = canSync,
                onClick = { run(SmartMode.AUTO) },
            )
            if (hasSyncedCopy) {
                SubtitleTextAction(
                    label = tr("استعادة الأصل", "Restore original"),
                    enabled = canSync,
                    onClick = { run(SmartMode.AUTO, undo = true) },
                )
            }
            if (selected != null) {
                SubtitleTextAction(
                    label = if (showAdvanced) tr("خيارات متقدمة ▴", "Advanced ▴") else tr("خيارات متقدمة ▾", "Advanced ▾"),
                    enabled = !uiState.running,
                    selected = showAdvanced,
                    onClick = { showAdvanced = !showAdvanced },
                )
            }
        }
        if (selected == null) {
            Text(
                text = tr(
                    "اختر ترجمة خارجية أو من الجهاز لمزامنتها؛ المسارات المدمجة تعمل كمرجع تلقائيًا.",
                    "Select an external or device subtitle to sync it; built-in tracks serve as reference.",
                ),
                color = MaterialTheme.nuvio.colors.textSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (selected != null && sourceUrl.isBlank()) {
            Text(tr("انتظر تحميل مصدر الفيديو", "Wait for the video source to load"),
                color = MaterialTheme.nuvio.colors.textSecondary, style = MaterialTheme.typography.bodySmall)
        }
        if (showAdvanced && selected != null && !uiState.running) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SubtitleTextAction(
                        label = tr("الصوت فقط", "Audio only"),
                        enabled = canSync,
                        onClick = { run(SmartMode.AUDIO) },
                    )
                    SubtitleTextAction(
                        label = tr("المراجع فقط", "References only"),
                        enabled = canSync,
                        onClick = { run(SmartMode.REFERENCE) },
                    )
                    SubtitleTextAction(
                        label = tr("ملف مرجعي من الجهاز", "Reference file"),
                        onClick = { referencePicker.launch(arrayOf("*/*")) },
                    )
                }
                if (groupedReferences.builtIn.isNotEmpty()) {
                    Text(
                        text = tr("الترجمات المدمجة في الفيديو", "Built-in video subtitles"),
                        color = MaterialTheme.nuvio.colors.textSecondary,
                        style = MaterialTheme.typography.labelSmall,
                    )
                    groupedReferences.builtIn.forEach { ref ->
                        SubtitleTextAction(
                            label = ref.display,
                            onClick = { run(SmartMode.REFERENCE, manual = ref.track) },
                        )
                    }
                }
                if (groupedReferences.external.isNotEmpty()) {
                    Text(
                        text = tr("ترجمات خارجية / الجهاز", "External / device subtitles"),
                        color = MaterialTheme.nuvio.colors.textSecondary,
                        style = MaterialTheme.typography.labelSmall,
                    )
                    groupedReferences.external.forEach { ref ->
                        SubtitleTextAction(
                            label = ref.display,
                            onClick = { run(SmartMode.REFERENCE, manual = ref.track) },
                        )
                    }
                }
            }
        }
        if (uiState.running) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            SubtitleTextAction(
                label = tr("إلغاء", "Cancel"),
                onClick = { SmartSyncTaskHost.cancel(taskKey) },
            )
        }
        if (uiState.message.isNotBlank()) {
            Text(
                text = uiState.message,
                color = if (uiState.isError) MaterialTheme.colorScheme.error else MaterialTheme.nuvio.colors.textPrimary,
                style = MaterialTheme.typography.bodySmall,
            )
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
    val selected = player?.resolveActiveSyncTarget()
    val isAddonSelected = player?.selectedAddonSubtitle != null
    val builtInIndex = player?.selectedSubtitleIndex ?: -1
    val sourceUrl = player?.activeSourceUrl ?: download?.localFileUri
    var showAdvanced by remember(target) { mutableStateOf(false) }
    var message by remember(target, selected?.url, sourceUrl) { mutableStateOf("") }
    var task by remember(target, selected?.url, sourceUrl) { mutableStateOf<Job?>(null) }
    var copyRevision by remember(target, selected?.url, sourceUrl) { mutableIntStateOf(0) }
    val hasSyncedCopy by produceState(false, target, selected?.url, sourceUrl, copyRevision) {
        value = if (selected != null && !sourceUrl.isNullOrBlank()) {
            withContext(Dispatchers.IO) {
                runCatching { timingFiles(target, sourceUrl, selected.url).hasCopy() }.getOrDefault(false)
            }
        } else false
    }
    val downloadedRefs by produceState<List<TvLocalTrack>>(emptyList(), showAdvanced, download) {
        if (showAdvanced && player == null && download != null) value = withContext(Dispatchers.IO) {
            runCatching {
                val entry = prepareTvServedEntries(context, listOf(download)).single()
                entry.sources.filterIndexed { i, _ -> i != entry.tracks.selected }
            }.getOrDefault(emptyList())
        }
    }
    val originalLang = MetaDetailsRepository.peek(player?.parentMetaType ?: download?.parentMetaType.orEmpty(), target.parentMetaId)?.language
    val localRefs = player?.externalSubtitles.orEmpty().filter { it.url.isLocalSubtitleUri() }.map { it.toAddonSubtitle() }
    val referenceChoices = if (player != null) {
        SyncReferenceRegistry.buildChoices(
            embeddedTracks = player.subtitleTracks,
            addonSubtitles = player.addonSubtitles,
            deviceSubtitles = player.deviceSubtitles,
            localRefs = localRefs,
            selectedUrl = selected?.url,
            originalLanguage = originalLang,
            smartTrackOf = { player.smartTrack(it) },
            embeddedBadge = tr("مدمجة", "Built-in"),
        )
    } else emptyList()
    val groupedReferences = UnifiedSyncCoordinator.groupReferences(referenceChoices)
    DisposableEffect(target, selected?.url, sourceUrl) { onDispose { task?.cancel() } }
    fun run(mode: SmartMode, undo: Boolean = false, manual: SmartText? = null) {
        if (sourceUrl == null || (player != null && selected == null)) {
            message = tr("اختر ملف ترجمة أولًا", "Select an external subtitle first")
            return
        }
        showAdvanced = false
        val store = DeviceSubtitleStorage.requireStore()
        val epoch = store.generation(target.profileId)
        val controller = player?.playerController
        val previousDelay = player?.subtitleDelayMs
        val identity = player?.activePlaybackIdentity
        fun current() = ProfileRepository.activeProfileId == target.profileId && epoch == store.generation(target.profileId) &&
            (player == null || (player.activePlaybackIdentity == identity && player.localSubtitleTarget == target &&
                controller === player.playerController && player.resolveActiveSyncTarget()?.url == selected?.url &&
                player.subtitleDelayMs == previousDelay && (!isAddonSelected || player.useCustomSubtitles)))
        val headers = player?.activeSourceHeaders.orEmpty()
        val mediaUrl = player?.takeIf { it.activeTorrentInfoHash != null }?.p2pResolvedSourceUrl?.takeIf { it.isNotBlank() } ?: sourceUrl
        val audio = player?.activeSourceAudioUrl?.takeIf { it.isNotBlank() } ?: mediaUrl
        val live = if (player != null && selected != null) player.smartTrack(selected) else null
        val candidates = referenceChoices.filterNot { it.isEmbedded }.map { it.track }
        val chosen = manual
        val original = MetaDetailsRepository.peek(player?.parentMetaType ?: download?.parentMetaType.orEmpty(), target.parentMetaId)?.language
        val noFit = smartSyncDiagnosticMessage(null, ar)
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
                        player?.restoreSmartOriginal(track.url, builtInIndex)
                        copyRevision++
                        message = tr("استُعيد الملف الأصلي", "Original restored")
                    }
                    return@launch
                }
                val alternatives = entry?.sources?.map { SmartText(it.url, language = it.language) } ?: candidates
                val (raw, outcome) = SmartSync.analyzeFile(context, SmartSource(mediaUrl, headers, original, audio), track, alternatives, mode, chosen)
                ensureActive()
                val result = outcome.output
                if (result == null || !current()) {
                    message = smartSyncDiagnosticMessage(outcome.reason, ar)
                    return@launch
                }
                if (!result.changed) {
                    message = smartSyncDiagnosticMessage(SmartSyncReason.NOT_NEEDED, ar)
                    return@launch
                }
                val file = withContext(Dispatchers.IO) {
                    synchronized(store) { check(current()); cache.save(requireNotNull(raw), result, previousDelay ?: entry?.tracks?.delayMs ?: 0) }
                }
                if (current()) {
                    if (player != null) {
                        player.setSubtitleDelay(0)
                        player.applySmart(Uri.fromFile(file).toString(), original = selected, fallbackBuiltInIndex = builtInIndex)
                    } else {
                        val delayKey = if (track.url.contains("/personal-subtitles/")) {
                            "personal/" + target.preferenceKey + "/" + track.url.substringAfterLast('/')
                        } else target.preferenceKey
                        PlayerTrackPreferenceStorage.saveSubtitleDelayMs(delayKey, 0)
                    }
                    copyRevision++
                    message = tr("تم حفظ نسخة متزامنة. الأصل محفوظ.", "Synced copy saved. Original retained.")
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { message = noFit }
            finally { task = null }
        }
    }
    if (sourceUrl != null) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilledTonalButton(enabled = task == null, onClick = { run(SmartMode.AUTO) }) {
                Text(tr("مزامنة تلقائية", "Auto sync"))
            }
            if (hasSyncedCopy) {
                OutlinedButton(enabled = task == null, onClick = { run(SmartMode.AUTO, undo = true) }) {
                    Text(tr("استعادة الأصل", "Restore original"))
                }
            }
            TextButton(enabled = task == null, onClick = { showAdvanced = !showAdvanced }) {
                Text(if (showAdvanced) tr("خيارات متقدمة ▴", "Advanced ▴") else tr("خيارات متقدمة ▾", "Advanced ▾"))
            }
        }
        if (task != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = { task?.cancel(); message = "" }) { Text(tr("إلغاء", "Cancel")) }
        }
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
        if (showAdvanced && task == null) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (isRemoteAutoSyncSubtitle(sourceUrl)) {
                    Text(
                        tr("يقرأ التحليل عينات من المصدر وقد يستهلك بيانات.", "Analysis samples the stream and may use data."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.nuvio.colors.textSecondary,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(onClick = { run(SmartMode.AUDIO) }) { Text(tr("الصوت فقط", "Audio only")) }
                    TextButton(onClick = { run(SmartMode.REFERENCE) }) { Text(tr("المراجع فقط", "References only")) }
                    if (!hasSyncedCopy) {
                        TextButton(onClick = { run(SmartMode.AUTO, undo = true) }) { Text(tr("استعادة الأصل", "Restore original")) }
                    }
                }
                if (groupedReferences.builtIn.isNotEmpty()) {
                    Text(
                        tr("الترجمات المدمجة في الفيديو", "Built-in video subtitles"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.nuvio.colors.textSecondary,
                    )
                    groupedReferences.builtIn.forEach { ref ->
                        TextButton(onClick = { run(SmartMode.REFERENCE, manual = ref.track) }) {
                            Text(ref.display, maxLines = 2)
                        }
                    }
                }
                if (groupedReferences.external.isNotEmpty() || downloadedRefs.isNotEmpty()) {
                    Text(
                        tr("ترجمات خارجية / الجهاز", "External / device subtitles"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.nuvio.colors.textSecondary,
                    )
                    groupedReferences.external.forEach { ref ->
                        TextButton(onClick = { run(SmartMode.REFERENCE, manual = ref.track) }) {
                            Text(ref.display, maxLines = 2)
                        }
                    }
                    downloadedRefs.forEach { ref ->
                        TextButton(onClick = { run(SmartMode.REFERENCE, manual = SmartText(ref.url, language = ref.language)) }) {
                            Text(ref.name + " · " + ref.language, maxLines = 2)
                        }
                    }
                }
                val episodes = items.filter { it.isPlayable && video.season != null && it.seasonNumber == video.season &&
                    it.parentMetaId == target.parentMetaId && it.isEpisode }
                if (episodes.isNotEmpty()) {
                    OutlinedButton(onClick = {
                        episodes.forEach { scheduleSmart(context, it, false, target.profileId) }
                        showAdvanced = false
                        message = tr("أُضيفت ${episodes.size} حلقة للتحليل في الخلفية", "Queued ${episodes.size} downloaded episodes")
                    }) { Text(tr("مزامنة الموسم المحمّل", "Sync downloaded season")) }
                }
            }
        }
    }
}
