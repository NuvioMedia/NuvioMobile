package com.nuvio.app.features.downloads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@Composable
internal actual fun rememberDownloadsFolderPicker(
    onPicked: (DownloadsFolderSelection?) -> Unit,
): () -> Unit = remember { { } }
