package com.nuvio.app.features.downloads

import androidx.compose.runtime.Composable

internal data class DownloadsFolderSelection(
    val uri: String,
    val label: String? = null,
)

/**
 * Opens the system folder picker and keeps read access across restarts. Used by the
 * offline library so Nuvio can find files written by external download managers.
 */
@Composable
internal expect fun rememberDownloadsFolderPicker(
    onPicked: (DownloadsFolderSelection?) -> Unit,
): () -> Unit
