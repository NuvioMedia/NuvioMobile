package com.nuvio.app.features.downloads

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private var folderScannerContext: Context? = null

internal fun initializeDownloadsFolderScanner(context: Context) {
    folderScannerContext = context.applicationContext
}

internal actual object DownloadsFolderScanner {
    actual suspend fun findMatchingFiles(
        folderUri: String,
        expectedNames: List<String>,
    ): Map<String, String> = withContext(Dispatchers.IO) {
        val context = folderScannerContext ?: return@withContext emptyMap()
        if (expectedNames.isEmpty()) return@withContext emptyMap()
        val treeUri = runCatching { Uri.parse(folderUri) }.getOrNull()
            ?: return@withContext emptyMap()
        val matches = mutableMapOf<String, String>()
        runCatching {
            walkTree(
                context = context,
                treeUri = treeUri,
                parentDocumentId = DocumentsContract.getTreeDocumentId(treeUri),
                depth = 0,
            ) { documentUri, displayName ->
                if (!displayName.isVideoFileName()) return@walkTree
                expectedNames.firstOrNull { expected ->
                    downloadFileNameMatches(displayName, expected)
                }?.let { expected ->
                    matches.putIfAbsent(expected, documentUri)
                }
            }
        }
        matches.toMap()
    }
}

private fun walkTree(
    context: Context,
    treeUri: Uri,
    parentDocumentId: String,
    depth: Int,
    onDocument: (documentUri: String, displayName: String) -> Unit,
) {
    if (depth > 3) return
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
    val projection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
    )
    val entries = mutableListOf<Triple<String, String, String>>()
    context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
        val idIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        val nameIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val mimeIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
        while (cursor.moveToNext()) {
            val documentId = cursor.getString(idIndex)
            val displayName = cursor.getString(nameIndex)
            if (documentId != null && displayName != null) {
                entries += Triple(documentId, displayName, cursor.getString(mimeIndex).orEmpty())
            }
        }
    }
    entries.forEach { (documentId, displayName, mimeType) ->
        if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
            walkTree(context, treeUri, documentId, depth + 1, onDocument)
        } else {
            onDocument(
                DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId).toString(),
                displayName,
            )
        }
    }
}

private val videoFileExtensions = setOf(
    "mkv", "mp4", "m4v", "avi", "mov", "webm", "ts", "m2ts", "mpg", "mpeg", "wmv", "flv", "3gp",
)

/** Subtitle, artwork and metadata files must never satisfy a video download match. */
private fun String.isVideoFileName(): Boolean =
    substringAfterLast('.', "").lowercase() in videoFileExtensions
