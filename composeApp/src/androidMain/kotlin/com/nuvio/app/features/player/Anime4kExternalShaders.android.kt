package com.nuvio.app.features.player

import android.content.Context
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
import java.io.ByteArrayOutputStream
import java.io.File

internal actual object AndroidAnime4kExternalShaderStorage {
    private const val directoryName = "anime4k-external-shaders"
    private val idPattern = Regex("external-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    private fun directory(context: Context): File = File(context.filesDir, directoryName)

    private fun file(id: String): File {
        require(idPattern.matches(id)) { "Invalid external shader identifier." }
        val context = requireNotNull(PlayerSettingsStorage.applicationContext()) {
            "Player settings storage is not initialized."
        }
        return File(directory(context), "$id.glsl")
    }

    actual fun write(id: String, bytes: ByteArray) {
        require(bytes.isNotEmpty() && bytes.size <= MaxAnime4kExternalShaderBytes)
        val destination = file(id)
        check(destination.parentFile?.isDirectory == true || destination.parentFile?.mkdirs() == true) {
            "Unable to create the external shader directory."
        }
        val temporary = File(destination.path + ".tmp")
        try {
            temporary.writeBytes(bytes)
            check(temporary.renameTo(destination)) {
                "Unable to install the external shader."
            }
        } catch (error: Exception) {
            temporary.delete()
            throw error
        }
    }

    actual fun remove(id: String) {
        val shaderFile = file(id)
        check(!shaderFile.exists() || shaderFile.delete()) {
            "Unable to remove external shader."
        }
    }

    actual fun resolve(id: String): String? = file(id).takeIf { it.isFile }?.absolutePath

    actual fun isManagedPath(path: String): Boolean {
        val context = PlayerSettingsStorage.applicationContext() ?: return false
        return runCatching {
            File(path).canonicalFile.parentFile == directory(context).canonicalFile
        }.getOrDefault(false)
    }
}

@Composable
internal actual fun rememberAnime4kExternalShaderImporter(
    onResult: (Result<AndroidAnime4kExternalShader>) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestResult = rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = context.contentResolver
                    val name = resolver.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) else null
                    } ?: error("Unable to read the shader file name.")

                    val bytes = requireNotNull(resolver.openInputStream(uri)) {
                        "Unable to open the shader file."
                    }.use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            require(output.size() + count <= MaxAnime4kExternalShaderBytes) {
                                "Shader files must be no larger than ${MaxAnime4kExternalShaderBytes / (1024 * 1024)} MB."
                            }
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                    Anime4kExternalShaders.import(name, bytes)
                }
            }
            latestResult.value(result)
        }
    }
    return { launcher.launch(arrayOf("*/*")) }
}
