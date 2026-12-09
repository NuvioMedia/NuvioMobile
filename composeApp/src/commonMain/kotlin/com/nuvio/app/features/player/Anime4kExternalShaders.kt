package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal const val MaxAnime4kExternalShaderBytes = 4 * 1024 * 1024
internal const val MaxAnime4kExternalShaderCount = 32

@Serializable
data class AndroidAnime4kExternalShader(
    val id: String,
    val name: String,
)

internal object Anime4kExternalShaders {
    private val idPattern = Regex("external-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    @OptIn(ExperimentalUuidApi::class)
    fun import(name: String, bytes: ByteArray): AndroidAnime4kExternalShader {
        val fileName = name.substringAfterLast('/').substringAfterLast('\\')
        require(fileName.substringAfterLast('.', "").equals("glsl", ignoreCase = true)) {
            "Choose a .glsl shader file."
        }
        require(bytes.isNotEmpty() && bytes.size <= MaxAnime4kExternalShaderBytes) {
            "Shader files must be between 1 byte and ${MaxAnime4kExternalShaderBytes / (1024 * 1024)} MB."
        }
        val shader = AndroidAnime4kExternalShader(
            id = "external-${Uuid.random()}",
            name = fileName.substringBeforeLast('.').take(100).ifBlank { "External shader" },
        )
        AndroidAnime4kExternalShaderStorage.write(shader.id, bytes)
        return shader
    }

    fun remove(shader: AndroidAnime4kExternalShader) {
        AndroidAnime4kExternalShaderStorage.remove(shader.id)
    }

    fun encode(shaders: List<AndroidAnime4kExternalShader>): String =
        Json.encodeToString(shaders)

    fun decode(encoded: String?): List<AndroidAnime4kExternalShader> =
        encoded?.let {
            runCatching { Json.decodeFromString<List<AndroidAnime4kExternalShader>>(it) }.getOrNull()
        }.orEmpty().filter {
            idPattern.matches(it.id) && it.name.isNotBlank() && it.name.length <= 100
        }.distinctBy(AndroidAnime4kExternalShader::id).take(MaxAnime4kExternalShaderCount)

    fun shaderPath(shader: AndroidAnime4kExternalShader): String =
        requireNotNull(AndroidAnime4kExternalShaderStorage.resolve(shader.id)) {
            "External shader is missing: ${shader.name}"
        }

    fun isManagedPath(path: String): Boolean = AndroidAnime4kExternalShaderStorage.isManagedPath(path)
}

internal expect object AndroidAnime4kExternalShaderStorage {
    fun write(id: String, bytes: ByteArray)
    fun remove(id: String)
    fun resolve(id: String): String?
    fun isManagedPath(path: String): Boolean
}

@Composable
internal expect fun rememberAnime4kExternalShaderImporter(
    onResult: (Result<AndroidAnime4kExternalShader>) -> Unit,
): () -> Unit
