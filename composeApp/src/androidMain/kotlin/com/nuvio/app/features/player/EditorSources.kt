package com.nuvio.app.features.player

import android.content.Context
import android.net.Uri
import com.nuvio.app.features.addons.httpRequestRaw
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
): SubtitleEditor? {
    val tracks = mutableListOf<EditorTrack>()
    var budget = 4_000_000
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
        local.add(StreamSubtitle(chosen, guessLanguageFromSubtitleFileName(name)))
    }
    var personalUrl: String? = null
    if (isEpisode) {
        val personal = PersonalSubtitleStorage.requireStore().load(PersonalSubtitleKey(
            target.profileId, parentMetaId, requireNotNull(seasonNumber), requireNotNull(episodeNumber)))
        if (personal != null) {
            personalUrl = personal.url
            local.add(StreamSubtitle(personal.url, personal.language))
        }
    }
    val ordered = local.sortedBy {
        when {
            it.url == chosen -> 0
            it.url == personalUrl -> 1
            languageMatchesPreference(it.language, "ar") -> 2
            original != null && languageMatchesPreference(it.language, original) -> 3
            languageMatchesPreference(it.language, "en") -> 4
            else -> 5
        }
    }
    for (track in ordered) {
        if (tracks.size >= 6 || budget <= 0) break
        val code = languages.find { languageMatchesPreference(track.language, it) }
        val isPreferred = track.url == chosen || track.url == personalUrl
        if (!isPreferred && code != null && count(code) >= (if (code == "ar") 3 else 2)) continue
        if (!isPreferred && code == null && tracks.size >= 4) continue
        optionalReference {
            val limit = minOf(1_000_000, budget).toLong()
            if (track.url.startsWith("content://", ignoreCase = true) && context != null) {
                val uri = Uri.parse(track.url)
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val bytes = stream.readBoundedBytes(limit.toInt()) ?: return@optionalReference
                    val name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "sub.srt"
                    add(track.language, bytes.decodeToString(), name)
                }
            } else {
                val file = File(URI(track.url))
                if (file.length() in 1L..limit) add(track.language, file.readText(), file.name)
            }
        }
    }
    val missing = languages.filter { count(it) == 0 }
    if (online && missing.isNotEmpty() && budget > 0) optionalReference {
        withTimeoutOrNull(18_000) {
            val addons = loadAddonSubtitles(subtitleRequests.distinctBy { it.url }.take(8))
            val candidates = rankDownloadSubtitles(sourceSubtitles + addons.map {
                StreamSubtitle(it.url, it.language, it.display)
            }, subtitlePolicy, addons.associate { it.url to it.label }).distinctBy { it.url }
            for (code in missing) {
                for (track in candidates.filter { it.url.startsWith("https://", ignoreCase = true) && languageMatchesPreference(it.language, code) }.take(2)) {
                    if (tracks.size >= 6 || budget <= 0 || count(code) > 0) break
                    optionalReference {
                        withTimeoutOrNull(5000) {
                            val limit = minOf(1_000_000, budget)
                            val r = httpRequestRaw(method = "GET", url = track.url, headers = track.headers.orEmpty(),
                                body = "", maxResponseBodyBytes = limit + 1)
                            if (r.status in 200..299 && r.bodyBytes.size <= limit) add(code, r.body, track.url)
                        }
                    }
                }
            }
        }
    }
    if (tracks.isEmpty()) return null
    return SubtitleEditor(resultName.removeSuffix(".ar.srt"), tracks, original, terms)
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
