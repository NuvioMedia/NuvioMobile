package com.nuvio.app.features.player

import com.nuvio.app.core.ui.NuvioMediaDialog
import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.autosync.SubtitleCharsetDetector
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import java.io.ByteArrayOutputStream

private data class ImportRequest(val season: PersonalSubtitleSeason, val generation: Long, val fallbackLanguage: String)
private data class ImportPreview(val request: ImportRequest, val entries: List<PreparedPersonalSubtitle>, val rejected: List<String>)

private const val MaxSeasonFolderDepth = 4

@Composable
internal actual fun rememberSeasonSubtitlePicker(
    season: PersonalSubtitleSeason?,
    onImported: (Map<Int, PersonalSubtitleRecord>) -> Unit,
    onSeasonDeleted: () -> Unit,
): (() -> Unit)? {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val latestSeason = rememberUpdatedState(season)
    val latestResult = rememberUpdatedState(onImported)
    val latestDeleted = rememberUpdatedState(onSeasonDeleted)
    var deleteRequest by remember { mutableStateOf<ImportRequest?>(null) }
    var chooser by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var language by remember { mutableStateOf("") }
    var request by remember { mutableStateOf<ImportRequest?>(null) }
    var preview by remember { mutableStateOf<ImportPreview?>(null) }

    fun isCurrent(req: ImportRequest): Boolean =
        latestSeason.value == req.season && ProfileRepository.activeProfileId == req.season.profileId &&
            PersonalSubtitleStorage.requireStore().generation(req.season.profileId) == req.generation

    fun stage(tree: Uri?, uris: List<Uri>) {
        val req = request ?: return
        request = null
        if (!isCurrent(req) || (tree == null && uris.isEmpty())) return
        busy = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val documents = readDocuments(resolver, tree, uris)
                    val matches = matchSeasonSubtitleFiles(documents.map { it.fileName }, req.season.season, req.season.episodes)
                    val accepted = mutableListOf<PreparedPersonalSubtitle>()
                    val rejected = mutableListOf<String>()
                    var decodedBytes = 0L
                    for (match in matches) {
                        val episode = match.episode
                        if (episode == null) {
                            rejected += match.fileName
                            continue
                        }
                        val doc = documents[match.index]
                        val prepared = runCatching {
                            val hint = guessLanguageFromSubtitleFileName(doc.fileName).ifBlank { req.fallbackLanguage }
                            val text = SubtitleCharsetDetector.decode(doc.bytes, languageHint = hint.ifBlank { null })
                            val extension = requireNotNull(localSubtitleFileExtension(doc.fileName, text))
                            require(text.isNotBlank() && PlayerSubtitleCueParser.parse(text, "subtitle.$extension").isNotEmpty())
                            PreparedPersonalSubtitle(episode, doc.fileName, text, extension, hint)
                        }.getOrNull()
                        if (prepared == null) rejected += doc.fileName else {
                            decodedBytes += prepared.text.encodeToByteArray().size
                            require(decodedBytes <= MaxSeasonSubtitleTotalBytes) { "Decoded subtitles too large" }
                            accepted += prepared
                        }
                    }
                    ImportPreview(req, accepted.sortedBy { it.episode }, rejected)
                }
                if (isCurrent(req)) preview = result
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (isCurrent(req)) NuvioToastController.show(getString(Res.string.personal_subtitle_import_failed))
            } finally {
                busy = false
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { stage(null, it) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { stage(it, emptyList()) }

    fun launchPick(folder: Boolean) {
        val selected = latestSeason.value ?: return
        if (busy || ProfileRepository.activeProfileId != selected.profileId) return
        request = ImportRequest(selected, PersonalSubtitleStorage.requireStore().generation(selected.profileId), language)
        chooser = false
        if (folder) folderPicker.launch(null) else filePicker.launch(arrayOf("*/*"))
    }

    if (chooser && season != null) {
        NuvioMediaDialog(
            onDismissRequest = { chooser = false },
            title = { Text(stringResource(Res.string.personal_subtitle_import)) },
            text = {
                Column {
                    Text(stringResource(Res.string.personal_subtitle_choose_description, season.season))
                    TextButton(onClick = {
                        val selected = latestSeason.value ?: return@TextButton
                        deleteRequest = ImportRequest(selected, PersonalSubtitleStorage.requireStore().generation(selected.profileId), "")
                        chooser = false
                    }) { Text(stringResource(Res.string.personal_subtitle_delete_season)) }
                    Text(stringResource(Res.string.personal_subtitle_language_hint))
                    for ((value, label) in listOf("" to Res.string.personal_subtitle_language_auto,
                        "ar" to Res.string.personal_subtitle_language_ar, "en" to Res.string.personal_subtitle_language_en)) {
                        TextButton(onClick = { language = value }) {
                            Text((if (language == value) "✓ " else "") + stringResource(label))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { launchPick(false) }) { Text(stringResource(Res.string.personal_subtitle_choose_files)) } },
            dismissButton = { TextButton(onClick = { launchPick(true) }) { Text(stringResource(Res.string.personal_subtitle_choose_folder)) } },
        )
    }

    val deletion = deleteRequest
    if (deletion != null && isCurrent(deletion)) {
        NuvioMediaDialog(
            onDismissRequest = { deleteRequest = null },
            title = { Text(stringResource(Res.string.personal_subtitle_delete_season)) },
            text = { Text(stringResource(Res.string.personal_subtitle_delete_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteRequest = null
                    busy = true
                    scope.launch {
                        try {
                            if (!isCurrent(deletion)) return@launch
                            val removed = withContext(Dispatchers.IO) {
                                PersonalSubtitleStorage.requireStore().deleteSeason(deletion.season, deletion.generation)
                            }
                            if (isCurrent(deletion)) {
                                for (episode in deletion.season.episodes) {
                                    PersonalSubtitleStorage.setSuppressed(deletion.season.key(episode), false)
                                }
                                latestDeleted.value()
                                NuvioToastController.show(getString(Res.string.personal_subtitle_delete_success, removed))
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            if (isCurrent(deletion)) NuvioToastController.show(getString(Res.string.personal_subtitle_delete_failed))
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(stringResource(Res.string.personal_subtitle_delete_season)) }
            },
            dismissButton = { TextButton(onClick = { deleteRequest = null }) { Text(stringResource(Res.string.personal_subtitle_cancel)) } },
        )
    }

    val pending = preview
    if (pending != null && isCurrent(pending.request)) {
        NuvioMediaDialog(
            onDismissRequest = { preview = null },
            title = { Text(stringResource(Res.string.personal_subtitle_review)) },
            text = {
                Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                    Text(stringResource(Res.string.personal_subtitle_review_counts, pending.entries.size, pending.rejected.size))
                    Text(stringResource(Res.string.personal_subtitle_review_warning))
                    for (item in pending.entries) Text("E" + item.episode.toString().padStart(2, '0') + " — " + item.name)
                    if (pending.rejected.isNotEmpty()) {
                        Text(stringResource(Res.string.personal_subtitle_unmatched))
                        pending.rejected.forEach { Text(it) }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = pending.entries.isNotEmpty() && !busy, onClick = {
                    preview = null
                    busy = true
                    scope.launch {
                        try {
                            if (!isCurrent(pending.request)) return@launch
                            val saved = withContext(Dispatchers.IO) {
                                PersonalSubtitleStorage.requireStore().saveBatch(pending.request.season,
                                    pending.entries, pending.request.generation)
                            }
                            if (isCurrent(pending.request)) {
                                latestResult.value(saved)
                                NuvioToastController.show(getString(Res.string.personal_subtitle_import_success, saved.size))
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            if (isCurrent(pending.request)) NuvioToastController.show(getString(Res.string.personal_subtitle_import_failed))
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(stringResource(Res.string.personal_subtitle_import)) }
            },
            dismissButton = { TextButton(onClick = { preview = null }) { Text(stringResource(Res.string.personal_subtitle_cancel)) } },
        )
    }

    LaunchedEffect(season?.profileId, season?.workId, season?.season) {
        if (preview?.request?.let { !isCurrent(it) } == true) preview = null
        if (deleteRequest?.let { !isCurrent(it) } == true) deleteRequest = null
    }

    return if (season == null || season.episodes.isEmpty()) null else {
        { if (!busy) { preview = null; chooser = true } }
    }
}

private fun readDocuments(resolver: ContentResolver, tree: Uri?, selected: List<Uri>): List<SeasonSubtitleDocument> {
    val files = if (tree == null) {
        require(selected.size <= MaxSeasonSubtitleDocuments)
        selected.map { uri ->
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                ?: throw IllegalArgumentException("Missing document name")
            uri to name
        }
    } else {
        val root = DocumentsContract.getTreeDocumentId(tree)
        val result = mutableListOf<Pair<Uri, String>>()
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        var count = 0
        val queue = ArrayDeque<Pair<String, Int>>()
        queue.addLast(root to 0)
        while (queue.isNotEmpty()) {
            val (folderId, depth) = queue.removeFirst()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId)
            resolver.query(children, columns, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    require(++count <= 500) { "Folder contains too many files" }
                    val docId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth < MaxSeasonFolderDepth && name != "__MACOSX" && !name.startsWith('.')) {
                            queue.addLast(docId to depth + 1)
                        }
                        continue
                    }
                    if (name.startsWith("._")) continue
                    val ext = name.substringAfterLast('.', "").lowercase()
                    if (!isCandidateLocalSubtitleExtension(ext)) continue
                    require(result.size < MaxSeasonSubtitleDocuments)
                    result += DocumentsContract.buildDocumentUriUsingTree(tree, docId) to name
                }
            }
        }
        result
    }
    if (files.size == 1 && files[0].second.endsWith(".zip", ignoreCase = true)) {
        return requireNotNull(resolver.openInputStream(files[0].first)).use(::readSeasonSubtitleZip)
    }
    require(files.none { it.second.endsWith(".zip", ignoreCase = true) }) { "Select one ZIP at a time" }
    val documents = mutableListOf<SeasonSubtitleDocument>()
    var total = 0L
    for ((uri, name) in files) {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (!isCandidateLocalSubtitleExtension(ext)) {
            documents += SeasonSubtitleDocument(name, byteArrayOf())
            continue
        }
        val bytes = requireNotNull(resolver.openInputStream(uri)).use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= MaxSeasonSubtitleTotalBytes && output.size() + count <= MaxLocalSubtitleBytes)
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        documents += SeasonSubtitleDocument(name, bytes)
    }
    return documents
}
