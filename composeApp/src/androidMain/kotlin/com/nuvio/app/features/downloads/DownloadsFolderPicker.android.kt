package com.nuvio.app.features.downloads

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

@Composable
internal actual fun rememberDownloadsFolderPicker(
    onPicked: (DownloadsFolderSelection?) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val latestOnPicked = rememberUpdatedState(onPicked)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) {
            latestOnPicked.value(null)
            return@rememberLauncherForActivityResult
        }
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        latestOnPicked.value(
            DownloadsFolderSelection(
                uri = uri.toString(),
                label = folderLabel(context, uri),
            ),
        )
    }
    return { launcher.launch(null) }
}

private fun folderLabel(context: android.content.Context, treeUri: Uri): String? {
    val displayName = runCatching {
        val documentUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )
        context.contentResolver.query(
            documentUri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()
    return displayName?.takeIf { it.isNotBlank() }
        ?: treeUri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
}
