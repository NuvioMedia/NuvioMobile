package com.nuvio.app.features.downloads

import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.autosync.SubtitleCharsetDetector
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
import kotlinx.coroutines.flow.MutableStateFlow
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
        val saved = manifest.tracks.filter { track ->
            isSubtitleFileName(track.fileName) && storage.localFileUri(track.fileName) != null
        }.distinctBy { it.sourceUrl }.toMutableList()
        if (manifest.complete && saved.size == manifest.tracks.size) return@withContext
        var nextFileIndex = (saved.maxOfOrNull { it.fileName.substringBefore('.').toIntOrNull() ?: -1 } ?: -1) + 1
        val policy = item.subtitlePolicy
        val retryOnResume = MutableStateFlow(false)
        val addonResults = if (policy?.languages?.isEmpty() == true ||
            (policy != null && saved.size >= MAX_SUBTITLES)) emptyList() else loadAddonSubtitles(
                item.subtitleRequests.distinctBy { it.url }, onUnavailable = { retryOnResume.value = true },
            )
        val addonSubtitles = addonResults.map {
            StreamSubtitle(url = it.url, language = it.language, name = it.display)
        }
        val hints = addonResults.associate { it.url to it.label }
        val candidates = (item.sourceSubtitles + addonSubtitles)
            .filter { subtitle ->
                (subtitle.url.startsWith("https://", true) || subtitle.url.startsWith("http://", true)) &&
                    saved.none { it.sourceUrl == subtitle.url }
            }
        val remaining = rankDownloadSubtitles(candidates, policy, hints).distinctBy { it.url }.toMutableList()
        val attempts = mutableMapOf<String, Int>()
        var attempted = 0
        var storageFailed = false
        while (remaining.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            // Reserve the remaining per-language attempt budget within this batch too.
            // Without reservations, a batch could cross the cap by up to three requests.
            val reserved = attempts.toMutableMap()
            val eligible = if (policy == null) remaining else remaining.filter {
                val bucket = subtitleLanguageBucket(it.language, policy)
                if (bucket == null || (reserved[bucket] ?: 0) >= MAX_ATTEMPTS_PER_LANGUAGE) false
                else {
                    reserved[bucket] = (reserved[bucket] ?: 0) + 1
                    true
                }
            }
            val capacity = if (policy == null) 4 else minOf(4, MAX_SUBTITLE_ATTEMPTS - attempted)
            if (capacity <= 0) break
            val batch = selectDownloadSubtitles(eligible, policy, saved.map { it.language }).take(capacity)
            if (batch.isEmpty()) break
            val urls = batch.map { it.url }.toSet()
            remaining.removeAll { it.url in urls }
            attempted += batch.size
            if (policy != null) batch.forEach {
                subtitleLanguageBucket(it.language, policy)?.let { bucket ->
                    attempts[bucket] = (attempts[bucket] ?: 0) + 1
                }
            }
            val fetched = coroutineScope {
                batch.map { subtitle ->
                    async {
                        val body = try {
                            val response = withTimeoutOrNull(8_000L) {
                                httpRequestRaw(
                                    method = "GET", url = subtitle.url, headers = subtitle.headers.orEmpty(),
                                    body = "", maxResponseBodyBytes = MAX_SUBTITLE_BYTES + 1,
                                )
                            }
                            if (response == null || response.status in setOf(408, 429) || response.status in 500..599) {
                                retryOnResume.value = true
                            }
                            response
                                ?.takeIf { it.status in 200..299 && it.bodyBytes.size <= MAX_SUBTITLE_BYTES }
                                ?.let { SubtitleCharsetDetector.decode(bytes = it.bodyBytes, languageHint = subtitle.language) }
                                ?.takeIf { it.isNotBlank() && PlayerSubtitleCueParser.parse(it, subtitle.url).isNotEmpty() }
                        } catch (error: Exception) {
                            if (error is CancellationException) throw error
                            retryOnResume.value = true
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
                    var fileName = "${nextFileIndex++}.$extension"
                    // A crash after a file write but before its manifest commit may leave an orphan.
                    // Never overwrite it or an existing saved track while recovering.
                    while (storage.localFileUri(fileName) != null) fileName = "${nextFileIndex++}.$extension"
                    try {
                        storage.write(fileName, body)
                        saved += DownloadedSubtitle(subtitle.url, fileName, subtitle.language, subtitle.name)
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        storageFailed = true
                    }
                }
            } finally {
                if (saved.size != beforeBatch) {
                    // A synchronous atomic write also records completed tracks if cancelled mid-batch.
                    try {
                        storage.write("manifest.json", json.encodeToString(SubtitleManifest(tracks = saved.toList())))
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        storageFailed = true
                    }
                }
            }
            if (storageFailed) break
        }
        currentCoroutineContext().ensureActive()
        // Do not claim completion when a storage write failed. Video remains independently usable.
        try {
            storage.write("manifest.json", json.encodeToString(SubtitleManifest(complete = !storageFailed && !retryOnResume.value, tracks = saved)))
            if (!storageFailed) storage.removeOrphans(saved.mapTo(mutableSetOf()) { it.fileName })
        } catch (error: Exception) {
            if (error is CancellationException) throw error
        }
        Unit
    }

    fun isIncomplete(localVideoUri: String): Boolean {
        if (!localVideoUri.startsWith("file:") && !localVideoUri.startsWith("content:")) return false
        val storage = DownloadSubtitleStorage(localVideoUri)
        val manifest = readManifest(storage)
        if (!manifest.complete) return true
        return manifest.tracks.any { !isSubtitleFileName(it.fileName) || storage.localFileUri(it.fileName) == null }
    }

    fun localSubtitles(localVideoUri: String): List<StreamSubtitle> {
        if (!localVideoUri.startsWith("file:") && !localVideoUri.startsWith("content:")) return emptyList()
        val storage = DownloadSubtitleStorage(localVideoUri)
        val fromManifest = readManifest(storage).tracks.distinctBy { it.sourceUrl }.mapNotNull { track ->
            if (!isSubtitleFileName(track.fileName)) return@mapNotNull null
            val uri = storage.localFileUri(track.fileName) ?: return@mapNotNull null
            StreamSubtitle(url = uri, language = track.language, name = track.name)
        }
        return fromManifest.ifEmpty { storage.fallbackSidecarSubtitles() }
    }

    /** The caller supplies a completed download belonging to the active profile. */
    fun removeLocalTrack(videoUri: String, url: String) {
        require(videoUri.startsWith("file:") || videoUri.startsWith("content:"))
        val storage = DownloadSubtitleStorage(videoUri)
        val manifest = readManifest(storage)
        val track = manifest.tracks.firstOrNull {
            isSubtitleFileName(it.fileName) && storage.localFileUri(it.fileName) == url
        } ?: return
        val kept = manifest.tracks.filterNot { it.fileName == track.fileName }
        storage.write("manifest.json", json.encodeToString(manifest.copy(tracks = kept)))
        storage.removeOrphans(kept.map { it.fileName }.toSet())
        storage.removeExportedTrack(track.language, track.fileName.substringAfterLast('.', ""))
    }

    private fun readManifest(storage: DownloadSubtitleStorage): SubtitleManifest =
        runCatching {
            storage.read("manifest.json")?.let { json.decodeFromString<SubtitleManifest>(it) }
        }.getOrNull() ?: SubtitleManifest()
}

private const val MAX_SUBTITLE_BYTES = 2 * 1024 * 1024
private const val MAX_SUBTITLES_PER_LANGUAGE = 5
private const val MAX_SUBTITLES = 10
// Bound network work even when a provider returns hundreds of broken links.
private const val MAX_ATTEMPTS_PER_LANGUAGE = 15
private const val MAX_SUBTITLE_ATTEMPTS = 30

internal fun isSubtitleFileName(name: String): Boolean =
    name.matches(Regex("[0-9]{1,10}\\.[a-zA-Z0-9]{1,10}")) &&
        name.substringBefore('.').toIntOrNull()?.let { it in 0..1_000_000 } == true

private fun subtitleLanguageBucket(language: String, policy: DownloadSubtitlePolicy): String? {
    val targets = policy.languages
    val normalized = normalizeLanguageCode(language)
    val base = normalized?.substringBefore('-')?.takeIf { it.matches(Regex("[a-z]{2,3}")) && it != "und" }
    if (base == null) return if (targets == null) "unknown" else null
    if (targets == null) return base
    return targets.firstOrNull { languageMatchesPreference(normalized, it) }
        ?.let { normalizeLanguageCode(it)?.substringBefore('-') }
}

/**
 * Rank only explicit metadata matches, never infer a match merely from an add-on name.
 * Stable sort retains original stream/add-on ordering on ties. Legacy records keep their order.
 */
internal fun rankDownloadSubtitles(
    candidates: List<StreamSubtitle>,
    policy: DownloadSubtitlePolicy?,
    addonHints: Map<String, String?> = emptyMap(),
): List<StreamSubtitle> {
    if (policy == null) return candidates
    val hash = policy.videoHash?.trim()?.lowercase()?.takeIf { it.matches(Regex("[a-f0-9]{16,64}")) }
    val file = policy.videoFileName?.let(::subtitleMatchStem)?.takeIf { it.length >= 3 }
    fun score(candidate: StreamSubtitle): Int {
        val hints = listOfNotNull(candidate.name, addonHints[candidate.url],
            candidate.url.substringBefore('?').substringBefore('#').substringAfterLast('/'))
        if (hash != null && hints.any { hint ->
                hint.lowercase().split(Regex("[^a-z0-9]+")).any { it == hash }
            }) return 2
        if (file != null && hints.any { hint ->
                val stem = subtitleMatchStem(hint)
                val language = normalizeLanguageCode(candidate.language)?.substringBefore('-')
                stem == file || (language != null && stem == "$file $language")
            }) return 1
        return 0
    }
    val preferred = if (policy.languages == null) policy.preferredLanguages else emptyList()
    fun preferredRank(candidate: StreamSubtitle): Int {
        if (preferred.isEmpty()) return 0
        val normalized = normalizeLanguageCode(candidate.language) ?: return 0
        return if (preferred.any { languageMatchesPreference(normalized, it) }) 1 else 0
    }
    // Compute priority + metadata score once per candidate rather than at every sort comparison.
    return candidates
        .map { candidate -> Triple(candidate, preferredRank(candidate), score(candidate)) }
        .sortedWith(compareByDescending<Triple<StreamSubtitle, Int, Int>> { it.second }.thenByDescending { it.third })
        .map { it.first }
}

private fun subtitleMatchStem(value: String): String =
    value.trim().substringAfterLast('/').substringAfterLast('\\')
        .replace(Regex("(?i)\\.(mkv|mp4|avi|mov|webm|m4v|ts|srt|vtt|ass|ssa|ttml|sub)$"), "")
        .lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

/** Count saved tracks, not failed attempts, toward the limits. */
internal fun selectDownloadSubtitles(
    candidates: List<StreamSubtitle>,
    policy: DownloadSubtitlePolicy?,
    savedLanguages: List<String> = emptyList(),
): List<StreamSubtitle> {
    if (policy == null) return candidates
    val counts = mutableMapOf<String, Int>()
    savedLanguages.forEach { language -> subtitleLanguageBucket(language, policy)?.let { counts[it] = (counts[it] ?: 0) + 1 } }
    val result = mutableListOf<StreamSubtitle>()
    for (candidate in candidates) {
        if (result.size + savedLanguages.size >= MAX_SUBTITLES) break
        val key = subtitleLanguageBucket(candidate.language, policy) ?: continue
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
    fun removeOrphans(keep: Set<String>)
    fun remove()
    fun removeExportedTrack(language: String, extension: String)
    fun fallbackSidecarSubtitles(): List<StreamSubtitle>
}
