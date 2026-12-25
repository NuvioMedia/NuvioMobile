package com.nuvio.app.features.player

import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

internal fun List<SubtitleSyncCue>.clockId(): String {
    val bytes = joinToString(";") { "${it.startTimeMs},${it.endTimeMs}" }.encodeToByteArray()
    return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
}

internal fun readEditorResults(stream: InputStream, name: String): Map<String, String> {
    val results = linkedMapOf<String, String>()
    var budget = 16_000_000
    fun read(input: InputStream, file: String) {
        require(file.endsWith(".srt", true) && file !in results && results.size < 100)
        val bytes = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            budget -= count
            require(budget >= 0 && bytes.size() + count <= 1_000_000)
            bytes.write(buffer, 0, count)
        }
        val text = bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
            .removePrefix("\uFEFF").replace("\r\n", "\n").trim()
        require(text.any { it in 'ء'..'ي' } && text.none { it.isISOControl() && it != '\n' })
        require(text.count { it == '\n' } <= 30000)
        val blocks = text.split(Regex("\n{2,}"))
        require(blocks.size in 1..6000)
        blocks.forEachIndexed { index, block ->
            val lines = block.lines()
            require(lines.size in 3..4 && lines[0].trim().toIntOrNull() == index + 1)
            require(lines[1].matches(clockLine))
            require(lines.drop(2).all { line -> line.isNotBlank() && line.length <= 240 &&
                "-->" !in line && line.none { it in "<>{}" } })
        }
        require(PlayerSubtitleCueParser.parse(text, file).size == blocks.size)
        results[file] = text
    }
    if (name.endsWith(".zip", true)) {
        ZipInputStream(stream).use { zip ->
            var entries = 0
            while (true) {
                val entry = zip.nextEntry ?: break
                require(++entries <= 120 && entry.name.length <= 512)
                if (entry.isDirectory) {
                    require(zip.read() == -1)
                } else {
                    val baseName = entry.name.substringAfterLast('/')
                    if (entry.name.startsWith("__MACOSX/") || baseName.isEmpty() || baseName == ".DS_Store" || baseName == "Thumbs.db") {
                        continue
                    }
                    read(zip, baseName)
                }
            }
        }
    } else read(stream, name)
    require(results.isNotEmpty())
    return results
}

private val clockLine = Regex("""\d{2}:\d{2}:\d{2},\d{3} --> \d{2}:\d{2}:\d{2},\d{3}""")
