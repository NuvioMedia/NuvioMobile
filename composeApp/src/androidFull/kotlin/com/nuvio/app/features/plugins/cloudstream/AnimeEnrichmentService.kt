package com.nuvio.app.features.plugins.cloudstream

import android.util.Log
import com.lagradost.cloudstream3.app
import com.nuvio.app.features.plugins.ANIME_ID_PREFIXES
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private const val TAG = "AnimeEnrichmentService"
private const val ANIME_ENRICHMENT_TIMEOUT_MS = 8_000L
private const val FAILURE_CACHE_TTL_MS = 60_000L
private const val MAX_ANIME_CANDIDATES = 8

internal data class AnimeEnrichment(
    val primaryTitle: String,
    val candidateTitles: List<String>,
    val year: Int?,
    val episodeCount: Int?,
)

@Serializable
private data class KitsuAnimeResponse(
    val data: KitsuAnimeData? = null,
)

@Serializable
private data class KitsuAnimeData(
    val attributes: KitsuAnimeAttributes? = null,
)

@Serializable
private data class KitsuAnimeAttributes(
    val canonicalTitle: String? = null,
    val titles: Map<String, String?> = emptyMap(),
    val abbreviatedTitles: List<String> = emptyList(),
    val startDate: String? = null,
    val episodeCount: Int? = null,
)

@Serializable
private data class AniListGraphQlResponse(
    val data: AniListMediaData? = null,
)

@Serializable
private data class AniListMediaData(
    @SerialName("Media") val media: AniListMedia? = null,
)

@Serializable
private data class AniListMedia(
    val title: AniListTitle? = null,
    val synonyms: List<String> = emptyList(),
    val seasonYear: Int? = null,
    val startDate: AniListFuzzyDate? = null,
    val episodes: Int? = null,
)

@Serializable
private data class AniListTitle(
    val romaji: String? = null,
    val english: String? = null,
    val native: String? = null,
)

@Serializable
private data class AniListFuzzyDate(
    val year: Int? = null,
)

internal object AnimeEnrichmentService {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }
    private val cache = ConcurrentHashMap<String, AnimeEnrichment>()
    private val failureCache = ConcurrentHashMap<String, Long>()
    private val keyLocks = ConcurrentHashMap<String, Mutex>()

    private val httpClient: OkHttpClient by lazy {
        app.baseClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    fun isAnimeExternalId(id: String): Boolean {
        val prefix = id.trim().substringBefore(':').lowercase()
        return prefix in ANIME_ID_PREFIXES
    }

    internal fun parseAnimeIdParts(rawId: String): Pair<String, String>? {
        val parts = rawId.trim().split(':')
        if (parts.size < 2) return null
        val prefix = parts[0].lowercase()
        val id = parts[1].trim()
        if (prefix !in ANIME_ID_PREFIXES || id.isBlank() || !id.all(Char::isDigit)) return null
        return prefix to id
    }

    internal fun clearCacheForTests() {
        cache.clear()
        failureCache.clear()
    }

    suspend fun fetchAnimeEnrichment(
        rawId: String,
        httpGet: (String) -> String? = ::defaultHttpGet,
        httpPostJson: (String, String) -> String? = ::defaultHttpPostJson,
        clockMs: () -> Long = System::currentTimeMillis,
    ): AnimeEnrichment? = withContext(Dispatchers.IO) {
        val (prefix, id) = parseAnimeIdParts(rawId) ?: return@withContext null
        val cacheKey = "$prefix:$id"
        cache[cacheKey]?.let { return@withContext it }
        failureCache[cacheKey]?.let { expiresAt ->
            if (clockMs() < expiresAt) return@withContext null
        }

        val mutex = keyLocks.computeIfAbsent(cacheKey) { Mutex() }
        mutex.withLock {
            cache[cacheKey]?.let { return@withLock it }
            failureCache[cacheKey]?.let { expiresAt ->
                if (clockMs() < expiresAt) return@withLock null
            }

            val result = withTimeoutOrNull(ANIME_ENRICHMENT_TIMEOUT_MS) {
                try {
                    when (prefix) {
                        "kitsu" -> {
                            val body = httpGet("https://kitsu.io/api/edge/anime/$id") ?: return@withTimeoutOrNull null
                            parseKitsuAnimeJson(body)
                        }
                        "anilist" -> {
                            val query = """{"query":"query{Media(id:$id,type:ANIME){title{romaji english native}synonyms seasonYear startDate{year}episodes}}"}"""
                            val body = httpPostJson("https://graphql.anilist.co", query) ?: return@withTimeoutOrNull null
                            parseAniListAnimeJson(body)
                        }
                        "mal" -> {
                            val query = """{"query":"query{Media(idMal:$id,type:ANIME){title{romaji english native}synonyms seasonYear startDate{year}episodes}}"}"""
                            val body = httpPostJson("https://graphql.anilist.co", query) ?: return@withTimeoutOrNull null
                            parseAniListAnimeJson(body)
                        }
                        else -> null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    runCatching { Log.w(TAG, "Failed to fetch anime metadata for $cacheKey: ${e.message}") }
                    null
                }
            }
            if (result != null) {
                failureCache.remove(cacheKey)
                cache[cacheKey] = result
            } else {
                failureCache[cacheKey] = clockMs() + FAILURE_CACHE_TTL_MS
            }
            result
        }
    }

    internal fun parseKitsuAnimeJson(rawJson: String): AnimeEnrichment? {
        val attrs = runCatching {
            json.decodeFromString<KitsuAnimeResponse>(rawJson).data?.attributes
        }.getOrNull() ?: return null

        val titles = buildCandidateList(
            attrs.canonicalTitle,
            attrs.titles["en"],
            attrs.titles["en_jp"],
            attrs.titles["ja_jp"],
            *attrs.abbreviatedTitles.toTypedArray(),
        )
        val primary = titles.firstOrNull() ?: return null
        val year = attrs.startDate?.take(4)?.toIntOrNull()
        return AnimeEnrichment(
            primaryTitle = primary,
            candidateTitles = titles,
            year = year,
            episodeCount = attrs.episodeCount,
        )
    }

    internal fun parseAniListAnimeJson(rawJson: String): AnimeEnrichment? {
        val media = runCatching {
            json.decodeFromString<AniListGraphQlResponse>(rawJson).data?.media
        }.getOrNull() ?: return null

        val titles = buildCandidateList(
            media.title?.english,
            media.title?.romaji,
            media.title?.native,
            *media.synonyms.toTypedArray(),
        )
        val primary = titles.firstOrNull() ?: return null
        val year = media.seasonYear ?: media.startDate?.year
        return AnimeEnrichment(
            primaryTitle = primary,
            candidateTitles = titles,
            year = year,
            episodeCount = media.episodes,
        )
    }

    private fun buildCandidateList(vararg rawTitles: String?): List<String> {
        val out = mutableListOf<String>()
        for (raw in rawTitles) {
            val clean = raw?.trim()?.takeIf { it.isNotBlank() } ?: continue
            if (out.none { it.equals(clean, ignoreCase = true) }) {
                out.add(clean)
                if (out.size >= MAX_ANIME_CANDIDATES) break
            }
        }
        return out
    }

    private fun defaultHttpGet(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.api+json, application/json")
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string()
        }
    }

    private fun defaultHttpPostJson(url: String, payload: String): String? {
        val body = payload.toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder()
            .url(url)
            .post(body)
            .header("Accept", "application/json")
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string()
        }
    }
}
