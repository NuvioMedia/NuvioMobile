package com.nuvio.app.features.player

import android.content.Context
import android.net.Uri
import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.autosync.SubtitleCharsetDetector
import com.nuvio.app.features.downloads.*
import com.nuvio.app.features.streams.StreamSubtitle
import com.nuvio.app.features.tmdb.*
import java.io.File
import java.net.URI
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal val DownloadItem.resultName get() = editorName(title, seasonNumber, episodeNumber, episodeTitle)

internal suspend fun <T> optionalReference(block: suspend () -> T): T? = try {
    block()
} catch (error: Exception) {
    if (error is CancellationException) throw error
    null
}

internal suspend fun DownloadItem.originalCode(): String? = optionalReference {
    if (!TmdbSettingsRepository.snapshot().enabled) return@optionalReference null
    withTimeoutOrNull(6_000) {
        val type = if (isEpisode) "tv" else "movie"
        val id = TmdbService.ensureTmdbId(parentMetaId, type)?.toIntOrNull() ?: return@withTimeoutOrNull null
        val url = buildTmdbUrl("$type/$id", TmdbSettingsRepository.effectiveApiKey())
        val response = httpRequestRaw(method = "GET", url = url, headers = emptyMap(), body = "", followRedirects = false, maxResponseBodyBytes = 512000)
        Json.parseToJsonElement(response.body).jsonObject["original_language"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.matches(Regex("[a-z]{2,3}")) }
    }
}

internal suspend fun DownloadItem.prepareEditor(
    target: LocalSubtitleTarget,
    selected: String?,
    original: String?,
    online: Boolean,
    terms: String,
    context: Context? = null,
    compactSeason: Boolean = false,
    preferredTrackNameHint: String? = null,
): SubtitleEditor? {
    val tracks = mutableListOf<EditorTrack>()
    var budget = if (compactSeason) 1_500_000 else 4_000_000
    val maxTracks = if (compactSeason) 3 else 6
    val maxAr = if (compactSeason) 1 else 3
    val maxOtherLang = if (compactSeason) 1 else 2
    val maxUntyped = if (compactSeason) 2 else 4
    val languages = listOfNotNull(original, "ar", "en").distinct()
    fun add(language: String, body: String, name: String) {
        val cues = sanitizeEditorCues(PlayerSubtitleCueParser.parse(body, name))
        if (validEditorCues(cues) && tracks.none { it.cues == cues }) {
            tracks += EditorTrack(language, cues)
            budget -= body.encodeToByteArray().size
        }
    }
    fun count(code: String) = tracks.count { languageMatchesPreference(it.language, code) }
    val local = DownloadSubtitles.localSubtitles(localFileUri ?: return null).toMutableList()
    val store = DeviceSubtitleStorage.requireStore()
    val chosen = selected ?: target.devicePreference()?.addonSubtitleUrl
    if (chosen != null && store.validate(target, chosen)) {
        val name = store.copies(target).firstOrNull { it.url == chosen }?.fileName.orEmpty()
        local.add(StreamSubtitle(chosen, guessLanguageFromSubtitleFileName(name), name))
    }
    var personalUrl: String? = null
    if (isEpisode) {
        val personal = PersonalSubtitleStorage.requireStore().load(PersonalSubtitleKey(
            target.profileId, parentMetaId, requireNotNull(seasonNumber), requireNotNull(episodeNumber)))
        if (personal != null) {
            personalUrl = personal.url
            local.add(StreamSubtitle(personal.url, personal.language, personal.fileName))
        }
    }
    val hintTokens = preferredTrackNameHint?.let(::extractReleaseHintTokens).orEmpty()
    val ordered = local.sortedWith(
        compareBy<StreamSubtitle>(
            {
                when {
                    it.url == chosen -> 0
                    it.url == personalUrl -> 1
                    languageMatchesPreference(it.language, "ar") -> 2
                    original != null && languageMatchesPreference(it.language, original) -> 3
                    languageMatchesPreference(it.language, "en") -> 4
                    else -> 5
                }
            },
            { -releaseHintScore(it, hintTokens) },
        ),
    )
    for (track in ordered) {
        if (tracks.size >= maxTracks || budget <= 0) break
        val code = languages.find { languageMatchesPreference(track.language, it) }
        val isPreferred = track.url == chosen || track.url == personalUrl
        if (!isPreferred && code != null && count(code) >= (if (code == "ar") maxAr else maxOtherLang)) continue
        if (!isPreferred && code == null && tracks.size >= maxUntyped) continue
        optionalReference {
            val limit = minOf(1_000_000, budget).toLong()
            if (track.url.startsWith("content://", ignoreCase = true) && context != null) {
                val uri = Uri.parse(track.url)
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val bytes = stream.readBoundedBytes(limit.toInt()) ?: return@optionalReference
                    val name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "sub.srt"
                    add(track.language, SubtitleCharsetDetector.decode(bytes, languageHint = track.language), name)
                }
            } else {
                val file = File(URI(track.url))
                if (file.length() in 1L..limit) add(track.language, SubtitleCharsetDetector.decode(file.readBytes(), languageHint = track.language), file.name)
            }
        }
    }
    val missing = languages.filter { count(it) == 0 }
    if (online && missing.isNotEmpty() && budget > 0 && tracks.size < maxTracks) optionalReference {
        withTimeoutOrNull(18_000) {
            val addons = loadAddonSubtitles(subtitleRequests.distinctBy { it.url }.take(8))
            val candidates = rankDownloadSubtitles(sourceSubtitles + addons.map {
                StreamSubtitle(it.url, it.language, it.display)
            }, subtitlePolicy, addons.associate { it.url to it.label }).distinctBy { it.url }
            for (code in missing) {
                val matchingCandidates = candidates
                    .filter { it.url.startsWith("https://", ignoreCase = true) && languageMatchesPreference(it.language, code) }
                    .let { list ->
                        if (hintTokens.isEmpty()) list else list.sortedByDescending { releaseHintScore(it, hintTokens) }
                    }
                    .take(2)
                for (track in matchingCandidates) {
                    if (tracks.size >= maxTracks || budget <= 0 || count(code) > 0) break
                    optionalReference {
                        withTimeoutOrNull(5000) {
                            val limit = minOf(1_000_000, budget)
                            val r = httpRequestRaw(method = "GET", url = track.url, headers = track.headers.orEmpty(),
                                body = "", maxResponseBodyBytes = limit + 1)
                            if (r.status in 200..299 && r.bodyBytes.size <= limit) add(code, SubtitleCharsetDetector.decode(r.bodyBytes, languageHint = code), track.url)
                        }
                    }
                }
            }
        }
    }
    if (tracks.isEmpty()) return null
    return SubtitleEditor(resultName.removeSuffix(".ar.srt"), tracks, original, terms)
}

private val episodeCodeHintRegex = Regex("""\bS\d{1,2}E\d{1,3}\b""", RegexOption.IGNORE_CASE)
private val genericHintTokens = setOf(
    "srt", "vtt", "ass", "ssa", "sub", "subtitle", "subtitles",
    "ar", "ara", "arabic", "en", "eng", "english", "1080p", "720p", "2160p",
)

internal fun extractReleaseHintTokens(nameOrLabel: String): Set<String> =
    episodeCodeHintRegex.replace(nameOrLabel.substringBeforeLast('.'), " ")
        .split(Regex("""[^A-Za-z0-9]+"""))
        .map { it.lowercase() }
        .filter { it.length >= 2 && it !in genericHintTokens && it.any(Char::isLetter) }
        .toSet()

internal fun releaseHintScore(track: StreamSubtitle, hintTokens: Set<String>): Int {
    if (hintTokens.isEmpty()) return 0
    val candidate = listOfNotNull(track.name, track.url.substringAfterLast('/')).joinToString(" ")
    val tokens = extractReleaseHintTokens(candidate)
    return tokens.count { it in hintTokens }
}

private fun java.io.InputStream.readBoundedBytes(maxBytes: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (true) {
        val n = read(buf)
        if (n < 0) break
        if (out.size() + n > maxBytes) return null
        out.write(buf, 0, n)
    }
    return out.toByteArray().takeIf { it.isNotEmpty() }
}
