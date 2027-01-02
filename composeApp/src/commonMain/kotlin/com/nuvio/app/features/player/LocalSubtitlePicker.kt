package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.subtitle_load_from_device_empty
import nuvio.composeapp.generated.resources.subtitle_load_from_device_empty_archive
import nuvio.composeapp.generated.resources.subtitle_load_from_device_failed
import nuvio.composeapp.generated.resources.subtitle_load_from_device_invalid
import nuvio.composeapp.generated.resources.subtitle_load_from_device_too_large
import nuvio.composeapp.generated.resources.subtitle_load_from_device_unsupported
import org.jetbrains.compose.resources.StringResource

/** A subtitle file picked from the device, already copied to app storage as UTF-8. */
internal data class PickedLocalSubtitle(
    val url: String,
    val fileName: String,
)

internal enum class LocalSubtitleImportReason {
    Empty,
    TooLarge,
    UnsupportedFormat,
    InvalidContent,
    EmptyArchive,
    ReadError,
}

internal class LocalSubtitleImportException(
    val reason: LocalSubtitleImportReason,
    message: String,
) : IllegalArgumentException(message)

internal fun localSubtitleImportErrorRes(error: Throwable?): StringResource =
    when ((error as? LocalSubtitleImportException)?.reason) {
        LocalSubtitleImportReason.Empty -> Res.string.subtitle_load_from_device_empty
        LocalSubtitleImportReason.TooLarge -> Res.string.subtitle_load_from_device_too_large
        LocalSubtitleImportReason.UnsupportedFormat -> Res.string.subtitle_load_from_device_unsupported
        LocalSubtitleImportReason.InvalidContent -> Res.string.subtitle_load_from_device_invalid
        LocalSubtitleImportReason.EmptyArchive -> Res.string.subtitle_load_from_device_empty_archive
        LocalSubtitleImportReason.ReadError, null -> Res.string.subtitle_load_from_device_failed
    }

internal data class LocalSubtitleTarget(val profileId: Int, val parentMetaId: String, val videoId: String) {
    val preferenceKey: String get() = "work/${parentMetaId.length}/$parentMetaId/$videoId"
}

internal expect object DeviceSubtitleStorage {
    fun ownsUrl(target: LocalSubtitleTarget, url: String): Boolean
    suspend fun validate(target: LocalSubtitleTarget, url: String): Boolean
    suspend fun resolvePreferredSubtitle(target: LocalSubtitleTarget): PickedLocalSubtitle?
    fun removeProfile(profileId: Int)
}

/** Largest subtitle file accepted from the device. */
internal const val MaxLocalSubtitleBytes = 10 * 1024 * 1024

/**
 * Returns a launcher that opens the system file picker for a subtitle file, or null when the
 * platform does not support it (the button is hidden then).
 */
@Composable
internal expect fun rememberLocalSubtitlePicker(
    target: LocalSubtitleTarget,
    onResult: (Result<PickedLocalSubtitle>) -> Unit,
): (() -> Unit)?

internal fun PickedLocalSubtitle.toAddonSubtitle(sourceLabel: String): AddonSubtitle =
    AddonSubtitle(
        id = "device:$url",
        url = url,
        language = guessLanguageFromSubtitleFileName(fileName),
        display = fileName,
        addonName = sourceLabel,
    )

private val TrailingNonLanguageSubtitleTokens = setOf(
    "hi", "sdh", "cc", "forced", "default", "full", "complete", "signs", "songs",
    "web", "dl", "webdl", "webrip", "hd", "hdr", "hdr10", "dv", "sdr",
    "bluray", "bdrip", "brrip", "dvdrip", "hdtv", "remux", "proper", "repack",
    "extended", "uncut", "unrated", "directors", "cut", "dub", "dubbed",
    "sub", "subs", "subtitle", "subtitles", "sync", "synced", "fixed", "final",
    "x264", "x265", "h264", "h265", "hevc", "avc", "aac", "ac3", "eac3", "dts",
    "atmos", "nf", "amzn", "dsnp", "hmax", "atvp", "hulu",
)

private val SubtitleTokenSeparators = charArrayOf('.', '_', '-', ' ', '(', ')', '[', ']')

/**
 * Reads a trailing language tag such as `movie.ar.srt`, `movie.ar.HI.srt`, `movie.arabic.srt`, or
 * `Show.S01E01.ara.WEB-DL.srt` from the file name. Scans only trailing metadata tokens right-to-left
 * (skipping known accessibility/release tags) and stops at title words or years so titles like
 * `It.2017.1080p.WEB.srt` or `No.Time.To.Die.srt` never false-positive as languages.
 */
internal fun guessLanguageFromSubtitleFileName(fileName: String): String {
    val stem = fileName.substringBeforeLast('.', missingDelimiterValue = fileName)
    val tokens = stem.split(*SubtitleTokenSeparators).filter { it.isNotBlank() }
    if (tokens.isEmpty()) return ""

    for (index in tokens.lastIndex downTo 0) {
        val token = tokens[index].lowercase()
        if (token in TrailingNonLanguageSubtitleTokens) continue
        if (token.any { it.isDigit() }) {
            // Skip technical tokens containing digits (1080p, 720p, 4k, 10bit, 5.1, v2)
            // but stop at a 4-digit year or S01E01 episode marker because the title starts there.
            val isYear = token.length == 4 && token.all { it.isDigit() }
            val isEpisodeCode = token.startsWith("s") && token.contains('e') && token.any { it.isDigit() }
            if (isYear || isEpisodeCode) break
            continue
        }
        if (!token.all { it in 'a'..'z' }) break
        val isShortCode = token.length in 2..3
        val isFullLanguageName = token.length >= 4
        if (!isShortCode && !isFullLanguageName) break
        // Avoid treating a bare single-token 2-letter movie title like "It.srt" as Italian.
        if (token.length == 2 && tokens.size == 1) break

        val normalized = normalizeLanguageCode(token)
            ?.takeIf { languageLabelResForCode(it) != null }
        if (normalized != null) return normalized
        // Hit a regular non-tag, non-language word (e.g. a title word): stop scanning left.
        break
    }
    return ""
}

/** Extensions the players accept for a subtitle file. */
internal val LocalSubtitleExtensions = setOf("srt", "vtt", "webvtt", "ass", "ssa", "ttml", "dfxp")

/**
 * The extension to store a picked subtitle under (the players choose the format by it), or null
 * when the file is not a subtitle. A supported extension is kept. Otherwise (`.txt`, no extension)
 * the format is read from the text, and the file is accepted only if that format yields lines:
 * an ASS file named `.txt` is stored as `.ass`, never passed to the SRT reader as `.srt`.
 */
internal fun localSubtitleFileExtension(displayName: String, text: String): String? {
    val named = displayName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
    if (named in LocalSubtitleExtensions) return named
    val detected = PlayerSubtitleCueParser.fileExtension(text, sourceUrl = "")
    return detected.takeIf { PlayerSubtitleCueParser.parse(text, "subtitle.$it").isNotEmpty() }
}

@Composable
internal expect fun PlayerScreenRuntime.rememberSubtitleImprover(): (() -> Unit)?

@Composable
internal expect fun rememberSubtitleLibrary(player: PlayerScreenRuntime?): (() -> Unit)?

@androidx.compose.runtime.Composable
internal expect fun EditorReturnHost(profile: Int)

@Composable
internal expect fun rememberPlayerSmartSyncContent(
    player: PlayerScreenRuntime,
): (@Composable () -> Unit)?

@Composable
internal expect fun DownloadAutoSyncSettingRow()
