package com.nuvio.app.features.plugins.cloudstream

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.features.plugins.DEV_SIDELOAD_ID_PREFIX
import com.nuvio.app.features.plugins.DEV_SIDELOAD_REPOSITORY_URL
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.plugins.PluginRepositoryType
import com.nuvio.app.features.plugins.PluginScraper
import com.nuvio.app.features.plugins.normalizePluginType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

internal data class DevSideloadPreview(
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val internalName: String,
    val displayName: String,
    val version: Int,
    val supportedTypes: List<String>,
    val description: String,
    val bytes: ByteArray,
)

internal object DevSideloadManager {
    internal const val MAX_DEV_CS3_SIZE = 10 * 1024 * 1024L // 10MB max per .cs3 file
    internal const val MAX_MANIFEST_BYTES = 64 * 1024L // 64KB max for manifest.json
    internal const val INVALID_CS3_MESSAGE = "ليس ملف CS3 صالحًا"

    suspend fun inspectUri(
        context: Context,
        uri: Uri,
        isGateEnabled: () -> Boolean = { AppVersionConfig.DEV_SIDELOAD_ENABLED },
    ): Result<DevSideloadPreview> = withContext(Dispatchers.IO) {
        if (!isGateEnabled()) {
            return@withContext Result.failure(IllegalStateException("Dev sideload is disabled"))
        }
        runCatching {
            val resolver = context.contentResolver
            var displayFileName: String? = null
            var reportedSize: Long? = null
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0) displayFileName = cursor.getString(nameIdx)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            reportedSize = cursor.getLong(sizeIdx)
                        }
                    }
                }
            if (reportedSize != null && reportedSize!! > MAX_DEV_CS3_SIZE) {
                throw IllegalArgumentException("File exceeds 10MB limit (${reportedSize} bytes)")
            }
            val fileName = displayFileName?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment?.substringAfterLast('/')
                ?: "plugin.cs3"
            val stream = resolver.openInputStream(uri)
                ?: throw IllegalStateException("Unable to open selected file")
            stream.use { input ->
                inspectStream(fileName = fileName, input = input, isGateEnabled = isGateEnabled).getOrThrow()
            }
        }
    }

    internal fun inspectStream(
        fileName: String,
        input: InputStream,
        isGateEnabled: () -> Boolean = { AppVersionConfig.DEV_SIDELOAD_ENABLED },
    ): Result<DevSideloadPreview> {
        if (!isGateEnabled()) {
            return Result.failure(IllegalStateException("Dev sideload is disabled"))
        }
        return runCatching {
            val bytes = readBoundedBytes(input, MAX_DEV_CS3_SIZE)
            val sha256 = sha256Hex(bytes)
            val manifest = parseAndValidateCs3(bytes)
                ?: throw IllegalArgumentException(INVALID_CS3_MESSAGE)
            val fallbackName = fileName.removeSuffix(".cs3").ifBlank { "local_plugin" }
            val rawName = manifest.internalName?.takeIf { it.isNotBlank() }
                ?: manifest.name?.takeIf { it.isNotBlank() }
                ?: fallbackName
            val internalName = sanitizeInternalName(rawName)
            val displayName = manifest.name?.takeIf { it.isNotBlank() } ?: rawName
            val supportedTypes = manifest.tvTypes
                ?.map { normalizePluginType(it) }
                ?.distinct()
                ?.ifEmpty { null }
                ?: listOf("movie", "tv", "anime")

            DevSideloadPreview(
                fileName = fileName,
                sizeBytes = bytes.size.toLong(),
                sha256 = sha256,
                internalName = internalName,
                displayName = displayName,
                version = manifest.version ?: 1,
                supportedTypes = supportedTypes,
                description = manifest.description.orEmpty(),
                bytes = bytes,
            )
        }
    }

    suspend fun installConfirmed(
        preview: DevSideloadPreview,
        extensionsDirProvider: () -> File = { ExternalExtensionLoader.extensionsDir },
        isGateEnabled: () -> Boolean = { AppVersionConfig.DEV_SIDELOAD_ENABLED },
        registerScraper: (PluginScraper) -> Unit = { PluginRepository.registerDevSideloadScraper(it) },
        evictCache: (String) -> Unit = { ExternalExtensionLoader.evictCache(it) },
    ): Result<PluginScraper> = withContext(Dispatchers.IO) {
        if (!isGateEnabled()) {
            return@withContext Result.failure(IllegalStateException("Dev sideload is disabled"))
        }
        if (preview.bytes.size.toLong() > MAX_DEV_CS3_SIZE) {
            return@withContext Result.failure(IllegalArgumentException("File exceeds 10MB limit"))
        }
        runCatching {
            val scraperId = "$DEV_SIDELOAD_ID_PREFIX${preview.internalName}"
            val dir = extensionsDirProvider().also { it.mkdirs() }
            val safeName = ExternalExtensionLoader.safeFileName(scraperId)
            val targetFile = File(dir, "$safeName.cs3")
            evictCache(scraperId)
            replaceFileKeepingOldOnFailure(
                target = targetFile,
                bytes = preview.bytes,
                readOnly = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P,
            )
            val scraper = PluginScraper(
                id = scraperId,
                repositoryUrl = DEV_SIDELOAD_REPOSITORY_URL,
                name = preview.displayName,
                description = preview.description,
                version = preview.version.toString(),
                filename = preview.fileName,
                supportedTypes = preview.supportedTypes,
                enabled = false,
                manifestEnabled = true,
                hasSettings = false,
                logo = null,
                contentLanguage = emptyList(),
                formats = null,
                code = "",
                type = PluginRepositoryType.EXTERNAL_DEX,
            )
            registerScraper(scraper)
            scraper
        }
    }

    suspend fun deleteDevPlugin(
        scraperId: String,
        deleteFileAndCache: (String) -> Unit = { ExternalExtensionLoader.deleteExtension(it) },
        unregisterScraper: (String) -> Unit = { PluginRepository.removeDevSideloadScraper(it) },
    ) = withContext(Dispatchers.IO) {
        if (!scraperId.startsWith(DEV_SIDELOAD_ID_PREFIX)) return@withContext
        deleteFileAndCache(scraperId)
        unregisterScraper(scraperId)
    }

    private fun readBoundedBytes(input: InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw IllegalArgumentException("File exceeds 10MB limit")
            }
            out.write(buffer, 0, read)
        }
        if (total == 0L) {
            throw IllegalArgumentException("Selected file is empty")
        }
        return out.toByteArray()
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun sanitizeInternalName(raw: String): String =
        raw.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "local_plugin" }

    private data class ParsedCs3Manifest(
        val internalName: String?,
        val name: String?,
        val version: Int?,
        val tvTypes: List<String>?,
        val description: String?,
    )

    private fun parseAndValidateCs3(bytes: ByteArray): ParsedCs3Manifest? {
        return runCatching {
            var hasClassesDex = false
            var parsedManifest: ParsedCs3Manifest? = null
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        when {
                            entry.name.equals("classes.dex", ignoreCase = true) -> {
                                hasClassesDex = true
                            }
                            entry.name.equals("manifest.json", ignoreCase = true) -> {
                                val manifestBytes = readBoundedBytes(zis, MAX_MANIFEST_BYTES)
                                val obj = JSONObject(manifestBytes.toString(Charsets.UTF_8))
                                val pluginClassName = obj.optString("pluginClassName").trim()
                                if (pluginClassName.isEmpty()) return null
                                val tvTypesArr = obj.optJSONArray("tvTypes")
                                val tvTypes = if (tvTypesArr != null) {
                                    (0 until tvTypesArr.length()).mapNotNull { idx ->
                                        tvTypesArr.optString(idx).takeIf { it.isNotBlank() }
                                    }
                                } else {
                                    null
                                }
                                parsedManifest = ParsedCs3Manifest(
                                    internalName = obj.optString("internalName").takeIf { it.isNotBlank() },
                                    name = obj.optString("name").takeIf { it.isNotBlank() },
                                    version = if (obj.has("version")) obj.optInt("version", 1) else null,
                                    tvTypes = tvTypes,
                                    description = obj.optString("description").takeIf { it.isNotBlank() },
                                )
                            }
                        }
                    }
                    entry = zis.nextEntry
                }
            }
            if (hasClassesDex) parsedManifest else null
        }.getOrNull()
    }
}

