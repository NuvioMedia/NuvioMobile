package com.nuvio.app.features.player

import com.nuvio.app.features.autosync.SubtitleCharsetDetector
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

internal fun List<SubtitleSyncCue>.clockId(): String {
    val bytes = joinToString(";") { "${it.startTimeMs},${it.endTimeMs}" }.encodeToByteArray()
    return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
}

private val benignSrtTag = Regex("""</?(?:i|b|u)(?:\s[^>]*)?>""", RegexOption.IGNORE_CASE)
private val bundleFileHeader = Regex("""^===\s*FILE:\s*(.+?)\s*===$""")
private val bundleFileEnd = Regex("""^===\s*END\s+FILE\s*===$""")

internal fun readEditorResults(stream: InputStream, name: String): Map<String, String> {
    val results = linkedMapOf<String, String>()
    var budget = 16_000_000

    fun validateAndStore(raw: String, file: String) {
        require(file.isNotBlank() && '/' !in file && '\\' !in file && ".." !in file && file.none { it.isISOControl() })
        require(file.endsWith(".srt", true) && file !in results && results.size < 100)
        val text = raw.removePrefix("\uFEFF").replace("\r\n", "\n").trim()
        require(text.any { it in 'ء'..'ي' } && text.none { it.isISOControl() && it != '\n' })
        require(text.count { it == '\n' } <= 30000)
        val blocks = text.split(Regex("\n{2,}"))
        require(blocks.size in 1..6000)
        blocks.forEachIndexed { index, block ->
            val lines = block.lines()
            require(lines.size in 3..5 && lines[0].trim().toIntOrNull() == index + 1)
            require(lines[1].matches(clockLine))
            require(
                lines.drop(2).all { line ->
                    val stripped = benignSrtTag.replace(line, "")
                    line.isNotBlank() && line.length <= 360 &&
                        "-->" !in stripped && stripped.none { it in "<>{}" }
                },
            )
        }
        require(PlayerSubtitleCueParser.parse(text, file).size == blocks.size)
        results[file] = text
    }

    fun readRaw(input: InputStream): String {
        val bytes = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            budget -= count
            require(budget >= 0 && bytes.size() + count <= 1_000_000)
            bytes.write(buffer, 0, count)
        }
        return SubtitleCharsetDetector.decode(bytes.toByteArray(), languageHint = "ar")
    }

    fun readBundleTxt(input: InputStream, fallbackName: String) {
        val bytes = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            budget -= count
            require(budget >= 0 && bytes.size() + count <= 16_000_000)
            bytes.write(buffer, 0, count)
        }
        val text = bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
            .removePrefix("\uFEFF").replace("\r\n", "\n")
        val lines = text.lines()
        if (lines.any { bundleFileHeader.matches(it.trim()) }) {
            var currentFile: String? = null
            val currentBody = mutableListOf<String>()
            fun flush() {
                val target = currentFile?.trim()?.substringAfterLast('/')?.substringAfterLast('\\') ?: return
                currentFile = null
                val cleaned = currentBody.joinToString("\n").trim()
                    .removePrefix("```srt").removePrefix("```SRT").removePrefix("```")
                    .removeSuffix("```").trim()
                currentBody.clear()
                if (cleaned.isNotBlank()) validateAndStore(cleaned, target)
            }
            for (line in lines) {
                val trimmed = line.trim()
                val header = bundleFileHeader.matchEntire(trimmed)
                when {
                    header != null -> {
                        flush()
                        currentFile = header.groupValues[1]
                    }
                    bundleFileEnd.matches(trimmed) -> flush()
                    currentFile != null -> currentBody += line
                }
            }
            flush()
        } else {
            val srtName = fallbackName.removeSuffix(".txt").removeSuffix(".TXT")
                .let { if (it.endsWith(".srt", true)) it else "$it.srt" }
            validateAndStore(text, srtName)
        }
    }

    when {
        name.endsWith(".zip", true) -> {
            ZipInputStream(stream).use { zip ->
                var entries = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    require(++entries <= 120 && entry.name.length <= 512)
                    if (entry.isDirectory) {
                        require(zip.read() == -1)
                    } else {
                        val normalized = entry.name.replace('\\', '/')
                        require(!normalized.startsWith("/") && !normalized.split('/').any { it == ".." })
                        val baseName = normalized.substringAfterLast('/')
                        if (normalized.startsWith("__MACOSX/") || baseName.isEmpty() || baseName == ".DS_Store" || baseName == "Thumbs.db") {
                            continue
                        }
                        if (entry.size > 1_000_000L) throw IllegalArgumentException("Zip entry too large")
                        validateAndStore(readRaw(zip), baseName)
                    }
                }
            }
        }
        name.endsWith(".txt", true) -> readBundleTxt(stream, name)
        else -> validateAndStore(readRaw(stream), name)
    }
    require(results.isNotEmpty())
    return results
}

private val clockLine = Regex("""\d{2}:\d{2}:\d{2},\d{3} --> \d{2}:\d{2}:\d{2},\d{3}""")
