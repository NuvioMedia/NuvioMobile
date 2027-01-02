package com.nuvio.app.features.player

import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

internal data class SeasonSubtitleDocument(val fileName: String, val bytes: ByteArray)

internal const val MaxSeasonSubtitleDocuments = 250
internal const val MaxSeasonSubtitleTotalBytes = 24 * 1024 * 1024
private const val MaxSeasonArchiveEntries = 500
private const val MaxSeasonArchiveInputBytes = 32 * 1024 * 1024

internal fun isCandidateLocalSubtitleExtension(extension: String): Boolean =
    extension in LocalSubtitleExtensions || extension == "txt"

/** Reads selected subtitle files in memory, without extracting archive paths to disk.
 * All entries, including unsupported files, count against decompression limits.
 */
internal fun readSeasonSubtitleZip(input: InputStream): List<SeasonSubtitleDocument> {
    val result = mutableListOf<SeasonSubtitleDocument>()
    var total = 0L
    var entries = 0
    val bounded = object : FilterInputStream(input) {
        private var consumed = 0L
        private fun account(count: Int): Int {
            if (count > 0) {
                consumed += count
                require(consumed <= MaxSeasonArchiveInputBytes) { "Archive input too large" }
            }
            return count
        }
        override fun read(): Int {
            val value = super.read()
            if (value >= 0) account(1)
            return value
        }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
            account(super.read(bytes, offset, length))
    }
    ZipInputStream(bounded).use { zip ->
        val buffer = ByteArray(8192)
        while (true) {
            val entry = zip.nextEntry ?: break
            require(++entries <= MaxSeasonArchiveEntries) { "Too many archive entries" }
            val normalizedPath = entry.name.replace('\\', '/')
            require(!normalizedPath.startsWith('/') && normalizedPath.split('/').none { it == ".." } && ':' !in normalizedPath) { "Unsafe archive entry" }
            val name = normalizedPath.substringAfterLast('/')
            val isMacOsMetadata = normalizedPath.split('/').any { it == "__MACOSX" } || name.startsWith("._")
            val ext = name.substringAfterLast('.', "").lowercase()
            val supported = !entry.isDirectory && !isMacOsMetadata && isCandidateLocalSubtitleExtension(ext)
            val output = if (supported) ByteArrayOutputStream() else null
            var size = 0L
            while (true) {
                val count = zip.read(buffer)
                if (count < 0) break
                total += count
                size += count
                require(total <= MaxSeasonSubtitleTotalBytes) { "Archive expands beyond limit" }
                if (output != null) {
                    require(size <= MaxLocalSubtitleBytes) { "Subtitle file is too large" }
                    output.write(buffer, 0, count)
                }
            }
            if (output != null) {
                require(result.size < MaxSeasonSubtitleDocuments) { "Too many subtitle files" }
                if (size > 0) result += SeasonSubtitleDocument(name, output.toByteArray())
            }
            zip.closeEntry()
        }
    }
    return result
}
