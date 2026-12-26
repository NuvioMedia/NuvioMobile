package com.nuvio.app.features.downloads

import androidx.compose.runtime.Composable

internal data class SelectedLocalFolder(
    val uri: String,
    val displayName: String,
    val initialSources: List<LocalMediaImportSource>,
)

@Composable
internal expect fun rememberLocalMediaFileImporter(
    onResult: (List<LocalMediaImportSource>) -> Unit,
): () -> Unit

@Composable
internal expect fun rememberLocalMediaFolderImporter(
    onResult: (SelectedLocalFolder) -> Unit,
): () -> Unit

internal expect object LocalMediaFolderScanner {
    suspend fun scanFolder(folderUri: String): List<LocalMediaImportSource>
    fun releaseFolderPermission(folderUri: String)
}
