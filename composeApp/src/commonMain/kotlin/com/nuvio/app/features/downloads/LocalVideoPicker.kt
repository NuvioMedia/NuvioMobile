package com.nuvio.app.features.downloads

import androidx.compose.runtime.Composable

internal data class PickedLocalVideo(
    val uri: String,
    val displayName: String? = null,
    val sizeBytes: Long? = null,
)

/**
 * Opens the system document picker so a finished external download can be attached
 * to its Nuvio metadata record. Returns a no-op launcher on platforms without one.
 */
@Composable
internal expect fun rememberLocalVideoPicker(onPicked: (PickedLocalVideo?) -> Unit): () -> Unit
