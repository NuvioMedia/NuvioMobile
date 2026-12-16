package com.nuvio.app.features.plugins.cloudstream

import android.util.Log
import com.lagradost.cloudstream3.app
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeToSequence
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

private const val TAG = "AnimeIdMapper"
private const val INDEX_FILE_NAME = "anime_tmdb_index.json"
private const val WEEKLY_REFRESH_MS = 7L * 24L * 60L * 60L * 1000L
private const val CURRENT_INDEX_VERSION = 3
private const val FAILURE_RETRY_BACKOFF_MS = 60L * 60L * 1000L
private const val DOWNLOAD_TIMEOUT_MS = 15_000L

private val ANIME_LIST_URLS = listOf(
    "https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-mini.json",
    "https://cdn.jsdelivr.net/gh/Fribb/anime-lists@master/anime-list-mini.json",
)

@Serializable
internal data class CompactAnimeIndexEntry(
    val s: Int,
    val tv: Int? = null,
    val off: Int = 0,
    val tvOff: Int = 0,
    val al: Int? = null,
    val kt: Int? = null,
    val mal: Int? = null,
)

@Serializable
internal data class CompactAnimeIndexFile(
    val v: Int = 1,
    val updatedAtMs: Long = 0L,
    val entries: Map<String, List<CompactAnimeIndexEntry>> = emptyMap(),
)

@Serializable
private data class RawAnimeListEntry(
    val type: String? = null,
    @SerialName("anilist_id") val anilistId: Int? = null,
    @SerialName("kitsu_id") val kitsuId: Int? = null,
    @SerialName("mal_id") val malId: Int? = null,
    @SerialName("themoviedb_id") val themoviedbId: RawTmdbId? = null,
    val season: RawSeasonInfo? = null,
    @SerialName("episode_offset") val episodeOffset: RawOffsetInfo? = null,
)

@Serializable
private data class RawTmdbId(
    val tv: Int? = null,
)

@Serializable
private data class RawSeasonInfo(
    val tmdb: Int? = null,
    val tvdb: Int? = null,
)

@Serializable
private data class RawOffsetInfo(
    val tmdb: Int? = null,
    val tvdb: Int? = null,
)

internal data class MappedAnimeEpisode(
    val animeId: String,
    val localEpisode: Int,
)

internal object AnimeIdMapper {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }
    private val refreshMutex = Mutex()
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var cachedIndex: CompactAnimeIndexFile? = null

    @Volatile
    private var activeRefreshJob: Job? = null

    @Volatile
    private var lastFailureAtMs: Long = Long.MIN_VALUE

    private val httpClient: OkHttpClient by lazy {
        app.baseClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    internal fun clearCacheForTests() {
        activeRefreshJob?.cancel()
        activeRefreshJob = null
        cachedIndex = null
        lastFailureAtMs = Long.MIN_VALUE
    }

    suspend fun resolveForTmdb(
        tmdbId: String,
        tmdbSeason: Int?,
        episode: Int?,
        storageDir: File?,
        clockMs: () -> Long = System::currentTimeMillis,
        streamFetcher: ((String) -> InputStream?)? = null,
    ): MappedAnimeEpisode? = withContext(Dispatchers.IO) {
        val numericTmdb = tmdbId.trim().toIntOrNull() ?: return@withContext null
        if (tmdbSeason == null || tmdbSeason < 1 || episode == null || episode < 1) return@withContext null

        val diskFile = storageDir?.let { File(it, INDEX_FILE_NAME) }
        val current = cachedIndex ?: readIndexFromDisk(diskFile)?.also { cachedIndex = it }
        val now = clockMs()
        val inFailureBackoff = lastFailureAtMs != Long.MIN_VALUE && (now - lastFailureAtMs) < FAILURE_RETRY_BACKOFF_MS
        val needsRefresh = current == null ||
            current.v < CURRENT_INDEX_VERSION ||
            (now - current.updatedAtMs) >= WEEKLY_REFRESH_MS
        if (!inFailureBackoff && needsRefresh) {
            scheduleBackgroundRefresh(
                storageDir = storageDir,
                clockMs = clockMs,
                streamFetcher = streamFetcher ?: ::defaultOpenStream,
            )
        }
        // Non-blocking: if no index on disk yet, fall back immediately to the TMDB path.
        val index = current ?: return@withContext null

        val candidates = index.entries[numericTmdb.toString()].orEmpty()
        val (match, localEpisode) = selectMappingEntryAndEpisode(candidates, tmdbSeason, episode)
            ?: return@withContext null
        val targetId = when {
            match.al != null -> "anilist:${match.al}:$localEpisode"
            match.kt != null -> "kitsu:${match.kt}:$localEpisode"
            match.mal != null -> "mal:${match.mal}:$localEpisode"
            else -> return@withContext null
        }
        MappedAnimeEpisode(animeId = targetId, localEpisode = localEpisode)
    }

    internal fun scheduleBackgroundRefresh(
        storageDir: File?,
        clockMs: () -> Long = System::currentTimeMillis,
        streamFetcher: (String) -> InputStream? = ::defaultOpenStream,
    ): Job {
        activeRefreshJob?.let { existing ->
            if (existing.isActive) return existing
        }
        return backgroundScope.launch {
            refreshIfNeeded(
                storageDir = storageDir,
                clockMs = clockMs,
                streamFetcher = streamFetcher,
            )
        }.also { activeRefreshJob = it }
    }

    internal fun selectMappingEntry(
        entries: List<CompactAnimeIndexEntry>,
        tmdbSeason: Int,
        episode: Int,
    ): CompactAnimeIndexEntry? =
        selectMappingEntryAndEpisode(entries, tmdbSeason, episode)?.first

    internal fun selectMappingEntryAndEpisode(
        entries: List<CompactAnimeIndexEntry>,
        requestedSeason: Int,
        episode: Int,
    ): Pair<CompactAnimeIndexEntry, Int>? {
        val tmdbCandidates = entries.filter { it.s >= 1 && it.s == requestedSeason && it.off <= episode - 1 }
        val maxTmdbOff = tmdbCandidates.maxOfOrNull { it.off }
        if (maxTmdbOff != null) {
            val top = tmdbCandidates.filter { it.off == maxTmdbOff }
            if (top.size > 1) {
                val ids = top.mapNotNull { it.al ?: it.kt ?: it.mal }
                runCatching { Log.i("AnimeMap", "ambiguous season=$requestedSeason ep=$episode off=$maxTmdbOff ids=$ids") }
                return null
            }
            return top.single() to (episode - maxTmdbOff)
        }
        // Fallback for TVDB-numbered catalogs (e.g. Cinemeta S2E6 / S3E1 when TMDB only has S1).
        val tvdbCandidates = entries.filter { it.tv == requestedSeason && it.tvOff <= episode - 1 }
        val maxTvdbOff = tvdbCandidates.maxOfOrNull { it.tvOff } ?: return null
        val topTvdb = tvdbCandidates.filter { it.tvOff == maxTvdbOff }
        if (topTvdb.size > 1) {
            val ids = topTvdb.mapNotNull { it.al ?: it.kt ?: it.mal }
            runCatching { Log.i("AnimeMap", "ambiguous season=$requestedSeason ep=$episode tvOff=$maxTvdbOff ids=$ids") }
            return null
        }
        return topTvdb.single() to (episode - maxTvdbOff)
    }

    @OptIn(ExperimentalSerializationApi::class)
    internal fun buildCompactIndexFromStream(
        input: InputStream,
        nowMs: Long,
    ): CompactAnimeIndexFile {
        val grouped = HashMap<String, MutableList<CompactAnimeIndexEntry>>()
        input.buffered().use { buffered ->
            val seq = json.decodeToSequence<RawAnimeListEntry>(buffered, DecodeSequenceMode.ARRAY_WRAPPED)
            for (raw in seq) {
                if (!raw.type.equals("TV", ignoreCase = true)) continue
                val tmdbTv = raw.themoviedbId?.tv ?: continue
                val tmdbSeason = raw.season?.tmdb?.takeIf { it >= 1 }
                val tvdbSeason = raw.season?.tvdb?.takeIf { it >= 1 }
                if (tmdbSeason == null && tvdbSeason == null) continue
                if (raw.anilistId == null && raw.kitsuId == null && raw.malId == null) continue

                val offset = raw.episodeOffset?.tmdb?.takeIf { it >= 0 } ?: 0
                val tvdbOffset = raw.episodeOffset?.tvdb?.takeIf { it >= 0 } ?: 0
                val entry = CompactAnimeIndexEntry(
                    s = tmdbSeason ?: 0,
                    tv = tvdbSeason,
                    off = offset,
                    tvOff = tvdbOffset,
                    al = raw.anilistId,
                    kt = raw.kitsuId,
                    mal = raw.malId,
                )
                grouped.getOrPut(tmdbTv.toString()) { mutableListOf() }.add(entry)
            }
        }
        return CompactAnimeIndexFile(v = CURRENT_INDEX_VERSION, updatedAtMs = nowMs, entries = grouped)
    }

    internal suspend fun refreshIfNeeded(
        storageDir: File?,
        clockMs: () -> Long,
        streamFetcher: (String) -> InputStream?,
    ): CompactAnimeIndexFile? {
        val diskFile = storageDir?.let { File(it, INDEX_FILE_NAME) }
        return refreshMutex.withLock {
            val now = clockMs()
            if (lastFailureAtMs != Long.MIN_VALUE && (now - lastFailureAtMs) < FAILURE_RETRY_BACKOFF_MS) {
                return@withLock cachedIndex ?: readIndexFromDisk(diskFile)?.also { cachedIndex = it }
            }
            val latest = cachedIndex ?: readIndexFromDisk(diskFile)?.also { cachedIndex = it }
            if (latest != null && latest.v >= CURRENT_INDEX_VERSION && (now - latest.updatedAtMs) < WEEKLY_REFRESH_MS) {
                return@withLock latest
            }

            val downloaded = withTimeoutOrNull(DOWNLOAD_TIMEOUT_MS) {
                try {
                    var parsed: CompactAnimeIndexFile? = null
                    for (url in ANIME_LIST_URLS) {
                        try {
                            val stream = streamFetcher(url) ?: continue
                            val candidate = buildCompactIndexFromStream(stream, clockMs())
                            if (candidate.entries.isNotEmpty()) {
                                parsed = candidate
                                break
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            runCatching { Log.w(TAG, "AnimeIdMapper refresh failed for $url: ${e.message}") }
                        }
                    }
                    parsed
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    runCatching { Log.w(TAG, "AnimeIdMapper refresh failed: ${e.message}") }
                    null
                }
            }

            if (downloaded != null && downloaded.entries.isNotEmpty()) {
                lastFailureAtMs = Long.MIN_VALUE
                cachedIndex = downloaded
                writeIndexAtomic(diskFile, downloaded)
                downloaded
            } else {
                lastFailureAtMs = clockMs()
                latest
            }
        }
    }

    private fun readIndexFromDisk(file: File?): CompactAnimeIndexFile? {
        if (file == null || !file.isFile) return null
        return runCatching {
            json.decodeFromString<CompactAnimeIndexFile>(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    private fun writeIndexAtomic(file: File?, index: CompactAnimeIndexFile) {
        if (file == null) return
        val parent = file.parentFile ?: return
        runCatching {
            parent.mkdirs()
            val tempFile = File(parent, "$INDEX_FILE_NAME.tmp")
            tempFile.writeText(json.encodeToString(index), Charsets.UTF_8)
            try {
                Files.move(
                    tempFile.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                Files.move(
                    tempFile.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        }
    }

    private fun defaultOpenStream(url: String): InputStream? {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .build()
        val resp = httpClient.newCall(req).execute()
        if (!resp.isSuccessful) {
            resp.close()
            return null
        }
        return resp.body?.byteStream()
    }
}
