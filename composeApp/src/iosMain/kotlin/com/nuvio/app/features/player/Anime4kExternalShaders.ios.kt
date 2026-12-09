package com.nuvio.app.features.player

import androidx.compose.runtime.Composable

internal actual object AndroidAnime4kExternalShaderStorage {
    actual fun write(id: String, bytes: ByteArray) = Unit
    actual fun remove(id: String) = Unit
    actual fun resolve(id: String): String? = null
    actual fun isManagedPath(path: String): Boolean = false
}

@Composable
internal actual fun rememberAnime4kExternalShaderImporter(
    onResult: (Result<AndroidAnime4kExternalShader>) -> Unit,
): () -> Unit = { }
