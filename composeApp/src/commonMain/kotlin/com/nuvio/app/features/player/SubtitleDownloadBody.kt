package com.nuvio.app.features.player

import com.nuvio.app.features.autosync.SubtitleCharsetDetector
import okio.Buffer
import okio.BufferedSource
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import okio.IOException
import okio.Inflater
import okio.InflaterSource
import okio.use

/** A subtitle archive that gives no usable subtitle. Downloading it again gives the same result. */
internal class SubtitleArchiveException(val reason: Reason, message: String) : IOException(message) {
    enum class Reason { UNSUPPORTED_FORMAT, NO_SUBTITLE, TOO_LARGE }
}

/** The episode being played, used to pick its subtitle from a season pack. [season] is null when unknown. */
data class SubtitleEpisode(val season: Int?, val episode: Int)

/**
 * Reads a downloaded subtitle as text. Some addons serve a ZIP under a subtitle URL and MIME type, so the body is
 * recognised by its signature and the subtitle is extracted in memory.
 *
 * A ZIP with one subtitle gives that subtitle. With several, entries named after an episode (`S01E02`, `1x02`,
 * `E02`) make it a pack: only the playing [SubtitleEpisode]'s entries count, and none means no subtitle rather than
 * another episode's. Otherwise the largest is used: forced-only files are small, and AutoSync can align one made
 * for another release. Equal sizes keep the first, so every caller picks the same file.
 */
internal object SubtitleDownloadBody {
    /** Largest archive read, and most bytes extracted from it. */
    const val MAX_ARCHIVE_BYTES = 8 * 1024 * 1024

    private val zipHeader = "504b0304".decodeHex()
    private val emptyZipHeader = "504b0506".decodeHex()
    private val unsupportedArchiveHeaders = listOf("526172211a07".decodeHex(), "377abcaf271c".decodeHex())

    /** The subtitle as text, and whether it was extracted from a ZIP. */
    class Decoded(val text: String, val fromArchive: Boolean)

    /** True when [source] starts like an archive (ZIP, RAR or 7z) rather than subtitle text. */
    fun startsLikeArchive(source: BufferedSource): Boolean =
        source.startsWithAny(listOf(zipHeader, emptyZipHeader) + unsupportedArchiveHeaders)

    /**
     * Decodes [bytes], read with a limit of [maxBytes]. [truncated] means the response went on past [maxBytes];
     * that is an error, since a cut subtitle or archive cannot be read correctly.
     */
    fun decode(
        bytes: ByteArray,
        languageHint: String?,
        episode: SubtitleEpisode? = null,
        maxBytes: Int = MAX_ARCHIVE_BYTES,
        truncated: Boolean = false,
    ): Decoded {
        if (unsupportedArchiveHeaders.any { bytes.startsWith(it) }) {
            throw SubtitleArchiveException(SubtitleArchiveException.Reason.UNSUPPORTED_FORMAT, "Subtitle is in a RAR or 7z archive")
        }
        val zipped = bytes.startsWith(zipHeader) || bytes.startsWith(emptyZipHeader)
        if (!zipped) {
            if (truncated) throw IOException("Subtitle response exceeded $maxBytes bytes")
            return Decoded(SubtitleCharsetDetector.decode(bytes, languageHint = languageHint), fromArchive = false)
        }
        val archiveLimit = minOf(maxBytes, MAX_ARCHIVE_BYTES)
        if (truncated || bytes.size > archiveLimit) tooLarge("Subtitle ZIP exceeds $archiveLimit bytes")
        val subtitle = SubtitleZip.extract(bytes, archiveLimit, episode)
        return Decoded(SubtitleCharsetDetector.decode(subtitle, languageHint = languageHint), fromArchive = true)
    }

    private fun BufferedSource.startsWithAny(headers: List<ByteString>): Boolean =
        headers.any { header -> rangeEquals(0, header) }

    private fun ByteArray.startsWith(header: ByteString): Boolean =
        size >= header.size && (0 until header.size).all { this[it] == header[it] }
}

/**
 * The subtitle entries of a ZIP, read through its central directory so that only subtitles are inflated.
 * Only what a subtitle download needs: stored and deflated entries, no encryption, no ZIP64, one disk.
 */
private object SubtitleZip {
    private const val MAX_ENTRIES = 256
    private const val END_OF_CENTRAL_DIRECTORY = 0x06054b50L
    private const val CENTRAL_DIRECTORY_ENTRY = 0x02014b50L
    private const val LOCAL_FILE_HEADER = 0x04034b50L
    private const val END_RECORD_SIZE = 22
    private const val CENTRAL_ENTRY_SIZE = 46
    private const val LOCAL_HEADER_SIZE = 30
    private const val MAX_COMMENT_SIZE = 0xFFFF
    private const val METHOD_STORED = 0
    private const val METHOD_DEFLATED = 8
    private const val FLAG_ENCRYPTED = 0x1
    private const val FLAG_UTF8_NAMES = 0x800
    private const val ZIP64_MARKER = 0xFFFFFFFFL
    private val textExtensions = setOf("srt", "vtt", "webvtt", "ass", "ssa", "ttml", "dfxp")

    fun extract(archive: ByteArray, limit: Int, episode: SubtitleEpisode?): ByteArray {
        val end = findEndRecord(archive) ?: malformed()
        val entryCount = archive.u16(end + 10)
        if (entryCount > MAX_ENTRIES) tooLarge("Too many entries in subtitle ZIP")
        var position = archive.u32(end + 16).toInt()
        if (position < 0 || position > end) malformed()

        var largest: ByteArray? = null
        var largestForEpisode: ByteArray? = null
        var subtitles = 0
        var episodeNamed = 0
        var expandedBytes = 0L
        repeat(entryCount) {
            if (position + CENTRAL_ENTRY_SIZE > archive.size || archive.u32(position) != CENTRAL_DIRECTORY_ENTRY) {
                malformed()
            }
            val flags = archive.u16(position + 8)
            val method = archive.u16(position + 10)
            val compressedSize = archive.u32(position + 20)
            val size = archive.u32(position + 24)
            val nameLength = archive.u16(position + 28)
            val next = position + CENTRAL_ENTRY_SIZE + nameLength + archive.u16(position + 30) + archive.u16(position + 32)
            val localHeader = archive.u32(position + 42)
            if (next > archive.size) malformed()
            val name = archive.entryName(position + CENTRAL_ENTRY_SIZE, nameLength, flags)
            position = next

            val fileName = subtitleFileName(name) ?: return@repeat
            val readable = flags and FLAG_ENCRYPTED == 0 &&
                (method == METHOD_STORED || method == METHOD_DEFLATED) &&
                compressedSize != ZIP64_MARKER && size != ZIP64_MARKER && localHeader != ZIP64_MARKER
            if (!readable) return@repeat
            if (size > limit) tooLarge("Subtitle in ZIP exceeds $limit bytes")
            // The sizes a ZIP declares can lie: the expansion budget counts the bytes really extracted.
            val budget = SubtitleDownloadBody.MAX_ARCHIVE_BYTES - expandedBytes
            if (size > budget) tooLarge("Subtitle ZIP exceeds expansion limit")

            val data = archive.entryData(localHeader.toInt(), compressedSize.toInt())
            val bytes = if (method == METHOD_STORED) {
                archive.copyOfRange(data, data + compressedSize.toInt())
            } else {
                inflate(archive, data, compressedSize.toInt(), minOf(limit.toLong(), budget))
            }
            if (bytes.size > limit) tooLarge("Subtitle in ZIP exceeds $limit bytes")
            expandedBytes += bytes.size
            if (expandedBytes > SubtitleDownloadBody.MAX_ARCHIVE_BYTES) tooLarge("Subtitle ZIP exceeds expansion limit")
            subtitles++
            if (bytes.size > (largest?.size ?: -1)) largest = bytes
            val named = episode?.let { SubtitleEpisodeTag.parse(fileName) } ?: return@repeat
            episodeNamed++
            if (named.matches(episode) && bytes.size > (largestForEpisode?.size ?: -1)) largestForEpisode = bytes
        }
        if (subtitles > 1 && episodeNamed > 0) {
            return largestForEpisode ?: throw SubtitleArchiveException(
                SubtitleArchiveException.Reason.NO_SUBTITLE,
                "No subtitle for the playing episode in ZIP",
            )
        }
        return largest ?: throw SubtitleArchiveException(
            SubtitleArchiveException.Reason.NO_SUBTITLE,
            "No supported subtitle in ZIP",
        )
    }

    /** The end of central directory record sits last, followed only by the archive comment. */
    private fun findEndRecord(archive: ByteArray): Int? {
        val last = archive.size - END_RECORD_SIZE
        val first = maxOf(0, last - MAX_COMMENT_SIZE)
        for (position in last downTo first) {
            if (archive.u32(position) == END_OF_CENTRAL_DIRECTORY) return position
        }
        return null
    }

    private fun ByteArray.entryData(localHeader: Int, compressedSize: Int): Int {
        if (localHeader < 0 || localHeader + LOCAL_HEADER_SIZE > size || u32(localHeader) != LOCAL_FILE_HEADER) {
            malformed()
        }
        val data = localHeader + LOCAL_HEADER_SIZE + u16(localHeader + 26) + u16(localHeader + 28)
        if (compressedSize < 0 || data + compressedSize > size) malformed()
        return data
    }

    /** Inflates one deflated entry, stopping as soon as it would give more than [maxBytes]. */
    private fun inflate(archive: ByteArray, offset: Int, length: Int, maxBytes: Long): ByteArray {
        // The trailing zero byte is the extra input that zlib's raw inflate may ask for after the last block.
        val compressed = Buffer().write(archive, offset, length).writeByte(0)
        val output = Buffer()
        InflaterSource(compressed, Inflater(true)).use { source ->
            while (source.read(output, 8_192) != -1L) {
                if (output.size > maxBytes) tooLarge("Subtitle ZIP exceeds its extraction limit")
            }
        }
        return output.readByteArray()
    }

    /** The entry's file name when it is a subtitle, or null for folders, other files and macOS metadata. */
    private fun subtitleFileName(name: String): String? {
        val path = name.replace('\\', '/')
        if (path.endsWith('/')) return null
        val fileName = path.substringAfterLast('/')
        if (fileName.startsWith("._") || "__MACOSX" in path.split('/')) return null
        return fileName.takeIf { it.substringAfterLast('.', "").lowercase() in textExtensions }
    }

    /** Legacy names may use a local code page; only ASCII extensions and episode tags matter here. */
    private fun ByteArray.entryName(offset: Int, length: Int, flags: Int): String =
        if (flags and FLAG_UTF8_NAMES != 0) {
            decodeToString(offset, offset + length)
        } else {
            CharArray(length) { (this[offset + it].toInt() and 0xFF).toChar() }.concatToString()
        }

    private fun ByteArray.u16(offset: Int): Int =
        (this[offset].toInt() and 0xFF) or ((this[offset + 1].toInt() and 0xFF) shl 8)

    private fun ByteArray.u32(offset: Int): Long =
        u16(offset).toLong() or (u16(offset + 2).toLong() shl 16)

    private fun malformed(): Nothing = throw IOException("Malformed subtitle ZIP")
}

private fun tooLarge(message: String): Nothing =
    throw SubtitleArchiveException(SubtitleArchiveException.Reason.TOO_LARGE, message)

/** The season and episodes a subtitle file name is tagged with, e.g. `S01E02`, `S01E02E03`, `1x02` or `E02`. */
internal data class SubtitleEpisodeTag(val season: Int?, val episodes: Set<Int>) {

    fun matches(playing: SubtitleEpisode): Boolean =
        playing.episode in episodes && (season == null || playing.season == null || season == playing.season)

    companion object {
        private val seasonEpisode =
            Regex("""(?i)(?<![a-z0-9])s(\d{1,2})[ ._-]*e(\d{1,3})(?:[ ._-]*e(\d{1,3}))?(?![0-9])""")
        private val crossEpisode = Regex("""(?i)(?<![a-z0-9])(\d{1,2})x(\d{2,3})(?![0-9])""")
        private val episodeOnly = Regex("""(?i)(?<![a-z0-9])(?:episode|ep|e)[ ._-]?(\d{1,3})(?![0-9])""")

        fun parse(fileName: String): SubtitleEpisodeTag? {
            seasonEpisode.find(fileName)?.let { match ->
                val (season, first, second) = match.destructured
                val episodes = listOfNotNull(first.toInt(), second.toIntOrNull()).toSet()
                return SubtitleEpisodeTag(season.toInt(), episodes)
            }
            crossEpisode.find(fileName)?.let { match ->
                val (season, episode) = match.destructured
                return SubtitleEpisodeTag(season.toInt(), setOf(episode.toInt()))
            }
            episodeOnly.find(fileName)?.let { match ->
                return SubtitleEpisodeTag(null, setOf(match.groupValues[1].toInt()))
            }
            return null
        }
    }
}
