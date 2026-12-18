package com.nuvio.app.features.player

import com.nuvio.app.features.autosync.AutoSyncSubtitleCueParser
import okio.Buffer
import okio.IOException
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SubtitleDownloadBodyTest {

    private val srt = "1\n00:00:01,000 --> 00:00:02,000\nNão sei se é verdade, coração.\n"

    private fun srt(text: String) = "1\n00:00:01,000 --> 00:00:02,000\n$text\n"

    private val pack = zip(
        "Show.S01E01.720p.srt" to srt("Episode one").toByteArray(),
        "Show.S01E02.WEB.srt" to srt("Two").toByteArray(),
        "Show.S01E02.BluRay.srt" to srt("Episode two, longer").toByteArray(),
        "Show.S01E03.srt" to srt("Episode three, the longest file of all").toByteArray(),
    )

    @Test
    fun `plain subtitles keep the charset detection`() {
        val decoded = SubtitleDownloadBody.decode(srt.toByteArray(Charset.forName("windows-1252")), "pt")

        assertEquals(srt, decoded.text)
        assertFalse(decoded.fromArchive)
    }

    @Test
    fun `a mislabeled zip gives the subtitle inside, decoded like a plain download`() {
        val bytes = srt.toByteArray(Charset.forName("windows-1252"))
        val archive = zip("notes.nfo" to byteArrayOf(1), "__MACOSX/._movie.srt" to byteArrayOf(2), "subs/movie.SRT" to bytes)

        val plain = SubtitleDownloadBody.decode(bytes, "pt")
        val extracted = SubtitleDownloadBody.decode(archive, "pt")

        assertEquals(plain.text, extracted.text)
        assertTrue(extracted.fromArchive)
        val cue = AutoSyncSubtitleCueParser.parse(extracted.text, "subtitle.srt").single()
        assertEquals(1000L, cue.startTimeMs)
        assertEquals(2000L, cue.endTimeMs)
    }

    @Test
    fun `uses the largest of several subtitles and the first of equal ones`() {
        val forced = "1\n00:00:05,000 --> 00:00:06,000\nForced\n"
        val full = srt + "\n2\n00:00:03,000 --> 00:00:04,000\nFull\n"
        val other = full.replace("Full", "Same")
        val archive = zip("forced.srt" to forced.toByteArray(), "full.srt" to full.toByteArray(), "other.srt" to other.toByteArray())

        assertEquals(full, SubtitleDownloadBody.decode(archive, "pt").text)
    }

    @Test
    fun `reports archives without a readable subtitle`() {
        val rar = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0x01, 0x00)
        val sevenZip = byteArrayOf(0x37, 0x7a, 0xbc.toByte(), 0xaf.toByte(), 0x27, 0x1c, 0x00, 0x04)
        val cases = listOf(
            rar to SubtitleArchiveException.Reason.UNSUPPORTED_FORMAT,
            sevenZip to SubtitleArchiveException.Reason.UNSUPPORTED_FORMAT,
            zip() to SubtitleArchiveException.Reason.NO_SUBTITLE,
            zip("notes.nfo" to byteArrayOf(1), "movie.sub" to byteArrayOf(2)) to SubtitleArchiveException.Reason.NO_SUBTITLE,
        )
        for ((bytes, reason) in cases) {
            val error = assertFailsWith<SubtitleArchiveException> { SubtitleDownloadBody.decode(bytes, "pt") }
            assertEquals(reason, error.reason)
        }
    }

    @Test
    fun `enforces the limit on downloaded and extracted bytes`() {
        val plain = ByteArray(4097)
        assertFailsWith<IOException> { SubtitleDownloadBody.decode(plain.copyOf(4096), "pt", maxBytes = 4096, truncated = true) }
        val archive = zip("movie.srt" to plain)
        val error = assertFailsWith<SubtitleArchiveException> { SubtitleDownloadBody.decode(archive, "pt", maxBytes = 4096) }
        assertEquals(SubtitleArchiveException.Reason.TOO_LARGE, error.reason)
    }

    @Test
    fun `a highly compressed entry cannot expand past the limit`() {
        val bomb = zip("movie.srt" to ByteArray(SubtitleDownloadBody.MAX_ARCHIVE_BYTES + 1) { 'a'.code.toByte() })

        assertTrue(bomb.size < 64 * 1024)
        val error = assertFailsWith<SubtitleArchiveException> { SubtitleDownloadBody.decode(bomb, "en") }
        assertEquals(SubtitleArchiveException.Reason.TOO_LARGE, error.reason)
    }

    @Test
    fun `a zip that understates its sizes still stops at the limit`() {
        val bomb = zip("movie.srt" to ByteArray(SubtitleDownloadBody.MAX_ARCHIVE_BYTES + 1) { 'a'.code.toByte() })
        val central = centralDirectoryEntry(bomb)
        // Declares a 16-byte subtitle in the central directory.
        bomb[central + 24] = 16
        for (index in 25..27) bomb[central + index] = 0

        val error = assertFailsWith<SubtitleArchiveException> { SubtitleDownloadBody.decode(bomb, "en") }
        assertEquals(SubtitleArchiveException.Reason.TOO_LARGE, error.reason)
    }

    @Test
    fun `too many entries is too large`() {
        val entries = (0..256).map { "file$it.nfo" to byteArrayOf(1) }.toTypedArray()

        val error = assertFailsWith<SubtitleArchiveException> { SubtitleDownloadBody.decode(zip(*entries), "en") }
        assertEquals(SubtitleArchiveException.Reason.TOO_LARGE, error.reason)
    }

    @Test
    fun `reads stored entries, utf8 names and archives with a comment`() {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.setComment("Downloaded from a subtitle site")
            val bytes = srt.toByteArray()
            zip.putNextEntry(
                ZipEntry("Série/Épisode.srt").apply {
                    method = ZipEntry.STORED
                    size = bytes.size.toLong()
                    crc = CRC32().apply { update(bytes) }.value
                },
            )
            zip.write(bytes)
            zip.closeEntry()
        }

        assertEquals(srt, SubtitleDownloadBody.decode(output.toByteArray(), "pt").text)
    }

    @Test
    fun `skips encrypted entries`() {
        val archive = zip("locked.srt" to srt("Locked").toByteArray(), "open.srt" to srt("Open").toByteArray())
        // Sets the encryption flag of the first entry in its local header and in the central directory.
        markFirstEntryEncrypted(archive)

        assertEquals(srt("Open"), SubtitleDownloadBody.decode(archive, "en").text)
    }

    @Test
    fun `a broken zip fails to download`() {
        val archive = zip("movie.srt" to srt.toByteArray())

        assertFailsWith<IOException> { SubtitleDownloadBody.decode(archive.copyOf(archive.size - 30), "pt") }
    }

    @Test
    fun `recognises archives by their first bytes`() {
        assertTrue(SubtitleDownloadBody.startsLikeArchive(Buffer().write(zip("movie.srt" to srt.toByteArray()))))
        assertTrue(SubtitleDownloadBody.startsLikeArchive(Buffer().write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0x00))))
        assertFalse(SubtitleDownloadBody.startsLikeArchive(Buffer().writeUtf8(srt)))
        assertFalse(SubtitleDownloadBody.startsLikeArchive(Buffer().writeUtf8("PK")))
    }

    @Test
    fun `picks the largest subtitle of the playing episode`() {
        val playing = SubtitleEpisode(season = 1, episode = 2)

        assertEquals(srt("Episode two, longer"), SubtitleDownloadBody.decode(pack, "en", episode = playing).text)
    }

    @Test
    fun `gives no subtitle rather than another episode`() {
        for (playing in listOf(SubtitleEpisode(1, 5), SubtitleEpisode(2, 2))) {
            val error = assertFailsWith<SubtitleArchiveException> {
                SubtitleDownloadBody.decode(pack, "en", episode = playing)
            }
            assertEquals(SubtitleArchiveException.Reason.NO_SUBTITLE, error.reason)
        }
    }

    @Test
    fun `keeps the largest rule without an episode or episode names`() {
        assertEquals(srt("Episode three, the longest file of all"), SubtitleDownloadBody.decode(pack, "en").text)

        val releases = zip("Movie.WEB.srt" to srt("Short").toByteArray(), "Movie.BluRay.srt" to srt("The full one").toByteArray())
        assertEquals(srt("The full one"), SubtitleDownloadBody.decode(releases, "en", episode = SubtitleEpisode(1, 2)).text)
    }

    @Test
    fun `keeps a single subtitle whatever its name`() {
        val single = zip("Show.S01E03.srt" to srt("Only file").toByteArray())

        assertEquals(srt("Only file"), SubtitleDownloadBody.decode(single, "en", episode = SubtitleEpisode(1, 2)).text)
    }

    @Test
    fun `reads common episode tags`() {
        val playing = SubtitleEpisode(season = 1, episode = 2)
        for (name in listOf(
            "Show.S01E02.srt", "show.s1e2.srt", "Show S01 E02.srt", "Show.S01E01E02.srt", "Show.S01E01-E02.srt",
            "Show.1x02.srt", "Show.E02.srt", "Show - Ep 02.srt", "Episode.2.srt",
        )) {
            val tag = SubtitleEpisodeTag.parse(name)
            assertTrue(tag != null && tag.matches(playing), name)
        }
        for (name in listOf("Show.S02E02.srt", "Show.S01E12.srt", "Show.2x02.srt")) {
            assertFalse(SubtitleEpisodeTag.parse(name)!!.matches(playing), name)
        }
        for (name in listOf("Movie.2007.1080p.x264.srt", "Movie.1920x1080.srt", "Movie.DDP5.1.E-AC3.srt", "Movie.HEVC.srt")) {
            assertNull(SubtitleEpisodeTag.parse(name), name)
        }
    }

    private fun markFirstEntryEncrypted(archive: ByteArray) {
        fun setFlag(offset: Int) {
            archive[offset] = (archive[offset].toInt() or 0x1).toByte()
        }
        setFlag(6)
        setFlag(centralDirectoryEntry(archive) + 8)
    }

    /** Offset of the first central directory entry. */
    private fun centralDirectoryEntry(archive: ByteArray): Int =
        (0 until archive.size - 3).first { index ->
            archive[index] == 0x50.toByte() && archive[index + 1] == 0x4b.toByte() &&
                archive[index + 2] == 0x01.toByte() && archive[index + 3] == 0x02.toByte()
        }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }
}
