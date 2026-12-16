package com.nuvio.app.features.search

import com.nuvio.app.core.poster.CustomPosterScreen
import com.nuvio.app.core.poster.CustomPosterUrlRepository
import com.nuvio.app.core.poster.withCustomPosterUrls
import com.nuvio.app.features.addons.fetchAddonResponseText
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.filterReleasedItems
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.discover_catalog_context
import org.jetbrains.compose.resources.getString

private const val TMDB_SEARCH_MAX_PAGES = 3
private const val TMDB_ANIME_GENRE_ID = 16
private val tmdbSearchJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class TmdbSearchPageDto(
    val page: Int = 1,
    @SerialName("total_pages") val totalPages: Int = 1,
    val results: List<TmdbSearchItemDto> = emptyList(),
)

@Serializable
private data class TmdbSearchItemDto(
    val id: Int = 0,
    val title: String? = null,
    val name: String? = null,
    @SerialName("original_title") val originalTitle: String? = null,
    @SerialName("original_name") val originalName: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    val overview: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    @SerialName("vote_average") val voteAverage: Double? = null,
    val popularity: Double? = null,
    @SerialName("genre_ids") val genreIds: List<Int> = emptyList(),
    @SerialName("original_language") val originalLanguage: String? = null,
)

internal fun buildTmdbSearchUrl(
    endpoint: String,
    apiKey: String,
    query: String,
    language: String,
    page: Int,
): String {
    val encodedQuery = encodeQueryComponent(query.trim())
    val languageParam = language.trim()
        .takeIf { it.isNotEmpty() }
        ?.let { "&language=${encodeQueryComponent(it)}" }
        .orEmpty()
    return "https://api.themoviedb.org/3/search/$endpoint" +
        "?api_key=$apiKey&query=$encodedQuery$languageParam&include_adult=false&page=$page"
}

private suspend fun fetchTmdbSearchPage(
    endpoint: String,
    apiKey: String,
    query: String,
    language: String,
    page: Int,
    forceRefresh: Boolean,
): TmdbSearchPageDto? {
    val url = buildTmdbSearchUrl(
        endpoint = endpoint,
        apiKey = apiKey,
        query = query,
        language = language,
        page = page,
    )
    return try {
        val payload = fetchAddonResponseText(url = url, forceRefresh = forceRefresh)
        tmdbSearchJson.decodeFromString<TmdbSearchPageDto>(payload)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }
}

internal suspend fun fetchTmdbSearchSection(
    query: String,
    isMovie: Boolean,
    typeLabel: String,
    forceRefresh: Boolean,
): HomeCatalogSection? {
    val settings = TmdbSettingsRepository.snapshot()
    if (!settings.enabled) return null
    val apiKey = TmdbSettingsRepository.effectiveApiKey().trim()
    if (apiKey.isEmpty()) return null

    val endpoint = if (isMovie) "movie" else "tv"
    val contentType = if (isMovie) "movie" else "series"
    val language = settings.language.trim()

    val page1 = fetchTmdbSearchPage(
        endpoint = endpoint,
        apiKey = apiKey,
        query = query,
        language = language,
        page = 1,
        forceRefresh = forceRefresh,
    ) ?: return null

    val maxPage = minOf(page1.totalPages.coerceAtLeast(1), TMDB_SEARCH_MAX_PAGES)
    val remainingPages = if (maxPage >= 2) {
        coroutineScope {
            (2..maxPage).map { page ->
                async {
                    fetchTmdbSearchPage(
                        endpoint = endpoint,
                        apiKey = apiKey,
                        query = query,
                        language = language,
                        page = page,
                        forceRefresh = forceRefresh,
                    )
                }
            }.awaitAll()
        }
    } else {
        emptyList()
    }
    val pages = listOf(page1) + remainingPages

    val collected = LinkedHashMap<Int, MetaPreview>()
    var totalAvailable = 0
    for (parsed in pages) {
        if (parsed == null) continue
        totalAvailable += parsed.results.size
        for (dto in parsed.results) {
            if (dto.id <= 0 || collected.containsKey(dto.id)) continue
            val displayName = dto.title?.takeIf { it.isNotBlank() }
                ?: dto.name?.takeIf { it.isNotBlank() }
                ?: dto.originalTitle?.takeIf { it.isNotBlank() }
                ?: dto.originalName?.takeIf { it.isNotBlank() }
                ?: continue
            val isAnime = TMDB_ANIME_GENRE_ID in dto.genreIds &&
                dto.originalLanguage.equals("ja", ignoreCase = true)
            val releaseDate = dto.releaseDate?.takeIf { it.isNotBlank() }
                ?: dto.firstAirDate?.takeIf { it.isNotBlank() }
            collected[dto.id] = MetaPreview(
                id = "tmdb:${dto.id}",
                type = contentType,
                name = displayName,
                poster = dto.posterPath?.takeIf { it.isNotBlank() }?.let { "https://image.tmdb.org/t/p/w500$it" },
                landscapePoster = dto.backdropPath?.takeIf { it.isNotBlank() }?.let { "https://image.tmdb.org/t/p/w780$it" },
                description = dto.overview?.takeIf { it.isNotBlank() },
                releaseInfo = releaseDate?.take(4),
                rawReleaseDate = releaseDate,
                popularity = dto.popularity,
                imdbRating = dto.voteAverage?.takeIf { it > 0.0 }?.let {
                    ((it * 10.0).roundToInt() / 10.0).toString()
                },
                genres = if (isAnime) listOf("Anime") else emptyList(),
                language = dto.originalLanguage,
            )
        }
    }

    val posterPattern = CustomPosterUrlRepository.let {
        it.ensureLoaded()
        it.patternForScreen(CustomPosterScreen.SEARCH)
    }
    val items = collected.values.toList()
        .filterReleasedItems(CurrentDateProvider.todayIsoDate())
        .withCustomPosterUrls(posterPattern)

    if (items.isEmpty()) return null

    return HomeCatalogSection(
        key = "tmdb:search:$contentType:${query.lowercase()}",
        title = getString(Res.string.discover_catalog_context, "TMDB", typeLabel),
        subtitle = "TMDB",
        addonName = "TMDB",
        target = CatalogTarget.Addon(
            manifestUrl = "https://api.themoviedb.org/3/search/$endpoint",
            contentType = contentType,
            catalogId = "tmdb-search-$endpoint",
            supportsPagination = false,
        ),
        items = items,
        availableItemCount = totalAvailable,
        hasMore = false,
    )
}

private fun encodeQueryComponent(value: String): String {
    val sb = StringBuilder(value.length * 2)
    for (byte in value.encodeToByteArray()) {
        val c = byte.toInt() and 0xFF
        val isUnreserved = (c in 'A'.code..'Z'.code) ||
            (c in 'a'.code..'z'.code) ||
            (c in '0'.code..'9'.code) ||
            c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
        if (isUnreserved) {
            sb.append(c.toChar())
        } else if (c == ' '.code) {
            sb.append("%20")
        } else {
            sb.append('%')
            val hex = c.toString(16).uppercase()
            if (hex.length == 1) sb.append('0')
            sb.append(hex)
        }
    }
    return sb.toString()
}
