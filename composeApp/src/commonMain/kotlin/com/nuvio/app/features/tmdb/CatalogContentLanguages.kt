package com.nuvio.app.features.tmdb

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.touchlab.kermit.Logger
import com.nuvio.app.core.cache.BoundedCache
import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.home.MetaPreview
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import com.nuvio.app.features.downloads.DownloadsClock
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Nuvio Plus: content languages for titles that come from add-ons (home rows, catalogs, search,
 * library, recommendations). Add-ons send their own names and posters; when the user has chosen
 * content languages, each card shown on screen asks TMDB once for that title (one request: details
 * with translations and images) and shows the chosen title, poster, backdrop and logo.
 *
 * - Nothing changes, and nothing is requested, while every choice is Automatic.
 * - Only titles with an id TMDB can match exactly (IMDb `tt…` or TMDB ids) are changed; anime or
 *   other ids keep the add-on's data, so no title is ever matched by name.
 * - Only visible cards are looked up, at most four at once. Successful localized metadata is
 *   cached in memory and in bounded device-local storage; failed refreshes retain old data.
 * - A missing translation keeps the add-on's own text or image; nothing is invented.
 */
internal object CatalogContentLanguages {
    private val log = Logger.withTag("CatalogContentLanguages")
    private val json = Json { ignoreUnknownKeys = true }
    private class Requests {
        val profileId = ProfileRepository.activeProfileId
        val results = BoundedCache<String, CachedValue>(CACHE_SIZE)
        val combinedDetails = TmdbCombinedDetailsCache()
        val diskLock = Mutex()
        @kotlin.concurrent.Volatile
        var diskLoaded = false
        val disk = LinkedHashMap<String, CachedValue>()
        var writeScheduled = false
        val retryAfter = BoundedCache<String, kotlin.time.TimeMark>(CACHE_SIZE)
        val pending = mutableMapOf<String, Pending>()
    }

    private class Pending(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val lock = SynchronizedObject()
    private var requests = Requests()
    private val revision = androidx.compose.runtime.mutableLongStateOf(0L)
    val generation: Long get() = revision.longValue
    private val permits = Semaphore(CONCURRENT_REQUESTS)
    private val storageScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Serializable
    private data class CachedValue(val value: Localized, val fetchedAt: Long)

    @Serializable
    data class Localized(
        val title: String? = null,
        val description: String? = null,
        val poster: String? = null,
        val backdrop: String? = null,
        val logo: String? = null,
    )

    private fun Localized.withMissingFrom(previous: Localized?): Localized = copy(
        title = title ?: previous?.title,
        description = description ?: previous?.description,
        poster = poster ?: previous?.poster,
        backdrop = backdrop ?: previous?.backdrop,
        logo = logo ?: previous?.logo,
    )

    private val nothing = Localized()

    fun clear() {
        synchronized(lock) {
            prefetchJob?.cancel()
            prefetchJob = null
            requests = Requests()
            revision.longValue++
        }
        warmUp()
    }

    /**
     * Nuvio Plus: reads the saved results of this profile in the background right away, so cards
     * seen before show their chosen languages from their first frame instead of a placeholder.
     */
    fun warmUp() {
        val batch = synchronized(lock) { requests }
        if (batch.diskLoaded) return
        storageScope.launch { runCatching { ensureDisk(batch) } }
    }

    private var prefetchJob: kotlinx.coroutines.Job? = null

    /**
     * Nuvio Plus: looks up the first cards of each row as soon as the rows arrive, before they are
     * scrolled into view; rows are taken in turn so the top of every row is ready first. Cards on
     * screen share the same requests (no duplicates) and are never held back by this.
     */
    fun prefetch(rows: List<List<MetaPreview>>) {
        val settings = TmdbSettingsRepository.snapshot()
        val wanted = buildList {
            for (index in 0 until PREFETCH_PER_ROW) rows.forEach { row -> row.getOrNull(index)?.let(::add) }
        }.filter { cacheKey(it, settings) != null }.distinctBy { cacheKey(it, settings) }
        if (wanted.isEmpty()) return
        synchronized(lock) {
            prefetchJob?.cancel()
            prefetchJob = storageScope.launch {
                val batch = synchronized(lock) { requests }
                ensureDisk(batch)
                val queue = kotlinx.coroutines.channels.Channel<MetaPreview>(kotlinx.coroutines.channels.Channel.UNLIMITED)
                wanted.forEach { queue.trySend(it) }
                queue.close()
                List(PREFETCH_WORKERS) {
                    launch {
                        for (item in queue) {
                            if (synchronized(lock) { requests !== batch }) return@launch
                            runCatching { localize(item, settings, persistent = true) }
                        }
                    }
                }.forEach { it.join() }
            }
        }
    }

    fun cached(item: MetaPreview, settings: TmdbSettings): MetaPreview? =
        cacheKey(item, settings)?.let { key -> synchronized(lock) { requests.results[key] } }
            ?.let { item.withLocalized(it.value, settings.contentLanguages) }

    private fun isFresh(value: CachedValue): Boolean =
        (DownloadsClock.nowEpochMs() - value.fetchedAt) in 0L..CACHE_AGE_MS

    private suspend fun ensureDisk(batch: Requests) = batch.diskLock.withLock {
        if (batch.diskLoaded) return@withLock
        val stored = withContext(Dispatchers.Default) {
            runCatching {
                TmdbSettingsStorage.loadCardLanguageCache(batch.profileId)
                    ?.takeIf { it.length <= MAX_CACHE_CHARS }
                    ?.let { json.decodeFromString<Map<String, CachedValue>>(it) }
            }.getOrNull()
        }.orEmpty()
        synchronized(lock) {
            if (requests === batch) {
                stored.entries.toList().takeLast(CACHE_SIZE).forEach { (key, value) ->
                    batch.disk[key] = value
                    if (batch.results[key] == null) batch.results[key] = value
                }
            }
        }
        batch.diskLoaded = true
    }

    private fun rememberOnDisk(batch: Requests, key: String, entry: CachedValue) {
        synchronized(lock) {
            if (requests !== batch || ProfileRepository.activeProfileId != batch.profileId) return
            if (batch.disk[key] == entry) return
            batch.disk.remove(key)
            batch.disk[key] = entry
            while (batch.disk.size > CACHE_SIZE) batch.disk.remove(batch.disk.keys.first())
            if (batch.writeScheduled) return
            batch.writeScheduled = true
        }
        // Coalesce nearby card responses; never perform storage serialization on the UI thread.
        storageScope.launch {
            delay(750)
            batch.diskLock.withLock {
                val snapshot = synchronized(lock) {
                    batch.writeScheduled = false
                    if (requests !== batch || ProfileRepository.activeProfileId != batch.profileId) null
                    else LinkedHashMap(batch.disk)
                } ?: return@withLock
                // Bound storage without holding the shared lookup lock during encoding.
                var encoded = json.encodeToString(snapshot)
                while (encoded.length > MAX_CACHE_CHARS && snapshot.isNotEmpty()) {
                    snapshot.remove(snapshot.keys.first())
                    encoded = json.encodeToString(snapshot)
                }
                synchronized(lock) {
                    if (requests === batch && ProfileRepository.activeProfileId == batch.profileId) {
                        runCatching { TmdbSettingsStorage.saveCardLanguageCache(batch.profileId, encoded) }
                    }
                }
            }
        }
    }

    suspend fun stored(item: MetaPreview, settings: TmdbSettings): MetaPreview? {
        val key = cacheKey(item, settings) ?: return null
        val batch = synchronized(lock) { requests }
        ensureDisk(batch)
        return synchronized(lock) {
            if (requests !== batch) null else batch.results[key]?.value?.let { item.withLocalized(it, settings.contentLanguages) }
        }
    }

    fun pendingPreview(item: MetaPreview, settings: TmdbSettings): MetaPreview =
        if (cacheKey(item, settings) == null) item else item.awaitingContentLanguages(settings.contentLanguages)

    suspend fun localize(
        item: MetaPreview,
        settings: TmdbSettings,
        persistent: Boolean = false,
        lookup: suspend (MetaPreview, TmdbSettings) -> Localized? = ::lookUp,
    ): MetaPreview {
        val key = cacheKey(item, settings) ?: return item
        val (batch, pending) = synchronized(lock) {
            val batch = requests
            val pending = batch.pending.getOrPut(key) { Pending() }
            pending.users++
            batch to pending
        }
        val localized = try {
            if (persistent) ensureDisk(batch)
            pending.mutex.withLock {
                val previous = batch.results[key]
                if (previous != null && isFresh(previous)) {
                    if (persistent) rememberOnDisk(batch, key, previous)
                    previous.value
                } else if (batch.retryAfter[key]?.hasNotPassedNow() == true) previous?.value
                else {
                    permits.withPermit {
                        if (synchronized(lock) { requests !== batch }) return@withPermit null
                        val result = withTimeoutOrNull(9_000L) { lookup(item, settings) }
                        if (synchronized(lock) { requests !== batch }) return@withPermit null
                        if (result == null) {
                            batch.retryAfter[key] = TimeSource.Monotonic.markNow() + 15.seconds
                            previous?.value
                        } else {
                            val entry = CachedValue(result, DownloadsClock.nowEpochMs())
                            batch.results[key] = entry
                            if (persistent) rememberOnDisk(batch, key, entry)
                            entry.value
                        }
                    }
                }
            }
        } finally {
            synchronized(lock) {
                if (--pending.users == 0) batch.pending.remove(key)
            }
        } ?: return item
        if (synchronized(lock) { requests !== batch }) return item
        return item.withLocalized(localized, settings.contentLanguages)
    }

    private fun cacheKey(item: MetaPreview, settings: TmdbSettings): String? {
        val prefs = settings.contentLanguages
        if (prefs.isDefault || !settings.enabled || !prefs.changesCards()) return null
        val type = mediaType(item.type) ?: return null
        val exact = exactTmdbIdCandidate(item.id)?.lowercase() ?: return null
        return "$type:$exact:${normalizeTmdbLanguage(settings.language)}:${prefs.signature()}"
    }

    /** A single exact raw response shared by cards, details and the hero's details pipeline.
     * The cache belongs to the current profile/settings generation, never to disk.
     */
    suspend fun combinedDetails(tmdbId: String, type: String, settings: TmdbSettings): String? {
        if (!settings.enabled || settings.contentLanguages.isDefault) return null
        val key = settings.apiKey.ifBlank { TmdbConfig.API_KEY }.takeIf(String::isNotBlank) ?: return null
        val query = combinedContentDetailsQuery(settings)
        val url = buildTmdbUrl(endpoint = "$type/$tmdbId", apiKey = key, query = query)
        val batch = synchronized(lock) { requests }
        val result = batch.combinedDetails.get(url) {
            if (synchronized(lock) { requests !== batch }) null
            else try {
                withTimeoutOrNull(8_000L) { httpGetText(url) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                log.w { "Combined TMDB lookup failed (${error::class.simpleName})" }
                null
            }
        }
        return synchronized(lock) { result.takeIf { requests === batch } }
    }

    private suspend fun lookUp(item: MetaPreview, settings: TmdbSettings): Localized? = withContext(Dispatchers.Default) {
        try {
            val type = mediaType(item.type) ?: return@withContext nothing
            val tmdbId = TmdbService.ensureTmdbId(item.id, type) ?: return@withContext null
            val prefs = settings.contentLanguages
            val base = normalizeTmdbLanguage(settings.language)
            val raw = combinedDetails(tmdbId, type, settings) ?: return@withContext null
            val response = json.decodeFromString<CardDetails>(raw)
            response.toLocalized(prefs, base, combinedContentDetailsLanguage(settings))
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            log.w { "Card language lookup failed (${error::class.simpleName})" }
            null
        }
    }

    private fun mediaType(type: String): String? = when (type.trim().lowercase()) {
        "movie", "film" -> "movie"
        "series", "tv", "show", "tvshow" -> "tv"
        else -> null
    }

    private const val CACHE_SIZE = 600
    private const val CACHE_AGE_MS = 30 * 24 * 60 * 60 * 1000L
    private const val MAX_CACHE_CHARS = 1_000_000
    private const val CONCURRENT_REQUESTS = 8
    private const val PREFETCH_PER_ROW = 10
    private const val PREFETCH_WORKERS = 3
}

/** Use exactly the same request language and append set on both paths. Automatic is untouched. */
internal fun combinedContentDetailsLanguage(settings: TmdbSettings): String {
    val base = normalizeTmdbLanguage(settings.language)
    return settings.contentLanguages.descriptions.resolve(base, null) ?: base
}

internal fun combinedContentDetailsQuery(settings: TmdbSettings): Map<String, String> {
    val prefs = settings.contentLanguages
    val base = normalizeTmdbLanguage(settings.language)
    return buildMap {
        put("language", combinedContentDetailsLanguage(settings))
        put("append_to_response", "translations,images")
        // Original language is unknown before the request: do not guess a finite list.
        if (ContentLanguage.Original !in listOf(prefs.posters, prefs.backdropsAndLogos, prefs.fallback)) {
            put("include_image_language", imageLanguagesParameter(
                languageOrder(prefs.posters, prefs, base, null) +
                    languageOrder(prefs.backdropsAndLogos, prefs, base, null), base,
            ))
        }
    }
}

/** Short-lived, bounded, caller-owned request sharing. No detached requests or global IO lock. */
internal class TmdbCombinedDetailsCache {
    private data class Entry(val raw: String, val expires: kotlin.time.TimeMark)
    private class Pending(val mutex: Mutex = Mutex(), var users: Int = 0) {
        // Only live consumers of this request can reuse a response too large for the LRU.
        var raw: String? = null
    }
    private val lock = SynchronizedObject()
    private val results = BoundedCache<String, Entry>(24)
    private val pending = mutableMapOf<String, Pending>()
    private val permits = Semaphore(8)

    suspend fun get(key: String, fetch: suspend () -> String?): String? {
        val request = synchronized(lock) { pending.getOrPut(key) { Pending() }.also { it.users++ } }
        try {
            return request.mutex.withLock {
                results[key]?.takeIf { it.expires.hasNotPassedNow() }?.raw?.let { return@withLock it }
                request.raw?.let { return@withLock it }
                val raw = permits.withPermit { fetch() } ?: return@withLock null
                request.raw = raw
                // Large responses are shared only with current waiters, not retained in the LRU. Failed responses are not cached.
                if (raw.length <= 256_000) {
                    results[key] = Entry(raw, TimeSource.Monotonic.markNow() + 60.seconds)
                }
                raw
            }
        } finally {
            synchronized(lock) {
                if (--request.users == 0) pending.remove(key)
            }
        }
    }
}

/** True when a choice affects what a card shows (title, poster, backdrop or logo). */
private fun ContentLanguagePreferences.changesCards(): Boolean =
    titles != ContentLanguage.Auto || posters != ContentLanguage.Auto ||
        backdropsAndLogos != ContentLanguage.Auto || descriptions != ContentLanguage.Auto

/** An id TMDB matches exactly: an IMDb id or a TMDB id; anything else is left alone. */
internal fun exactTmdbIdCandidate(id: String): String? {
    val normalized = id.trim().removePrefix("tmdb:").substringBefore(':').substringBefore('/')
    return normalized.takeIf {
        (it.startsWith("tt", ignoreCase = true) && it.length > 2 && it.drop(2).all(Char::isDigit)) ||
            (id.trim().startsWith("tmdb:") && it.isNotEmpty() && it.all(Char::isDigit))
    }
}

private fun MetaPreview.hasCustomPoster(): Boolean = poster != null && rawPosterUrl != null && rawPosterUrl != poster

internal fun MetaPreview.awaitingContentLanguages(prefs: ContentLanguagePreferences): MetaPreview = copy(
    name = if (prefs.titles != ContentLanguage.Auto) "…" else name,
    description = if (prefs.descriptions != ContentLanguage.Auto) null else description,
    poster = if (prefs.posters != ContentLanguage.Auto && !hasCustomPoster()) null else poster,
    rawPosterUrl = if (prefs.posters != ContentLanguage.Auto && !hasCustomPoster()) null else rawPosterUrl,
    banner = if (prefs.backdropsAndLogos != ContentLanguage.Auto) null else banner,
    logo = if (prefs.backdropsAndLogos != ContentLanguage.Auto) null else logo,
)

internal fun MetaPreview.withLocalized(
    localized: CatalogContentLanguages.Localized,
    prefs: ContentLanguagePreferences,
): MetaPreview {
    fun chosen(choice: ContentLanguage) = choice != ContentLanguage.Auto
    val selectedPoster = localized.poster?.takeIf { chosen(prefs.posters) }
    val customPoster = hasCustomPoster()
    return copy(
        name = localized.title?.takeIf { chosen(prefs.titles) } ?: name,
        description = localized.description?.takeIf { chosen(prefs.descriptions) } ?: description,
        poster = selectedPoster?.takeUnless { customPoster } ?: poster,
        // A restored (raw == poster) item is not a custom overlay. Keep its fallback
        // in step with the selected poster, rather than making the next pass think
        // that the newly localized poster is a custom URL.
        rawPosterUrl = when {
            selectedPoster == null -> rawPosterUrl
            customPoster || rawPosterUrl != null -> selectedPoster
            else -> null
        },
        banner = localized.backdrop?.takeIf { chosen(prefs.backdropsAndLogos) } ?: banner,
        logo = localized.logo?.takeIf { chosen(prefs.backdropsAndLogos) } ?: logo,
    )
}

@Serializable
internal data class CardDetails(
    val title: String? = null,
    val name: String? = null,
    @SerialName("original_title") val originalTitle: String? = null,
    @SerialName("original_name") val originalName: String? = null,
    @SerialName("original_language") val originalLanguage: String? = null,
    val overview: String? = null,
    val translations: TmdbTranslationsResponse? = null,
    val images: TmdbImagesResponse? = null,
)

internal fun CardDetails.toLocalized(
    prefs: ContentLanguagePreferences,
    baseLanguage: String,
    detailsLanguage: String = baseLanguage,
): CatalogContentLanguages.Localized {
    val original = originalLanguage
    val translations = translations?.translations.orEmpty()
    val images = images ?: TmdbImagesResponse()
    fun order(choice: ContentLanguage) = languageTagOrder(choice, prefs, baseLanguage, original)
    return CatalogContentLanguages.Localized(
        title = titleFor(order(prefs.titles), original, originalTitle ?: originalName, translations, title ?: name),
        description = descriptionFor(order(prefs.descriptions), detailsLanguage, overview, translations),
        poster = images.posters.selectByLanguages(order(prefs.posters), originalLanguage = original).toImageUrl("w500"),
        backdrop = images.backdrops.selectByLanguages(order(prefs.backdropsAndLogos), originalLanguage = original).toImageUrl("w1280"),
        logo = images.logos.selectByLanguages(order(prefs.backdropsAndLogos), originalLanguage = original).toImageUrl("w500"),
    )
}

private fun String?.toImageUrl(size: String): String? =
    this?.trim()?.takeIf(String::isNotBlank)?.let { "https://image.tmdb.org/t/p/$size$it" }

/**
 * Resolve selected fields before displaying them; show a neutral placeholder on a cold miss.
 * A saved result is shown before any network refresh, and retained if refresh fails.
 */
@Composable
fun rememberContentLanguagePreview(item: MetaPreview): MetaPreview {
    val settings by remember {
        TmdbSettingsRepository.ensureLoaded()
        TmdbSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    if (settings.contentLanguages.isDefault) return item
    // Nuvio Plus: unrelated TMDB toggles must not re-create (and blank) every card.
    return androidx.compose.runtime.key(item, settings.cardSignature(), CatalogContentLanguages.generation) {
        val initial = remember { CatalogContentLanguages.cached(item, settings) ?: CatalogContentLanguages.pendingPreview(item, settings) }
        val localized by produceState(initialValue = initial) {
            CatalogContentLanguages.stored(item, settings)?.let { value = it }
            value = CatalogContentLanguages.localize(item, settings, persistent = true)
        }
        localized
    }
}

/** Only the settings that change what a card shows or how it is looked up. */
private fun TmdbSettings.cardSignature(): String =
    "$enabled|$apiKey|${normalizeTmdbLanguage(language)}|${contentLanguages.signature()}"
