package com.nuvio.app.features.player

import com.nuvio.app.core.ui.NuvioMediaDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.DownloadsStorage
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

private var offered by mutableStateOf<Uri?>(null)
internal val editorApplied = MutableSharedFlow<Pair<LocalSubtitleTarget, PickedLocalSubtitle>>()

@Suppress("DEPRECATION")
internal fun offerEditorResult(intent: Intent, ownPackage: String): Boolean {
    val uri = when (intent.action) {
        Intent.ACTION_SEND -> runCatching { intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) }.getOrNull()
        Intent.ACTION_VIEW -> intent.data
        else -> null
    } ?: return false
    if (uri.scheme != "content" || uri.authority.orEmpty().substringAfterLast('@').startsWith(ownPackage)) return false
    offered = uri
    return true
}

internal suspend fun importEditorResultUri(
    context: Context,
    uri: Uri,
    profile: Int,
    items: List<DownloadItem>,
    isStillCurrent: () -> Boolean,
): Int {
    DeviceSubtitleStorage.initialize(context.applicationContext)
    val store = DeviceSubtitleStorage.requireStore()
    val epoch = store.generation(profile)
    fun current() = isStillCurrent() && profile == ProfileRepository.activeProfileId && epoch == store.generation(profile)
    check(current())
    val episodeCodePattern = Regex("""S\d{2}E\d{2}""", RegexOption.IGNORE_CASE)
    val matches = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "subtitle.srt"
        val data = requireNotNull(resolver.openInputStream(uri)).use { readEditorResults(it, name) }
        val allTargets = items.map { it to LocalSubtitleTarget(profile, it.parentMetaId, it.videoId) }
            .distinctBy { it.second }
        data.map { (file, text) ->
            val clock = PlayerSubtitleCueParser.parse(text, file).clockId()
            val exact = allTargets.filter { (item, target) ->
                item.resultName == file && store.matchesEditor(target, clock)
            }
            val matched = if (exact.isNotEmpty()) {
                exact.single()
            } else {
                val clockMatches = allTargets.filter { (_, target) -> store.matchesEditor(target, clock) }
                val code = episodeCodePattern.find(file)?.value
                val hinted = if (code != null && clockMatches.size > 1) {
                    clockMatches.filter { (item, _) -> item.resultName.contains(code, ignoreCase = true) }
                } else {
                    clockMatches
                }
                hinted.single()
            }
            Triple(matched.second, matched.first.resultName, text)
        }.also { rows ->
            require(rows.map { it.first.parentMetaId }.distinct().size == 1)
            require(rows.distinctBy { it.first }.size == rows.size)
        }
    }
    var saved = 0
    for ((target, name, text) in matches) {
        currentCoroutineContext().ensureActive()
        check(current())
        val old = target.devicePreference()?.addonSubtitleUrl
        val url = withContext(Dispatchers.IO) {
            val clock = PlayerSubtitleCueParser.parse(text, name).clockId()
            check(store.matchesEditor(target, clock))
            store.save(target, text, "srt", epoch, old, name).also {
                exportImprovedSidecarsIfDownloaded(context, target, text, name)
            }
        }
        check(current())
        val copy = PickedLocalSubtitle(url, name)
        target.activateEditorCopy(copy)
        saved++
        withContext(Dispatchers.IO) { store.markEditor(target, epoch, null) }
        editorApplied.emit(target to copy)
    }
    return saved
}

@Composable
internal actual fun EditorReturnHost(profile: Int) {
    val uri = offered ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(context, profile) {
        withContext(Dispatchers.IO) {
            DownloadsStorage.initialize(context.applicationContext)
            DownloadsRepository.ensureLoaded()
        }
    }
    val items = DownloadsRepository.uiState.collectAsState().value.items.filter { it.isPlayable }
    var status by remember(profile, uri) { mutableStateOf("") }
    var busy by remember(profile, uri) { mutableStateOf(false) }
    val failure = stringResource(Res.string.editor_mismatch)
    val done = stringResource(Res.string.editor_done)
    val apply = stringResource(Res.string.editor_import)
    fun close() { if (offered == uri) offered = null }
    NuvioMediaDialog(onDismissRequest = { if (!busy) close() },
        title = { Text(stringResource(Res.string.subtitle_improve)) },
        text = {
            if (busy) LinearProgressIndicator()
            else Text(status.ifBlank { stringResource(Res.string.editor_return) })
        },
        confirmButton = {
            if (status.isEmpty()) Button(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        val loadedItems = withContext(Dispatchers.IO) {
                            DownloadsStorage.initialize(context.applicationContext)
                            DownloadsRepository.ensureLoaded()
                            DownloadsRepository.uiState.value.items.filter { it.isPlayable }
                        }.ifEmpty { items }
                        val saved = importEditorResultUri(
                            context = context,
                            uri = uri,
                            profile = profile,
                            items = loadedItems,
                            isStillCurrent = { offered == uri },
                        )
                        status = "$done $saved"
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        status = failure
                    } finally { busy = false }
                }
            }) { Text(apply) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { close() }) { Text(stringResource(Res.string.action_close)) } })
}
