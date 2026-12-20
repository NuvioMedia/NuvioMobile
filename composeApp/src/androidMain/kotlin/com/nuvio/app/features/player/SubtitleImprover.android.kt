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
import java.net.URI

@Composable
internal actual fun PlayerScreenRuntime.rememberSubtitleImprover(): (() -> Unit)? {
    val target = localSubtitleTarget
    val source = activeSourceUrl
    if (!source.startsWith("file:") && !source.startsWith("content:")) return null
    return key(target, source, activePlaybackIdentity, selectedAddonSubtitleId, selectedSubtitleIndex) {
        val context = LocalContext.current
        val jobs = rememberCoroutineScope()
        var open by remember { mutableStateOf(false) }
        var apiKey by remember { mutableStateOf("") }
        var job by remember { mutableStateOf<Job?>(null) }
        var progress by remember { mutableStateOf("") }
        var error by remember { mutableStateOf("") }
        val failure = stringResource(Res.string.editor_failure)
        val missing = stringResource(Res.string.editor_missing)
        val label = stringResource(Res.string.subtitle_improve)
        val selected = selectedAddonSubtitle?.url
        val identity = activePlaybackIdentity
        val work = "$title S${activeSeasonNumber ?: "-"} E${activeEpisodeNumber ?: "-"}"
        fun current() = localSubtitleTarget == target && profileId == ProfileRepository.activeProfileId &&
            activePlaybackIdentity == identity && source == activeSourceUrl && selectedAddonSubtitle?.url == selected

        fun start(destination: String?) {
            if (job != null || !current()) return
            error = ""
            val token = apiKey.trim()
            job = jobs.launch {
                try {
                    val store = DeviceSubtitleStorage.requireStore()
                    val generation = store.generation(target.profileId)
                    val editor = withContext(Dispatchers.IO) { loadEditor(target, source, selected, work) }
                    if (editor == null) {
                        error = missing
                        return@launch
                    }
                    if (!current() || generation != store.generation(target.profileId)) return@launch
                    if (destination != null) {
                        val share = withContext(Dispatchers.IO) { shareEditor(context, editor, destination) }
                        if (current()) context.startActivity(share)
                    } else {
                        val retained = target.devicePreference()?.addonSubtitleUrl
                        val srt = withContext(Dispatchers.Default) {
                            editor.translate(token) { count ->
                                withContext(Dispatchers.Main) {
                                    check(current() && generation == store.generation(target.profileId))
                                    progress = "$count / ${editor.timeline.size}"
                                }
                            }
                        }
                        if (!current()) return@launch
                        val url = withContext(Dispatchers.IO) { store.save(target, srt, "srt", generation, retained, "Nuvio.ar.srt") }
                        if (!current() || generation != store.generation(target.profileId)) return@launch
                        attachDeviceSubtitle(PickedLocalSubtitle(url, "Nuvio.ar.srt").toAddonSubtitle(label))
                        showSubtitleModal = false
                    }
                    open = false
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    error = failure
                } finally {
                    job = null
                    progress = ""
                    apiKey = ""
                }
            }
        }
        fun close() {
            job?.cancel()
            apiKey = ""
            open = false
        }
        if (open) AlertDialog(
            onDismissRequest = { close() },
            title = { Text(label) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(Res.string.editor_notice))
                    if (job == null) {
                        TextButton(onClick = { start("com.openai.chatgpt") }) { Text("ChatGPT") }
                        TextButton(onClick = { start("com.google.android.apps.bard") }) { Text("Gemini") }
                        TextButton(onClick = { start("") }) { Text(stringResource(Res.string.editor_share)) }
                        Text(stringResource(Res.string.editor_api))
                        OutlinedTextField(value = apiKey, onValueChange = { apiKey = it.take(256) },
                            singleLine = true, visualTransformation = PasswordVisualTransformation(),
                            label = { Text("Gemini API Key") })
                        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                    } else {
                        LinearProgressIndicator()
                        Text(progress)
                    }
                }
            },
            confirmButton = {
                if (apiKey.isNotBlank() && job == null) {
                    TextButton(onClick = { start(null) }) { Text(stringResource(Res.string.editor_apply)) }
                }
            },
            dismissButton = { TextButton(onClick = { close() }) { Text(stringResource(Res.string.action_close)) } },
        )
        val launch: () -> Unit = { error = ""; open = true }
        launch
    }
}

private fun loadEditor(target: LocalSubtitleTarget, source: String, selected: String?, work: String): SubtitleEditor? {
    DownloadsRepository.uiState.value.items.firstOrNull {
        it.parentMetaId == target.parentMetaId && it.videoId == target.videoId && it.localFileUri == source
    } ?: return null
    val tracks = DownloadSubtitles.localSubtitles(source).sortedByDescending { it.url == selected }
    var budget = 4_000_000L
    val inputs = tracks.take(10).mapNotNull { track ->
        val file = File(URI(track.url))
        val size = file.length()
        if (size !in 1L..minOf(budget, 1_000_000L)) return@mapNotNull null
        budget -= size
        val cues = PlayerSubtitleCueParser.parse(file.readText(), file.name)
        EditorTrack(track.language, cues)
    }
    if (inputs.isEmpty()) return null
    return SubtitleEditor(work, inputs)
}

private fun shareEditor(context: Context, editor: SubtitleEditor, destination: String): Intent {
    val directory = File(context.cacheDir, "subtitles/editor").apply { mkdirs() }
    directory.listFiles()?.sortedByDescending { it.lastModified() }?.drop(2)?.forEach { it.delete() }
    val file = File.createTempFile("Nuvio-", ".txt", directory)
    file.writeText(editor.chat())
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TEXT, "نفّذ تعليمات تحرير الترجمة في بداية الملف المرفق وأعد ملف Nuvio.ar.srt كاملاً.")
        clipData = ClipData.newUri(context.contentResolver, "Nuvio", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return if (destination.isEmpty()) Intent.createChooser(intent, null) else intent.setPackage(destination)
}
