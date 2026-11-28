package com.nuvio.app.features.downloads

import com.nuvio.app.features.addons.httpGetTextWithHeaders
import com.nuvio.app.features.player.PlayerSubtitleCueParser
import com.nuvio.app.features.player.loadAddonSubtitles
import com.nuvio.app.features.player.languageMatchesPreference
import com.nuvio.app.features.player.normalizeLanguageCode
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal object DownloadSubtitles {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun prepare(item: DownloadItem, localVideoUri: String): Unit = withContext(Dispatchers.Default) {
        val storage = DownloadSubtitleStorage(localVideoUri)
        val manifest = readManifest(storage)
        val saved = manifest.tracks.filter { storage.localFileUri(it.fileName) != null }.toMutableList()
        if (manifest.complete && saved.size == manifest.tracks.size) return@withContext
        var nextFileIndex = (saved.maxOfOrNull { it.fileName.substringBefore('.').toIntOrNull() ?: -1 } ?: -1) + 1
        val policy = item.subtitlePolicy
        val addonSubtitles = (if (policy?.languages?.isEmpty() == true ||
            (policy != null && saved.size >= MAX_SUBTITLES)) emptyList() else loadAddonSubtitles(item.subtitleRequests)).map {
            StreamSubtitle(url = it.url, language = it.language, name = it.display)
        }
        val candidates = (item.sourceSubtitles + addonSubtitles)
            .distinctBy { it.url }
            .filter { subtitle ->
                (subtitle.url.startsWith("https://", true) || subtitle.url.startsWith("http://", true)) &&
                    saved.none { it.sourceUrl == subtitle.url }
            }
        val pending = selectDownloadSubtitles(candidates, policy, saved.map { it.language })
        for (batch in pending.chunked(4)) {
            val fetched = coroutineScope {
                batch.map { subtitle ->
                    async {
                        val body = try {
                            withTimeoutOrNull(15_000L) {
                                httpGetTextWithHeaders(subtitle.url, subtitle.headers.orEmpty())
                            }?.takeIf { it.isNotBlank() && PlayerSubtitleCueParser.parse(it, subtitle.url).isNotEmpty() }
                        } catch (error: Exception) {
                            if (error is CancellationException) throw error
                            null
                        }
                        subtitle to body
                    }
                }.awaitAll()
            }
            val beforeBatch = saved.size
            try {
                for ((subtitle, body) in fetched) {
                    currentCoroutineContext().ensureActive()
                    if (body == null) continue
                    val extension = PlayerSubtitleCueParser.fileExtension(body, subtitle.url)
                    val fileName = "${nextFileIndex++}.$extension"
                    try {
                        storage.write(fileName, body)
                        saved += DownloadedSubtitle(subtitle.url, fileName, subtitle.language, subtitle.name)
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                    }
                }
            } finally {
                if (saved.size != beforeBatch) {
                    // Atomic on Android; persist progress once per batch, including cancellation.
                    runCatching { storage.write("manifest.json", json.encodeToString(SubtitleManifest(tracks = saved.toList()))) }
                }
            }
        }
        currentCoroutineContext().ensureActive()
        runCatching {
            storage.write("manifest.json", json.encodeToString(SubtitleManifest(complete = true, tracks = saved)))
        }
        Unit
    }

    fun localSubtitles(localVideoUri: String): List<StreamSubtitle> {
        if (!localVideoUri.startsWith("file:") && !localVideoUri.startsWith("content:")) return emptyList()
        val storage = DownloadSubtitleStorage(localVideoUri)
        return readManifest(storage).tracks.mapNotNull { track ->
            val uri = storage.localFileUri(track.fileName) ?: return@mapNotNull null
            StreamSubtitle(url = uri, language = track.language, name = track.name)
        }
    }

    private fun readManifest(storage: DownloadSubtitleStorage): SubtitleManifest =
        runCatching {
            storage.read("manifest.json")?.let { json.decodeFromString<SubtitleManifest>(it) }
        }.getOrNull() ?: SubtitleManifest()
}

private const val MAX_SUBTITLES_PER_LANGUAGE = 5
private const val MAX_SUBTITLES = 10

/** Direct stream subtitles precede add-on results, whose ordering is preserved. */
internal fun selectDownloadSubtitles(
    candidates: List<StreamSubtitle>,
    policy: DownloadSubtitlePolicy?,
    savedLanguages: List<String> = emptyList(),
): List<StreamSubtitle> {
    if (policy == null) return candidates // Legacy queued downloads retain their original policy.
    fun bucket(language: String): String? {
        val targets = policy.languages
        val normalized = normalizeLanguageCode(language) ?: return if (targets == null) "unknown" else null
        if (targets == null) return normalized.substringBefore('-')
        return targets.firstOrNull { languageMatchesPreference(normalized, it) }
            ?.let { normalizeLanguageCode(it)?.substringBefore('-') }
    }
    val counts = mutableMapOf<String, Int>()
    savedLanguages.forEach { language -> bucket(language)?.let { counts[it] = (counts[it] ?: 0) + 1 } }
    val result = mutableListOf<StreamSubtitle>()
    for (candidate in candidates) {
        if (result.size + savedLanguages.size >= MAX_SUBTITLES) break
        val key = bucket(candidate.language) ?: continue
        val count = counts[key] ?: 0
        if (count >= MAX_SUBTITLES_PER_LANGUAGE) continue
        counts[key] = count + 1
        result += candidate
    }
    return result
}

@Serializable
private data class SubtitleManifest(
    val complete: Boolean = false,
    val tracks: List<DownloadedSubtitle> = emptyList(),
)

@Serializable
private data class DownloadedSubtitle(
    val sourceUrl: String,
    val fileName: String,
    val language: String,
    val name: String? = null,
)

internal expect class DownloadSubtitleStorage(localVideoUri: String) {
    fun read(fileName: String): String?
    fun write(fileName: String, text: String)
    fun localFileUri(fileName: String): String?
    fun remove()
}
