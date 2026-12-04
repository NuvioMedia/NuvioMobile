package com.nuvio.app.features.downloads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@Composable
internal actual fun rememberLocalVideoPicker(onPicked: (PickedLocalVideo?) -> Unit): () -> Unit =
    remember { { } }
