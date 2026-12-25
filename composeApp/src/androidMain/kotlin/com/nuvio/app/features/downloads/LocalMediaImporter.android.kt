package com.nuvio.app.features.downloads

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_SCAN_DEPTH = 4
private const val MAX_SCANNED_FILES = 200

@Composable
internal actual fun rememberLocalMediaFileImporter(
    onResult: (List<LocalMediaImportSource>) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestResult = rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val sources = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    takePersistableReadPermission(context.contentResolver, uri)
                    queryImportSource(context.contentResolver, uri)
                }
            }
            latestResult.value(sources)
        }
    }
    return {
        launcher.launch(arrayOf("video/*", "application/x-matroska", "application/octet-stream"))
    }
}

@Composable
internal actual fun rememberLocalMediaFolderImporter(
    onResult: (SelectedLocalFolder) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestResult = rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        if (treeUri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val selected = withContext(Dispatchers.IO) {
                takePersistableReadPermission(context.contentResolver, treeUri)
                val folderName = resolveFolderDisplayName(context.contentResolver, treeUri)
                SelectedLocalFolder(
                    uri = treeUri.toString(),
                    displayName = folderName,
                    initialSources = scanDocumentTree(
                        resolver = context.contentResolver,
                        treeUri = treeUri,
                        rootDisplayName = folderName,
                    ),
                )
            }
            latestResult.value(selected)
        }
    }
    return {
        launcher.launch(null)
    }
}

internal actual object LocalMediaFolderScanner {
    actual suspend fun scanFolder(folderUri: String): List<LocalMediaImportSource> =
        withContext(Dispatchers.IO) {
            val context = DownloadsPlatformDownloader.contextOrNull() ?: return@withContext emptyList()
            val treeUri = runCatching { Uri.parse(folderUri) }.getOrNull() ?: return@withContext emptyList()
            val folderName = resolveFolderDisplayName(context.contentResolver, treeUri)
            scanDocumentTree(
                resolver = context.contentResolver,
                treeUri = treeUri,
                rootDisplayName = folderName,
            )
        }

    actual fun releaseFolderPermission(folderUri: String) {
        val context = DownloadsPlatformDownloader.contextOrNull() ?: return
        runCatching {
            val treeUri = Uri.parse(folderUri)
            context.contentResolver.releasePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }
}

private fun takePersistableReadPermission(resolver: ContentResolver, uri: Uri) {
    runCatching {
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

private fun resolveFolderDisplayName(resolver: ContentResolver, treeUri: Uri): String {
    val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
    if (!docId.isNullOrBlank()) {
        val docUri = runCatching {
            DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        }.getOrNull()
        if (docUri != null) {
            val queried = runCatching {
                resolver.query(
                    docUri,
                    arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull()
            if (!queried.isNullOrBlank()) return queried
        }
        return docId.substringAfter(':').substringAfterLast('/').ifBlank { docId }
    }
    return treeUri.lastPathSegment?.substringAfterLast('/')?.ifBlank { treeUri.toString() }
        ?: treeUri.toString()
}

private fun queryImportSource(resolver: ContentResolver, uri: Uri): LocalMediaImportSource? {
    val projection = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    return runCatching {
        resolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            val name = if (nameIndex >= 0) cursor.getString(nameIndex) else null
            val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else null
            if (name.isNullOrBlank() || !LocalMediaMetadataParser.isSupportedVideoFile(name)) {
                null
            } else {
                LocalMediaImportSource(
                    fileName = name,
                    localFileUri = uri.toString(),
                    sizeBytes = size?.takeIf { it > 0L },
                )
            }
        }
    }.getOrNull()
}

private data class ScannedDirEntry(
    val docId: String,
    val name: String,
    val size: Long?,
)

private fun scanDocumentTree(
    resolver: ContentResolver,
    treeUri: Uri,
    rootDisplayName: String,
): List<LocalMediaImportSource> {
    val results = mutableListOf<LocalMediaImportSource>()
    val treeUriString = treeUri.toString()
    val rootDocumentId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return results
    val queue = ArrayDeque<Triple<String, String, Int>>()
    queue.addLast(Triple(rootDocumentId, rootDisplayName, 0))

    val projection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
    )

    while (queue.isNotEmpty() && results.size < MAX_SCANNED_FILES) {
        val (parentDocId, parentPath, depth) = queue.removeFirst()
        val childrenUri = runCatching {
            DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        }.getOrNull() ?: continue

        val dirVideos = mutableListOf<ScannedDirEntry>()
        val dirSubtitles = mutableListOf<ScannedDirEntry>()

        runCatching {
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)

                while (cursor.moveToNext()) {
                    val docId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) else continue
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else ""
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else null

                    when {
                        mime == DocumentsContract.Document.MIME_TYPE_DIR -> {
                            if (depth < MAX_SCAN_DEPTH) {
                                val childPath = if (parentPath.isBlank()) name else "$parentPath/$name"
                                queue.addLast(Triple(docId, childPath, depth + 1))
                            }
                        }
                        LocalMediaMetadataParser.isSupportedVideoFile(name) -> {
                            dirVideos += ScannedDirEntry(docId, name, size)
                        }
                        LocalMediaMetadataParser.isSupportedSubtitleFile(name) -> {
                            dirSubtitles += ScannedDirEntry(docId, name, size)
                        }
                    }
                }
            }
        }

        for (video in dirVideos) {
            if (results.size >= MAX_SCANNED_FILES) break
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, video.docId)
            val matchedSubs = dirSubtitles
                .filter { sub -> LocalMediaMetadataParser.isSidecarSubtitleMatch(video.name, sub.name) }
                .map { sub ->
                    val subUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, sub.docId)
                    val lang = LocalMediaMetadataParser.inferSubtitleLanguage(video.name, sub.name)
                    StreamSubtitle(
                        url = subUri.toString(),
                        language = lang,
                        name = sub.name,
                    )
                }
            results += LocalMediaImportSource(
                fileName = video.name,
                localFileUri = docUri.toString(),
                sizeBytes = video.size?.takeIf { it > 0L },
                parentFolderPath = parentPath,
                sourceFolderUri = treeUriString,
                sidecarSubtitles = matchedSubs,
            )
        }
    }

    return results
}
