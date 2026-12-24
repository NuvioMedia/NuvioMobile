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
                SelectedLocalFolder(
                    uri = treeUri.toString(),
                    displayName = resolveFolderDisplayName(context.contentResolver, treeUri),
                    initialSources = scanDocumentTree(context.contentResolver, treeUri),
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
            scanDocumentTree(context.contentResolver, treeUri)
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

private fun scanDocumentTree(resolver: ContentResolver, treeUri: Uri): List<LocalMediaImportSource> {
    val results = mutableListOf<LocalMediaImportSource>()
    val rootDocumentId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return results
    val queue = ArrayDeque<Pair<String, Int>>()
    queue.addLast(rootDocumentId to 0)

    val projection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
    )

    while (queue.isNotEmpty() && results.size < MAX_SCANNED_FILES) {
        val (parentDocId, depth) = queue.removeFirst()
        val childrenUri = runCatching {
            DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        }.getOrNull() ?: continue

        runCatching {
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)

                while (cursor.moveToNext() && results.size < MAX_SCANNED_FILES) {
                    val docId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) else continue
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else ""
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else null

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth < MAX_SCAN_DEPTH) {
                            queue.addLast(docId to (depth + 1))
                        }
                    } else if (LocalMediaMetadataParser.isSupportedVideoFile(name)) {
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        results += LocalMediaImportSource(
                            fileName = name,
                            localFileUri = docUri.toString(),
                            sizeBytes = size?.takeIf { it > 0L },
                        )
                    }
                }
            }
        }
    }

    return results
}
