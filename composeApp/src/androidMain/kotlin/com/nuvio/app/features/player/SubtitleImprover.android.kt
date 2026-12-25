package com.nuvio.app.features.player

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.core.content.FileProvider
import com.nuvio.app.features.downloads.DownloadSubtitles
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.*
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import java.io.File

import com.nuvio.app.features.downloads.DownloadItem
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment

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
    val all = DownloadsRepository.uiState.collectAsState().value.items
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
    val label = stringResource(Res.string.subtitle_improve)
    val failure = stringResource(Res.string.editor_failure)
    val missing = stringResource(Res.string.editor_missing)
    val done = stringResource(Res.string.editor_done)
    val shared = stringResource(Res.string.editor_ready)
    val files = if (whole) season else listOfNotNull(single)
    val selected = player?.selectedAddonSubtitle?.url
    val store = DeviceSubtitleStorage.requireStore()
    val epoch = remember(profile) { store.generation(profile) }
    var terms by remember(target) { mutableStateOf<String?>(null) }
    LaunchedEffect(target) { terms = withContext(Dispatchers.IO) { store.editorTerms(target) } }
    fun current() = ProfileRepository.activeProfileId == profile && epoch == store.generation(profile) &&
        (player == null || player.localSubtitleTarget == target)

    fun start(destination: String?) {
        if (job != null || !current() || files.isEmpty()) return
        val glossary = terms ?: return
        val token = apiKey.trim()
        result = ""
        paused = false
        job = scope.launch {
            var completed = 0
            var archive: File? = null
            try {
                require(files.size <= 100 && files.distinctBy { it.resultName }.size == files.size)
                progress = "0 / ${files.size}"
                withContext(Dispatchers.IO) { store.saveEditorTerms(target, epoch, glossary) }
                val original = if (online) withContext(Dispatchers.IO) { files.first().originalCode() } else null
                val folder = File(context.cacheDir, "subtitles/editor")
                val pack = whole && destination != null
                val outgoing = if (destination != null) withContext(Dispatchers.IO) {
                    folder.mkdirs()
                    folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(2).forEach { it.delete() }
                    File.createTempFile("Edit-", if (pack) ".zip" else ".txt", folder)
                } else null
                archive = outgoing
                val tickets = mutableMapOf<LocalSubtitleTarget, String>()
                var size = 0L
                val output = if (pack) ZipOutputStream(requireNotNull(outgoing).outputStream().buffered()) else null
                output.use { zip ->
                    for ((index, item) in files.withIndex()) {
                        ensureActive()
                        while (paused) delay(250)
                        check(current())
                        val key = LocalSubtitleTarget(profile, item.parentMetaId, item.videoId)
                        val name = item.resultName
                        val prior = key.devicePreference()?.addonSubtitleUrl
                        progress = "${index + 1} / ${files.size} · $name"
                        if (whole && skip && withContext(Dispatchers.IO) { store.copies(key).any { it.fileName == name } }) {
                            continue
                        }
                        val editor = withContext(Dispatchers.IO) {
                            item.prepareEditor(key, selected.takeIf { key == target }, original, online, glossary)
                        } ?: continue
                        check(current())
                        if (outgoing != null) {
                            withContext(Dispatchers.IO) {
                                val bytes = editor.chat(name).encodeToByteArray()
                                size += bytes.size
                                require(size <= 64_000_000)
                                if (zip == null) outgoing.writeBytes(bytes) else {
                                    zip.putNextEntry(ZipEntry(name.removeSuffix(".srt") + ".txt"))
                                    zip.write(bytes)
                                    zip.closeEntry()
                                }
                                tickets[key] = editor.timeline.clockId()
                            }
                        } else {
                            val srt = withContext(Dispatchers.Default) {
                                editor.translate(token) { count ->
                                    withContext(Dispatchers.Main) {
                                        check(current())
                                        progress = "${index + 1} / ${files.size} · $name\n$count / ${editor.timeline.size}"
                                        while (paused) delay(250)
                                    }
                                }
                            }
                            check(current())
                            val url = withContext(Dispatchers.IO) { store.save(key, srt, "srt", epoch, prior, name) }
                            check(current())
                            val copy = PickedLocalSubtitle(url, name)
                            if (prior == key.devicePreference()?.addonSubtitleUrl) {
                                if (player != null && target == key) {
                                    if (player.selectedAddonSubtitle?.url == selected) player.attachDeviceSubtitle(copy.toAddonSubtitle(label))
                                } else key.activateEditorCopy(copy)
                            }
                        }
                        completed++
                    }
                }
                if (completed == 0) result = missing
                else if (outgoing != null && destination != null) {
                    withContext(Dispatchers.IO) { tickets.forEach { (key, clock) -> store.markEditor(key, epoch, clock) } }
                    check(current())
                    context.startActivity(shareEditor(context, outgoing, destination, pack))
                    archive = null
                    result = "$shared $completed / ${files.size}"
                } else result = "$done $completed / ${files.size}"
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                result = if (destination == null) "$failure\n$done $completed / ${files.size}" else failure
            } finally {
                archive?.delete()
                apiKey = ""
                progress = ""
                job = null
            }
        }
    }
    fun dismiss() { job?.cancel(); apiKey = ""; close() }
    AlertDialog(onDismissRequest = { if (job == null) dismiss() },
        title = { Text(label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(video.label, style = MaterialTheme.typography.titleMedium)
                if (job != null) {
                    LinearProgressIndicator()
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
                        OutlinedTextField(value = terms.orEmpty(), enabled = terms != null,
                            onValueChange = { terms = it.take(1500) }, maxLines = 3,
                            label = { Text(stringResource(Res.string.editor_terms)) })
                        Text(stringResource(Res.string.editor_notice), style = MaterialTheme.typography.bodyMedium)
                        Row {
                            TextButton(onClick = { start("com.openai.chatgpt") }) { Text("ChatGPT") }
                            TextButton(onClick = { start("com.google.android.apps.bard") }) { Text("Gemini") }
                        }
                        TextButton(onClick = { start("") }) { Text(stringResource(Res.string.editor_share)) }
                        HorizontalDivider()
                        Text(stringResource(Res.string.editor_api), style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(value = apiKey, onValueChange = { apiKey = it.take(256) },
                            singleLine = true, visualTransformation = PasswordVisualTransformation(),
                            label = { Text("Gemini API Key") })
                    }
                }
            }
        },
        confirmButton = {
            if (apiKey.isNotBlank() && job == null && files.isNotEmpty()) {
                Button(onClick = { start(null) }) { Text(stringResource(Res.string.editor_apply)) }
            }
        },
        dismissButton = { TextButton(onClick = { dismiss() }) {
            Text(stringResource(if (job == null) Res.string.action_close else Res.string.action_cancel))
        } })
}

private fun shareEditor(context: Context, file: File, destination: String, pack: Boolean): Intent {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = if (pack) "application/zip" else "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TEXT, if (pack)
            "طبّق تعليمات التحرير في كل ملف. وحّد الأسماء والمصطلحات عبر الحلقات وأعد ZIP واحدًا يحوي ملفات SRT فقط بأسماء output دون تغيير."
            else "نفّذ تعليمات التحرير في بداية الملف المرفق وأعد ملف SRT كاملًا باسم output المحدد.")
        clipData = ClipData.newUri(context.contentResolver, "subtitles", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return if (destination.isEmpty()) Intent.createChooser(intent, null) else intent.setPackage(destination)
}
