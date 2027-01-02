package com.nuvio.app.features.player

import com.nuvio.app.core.ui.NuvioMediaDialog
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadSubtitles
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.*
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val CHATGPT_PACKAGE = "com.openai.chatgpt"
private const val GEMINI_PACKAGE = "com.google.android.apps.bard"

@Composable
internal actual fun PlayerScreenRuntime.rememberSubtitleImprover(): (() -> Unit)? {
    val target = localSubtitleTarget
    val source = activeSourceUrl
    if (!source.startsWith("file:") && !source.startsWith("content:")) return null
    return key(target, source, activePlaybackIdentity) {
        var open by remember { mutableStateOf(false) }
        val video = LibraryVideo(target, title, activeSeasonNumber, activeEpisodeNumber)
        if (open) EditorDialog(video, this, source) { open = false }
        val launch: () -> Unit = { open = true }
        launch
    }
}

internal fun LocalSubtitleTarget.activateEditorCopy(copy: PickedLocalSubtitle) {
    check(profileId == ProfileRepository.activeProfileId)
    PlayerTrackPreferenceStorage.saveDeviceSubtitle(preferenceKey, PersistedPlayerTrackPreference(
        subtitleType = PersistedSubtitleSelectionType.DEVICE, subtitleName = copy.fileName,
        subtitleLanguage = "ar", addonSubtitleUrl = copy.url))
}

@Composable
internal fun EditorDialog(video: LibraryVideo, player: PlayerScreenRuntime?, source: String?, close: () -> Unit) {
    val context = LocalContext.current
    val target = video.target
    val profile = target.profileId
    val scope = rememberCoroutineScope()
    val all = remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsState().value.items
    val candidates = all.filter { it.isPlayable && it.parentMetaId == target.parentMetaId }
    val single = candidates.firstOrNull { it.videoId == target.videoId && (source == null || it.localFileUri == source) }
    val season = candidates.filter { it.isEpisode && it.seasonNumber == video.season }
        .sortedWith(
            compareByDescending<DownloadItem> { source != null && it.localFileUri == source }
                .thenByDescending { it.localFileUri?.let(DownloadSubtitles::localSubtitles)?.isNotEmpty() == true },
        )
        .distinctBy { it.videoId }
        .sortedBy { it.episodeNumber }
    var whole by remember { mutableStateOf(single == null && season.isNotEmpty()) }
    var online by remember { mutableStateOf(false) }
    var skip by remember { mutableStateOf(true) }
    var apiKey by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var paused by remember { mutableStateOf(false) }
    var seasonNextEpisodeIndex by remember(whole, skip, video.target, season.size) { mutableIntStateOf(0) }
    var completedBatchesCount by remember(whole, skip, video.target, season.size) { mutableIntStateOf(0) }
    var lastShareDestination by remember(whole, video.target) { mutableStateOf<String?>(null) }
    val label = stringResource(Res.string.subtitle_improve)
    val failure = stringResource(Res.string.editor_failure)
    val missing = stringResource(Res.string.editor_missing)
    val done = stringResource(Res.string.editor_done)
    val shared = stringResource(Res.string.editor_ready)
    val mismatchText = stringResource(Res.string.editor_mismatch)
    val glossaryUpdatedNote = stringResource(Res.string.editor_season_glossary_updated)
    val files = if (whole) season else listOfNotNull(single)
    val selectedSub = player?.selectedAddonSubtitle
    val selected = selectedSub?.url
    val selectedNameHint = remember(selectedSub) {
        selectedSub?.let { listOfNotNull(it.display, it.label, it.title).joinToString(" ").ifBlank { null } }
    }
    val store = DeviceSubtitleStorage.requireStore()
    val epoch = remember(profile) { store.generation(profile) }
    var terms by remember(target) { mutableStateOf<String?>(null) }
    LaunchedEffect(target) { terms = withContext(Dispatchers.IO) { store.editorTerms(target) } }
    fun current() = ProfileRepository.activeProfileId == profile && epoch == store.generation(profile) &&
        (player == null || player.localSubtitleTarget == target)

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null || job != null) return@rememberLauncherForActivityResult
        result = ""
        paused = false
        job = scope.launch {
            try {
                progress = "…"
                val saved = importEditorResultUri(
                    context = context,
                    uri = uri,
                    profile = profile,
                    items = all.filter { it.isPlayable },
                    isStillCurrent = { current() },
                )
                result = "$done $saved"
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                result = mismatchText
            } finally {
                progress = ""
                job = null
            }
        }
    }

    fun start(destination: String?, fromBatchCursor: Boolean = false) {
        if (job != null || !current() || files.isEmpty()) return
        val glossary = terms ?: return
        val token = apiKey.trim()
        result = ""
        paused = false
        val startIndex = if (whole && destination != null && fromBatchCursor) seasonNextEpisodeIndex else 0
        if (destination != null && !fromBatchCursor) {
            seasonNextEpisodeIndex = 0
            completedBatchesCount = 0
        }
        job = scope.launch {
            var completed = 0
            var skippedCount = 0
            val failedEpisodes = mutableListOf<String>()
            var lastErrorDetail = ""
            var archive: File? = null
            var workingTerms = glossary.trim()
            var glossaryAutoUpdated = false
            try {
                val cappedFiles = files.take(100)
                val usedNames = mutableSetOf<String>()
                val resolvedNames = cappedFiles.associate { item ->
                    var candidateName = item.resultName
                    if (!usedNames.add(candidateName)) {
                        val suffix = item.videoId.filter { it.isLetterOrDigit() }.takeLast(6).ifBlank { usedNames.size.toString() }
                        candidateName = candidateName.removeSuffix(".ar.srt") + " ($suffix).ar.srt"
                        usedNames.add(candidateName)
                    }
                    item.id to candidateName
                }
                val startAt = if (whole && destination != null) startIndex.coerceIn(0, cappedFiles.size) else 0
                progress = "0 / ${cappedFiles.size}"
                withContext(Dispatchers.IO) { store.saveEditorTerms(target, epoch, workingTerms) }
                val original = if (online) withContext(Dispatchers.IO) { cappedFiles.first().originalCode() } else null
                val folder = File(context.cacheDir, "subtitles/editor")
                // Google Gemini Android app rejects application/zip shares ("Something went wrong"),
                // so whole-season shares to Gemini (or apps without ZIP support) pack a unified .txt bundle.
                val sendZip = whole && destination != null && destination != GEMINI_PACKAGE &&
                    (destination.isEmpty() || canPackageHandleMime(context, destination, "application/zip"))
                val sendSeasonTxt = whole && destination != null && !sendZip
                val outgoing = if (destination != null) withContext(Dispatchers.IO) {
                    folder.mkdirs()
                    folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(2).forEach { it.delete() }
                    File.createTempFile("Edit-", if (sendZip) ".zip" else ".txt", folder)
                } else null
                archive = outgoing
                val tickets = mutableMapOf<LocalSubtitleTarget, String>()
                val pendingShareEntries = mutableListOf<Triple<String, String, ByteArray>>()
                var size = 0L
                var nextCursor = cappedFiles.size
                val includedLabels = mutableListOf<String>()
                var batchSplitStopped = false

                for (index in startAt until cappedFiles.size) {
                    val item = cappedFiles[index]
                    ensureActive()
                    while (paused) delay(250)
                    check(current())
                    val key = LocalSubtitleTarget(profile, item.parentMetaId, item.videoId)
                    val name = resolvedNames.getValue(item.id)
                    val epCode = episodeShortLabel(item, index)
                    val prior = key.devicePreference()?.addonSubtitleUrl
                    progress = "${index + 1} / ${cappedFiles.size} · $name"
                    if (whole && skip && withContext(Dispatchers.IO) { store.copies(key).any { it.fileName == name } }) {
                        skippedCount++
                        continue
                    }
                    val editor = withContext(Dispatchers.IO) {
                        item.prepareEditor(
                            target = key,
                            selected = selected.takeIf { key == target },
                            original = original,
                            online = online,
                            terms = workingTerms,
                            context = context,
                            compactSeason = whole && outgoing != null,
                            preferredTrackNameHint = selectedNameHint,
                        )
                    }
                    if (editor == null) {
                        failedEpisodes += epCode
                        continue
                    }
                    check(current())
                    if (outgoing != null) {
                        val chunk = when {
                            sendSeasonTxt -> "=== EPISODE ${index + 1}/${cappedFiles.size}: $name ===\n${editor.episodeChatPayload(name)}\n\n"
                            else -> editor.chat(name)
                        }
                        val bytes = chunk.encodeToByteArray()
                        if (whole && completed >= 1 &&
                            (completed >= DEFAULT_SEASON_CHAT_BATCH_EPISODES || size + bytes.size > DEFAULT_SEASON_CHAT_BATCH_BYTES)
                        ) {
                            nextCursor = index
                            batchSplitStopped = true
                            break
                        }
                        size += bytes.size
                        require(size <= 64_000_000)
                        pendingShareEntries += Triple(name, chunk, bytes)
                        includedLabels += epCode
                        tickets[key] = editor.timeline.clockId()
                        completed++
                    } else {
                        try {
                            val srt = withContext(Dispatchers.Default) {
                                editor.translate(token) { count ->
                                    withContext(Dispatchers.Main) {
                                        check(current())
                                        progress = "${index + 1} / ${cappedFiles.size} · $name\n$count / ${editor.timeline.size}"
                                        while (paused) delay(250)
                                    }
                                }
                            }
                            check(current())
                            val url = withContext(Dispatchers.IO) {
                                store.save(key, srt, "srt", epoch, prior, name).also {
                                    exportImprovedSidecarsIfDownloaded(context, key, srt, name)
                                }
                            }
                            check(current())
                            val copy = PickedLocalSubtitle(url, name)
                            if (prior == key.devicePreference()?.addonSubtitleUrl) {
                                if (player != null && target == key) {
                                    if (player.selectedAddonSubtitle?.url == selected) player.attachDeviceSubtitle(copy.toAddonSubtitle(label))
                                } else key.activateEditorCopy(copy)
                            }
                            completed++
                            if (whole && index < cappedFiles.lastIndex) {
                                val updated = withContext(Dispatchers.Default) {
                                    extractGlossaryMemory(
                                        key = token,
                                        title = video.label,
                                        existingTerms = workingTerms,
                                        sourceLines = editor.timeline.map { it.text },
                                        translatedSrt = srt,
                                    )
                                }
                                if (updated != workingTerms && updated.isNotBlank()) {
                                    workingTerms = updated
                                    glossaryAutoUpdated = true
                                    withContext(Dispatchers.IO) { store.saveEditorTerms(target, epoch, workingTerms) }
                                }
                            }
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (http: EditorHttpException) {
                            lastErrorDetail = http.message.orEmpty()
                            if (http.code == 400 || http.code == 401 || http.code == 403) throw http
                            failedEpisodes += epCode
                        } catch (e: Exception) {
                            lastErrorDetail = e.message.orEmpty()
                            failedEpisodes += epCode
                        }
                    }
                }

                if (outgoing != null && completed > 0) {
                    val baseCompletedBatches = if (fromBatchCursor) completedBatchesCount else 0
                    val currentBatchNumber = baseCompletedBatches + 1
                    val remainingEpisodesAfter = if (batchSplitStopped) (cappedFiles.size - nextCursor).coerceAtLeast(0) else 0
                    val estimatedRemainingBatches = if (remainingEpisodesAfter > 0) {
                        (remainingEpisodesAfter + DEFAULT_SEASON_CHAT_BATCH_EPISODES - 1) / DEFAULT_SEASON_CHAT_BATCH_EPISODES
                    } else 0
                    val totalBatches = currentBatchNumber + estimatedRemainingBatches
                    val rangeLabel = when {
                        includedLabels.size >= 2 -> "${includedLabels.first()}–${includedLabels.last()}"
                        includedLabels.size == 1 -> includedLabels.first()
                        else -> ""
                    }
                    withContext(Dispatchers.IO) {
                        if (sendZip) {
                            ZipOutputStream(outgoing.outputStream().buffered()).use { zip ->
                                if (totalBatches > 1) {
                                    val intro = seasonChatHeader(currentBatchNumber, totalBatches, rangeLabel).encodeToByteArray()
                                    zip.putNextEntry(ZipEntry("00-BATCH-INSTRUCTIONS.txt"))
                                    zip.write(intro)
                                    zip.closeEntry()
                                }
                                for ((name, _, bytes) in pendingShareEntries) {
                                    zip.putNextEntry(ZipEntry(name.removeSuffix(".srt") + ".txt"))
                                    zip.write(bytes)
                                    zip.closeEntry()
                                }
                            }
                        } else if (sendSeasonTxt) {
                            val header = seasonChatHeader(currentBatchNumber, totalBatches, rangeLabel)
                            val body = buildString(header.length + size.toInt() + 16) {
                                append(header).append("\n\n")
                                pendingShareEntries.forEach { append(it.second) }
                            }
                            outgoing.writeText(body)
                        } else {
                            outgoing.writeBytes(pendingShareEntries.single().third)
                        }
                    }
                }

                if (glossaryAutoUpdated) {
                    terms = workingTerms
                }

                if (completed == 0) {
                    if (outgoing != null) {
                        seasonNextEpisodeIndex = 0
                        completedBatchesCount = 0
                    }
                    result = when {
                        lastErrorDetail.isNotBlank() -> "$failure\n$lastErrorDetail"
                        skippedCount > 0 -> "$done 0 / ${cappedFiles.size}"
                        else -> missing
                    }
                } else if (outgoing != null && destination != null) {
                    withContext(Dispatchers.IO) { tickets.forEach { (key, clock) -> store.markEditor(key, epoch, clock) } }
                    check(current())
                    context.startActivity(shareEditor(context, outgoing, destination, sendZip, sendSeasonTxt))
                    archive = null
                    if (batchSplitStopped && nextCursor < cappedFiles.size) {
                        val batchNum = (if (fromBatchCursor) completedBatchesCount else 0) + 1
                        val rem = (cappedFiles.size - nextCursor).coerceAtLeast(1)
                        val totalEst = batchNum + (rem + DEFAULT_SEASON_CHAT_BATCH_EPISODES - 1) / DEFAULT_SEASON_CHAT_BATCH_EPISODES
                        val rangeLabel = if (includedLabels.size >= 2) "${includedLabels.first()}–${includedLabels.last()}" else includedLabels.firstOrNull().orEmpty()
                        seasonNextEpisodeIndex = nextCursor
                        completedBatchesCount = batchNum
                        lastShareDestination = destination
                        result = buildString {
                            append(getString(Res.string.editor_season_batch_done, batchNum, totalEst, rangeLabel))
                            if (failedEpisodes.isNotEmpty()) append("\n${failedEpisodes.joinToString(", ")}")
                        }
                    } else {
                        seasonNextEpisodeIndex = 0
                        completedBatchesCount = 0
                        result = buildString {
                            append("$shared $completed / ${cappedFiles.size}")
                            if (failedEpisodes.isNotEmpty()) append("\n${failedEpisodes.joinToString(", ")}")
                        }
                    }
                } else {
                    result = buildString {
                        append("$done $completed / ${cappedFiles.size}")
                        if (glossaryAutoUpdated) append("\n$glossaryUpdatedNote")
                        if (failedEpisodes.isNotEmpty()) append("\n${failedEpisodes.joinToString(", ")}")
                        if (lastErrorDetail.isNotBlank()) append("\n$lastErrorDetail")
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                val detail = e.message?.take(140).orEmpty()
                result = buildString {
                    append(failure)
                    if (detail.isNotBlank()) append("\n$detail")
                    if (destination == null) append("\n$done $completed / ${files.size}")
                }
            } finally {
                archive?.delete()
                apiKey = ""
                progress = ""
                job = null
            }
        }
    }
    fun dismiss() { job?.cancel(); apiKey = ""; close() }
    NuvioMediaDialog(onDismissRequest = { if (job == null) dismiss() },
        title = { Text(label) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(video.label, style = MaterialTheme.typography.titleMedium)
                if (job != null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(progress)
                    TextButton(onClick = { paused = !paused }) {
                        Text(stringResource(if (paused) Res.string.editor_resume else Res.string.editor_pause))
                    }
                } else {
                    if (result.isNotBlank()) Text(result, color = MaterialTheme.colorScheme.primary)
                    if (season.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(whole, { whole = it })
                            Text(stringResource(Res.string.editor_season) + " · " + season.size)
                        }
                        if (whole) Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(skip, { skip = it })
                            Text(stringResource(Res.string.editor_skip))
                        }
                    }
                    if (files.isEmpty()) Text(missing) else if (terms == null) LinearProgressIndicator() else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(online, { online = it })
                            Text(stringResource(Res.string.editor_online))
                        }
                        OutlinedTextField(
                            value = terms.orEmpty(),
                            enabled = terms != null,
                            onValueChange = { terms = it.take(1500) },
                            maxLines = 3,
                            label = { Text(stringResource(Res.string.editor_terms)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(stringResource(Res.string.editor_notice), style = MaterialTheme.typography.bodyMedium)
                        if (whole) {
                            Text(
                                text = stringResource(Res.string.editor_season_bundle_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (seasonNextEpisodeIndex in 1 until files.size) {
                                val remainingCount = (files.size - seasonNextEpisodeIndex).coerceAtLeast(1)
                                val nextBatchNum = completedBatchesCount + 1
                                val totalBatches = completedBatchesCount +
                                    (remainingCount + DEFAULT_SEASON_CHAT_BATCH_EPISODES - 1) / DEFAULT_SEASON_CHAT_BATCH_EPISODES
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { start(lastShareDestination ?: GEMINI_PACKAGE, fromBatchCursor = true) }) {
                                        Text(stringResource(Res.string.editor_season_next_batch, nextBatchNum, totalBatches))
                                    }
                                    TextButton(onClick = {
                                        seasonNextEpisodeIndex = 0
                                        completedBatchesCount = 0
                                        lastShareDestination = null
                                        result = ""
                                    }) {
                                        Text(stringResource(Res.string.editor_season_reset_batches))
                                    }
                                }
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = { start(CHATGPT_PACKAGE) }) { Text("ChatGPT") }
                            FilledTonalButton(onClick = { start(GEMINI_PACKAGE) }) { Text("Gemini") }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { start("") }) { Text(stringResource(Res.string.editor_share)) }
                            TextButton(onClick = {
                                importPicker.launch(arrayOf("*/*"))
                            }) { Text(stringResource(Res.string.editor_import_file)) }
                        }
                        HorizontalDivider()
                        Spacer(Modifier.height(2.dp))
                        Text(stringResource(Res.string.editor_api), style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = { apiKey = it.take(256) },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            label = { Text("Gemini API Key") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (job == null && files.isNotEmpty()) {
                Button(
                    enabled = apiKey.isNotBlank(),
                    onClick = { start(null) },
                ) { Text(stringResource(Res.string.editor_apply)) }
            }
        },
        dismissButton = { TextButton(onClick = { dismiss() }) {
            Text(stringResource(if (job == null) Res.string.action_close else Res.string.action_cancel))
        } })
}

private fun episodeShortLabel(item: DownloadItem, index: Int): String {
    val s = item.seasonNumber
    val e = item.episodeNumber
    return if (s != null && e != null) "S${s.toString().padStart(2, '0')}E${e.toString().padStart(2, '0')}" else "#${index + 1}"
}

private fun canPackageHandleMime(context: Context, packageName: String, mimeType: String): Boolean {
    val probe = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        setPackage(packageName)
    }
    return probe.resolveActivity(context.packageManager) != null
}

private fun shareEditor(
    context: Context,
    file: File,
    destination: String,
    packZip: Boolean,
    packSeasonTxt: Boolean,
): Intent {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = if (packZip) "application/zip" else "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(
            Intent.EXTRA_TEXT,
            when {
                packZip -> "طبّق تعليمات التحرير في كل ملف. وحّد الأسماء والمصطلحات عبر الحلقات وأعد ZIP واحدًا يحوي ملفات SRT فقط بأسماء output دون تغيير."
                packSeasonTxt -> "طبّق تعليمات التحرير في بداية الملف المرفق على جميع الحلقات. وحّد الأسماء والمصطلحات عبر الموسم وأعد ملف ZIP يحوي ملفات SRT أو ملفاً واحداً يفصل كل حلقة بـ === FILE: <output> ===."
                else -> "نفّذ تعليمات التحرير في بداية الملف المرفق وأعد ملف SRT كاملًا باسم output المحدد."
            },
        )
        clipData = ClipData.newUri(context.contentResolver, "subtitles", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    if (destination.isEmpty()) return Intent.createChooser(intent, null)
    val targeted = Intent(intent).setPackage(destination)
    return if (targeted.resolveActivity(context.packageManager) != null) targeted else Intent.createChooser(intent, null)
}
