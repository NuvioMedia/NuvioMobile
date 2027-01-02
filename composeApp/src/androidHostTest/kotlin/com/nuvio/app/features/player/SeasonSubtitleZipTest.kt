package com.nuvio.app.features.player

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SeasonSubtitleZipTest {
    private fun archive(vararg entries: Pair<String, ByteArray>): ByteArrayInputStream {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
                zip.closeEntry()
            }
        }
        return ByteArrayInputStream(bytes.toByteArray())
    }

    @Test fun archivePathsNeverBecomeStoragePaths() {
        val rows = readSeasonSubtitleZip(archive("season/S03E01.ar.srt" to "text".encodeToByteArray(),
            "nested/S03E02.vtt" to "WEBVTT".encodeToByteArray(), "movie.mkv" to byteArrayOf(1, 2)))
        assertEquals(listOf("S03E01.ar.srt", "S03E02.vtt"), rows.map { it.fileName })
    }

    @Test fun rejectsTraversalEntry() {
        assertFailsWith<IllegalArgumentException> {
            readSeasonSubtitleZip(archive("../../S03E01.srt" to byteArrayOf(1)))
        }
    }

    @Test fun rejectsOversizedSubtitle() {
        assertFailsWith<IllegalArgumentException> {
            readSeasonSubtitleZip(archive("S03E01.srt" to ByteArray(MaxLocalSubtitleBytes + 1)))
        }
    }

    @Test fun countsSkippedEntries() {
        val entries = (1..501).map { "$it.txt" to byteArrayOf(1) }.toTypedArray()
        assertFailsWith<IllegalArgumentException> { readSeasonSubtitleZip(archive(*entries)) }
    }

    @Test fun ignoresMacOsMetadataEntries() {
        val rows = readSeasonSubtitleZip(
            archive(
                "__MACOSX/season/._S03E01.srt" to byteArrayOf(0, 5, 22, 7),
                "season/._S03E01.srt" to byteArrayOf(0, 5, 22, 7),
                "season/S03E01.srt" to "1\n00:00:01,000 --> 00:00:02,000\nHello".encodeToByteArray(),
            ),
        )
        assertEquals(listOf("S03E01.srt"), rows.map { it.fileName })
    }

    @Test fun includesTxtSubtitleCandidatesFromArchive() {
        val rows = readSeasonSubtitleZip(
            archive(
                "season/S03E01.ar.txt" to "1\n00:00:01,000 --> 00:00:02,000\nمرحبا".encodeToByteArray(),
                "season/notes.pdf" to byteArrayOf(1, 2, 3),
            ),
        )
        assertEquals(listOf("S03E01.ar.txt"), rows.map { it.fileName })
    }
}
