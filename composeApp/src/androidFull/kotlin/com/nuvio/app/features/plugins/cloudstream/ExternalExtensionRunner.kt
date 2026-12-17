package com.nuvio.app.features.plugins.cloudstream

import com.nuvio.app.features.plugins.PluginRunProblems
import com.nuvio.app.features.plugins.PluginRunReason
import kotlinx.coroutines.currentCoroutineContext
import android.util.Log
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LiveStreamLoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.metaproviders.TmdbLink
import com.lagradost.cloudstream3.metaproviders.TmdbProvider
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.app
import com.nuvio.app.features.plugins.TestDiagnostics
import com.nuvio.app.features.plugins.computeAbsoluteAnimeEpisode
import com.nuvio.app.features.plugins.extractYearFromTextOrUrl
import com.nuvio.app.features.plugins.isAnimeGenreList
import com.nuvio.app.features.plugins.matchPluginEpisodeIndex
import com.nuvio.app.features.plugins.resolvePluginSeasonEpisode
import com.nuvio.app.features.plugins.stripTrailingYearForMatching
import com.nuvio.app.features.tmdb.TmdbMetadataService
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.plugins.PluginRuntimeResult
import com.nuvio.app.features.plugins.PluginSubtitleResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "ExtExtensionRunner"
private fun logD(msg: String) { runCatching { Log.d(TAG, msg) } }
private fun logW(msg: String) { runCatching { Log.w(TAG, msg) } }
private fun logE(msg: String, tr: Throwable? = null) { runCatching { if (tr != null) Log.e(TAG, msg, tr) else Log.e(TAG, msg) } }
private const val EXECUTION_TIMEOUT_MS = 120_000L
// Below PluginManager's 120 s scraper timeout, which would throw away finished providers.
private const val EXTENSION_BUDGET_MS = 110_000L
private const val MAX_PROVIDERS_AT_ONCE = 4
// Per-provider loadLinks cap. Mega-aggregators (Phisher StreamPlay, Ultima,
// TorraStream) scrape many source sites in parallel and happily burn through
// minutes â€” cap them at 60s and return the partial link set collected so far.
private const val LOADLINKS_TIMEOUT_MS = 60_000L
private const val MIN_TITLE_SIMILARITY = 0.5
private const val MAX_ALT_TITLES = 8

/** A film or live page has one link, which can't be the episode that was asked for. */
internal fun singleLinkFitsRequest(season: Int?, episode: Int?): Boolean = season == null && episode == null

private val JVM_CLASS_NAME = Regex("""L([\w$]+(?:/[\w$]+)+);""")
private val DOTTED_CLASS_NAME = Regex("""[\w$]+(?:[./][\w$]+)+""")

/** Finds the class in messages like: Failed resolution of: Lcom/foo/Bar; */
internal fun missingClassName(message: String?): String? {
    if (message == null) return null
    val name = JVM_CLASS_NAME.find(message)?.groupValues?.get(1)
        ?: DOTTED_CLASS_NAME.find(message)?.value
        ?: return null
    return name.replace('/', '.')
}

/**
 * Executes external DEX extensions by bridging between NuvioTV's TMDB ID-based system
 * and the extensions' text search-based API.
 *
 * Flow: TMDB ID â†’ title lookup â†’ search() â†’ match â†’ load() â†’ loadLinks() â†’ PluginRuntimeResult
 */
object ExternalExtensionRunner {
    suspend fun execute(
        scraperId: String,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?
    ): List<PluginRuntimeResult> = withContext(Dispatchers.IO) {
        ExternalExtensionLoader.ensureExtractorsLoaded(listOf(scraperId))

        val apis = ExternalExtensionLoader.loadExtension(scraperId)
        if (apis.isEmpty()) {
            Log.e(TAG, "No API loaded for scraper: $scraperId")
            coroutineContext[PluginRunProblems]?.note(PluginRunReason.DID_NOT_LOAD)
            return@withContext emptyList()
        }

        runProviders(apis, MAX_PROVIDERS_AT_ONCE, EXTENSION_BUDGET_MS) { api ->
            executeProvider(api, tmdbId, mediaType, season, episode)
        }.distinctBy { it.url }
    }

    private suspend fun executeProvider(
        api: MainAPI,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?
    ): List<PluginRuntimeResult> = try {
        executeInternal(api, tmdbId, mediaType, season, episode)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        noteProblem(e)
        Log.e(TAG, "Extension ${api.name} failed: ${e.javaClass.simpleName}: ${e.message}", e)
        emptyList()
    } catch (e: Error) {
        noteProblem(e)
        val missing = extractMissingClass(e)
        if (missing != null) {
            Log.e(TAG, "Extension ${api.name} MISSING CLASS: $missing", e)
        } else {
            Log.e(TAG, "Extension ${api.name} linkage error: ${e.javaClass.simpleName}: ${e.message}", e)
        }
        emptyList()
    }

    suspend fun executeWithDiagnostics(
        scraperId: String,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
        diagnostics: TestDiagnostics
    ): List<PluginRuntimeResult> = withContext(Dispatchers.IO) {
        ExternalExtensionLoader.ensureExtractorsLoaded(listOf(scraperId), diagnostics)

        diagnostics.addStep("Loading DEX extension...")
        val apis = ExternalExtensionLoader.loadExtensionWithDiagnostics(scraperId, diagnostics)

        if (apis.isEmpty()) {
            diagnostics.addStep("No MainAPI available after load")
            return@withContext emptyList()
        }

        // One at a time so each provider's steps stay together in the test output.
        runProviders(apis, maxAtOnce = 1, EXECUTION_TIMEOUT_MS) { api ->
            diagnostics.addStep("Using MainAPI: ${api.name} (${api.javaClass.simpleName})")
            val isTmdb = api is TmdbProvider
            diagnostics.addStep("Provider type: ${if (isTmdb) "TmdbProvider" else "search-based"}")
            try {
                if (isTmdb) {
                    executeTmdbProviderWithDiagnostics(api, tmdbId, mediaType, season, episode, diagnostics)
                } else {
                    executeSearchBasedWithDiagnostics(api, tmdbId, mediaType, season, episode, diagnostics)
                }
            } catch (e: CancellationException) {
                diagnostics.addStep("TIMEOUT after ${EXECUTION_TIMEOUT_MS}ms")
                throw e
            } catch (e: Error) {
                Log.e(TAG, "Diagnostic ${api.name} error: ${e.javaClass.simpleName}: ${e.message}", e)
                diagnostics.addStep("Runtime error: ${e.javaClass.simpleName}")
                diagnostics.addStep("Detail: ${e.message?.take(300)}")
                emptyList()
            } catch (e: Exception) {
                Log.e(TAG, "Diagnostic ${api.name} exception: ${e.javaClass.simpleName}: ${e.message}", e)
                diagnostics.addStep("Runtime exception: ${e.javaClass.simpleName}: ${e.message?.take(300)}")
                emptyList()
            }
        }.distinctBy { it.url }
    }

    private suspend fun executeTmdbProviderWithDiagnostics(
        api: MainAPI,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
        diagnostics: TestDiagnostics
    ): List<PluginRuntimeResult> {
        val tmdbIdInt = tmdbId.toIntOrNull()
        

        diagnostics.addStep("Fetching TMDB metadata...")
        val enrichment = TmdbMetadataService.fetchPluginEnrichment(tmdbId, mediaType)
        val movieName = enrichment?.localizedTitle
        diagnostics.addStep("TMDB title: ${movieName ?: "(null)"}")

        val imdbId = if (tmdbIdInt != null) TmdbService.tmdbToImdb(tmdbIdInt, mediaType) else null
        diagnostics.addStep("IMDB ID: ${imdbId ?: "(not found)"}")

        val tmdbLink = TmdbLink(
            imdbID = imdbId,
            tmdbID = tmdbIdInt,
            episode = episode,
            season = season,
            movieName = movieName
        )
        val data = tmdbLink.toJson()
        diagnostics.addStep("TmdbLink JSON: ${data.take(120)}")

        diagnostics.addStep("Calling loadLinks()...")
        val links = mutableListOf<ExtractorLink>()
        val subtitles = mutableListOf<SubtitleFile>()

        // Instrument loadExtractor to log each call's result
        data class ExtractorCall(val url: String, var matched: Boolean = false, var linkCount: Int = 0, var error: String? = null)
        val extractorCalls = mutableListOf<ExtractorCall>()

        val success = try {
            api.loadLinks(
                data = data,
                isCasting = false,
                subtitleCallback = { subtitles.add(it) },
                callback = { links.add(it) }
            )
        } catch (e: Throwable) {
            diagnostics.addStep("loadLinks THREW: ${e.javaClass.simpleName}: ${e.message?.take(120)}")
            false
        }

        diagnostics.addStep("loadLinks returned: success=$success, ${links.size} links, ${subtitles.size} subs")

        // Show missing extractor domains
        val missing = ExternalExtractorRegistry.getMissingExtractorDomains()
        if (missing.isNotEmpty()) {
            diagnostics.addStep("Missing extractors: ${missing.take(5).joinToString()}")
        }

        val domainSubtitles = subtitles.toDomainSubtitles(api.name)
        return links.filterValid().map { it.toLocalScraperResult(api.name, domainSubtitles) }
    }

    internal data class ResolvedSearchMetadata(
        val title: String,
        val year: Int?,
        val candidateTitles: List<String>,
        val tmdbAltTitles: List<String> = emptyList(),
        val arabicTitle: String? = null,
        val genres: List<String> = emptyList(),
        val seasonEpisodeCounts: Map<Int, Int> = emptyMap(),
        val isAnimeId: Boolean = false,
        val mappedLocalEpisode: Int? = null,
    )

    internal fun isMappedEpisodeOutOfBounds(localEpisode: Int, episodeCount: Int?): Boolean {
        return episodeCount != null && localEpisode > episodeCount
    }

    internal fun mergeCandidateTitles(
        primary: List<String>,
        secondary: List<String>,
        maxCount: Int = MAX_ALT_TITLES + 2,
    ): List<String> {
        val out = mutableListOf<String>()
        val source = if (primary.any { hasSeasonMarker(it) }) primary else (primary + secondary)
        for (raw in source) {
            val clean = raw.trim().takeIf { it.isNotBlank() } ?: continue
            if (out.none { equalsIgnoreCase(it, clean) }) {
                out.add(clean)
                if (out.size >= maxCount) break
            }
        }
        return out
    }

    internal fun buildProviderMatchCandidates(
        candidateTitles: List<String>,
        tmdbAltTitles: List<String>,
        arabicTitle: String?,
        apiLang: String?,
    ): List<String> {
        val out = candidateTitles.toMutableList()
        if (apiLang.equals("ar", ignoreCase = true) && !arabicTitle.isNullOrBlank()) {
            val cleanArabic = arabicTitle.trim()
            if (out.none { equalsIgnoreCase(it, cleanArabic) }) out.add(cleanArabic)
        }
        for (raw in tmdbAltTitles) {
            val clean = raw.trim().takeIf { it.isNotBlank() } ?: continue
            if (out.none { equalsIgnoreCase(it, clean) }) out.add(clean)
        }
        return out
    }

    internal fun buildProviderSearchAltTitles(
        primaryTitle: String,
        candidateTitles: List<String>,
        tmdbAltTitles: List<String>,
        arabicTitle: String?,
        apiLang: String?,
        triedQueries: Set<String> = emptySet(),
        maxNewTmdbTitles: Int = 2,
    ): List<String> {
        val out = mutableListOf<String>()
        // 1) Preserve ALL existing/old candidateTitles.drop(1) without capping.
        for (raw in candidateTitles.drop(1)) {
            val clean = raw.trim().takeIf { it.isNotBlank() } ?: continue
            if (equalsIgnoreCase(clean, primaryTitle)) continue
            if (triedQueries.any { equalsIgnoreCase(it, clean) }) continue
            if (out.any { equalsIgnoreCase(it, clean) }) continue
            out.add(clean)
        }

        // 2) Append at most maxNewTmdbTitles (2) new TMDB titles: arabicTitle (for "ar" only) then tmdbAltTitles.
        var addedNewTmdb = 0
        val newTmdbPool = buildList {
            if (apiLang.equals("ar", ignoreCase = true) && !arabicTitle.isNullOrBlank()) {
                add(arabicTitle)
            }
            addAll(tmdbAltTitles)
        }
        for (raw in newTmdbPool) {
            if (addedNewTmdb >= maxNewTmdbTitles) break
            val clean = raw.trim().takeIf { it.isNotBlank() } ?: continue
            if (equalsIgnoreCase(clean, primaryTitle)) continue
            if (triedQueries.any { equalsIgnoreCase(it, clean) }) continue
            if (out.any { equalsIgnoreCase(it, clean) }) continue
            out.add(clean)
            addedNewTmdb++
        }
        return out
    }

    internal suspend fun resolveSearchMetadata(
        contentId: String,
        mediaType: String,
        season: Int? = null,
        episode: Int? = null,
        allowAnimeMapping: Boolean = true,
        animeFetcher: suspend (String) -> AnimeEnrichment? = { AnimeEnrichmentService.fetchAnimeEnrichment(it) },
        tmdbFetcher: suspend (String, String) -> com.nuvio.app.features.tmdb.TmdbEnrichment? = { id, type ->
            TmdbMetadataService.fetchPluginEnrichment(id, type)
        },
        tmdbMapper: suspend (String, Int, Int) -> MappedAnimeEpisode? = { id, s, ep ->
            val storageDir = runCatching { com.nuvio.app.features.plugins.PluginStorage.appContext?.filesDir }.getOrNull()
            AnimeIdMapper.resolveForTmdb(tmdbId = id, tmdbSeason = s, episode = ep, storageDir = storageDir)
        },
    ): ResolvedSearchMetadata? {
        if (AnimeEnrichmentService.isAnimeExternalId(contentId)) {
            val anime = animeFetcher(contentId) ?: return null
            return ResolvedSearchMetadata(
                title = anime.primaryTitle,
                year = anime.year,
                candidateTitles = anime.candidateTitles,
                genres = listOf("Anime"),
                isAnimeId = true,
            )
        }
        if (allowAnimeMapping && !mediaType.equals("movie", ignoreCase = true) && season != null && episode != null) {
            val mapped = tmdbMapper(contentId, season, episode)
            if (mapped != null) {
                val anime = animeFetcher(mapped.animeId)
                if (anime != null && !isMappedEpisodeOutOfBounds(mapped.localEpisode, anime.episodeCount)) {
                    val tmdb = tmdbFetcher(contentId, mediaType)
                    val tmdbTitles = listOfNotNull(tmdb?.localizedTitle, tmdb?.originalTitle)
                    return ResolvedSearchMetadata(
                        title = anime.primaryTitle,
                        year = anime.year,
                        candidateTitles = mergeCandidateTitles(anime.candidateTitles, tmdbTitles),
                        tmdbAltTitles = tmdb?.alternativeTitles.orEmpty(),
                        arabicTitle = tmdb?.arabicTitle,
                        genres = listOf("Anime"),
                        isAnimeId = true,
                        mappedLocalEpisode = mapped.localEpisode,
                    )
                }
            }
        }
        val enrichment = tmdbFetcher(contentId, mediaType) ?: return null
        val title = enrichment.localizedTitle ?: return null
        val year = enrichment.releaseInfo?.take(4)?.toIntOrNull()
        val candidateTitles = buildList {
            add(title)
            enrichment.originalTitle
                ?.takeIf { it.isNotBlank() && !equalsIgnoreCase(it, title) }
                ?.let(::add)
        }
        return ResolvedSearchMetadata(
            title = title,
            year = year,
            candidateTitles = candidateTitles,
            tmdbAltTitles = enrichment.alternativeTitles,
            arabicTitle = enrichment.arabicTitle,
            genres = enrichment.genres,
            seasonEpisodeCounts = enrichment.seasonEpisodeCounts,
            isAnimeId = false,
        )
    }

    private suspend fun executeSearchBasedWithDiagnostics(
        api: MainAPI,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
        diagnostics: TestDiagnostics
    ): List<PluginRuntimeResult> {
        val isAnime = AnimeEnrichmentService.isAnimeExternalId(tmdbId)
        diagnostics.addStep(if (isAnime) "Fetching anime metadata..." else "Fetching TMDB metadata...")
        val meta = resolveSearchMetadata(tmdbId, mediaType, season, episode, allowAnimeMapping = true)
        if (meta == null) {
            diagnostics.addStep(if (isAnime) "Anime enrichment FAILED" else "TMDB enrichment FAILED")
            return emptyList()
        }
        val primary = executeSearchBasedWithDiagnosticsMeta(api, tmdbId, mediaType, season, episode, meta, diagnostics)
        if (primary.isNotEmpty() || meta.mappedLocalEpisode == null) {
            return primary
        }
        diagnostics.addStep("Mapped anime path yielded 0 links, retrying with TMDB metadata...")
        val fallbackMeta = resolveSearchMetadata(tmdbId, mediaType, season, episode, allowAnimeMapping = false)
            ?: return emptyList()
        return executeSearchBasedWithDiagnosticsMeta(api, tmdbId, mediaType, season, episode, fallbackMeta, diagnostics)
    }

    private suspend fun executeSearchBasedWithDiagnosticsMeta(
        api: MainAPI,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
        meta: ResolvedSearchMetadata,
        diagnostics: TestDiagnostics,
    ): List<PluginRuntimeResult> {
        val isAnime = meta.isAnimeId

        val title = meta.title
        val year = meta.year
        val (effectiveSeason, effectiveEpisode) = if (meta.mappedLocalEpisode != null) {
            null to meta.mappedLocalEpisode
        } else {
            resolvePluginSeasonEpisode(tmdbId, season, episode)
        }
        diagnostics.addStep("${if (isAnime) "Anime" else "TMDB"}: \"$title\" ($year) [S=$effectiveSeason E=$effectiveEpisode]")

        // Check if search() is actually overridden
        val searchMethod = try {
            api.javaClass.getMethod("search", String::class.java, kotlin.coroutines.Continuation::class.java)
        } catch (_: Exception) { null }
        val declaringClass = searchMethod?.declaringClass?.name ?: "unknown"
        diagnostics.addStep("search() declared in: $declaringClass")

        // Install temporary HTTP logging on the app singleton
        val httpLog = mutableListOf<String>()
        val originalClient = app.baseClient
        val loggingClient = originalClient.newBuilder()
            .addInterceptor { chain ->
                val req = chain.request()
                httpLog.add("â†’ ${req.method} ${req.url}")
                try {
                    val resp = chain.proceed(req)
                    httpLog.add("â† ${resp.code} (${resp.body?.contentLength() ?: "?"} bytes)")
                    resp
                } catch (e: Exception) {
                    httpLog.add("â† FAILED: ${e.javaClass.simpleName}: ${e.message?.take(80)}")
                    throw e
                }
            }
            .build()
        app.baseClient = loggingClient

        diagnostics.addStep("Searching for: \"$title\"")
        var searchResults = try {
            api.search(title, 1)?.items
        } catch (e: Exception) {
            diagnostics.addStep("search() THREW: ${e.javaClass.simpleName}: ${e.message?.take(120)}")
            null
        } catch (e: Error) {
            val missingCls = extractMissingClass(e)
            diagnostics.addStep("search() ERROR: ${missingCls ?: e.message?.take(120)}")
            null
        } finally {
            app.baseClient = originalClient
        }

        // Show HTTP activity
        if (httpLog.isEmpty()) {
            diagnostics.addStep("HTTP: no requests made by search()")
        } else {
            diagnostics.addStep("HTTP: ${httpLog.size / 2} request(s)")
            httpLog.take(6).forEach { diagnostics.addStep("  $it") }
            if (httpLog.size > 6) diagnostics.addStep("  ... and ${httpLog.size - 6} more")
        }

        diagnostics.addStep("Search returned: ${if (searchResults == null) "null" else "${searchResults.size} results"}")

        // Fallback: if title has special characters, try simplified version
        if (searchResults.isNullOrEmpty() && title.contains(Regex("[:\\-\u2013\u2014]"))) {
            val simplified = title.replace(Regex("[:\\-\u2013\u2014]"), " ").replace(Regex("\\s+"), " ").trim()
            diagnostics.addStep("Retrying with: \"$simplified\"")
            searchResults = try {
                api.search(simplified, 1)?.items
            } catch (e: Exception) {
                diagnostics.addStep("search(simplified) THREW: ${e.javaClass.simpleName}: ${e.message?.take(120)}")
                null
            } catch (e: Error) {
                null
            }
            diagnostics.addStep("Retry returned: ${if (searchResults == null) "null" else "${searchResults.size} results"}")
        }

        if (searchResults.isNullOrEmpty()) return emptyList()

        val strictSeasonMarker = meta.isAnimeId || isAnimeGenreList(meta.genres)
        val bestMatch = findBestMatch(searchResults, meta.candidateTitles, year, mediaType, strictSeasonMarker = strictSeasonMarker, targetSeason = effectiveSeason ?: season)
        if (bestMatch == null) {
            diagnostics.addStep("No match above similarity threshold ($MIN_TITLE_SIMILARITY)")
            searchResults.take(3).forEachIndexed { i, r ->
                val sim = calculateSimilarity(r.name, title)
                diagnostics.addStep("  [$i] \"${r.name}\" (sim=${String.format("%.2f", sim)})")
            }
            return emptyList()
        }
        diagnostics.addStep("Best match: \"${bestMatch.name}\" (${bestMatch.url.take(80)})")

        diagnostics.addStep("Loading page...")
        val loadResponse = api.load(bestMatch.url)
        if (loadResponse == null) {
            diagnostics.addStep("load() returned null")
            return emptyList()
        }
        diagnostics.addStep("Loaded: ${loadResponse.javaClass.simpleName}")

        val absEp = when {
            meta.isAnimeId -> effectiveEpisode
            isAnimeGenreList(meta.genres) || loadResponse is AnimeLoadResponse ->
                computeAbsoluteAnimeEpisode(effectiveSeason, effectiveEpisode, meta.seasonEpisodeCounts)
            else -> null
        }
        val data = extractData(loadResponse, mediaType, effectiveSeason, effectiveEpisode, absEp)
        if (data == null) {
            diagnostics.addStep("No episode data for S${effectiveSeason}E${effectiveEpisode}")
            return emptyList()
        }

        diagnostics.addStep("Calling loadLinks()...")
        val links = mutableListOf<ExtractorLink>()
        val subtitles = mutableListOf<SubtitleFile>()

        val success = api.loadLinks(
            data = data,
            isCasting = false,
            subtitleCallback = { subtitles.add(it) },
            callback = { links.add(it) }
        )

        diagnostics.addStep("loadLinks returned: success=$success, ${links.size} links, ${subtitles.size} subs")
        val domainSubtitles = subtitles.toDomainSubtitles(api.name)
        return links.filterValid().map { it.toLocalScraperResult(api.name, domainSubtitles) }
    }

    private fun extractMissingClass(e: Error): String? = missingClassName(e.message)

    private suspend fun executeInternal(
        api: MainAPI,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?
    ): List<PluginRuntimeResult> {
        if (api is TmdbProvider) {
            return executeTmdbProvider(api, tmdbId, mediaType, season, episode)
        }
        return executeSearchBased(api, tmdbId, mediaType, season, episode)
    }

    /**
     * Execute a TmdbProvider extension using the same flow as CloudStream:
     * 1. Construct the JSON that the extension's load() expects
     * 2. Call api.load(json) â†’ extension fetches metadata, constructs its internal LinkData
     * 3. Extract the data string from the LoadResponse
     * 4. Call api.loadLinks(data, ...) â†’ extension resolves streams
     *
     * TmdbProvider extensions (StreamPlay, Ultima, etc.) override load() to accept
     * JSON like {"id":803796,"type":"movie"}, NOT a TMDB URL. They then construct
     * their own internal data classes (LinkData) with fields like "id", "imdbId",
     * "title" etc. that differ from TmdbLink's field names.
     */
    private suspend fun executeTmdbProvider(
        api: MainAPI,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?
    ): List<PluginRuntimeResult> {
        val tmdbIdInt = tmdbId.toIntOrNull()
        val isMovie = mediaType.lowercase() == "movie"
        val type = if (isMovie) "movie" else "tv"

        // Construct the JSON that TmdbProvider extensions expect in load()
        // This matches what their search() returns as URLs
        val loadJson = """{"id":$tmdbIdInt,"type":"$type"}"""

        Log.d(TAG, "TmdbProvider ${api.name}: load($loadJson)")
        val loadResponse = try {
            api.load(loadJson)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            noteProblem(e)
            Log.w(TAG, "TmdbProvider ${api.name} load(json) threw: ${e.javaClass.simpleName}: ${e.message?.take(100)}")
            null
        } catch (e: Error) {
            noteProblem(e)
            val missing = extractMissingClass(e)
            Log.w(TAG, "TmdbProvider ${api.name} load(json) error: ${missing ?: e.message?.take(100)}")
            null
        }

        if (loadResponse != null) {
            Log.d(TAG, "TmdbProvider ${api.name}: loaded ${loadResponse.javaClass.simpleName}")
            val data = extractData(loadResponse, mediaType, season, episode)
            if (data != null) {
                Log.d(TAG, "TmdbProvider ${api.name}: loadLinks data=${data.take(200)}")
                return executeTmdbLoadLinks(api, data)
            }
            Log.w(TAG, "TmdbProvider ${api.name}: no data for S${season}E${episode}")
        }

        // Fallback: try with TMDB URL format (standard TmdbProvider.load())
        val tmdbUrl = if (isMovie) {
            "https://www.themoviedb.org/movie/$tmdbId"
        } else {
            "https://www.themoviedb.org/tv/$tmdbId"
        }
        Log.d(TAG, "TmdbProvider ${api.name}: fallback load($tmdbUrl)")
        val fallbackResponse = try {
            api.load(tmdbUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            noteProblem(e)
            Log.w(TAG, "TmdbProvider ${api.name} fallback load(url) threw: ${e.javaClass.simpleName}: ${e.message?.take(100)}")
            null
        } catch (e: Error) { noteProblem(e); null }

        if (fallbackResponse != null) {
            val data = extractData(fallbackResponse, mediaType, season, episode)
            if (data != null) {
                Log.d(TAG, "TmdbProvider ${api.name}: fallback loadLinks data=${data.take(200)}")
                return executeTmdbLoadLinks(api, data)
            }
        }

        Log.w(TAG, "TmdbProvider ${api.name}: both load() paths failed")
        return emptyList()
    }

    private suspend fun executeTmdbLoadLinks(
        api: MainAPI,
        data: String
    ): List<PluginRuntimeResult> {
        // Use thread-safe list so links collected during loadLinks survive timeout
        val links = java.util.Collections.synchronizedList(mutableListOf<ExtractorLink>())
        val subtitles = java.util.Collections.synchronizedList(mutableListOf<SubtitleFile>())

        // Wrap loadLinks in withTimeoutOrNull so the timeout cancels only this block
        // (returning null locally) rather than propagating cancellation out and
        // discarding the already-collected link set. This is the cancellation-scope
        // trick that lets us return partial results from mega-aggregators.
        val completed = withTimeoutOrNull(linkWaitMs()) {
            try {
                api.loadLinks(
                    data = data,
                    isCasting = false,
                    subtitleCallback = { subtitles.add(it) },
                    callback = { links.add(it) }
                )
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                noteProblem(e)
                Log.w(TAG, "TmdbProvider ${api.name} loadLinks threw: ${e.javaClass.simpleName} (${links.size} links collected)")
                false
            } catch (e: Error) {
                noteProblem(e)
                val missing = extractMissingClass(e)
                Log.w(TAG, "TmdbProvider ${api.name} loadLinks error: ${missing ?: e.message} (${links.size} links collected)")
                false
            }
        }
        if (completed == null) {
            Log.w(TAG, "TmdbProvider ${api.name} loadLinks timed out (${links.size} links collected so far)")
            currentCoroutineContext()[PluginRunProblems]?.note(PluginRunReason.TIMEOUT)
        }

        if (links.isEmpty()) {
            Log.w(TAG, "TmdbProvider ${api.name}: 0 links collected")
            return emptyList()
        }

        Log.d(TAG, "TmdbProvider ${api.name}: ${links.size} links, ${subtitles.size} subs")
        val domainSubtitles = subtitles.toDomainSubtitles(api.name)
        return links.filterValid().map { link -> link.toLocalScraperResult(api.name, domainSubtitles) }
    }

    private suspend fun executeSearchBased(
        api: MainAPI,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?
    ): List<PluginRuntimeResult> {
        val meta = resolveSearchMetadata(tmdbId, mediaType, season, episode, allowAnimeMapping = true)
        if (meta == null) {
            runCatching { Log.e(TAG, "Failed to fetch metadata for $tmdbId") }
            return emptyList()
        }
        val primary = executeSearchBasedWithMetadata(api, tmdbId, mediaType, season, episode, meta)
        if (primary.isNotEmpty() || meta.mappedLocalEpisode == null) {
            return primary
        }
        runCatching { Log.d(TAG, "SearchBased ${api.name}: mapped anime path yielded 0 links, falling back to TMDB for $tmdbId") }
        val fallbackMeta = resolveSearchMetadata(tmdbId, mediaType, season, episode, allowAnimeMapping = false)
            ?: return emptyList()
        return executeSearchBasedWithMetadata(api, tmdbId, mediaType, season, episode, fallbackMeta)
    }

    internal suspend fun executeSearchBasedWithFallback(
        api: MainAPI,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
        metadataResolver: suspend (allowAnimeMapping: Boolean) -> ResolvedSearchMetadata?,
    ): List<PluginRuntimeResult> {
        val meta = metadataResolver(true) ?: return emptyList()
        val primary = executeSearchBasedWithMetadata(api, tmdbId, mediaType, season, episode, meta)
        if (primary.isNotEmpty() || meta.mappedLocalEpisode == null) {
            return primary
        }
        val fallbackMeta = metadataResolver(false) ?: return emptyList()
        return executeSearchBasedWithMetadata(api, tmdbId, mediaType, season, episode, fallbackMeta)
    }

    internal data class SearchFlowResult(
        val searchResults: List<SearchResponse>?,
        val matchSelection: BestMatchSelection?,
        val hostDead: Boolean,
        val unsupported: Boolean,
        val triedQueries: Set<String>,
    )

    internal suspend fun searchWithPrimaryAndAltFallback(
        providerName: String,
        apiLang: String?,
        meta: ResolvedSearchMetadata,
        mediaType: String,
        effectiveSeason: Int?,
        rawSeason: Int?,
        searchFn: suspend (String) -> SearchOutcome,
    ): SearchFlowResult {
        val title = meta.title
        val year = meta.year
        val candidateTitles = meta.candidateTitles
        val triedQueries = mutableSetOf(title)
        var outcome = searchFn(title)
        var searchResults = outcome.items
        var hostDead = outcome.hostUnreachable
        var unsupported = outcome.unsupported

        if (searchResults.isNullOrEmpty() && !hostDead && !unsupported && title.contains(Regex("[:\\-\u2013\u2014]"))) {
            val simplified = title.replace(Regex("[:\\-\u2013\u2014]"), " ").replace(Regex("\\s+"), " ").trim()
            logD("SearchBased $providerName: retrying with simplified \"$simplified\"")
            triedQueries.add(simplified)
            outcome = searchFn(simplified)
            searchResults = outcome.items
            if (outcome.hostUnreachable) hostDead = true
            if (outcome.unsupported) unsupported = true
        }

        val matchCandidates = buildProviderMatchCandidates(
            candidateTitles = candidateTitles,
            tmdbAltTitles = meta.tmdbAltTitles,
            arabicTitle = meta.arabicTitle,
            apiLang = apiLang,
        )
        val strictSeasonMarker = meta.isAnimeId || isAnimeGenreList(meta.genres)
        val allowSeasonlessFallback = meta.isAnimeId && meta.mappedLocalEpisode != null
        var matchSelection = if (!searchResults.isNullOrEmpty()) {
            findBestMatchWithFallback(
                searchResults,
                matchCandidates,
                year,
                mediaType,
                strictSeasonMarker = strictSeasonMarker,
                targetSeason = effectiveSeason ?: rawSeason,
                allowSeasonlessFallback = allowSeasonlessFallback,
            )
        } else {
            null
        }

        // Alt-title fallback: only when searching with the primary title produced no match
        // (empty results or no candidate matched). Preserves all old candidateTitles.drop(1)
        // and caps new TMDB titles at 2 per provider.
        if ((searchResults.isNullOrEmpty() || matchSelection == null) && !hostDead && !unsupported) {
            val alts = buildProviderSearchAltTitles(
                primaryTitle = title,
                candidateTitles = candidateTitles,
                tmdbAltTitles = meta.tmdbAltTitles,
                arabicTitle = meta.arabicTitle,
                apiLang = apiLang,
                triedQueries = triedQueries,
                maxNewTmdbTitles = 2,
            )
            if (alts.isNotEmpty()) {
                triedQueries.addAll(alts)
                logD("SearchBased $providerName: trying ${alts.size} alt titles in parallel")
                val altOutcomes = coroutineScope {
                    alts.map { alt -> async { alt to searchFn(alt) } }.awaitAll()
                }
                altOutcomes.firstOrNull { it.second.hostUnreachable }?.let { hostDead = true }
                altOutcomes.firstOrNull { it.second.unsupported }?.let { unsupported = true }
                if (!hostDead && !unsupported) {
                    for ((alt, o) in altOutcomes) {
                        val items = o.items
                        if (items.isNullOrEmpty()) continue
                        val altMatch = findBestMatchWithFallback(
                            items,
                            matchCandidates,
                            year,
                            mediaType,
                            strictSeasonMarker = strictSeasonMarker,
                            targetSeason = effectiveSeason ?: rawSeason,
                            allowSeasonlessFallback = allowSeasonlessFallback,
                        )
                        if (altMatch != null) {
                            logD("SearchBased $providerName: alt title \"$alt\" matched \"${altMatch.response.name}\"")
                            searchResults = items
                            matchSelection = altMatch
                            break
                        }
                    }
                }
            }
        }

        return SearchFlowResult(
            searchResults = searchResults,
            matchSelection = matchSelection,
            hostDead = hostDead,
            unsupported = unsupported,
            triedQueries = triedQueries,
        )
    }

    private suspend fun executeSearchBasedWithMetadata(
        api: MainAPI,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
        meta: ResolvedSearchMetadata,
    ): List<PluginRuntimeResult> {

        val title = meta.title
        val year = meta.year
        val (effectiveSeason, effectiveEpisode) = if (meta.mappedLocalEpisode != null) {
            null to meta.mappedLocalEpisode
        } else {
            resolvePluginSeasonEpisode(tmdbId, season, episode)
        }
        val candidateTitles = meta.candidateTitles

        logD("SearchBased ${api.name}: searching for \"$title\" (${candidateTitles.size} candidates)")

        val flow = searchWithPrimaryAndAltFallback(
            providerName = api.name,
            apiLang = api.lang,
            meta = meta,
            mediaType = mediaType,
            effectiveSeason = effectiveSeason,
            rawSeason = season,
            searchFn = { q -> trySearch(api, q) },
        )
        var searchResults = flow.searchResults
        var hostDead = flow.hostDead
        var unsupported = flow.unsupported
        val triedQueries = flow.triedQueries
        var matchSelection = flow.matchSelection

        val matchCandidates = buildProviderMatchCandidates(
            candidateTitles = candidateTitles,
            tmdbAltTitles = meta.tmdbAltTitles,
            arabicTitle = meta.arabicTitle,
            apiLang = api.lang,
        )
        val strictSeasonMarker = meta.isAnimeId || isAnimeGenreList(meta.genres)
        val allowSeasonlessFallback = meta.isAnimeId && meta.mappedLocalEpisode != null

        if (allowSeasonlessFallback && !hostDead && !unsupported && (searchResults.isNullOrEmpty() || matchSelection == null)) {
            val retryQueries = baseTitleRetryQueries(title, matchCandidates, triedQueries)
            if (retryQueries.isNotEmpty()) {
                val retryOutcomes = coroutineScope {
                    retryQueries.map { q -> async { q to trySearch(api, q) } }.awaitAll()
                }
                retryOutcomes.firstOrNull { it.second.hostUnreachable }?.let { hostDead = true }
                retryOutcomes.firstOrNull { it.second.unsupported }?.let { unsupported = true }
                if (!hostDead && !unsupported) {
                    retryOutcomes.firstOrNull { !it.second.items.isNullOrEmpty() }?.let { (q, o) ->
                        runCatching { Log.i("AnimeMap", "base_retry provider=${api.name} req=$tmdbId query=\"$q\" results=${o.items?.size ?: 0}") }
                        searchResults = o.items
                        matchSelection = findBestMatchWithFallback(
                            o.items.orEmpty(),
                            matchCandidates,
                            year,
                            mediaType,
                            strictSeasonMarker = strictSeasonMarker,
                            targetSeason = effectiveSeason ?: season,
                            allowSeasonlessFallback = true,
                        )
                    }
                }
            }
        }

        if (searchResults.isNullOrEmpty()) {
            when {
                hostDead -> logW("SearchBased ${api.name}: host unreachable, skipping (primary=\"$title\")")
                unsupported -> logW("SearchBased ${api.name}: search() unsupported, skipping (primary=\"$title\")")
                else -> logW("SearchBased ${api.name}: 0 search results for any of ${candidateTitles.size} titles (primary=\"$title\")")
            }
            return emptyList()
        }
        logD("SearchBased ${api.name}: ${searchResults.size} results")

        if (matchSelection == null) {
            logD("No suitable match in ${api.name} results for: $title ($year) [candidates=${candidateTitles.size}]")
            searchResults.take(5).forEachIndexed { i, r ->
                val sim = candidateTitles.maxOf { calculateSimilarity(r.name, it) }
                logD("  [$i] \"${r.name}\" (sim=${String.format("%.2f", sim)}, type=${r.type})")
            }
            return emptyList()
        }
        val bestMatch = matchSelection.response
        logD("Best match from ${api.name}: ${bestMatch.name} (${bestMatch.url})")

        val loadResponse = try {
            api.load(bestMatch.url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            noteProblem(e)
            Log.e(TAG, "SearchBased ${api.name} load() threw: ${e.javaClass.simpleName}: ${e.message}", e)
            null
        } catch (e: Error) {
            noteProblem(e)
            val missing = extractMissingClass(e)
            Log.e(TAG, "SearchBased ${api.name} load() error: ${missing ?: e.message}", e)
            null
        }
        if (loadResponse == null) {
            Log.w(TAG, "SearchBased ${api.name}: load(${bestMatch.url}) returned null")
            return emptyList()
        }
        logD("SearchBased ${api.name}: loaded ${loadResponse.javaClass.simpleName}")

        val absEp = when {
            meta.isAnimeId -> effectiveEpisode
            isAnimeGenreList(meta.genres) || loadResponse is AnimeLoadResponse ->
                computeAbsoluteAnimeEpisode(effectiveSeason, effectiveEpisode, meta.seasonEpisodeCounts)
            else -> null
        }
        val data = if (matchSelection.isSeasonlessFallback) {
            extractSeasonlessFallbackData(
                response = loadResponse,
                candidateTitles = candidateTitles,
                episode = effectiveEpisode,
                fallbackSeason = season,
            )
        } else {
            extractData(loadResponse, mediaType, effectiveSeason, effectiveEpisode, absEp)
        }
        if (data == null) {
            val epSample = when (loadResponse) {
                is TvSeriesLoadResponse -> loadResponse.episodes.take(3).joinToString { "S${it.season}E${it.episode}" }
                is AnimeLoadResponse -> loadResponse.episodes.values.flatten().take(3).joinToString { "S${it.season}E${it.episode}" }
                else -> ""
            }
            Log.d(TAG, "No data extracted from ${api.name} for S${effectiveSeason}E${effectiveEpisode} (abs=$absEp, genres=${meta.genres}, sample=[$epSample])")
            return emptyList()
        }

        val links = java.util.Collections.synchronizedList(mutableListOf<ExtractorLink>())
        val subtitles = java.util.Collections.synchronizedList(mutableListOf<SubtitleFile>())

        val success = withTimeoutOrNull(linkWaitMs()) {
            try {
                api.loadLinks(
                    data = data,
                    isCasting = false,
                    subtitleCallback = { subtitles.add(it) },
                    callback = { links.add(it) }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                noteProblem(e)
                logE("SearchBased ${api.name} loadLinks threw: ${e.javaClass.simpleName}: ${e.message}", e)
                false
            } catch (e: Error) {
                noteProblem(e)
                val missing = extractMissingClass(e)
                logE("SearchBased ${api.name} loadLinks error: ${missing ?: e.message}", e)
                false
            }
        }
        if (success == null) {
            logW("SearchBased ${api.name} loadLinks timed out (${links.size} links collected so far)")
            currentCoroutineContext()[PluginRunProblems]?.note(PluginRunReason.TIMEOUT)
        }

        if (success != true && links.isEmpty()) {
            logW("SearchBased ${api.name}: loadLinks returned false/null, 0 links")
            return emptyList()
        }

        logD("SearchBased ${api.name}: ${links.size} links, ${subtitles.size} subs")
        val domainSubtitles = subtitles.toDomainSubtitles(api.name)
        return links.filterValid().map { link -> link.toLocalScraperResult(api.name, domainSubtitles) }
    }

    /** Extract year from SearchResponse concrete types, falling back to title/URL year. */
    private fun getSearchResponseYear(result: SearchResponse): Int? {
        val explicit = when (result) {
            is MovieSearchResponse -> result.year
            is TvSeriesSearchResponse -> result.year
            is AnimeSearchResponse -> result.year
            else -> null
        }
        return explicit ?: extractYearFromTextOrUrl(result.name, result.url)
    }

    internal data class BestMatchSelection(
        val response: SearchResponse,
        val isSeasonlessFallback: Boolean = false,
    )

    internal fun baseTitleRetryQueries(
        title: String,
        candidateTitles: List<String>,
        alreadyTried: Set<String>,
    ): List<String> {
        val out = mutableListOf<String>()
        for (raw in listOf(title) + candidateTitles) {
            val base = stripSeasonMarkersForAnime(raw).trim()
            if (base.isEmpty()) continue
            if (alreadyTried.any { equalsIgnoreCase(it, base) }) continue
            if (out.any { equalsIgnoreCase(it, base) }) continue
            out.add(base)
            if (out.size >= 3) break
        }
        return out
    }

    internal fun findBestMatchWithFallback(
        results: List<SearchResponse>,
        candidateTitles: List<String>,
        targetYear: Int?,
        mediaType: String,
        strictSeasonMarker: Boolean = false,
        targetSeason: Int? = null,
        allowSeasonlessFallback: Boolean = false,
    ): BestMatchSelection? {
        findBestMatch(
            results = results,
            candidateTitles = candidateTitles,
            targetYear = targetYear,
            mediaType = mediaType,
            strictSeasonMarker = strictSeasonMarker,
            targetSeason = targetSeason,
        )?.let { return BestMatchSelection(it, isSeasonlessFallback = false) }

        val isMovie = mediaType.lowercase() == "movie"
        if (isMovie || !strictSeasonMarker || !allowSeasonlessFallback || candidateTitles.isEmpty()) return null

        val movieTypes = setOf(TvType.Movie, TvType.AnimeMovie, TvType.Documentary)
        val tvTypes = setOf(TvType.TvSeries, TvType.Anime, TvType.OVA, TvType.Cartoon, TvType.AsianDrama)
        val targetHasEpisodeMarker = candidateTitles.any { hasEpisodeMarker(it) }

        return results
            .mapNotNull { result ->
                if (hasSeasonMarker(result.name)) return@mapNotNull null
                if (!targetHasEpisodeMarker && hasEpisodeMarker(result.name)) return@mapNotNull null
                val resultType = result.type
                if (resultType != null && (resultType in movieTypes || resultType !in tvTypes)) {
                    return@mapNotNull null
                }

                val effectiveResultName = stripSeasonMarkersForAnime(stripAnimeResultWrapperWords(result.name))
                val normalizedResultName = stripTrailingYearForMatching(effectiveResultName)
                val titleSimilarity = candidateTitles.maxOf { candidate ->
                    val effectiveCandidate = stripSeasonMarkersForAnime(candidate)
                    val normalizedCandidate = stripTrailingYearForMatching(effectiveCandidate)
                    maxOf(
                        calculateSimilarity(effectiveResultName, effectiveCandidate),
                        calculateSimilarity(normalizedResultName, normalizedCandidate),
                    )
                }
                if (titleSimilarity < 0.9) return@mapNotNull null

                val typeBonus = if (resultType != null && resultType in tvTypes) 0.05 else 0.0
                result to (titleSimilarity + typeBonus)
            }
            .maxByOrNull { it.second }
            ?.first
            ?.let { BestMatchSelection(it, isSeasonlessFallback = true) }
    }

    internal fun resolveAnimeSeasonFromCandidates(
        candidateTitles: List<String>,
        fallbackSeason: Int? = null,
    ): Int = candidateTitles.firstNotNullOfOrNull { extractSeasonNumber(it) } ?: fallbackSeason ?: 1

    internal fun extractSeasonlessFallbackData(
        response: LoadResponse,
        candidateTitles: List<String>,
        episode: Int?,
        fallbackSeason: Int? = null,
    ): String? {
        if (episode == null) return null
        val requiredSeason = resolveAnimeSeasonFromCandidates(candidateTitles, fallbackSeason)
        val episodes = when (response) {
            is TvSeriesLoadResponse -> response.episodes
            is AnimeLoadResponse -> response.episodes.values.flatten()
            else -> return null
        }
        return episodes.firstOrNull { it.season == requiredSeason && it.episode == episode }?.data
    }

    internal fun findBestMatch(
        results: List<SearchResponse>,
        candidateTitles: List<String>,
        targetYear: Int?,
        mediaType: String,
        strictSeasonMarker: Boolean = false,
        targetSeason: Int? = null,
    ): SearchResponse? {
        val isMovie = mediaType.lowercase() == "movie"
        val movieTypes = setOf(TvType.Movie, TvType.AnimeMovie, TvType.Documentary)
        val tvTypes = setOf(TvType.TvSeries, TvType.Anime, TvType.OVA, TvType.Cartoon, TvType.AsianDrama)
        // Catch-all TV types: niche providers (anime/dorama/donghua sites) may list
        // any result as Anime/AsianDrama/OVA, giving a free type-match against any
        // TV target. Require near-exact title for these to prevent false positives
        // like MundoDonghua matching "The Invincible" for the "Invincible" series.
        val catchAllTvTypes = setOf(TvType.Anime, TvType.OVA, TvType.AsianDrama)
        val targetHasEpisodeMarker = candidateTitles.any { hasEpisodeMarker(it) }
        val candidateHasSeasonMarker = candidateTitles.any { hasSeasonMarker(it) }
        val candidateSeasonNumber = candidateTitles.firstNotNullOfOrNull { extractSeasonNumber(it) }
            ?: targetSeason
            ?: 1

        return results
            .mapNotNull { result ->
                if (!targetHasEpisodeMarker && hasEpisodeMarker(result.name)) {
                    return@mapNotNull null
                }
                val resultType = result.type
                val resultYear = getSearchResponseYear(result)
                val useAnimeSeasonNorm = !isMovie && strictSeasonMarker
                val effectiveResultName = if (useAnimeSeasonNorm) {
                    stripSeasonMarkersForAnime(stripAnimeResultWrapperWords(result.name))
                } else {
                    result.name
                }
                val normalizedResultName = stripTrailingYearForMatching(effectiveResultName)
                val titleSimilarity = candidateTitles.maxOf { candidate ->
                    val effectiveCandidate = if (useAnimeSeasonNorm) stripSeasonMarkersForAnime(candidate) else candidate
                    val normalizedCandidate = stripTrailingYearForMatching(effectiveCandidate)
                    maxOf(
                        calculateSimilarity(effectiveResultName, effectiveCandidate),
                        calculateSimilarity(normalizedResultName, normalizedCandidate)
                    )
                }
                val isExactTitle = titleSimilarity >= 0.95

                // Type check: hard reject only when title is NOT near-exact. Latam/es
                // providers often mis-classify TV series as Movie; an exact title match
                // is strong enough to override that. But a fuzzy title match ("Atom Eve"
                // for "Invincible", "Hardy Boys" for "The Boys") must have matching type.
                if (resultType != null && !isExactTitle) {
                    val typeOk = if (isMovie) resultType in movieTypes else resultType in tvTypes
                    if (!typeOk) return@mapNotNull null
                }
                // Catch-all TV types need stronger title evidence.
                if (!isMovie && resultType in catchAllTvTypes && titleSimilarity < 0.9) {
                    return@mapNotNull null
                }
                // In anime context, normalize season markers on both sides (0.9 base title threshold)
                // and compare extracted season numbers (missing marker defaults to 1).
                val resultHasSeasonMarker = hasSeasonMarker(result.name)
                if (!isMovie && strictSeasonMarker && (candidateHasSeasonMarker || resultHasSeasonMarker)) {
                    val resultSeasonNumber = extractSeasonNumber(result.name) ?: 1
                    if (titleSimilarity < 0.9 || resultSeasonNumber != candidateSeasonNumber) {
                        return@mapNotNull null
                    }
                }
                // For non-anime series with known targetSeason, reject explicit mismatched season numbers;
                // results with no explicit season marker remain unchanged.
                if (!isMovie && !strictSeasonMarker && targetSeason != null) {
                    val explicitResultSeason = extractSeasonNumber(result.name)
                    if (explicitResultSeason != null && explicitResultSeason != targetSeason) {
                        return@mapNotNull null
                    }
                }
                // Year check: hard reject when both years known and differ by >1.
                if (targetYear != null && resultYear != null &&
                    kotlin.math.abs(targetYear - resultYear) > 1) {
                    return@mapNotNull null
                }

                val yearBonus = if (targetYear != null && resultYear == targetYear) 0.15 else 0.0
                val typeBonus = when {
                    resultType == null -> 0.0
                    isMovie && resultType in movieTypes -> 0.05
                    !isMovie && resultType in tvTypes -> 0.05
                    else -> 0.0 // type mismatch but exact title â€” neutral, don't boost
                }
                val score = titleSimilarity + yearBonus + typeBonus
                val titleEvidence = titleSimilarity >= MIN_TITLE_SIMILARITY ||
                    candidateTitles.any { titleContainedWholeWords(result.name, it) }
                if (!titleEvidence) return@mapNotNull null
                result to score
            }
            .filter { it.second >= MIN_TITLE_SIMILARITY }
            .maxByOrNull { it.second }
            ?.first
    }

    internal data class SearchOutcome(
        val items: List<SearchResponse>?,
        val hostUnreachable: Boolean = false,
        val unsupported: Boolean = false // provider didn't implement search()
    )

    private suspend fun trySearch(api: MainAPI, query: String): SearchOutcome = try {
        SearchOutcome(api.search(query, 1)?.items)
    } catch (e: java.net.UnknownHostException) {
        noteProblem(e)
        Log.e(TAG, "SearchBased ${api.name} search(\"$query\") DNS fail: ${e.message}")
        SearchOutcome(null, hostUnreachable = true)
    } catch (e: NotImplementedError) {
        // Provider (e.g. live-sports scrapers) doesn't override search(); retries
        // with alt titles will all throw the same. Short-circuit.
        Log.e(TAG, "SearchBased ${api.name}: search() not implemented; skipping provider")
        SearchOutcome(null, unsupported = true)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        noteProblem(e)
        Log.e(TAG, "SearchBased ${api.name} search(\"$query\") threw: ${e.javaClass.simpleName}: ${e.message}", e)
        SearchOutcome(null)
    } catch (e: Error) {
        noteProblem(e)
        val missing = extractMissingClass(e)
        Log.e(TAG, "SearchBased ${api.name} search(\"$query\") error: ${missing ?: e.message}", e)
        SearchOutcome(null)
    }

    private suspend fun linkWaitMs(): Long =
        currentCoroutineContext()[PluginRunProblems]?.linkWaitMs(LOADLINKS_TIMEOUT_MS) ?: LOADLINKS_TIMEOUT_MS

    private suspend fun noteProblem(error: Throwable) {
        currentCoroutineContext()[PluginRunProblems]?.noteFailure(error)
    }

    private fun equalsIgnoreCase(a: String, b: String): Boolean = a.equals(b, ignoreCase = true)

    /**
     * Returns true if the title is predominantly Latin-script (ASCII + Latin-1 +
     * Latin Extended). Filters out TMDB alternative titles in Cyrillic, CJK, Arabic,
     * Hebrew, Thai, Greek, Georgian, Korean, etc. â€” which waste search requests on
     * providers that index Latin-script titles only (most storm-ext / latam sites).
     */
    private fun isLatinScript(s: String): Boolean {
        val letters = s.filter(Char::isLetter)
        if (letters.isEmpty()) return true
        val latinCount = letters.count { c ->
            when (Character.UnicodeBlock.of(c)) {
                Character.UnicodeBlock.BASIC_LATIN,
                Character.UnicodeBlock.LATIN_1_SUPPLEMENT,
                Character.UnicodeBlock.LATIN_EXTENDED_A,
                Character.UnicodeBlock.LATIN_EXTENDED_B,
                Character.UnicodeBlock.LATIN_EXTENDED_ADDITIONAL -> true
                else -> false
            }
        }
        return latinCount.toDouble() / letters.length >= 0.7
    }

    private fun extractData(
        response: LoadResponse,
        mediaType: String,
        season: Int?,
        episode: Int?,
        absoluteAnimeEpisode: Int? = null
    ): String? = when (response) {
        is MovieLoadResponse -> response.dataUrl.takeIf { singleLinkFitsRequest(season, episode) }
        is LiveStreamLoadResponse -> response.dataUrl.takeIf { singleLinkFitsRequest(season, episode) }
        is TvSeriesLoadResponse -> {
            findEpisode(response.episodes, season, episode, absoluteAnimeEpisode)?.data
        }
        is AnimeLoadResponse -> {
            val allEpisodes = response.episodes.values.flatten()
            findEpisode(allEpisodes, season, episode, absoluteAnimeEpisode)?.data
        }
        else -> null
    }

    private fun findEpisode(
        episodes: List<Episode>,
        season: Int?,
        episode: Int?,
        absoluteAnimeEpisode: Int? = null
    ): Episode? {
        val index = matchPluginEpisodeIndex(
            entries = episodes.map { it.season to it.episode },
            season = season,
            episode = episode,
            absoluteAnimeEpisode = absoluteAnimeEpisode
        ) ?: return null
        return episodes.getOrNull(index)
    }

    /** Filter out broken ExtractorLinks (invalid URLs, error strings, etc.) */
    private fun List<ExtractorLink>.filterValid(): List<ExtractorLink> {
        return filter { link ->
            val url = link.url
            when {
                url.isBlank() -> false
                url == "error" || url == "null" -> false
                !url.startsWith("http://") && !url.startsWith("https://") -> false
                else -> true
            }.also { valid ->
                if (!valid) Log.w(TAG, "Filtered invalid link: source=${link.source}, url=${url.take(60)}")
            }
        }
    }

    private fun List<SubtitleFile>.toDomainSubtitles(addonName: String): List<PluginSubtitleResult> {
        return this.mapNotNull { file ->
            val subUrl = file.url.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val lang = file.lang.takeIf { it.isNotBlank() } ?: "Unknown"
            val fileHeaders = runCatching {
                val prop = file.javaClass.methods.find { it.name == "getHeaders" }
                @Suppress("UNCHECKED_CAST")
                prop?.invoke(file) as? Map<String, String>
            }.getOrNull()?.ifEmpty { null }

            PluginSubtitleResult(
                url = subUrl,
                language = lang,
                name = addonName,
                headers = fileHeaders
            )
        }
    }

    private fun ExtractorLink.toLocalScraperResult(
        providerName: String,
        subtitles: List<PluginSubtitleResult> = emptyList()
    ): PluginRuntimeResult {
        val qualityStr = Qualities.getStringByInt(quality).ifEmpty { null }
            ?: inferQualityFromMetadata(name, source, url)
        val streamType = when (type) {
            ExtractorLinkType.M3U8 -> "hls"
            ExtractorLinkType.DASH -> "dash"
            else -> null
        }
        val allHeaders = buildMap {
            putAll(headers)
            if (referer.isNotBlank()) put("Referer", referer)
        }

        return PluginRuntimeResult(
            title = name,
            name = source,
            url = url,
            quality = qualityStr,
            type = streamType,
            headers = allHeaders.ifEmpty { null },
            provider = providerName,
            subtitles = subtitles.ifEmpty { null }
        )
    }
}

private val QUALITY_HINT_REGEX = Regex(
    "(?<![a-z0-9])(2160p|4k|1440p|1080p|720p|480p|360p|240p)(?![a-z0-9])",
    RegexOption.IGNORE_CASE,
)

internal fun inferQualityFromMetadata(name: String, source: String, url: String): String? {
    val text = "$name $source $url"
    return QUALITY_HINT_REGEX.findAll(text)
        .mapNotNull { match ->
            when (match.groupValues[1].lowercase()) {
                "2160p", "4k" -> 2160 to "4K"
                "1440p" -> 1440 to "1440p"
                "1080p" -> 1080 to "1080p"
                "720p" -> 720 to "720p"
                "480p" -> 480 to "480p"
                "360p" -> 360 to "360p"
                "240p" -> 240 to "240p"
                else -> null
            }
        }
        .maxByOrNull { it.first }
        ?.second
}




