package com.nuvio.app.features.trakt

import co.touchlab.kermit.Logger
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.tracking.TrackingMutationResult
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingRatingProvider
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val TRAKT_RATINGS_API_URL = "https://api.trakt.tv"

internal object TraktRatings : TrackingRatingProvider {
    private val log = Logger.withTag("TraktRatings")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val resolvingMutex = Mutex()
    private val resolving = mutableSetOf<String>()
    private val traktEpisodes = MutableStateFlow<Map<String, Pair<Int, Int>>>(emptyMap())

    internal var traktEpisode: suspend (TrackingMediaReference) -> TraktEpisodeResolution = { media ->
        val episode = media.episode
        val season = episode?.season
        val contentId = media.catalog?.contentId ?: media.ids.imdb
        if (episode == null || season == null || contentId == null) {
            TraktEpisodeResolution.Unchanged
        } else {
            TraktEpisodeMappingService.resolveTraktEpisode(
                contentId = contentId,
                contentType = media.catalog?.contentType ?: "series",
                videoId = media.catalog?.videoId,
                season = season,
                episode = episode.number,
                episodeTitle = episode.title,
            )
        }
    }

    override val providerId = TrackingProviderId.TRAKT
    override val changes: Flow<Any?>
        get() = combine(TraktSyncRepository.state, traktEpisodes) { state, episodes -> state to episodes }

    override fun supports(media: TrackingMediaReference): Boolean =
        media.traktIds() != null && (media.episode == null || media.episode.season != null)

    override fun rating(media: TrackingMediaReference): Double? {
        TraktSyncRepository.ensureLoaded()
        val ratings = TraktSyncRepository.state.value.snapshot.ratings ?: return null
        val ids = media.traktIds() ?: return null
        val type = media.ratingType()
        val episode = if (type == TraktRatingType.EPISODE) {
            knownTraktEpisode(media) ?: return null
        } else {
            null
        }
        return ratings.firstOrNull { it.matches(type, ids, episode?.first, episode?.second) }?.rating?.toDouble()
    }

    override suspend fun rate(profileId: Int, media: TrackingMediaReference, rating: Int?): TrackingMutationResult {
        if (profileId != ProfileRepository.activeProfileId) return notFound()
        TraktSyncRepository.awaitLoaded()
        val ids = media.traktIds() ?: return notFound()
        val type = media.ratingType()
        val episode = if (type == TraktRatingType.EPISODE) resolveTraktEpisode(media) ?: return notFound() else null
        val authorization = TraktHistoryService.headers() ?: return notFound()
        val path = if (rating == null) "/sync/ratings/remove" else "/sync/ratings"
        val body = json.encodeToString(ratingRequest(type, ids.toDto(), rating, episode))
        val response = try {
            TraktHistoryService.http.send(
                "POST",
                "$TRAKT_RATINGS_API_URL$path",
                mapOf("Accept" to "application/json", "Content-Type" to "application/json") + authorization,
                body,
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log.w { "Trakt rating request failed: ${error.message}" }
            return notFound()
        }
        val result = response.body.takeIf(String::isNotBlank)
            ?.let { runCatching { json.decodeFromString<TraktHistoryResultDto>(it) }.getOrNull() }
        val counts = if (rating == null) result?.deleted else result?.added
        val succeeded = response.status in 200..299 &&
            result?.notFound.isEmpty() &&
            (rating == null || (counts?.movies ?: 0) + (counts?.shows ?: 0) + (counts?.episodes ?: 0) > 0)
        if (!succeeded) return notFound()
        TraktSyncRepository.commit(
            TraktMutationReceipt.RatingChanged(
                type = type,
                media = TraktSyncMedia(ids, media.title, media.year),
                rating = rating,
                ratedAtMs = TraktHistoryService.now(),
                season = episode?.first,
                number = episode?.second,
            ),
        )
        TraktSyncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
        return TrackingMutationResult(attemptedCount = 1)
    }

    override fun onEnabled() {
        TraktSyncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
    }

    private fun knownTraktEpisode(media: TrackingMediaReference): Pair<Int, Int>? {
        val key = episodeKey(media) ?: return null
        traktEpisodes.value[key]?.let { return it }
        scope.launch {
            val shouldResolve = resolvingMutex.withLock { resolving.add(key) }
            if (!shouldResolve) return@launch
            try {
                resolveTraktEpisode(media)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            } finally {
                resolvingMutex.withLock { resolving.remove(key) }
            }
        }
        return null
    }

    private suspend fun resolveTraktEpisode(media: TrackingMediaReference): Pair<Int, Int>? {
        val episode = media.episode ?: return null
        val season = episode.season ?: return null
        val key = episodeKey(media) ?: return null
        traktEpisodes.value[key]?.let { return it }
        val resolved = when (val resolution = traktEpisode(media)) {
            TraktEpisodeResolution.Unchanged -> season to episode.number
            is TraktEpisodeResolution.Mapped -> resolution.entry.season to resolution.entry.episode
            TraktEpisodeResolution.Unavailable -> return null
        }
        traktEpisodes.update { it + (key to resolved) }
        return resolved
    }

    private fun episodeKey(media: TrackingMediaReference): String? {
        val episode = media.episode ?: return null
        return listOf(
            ProfileRepository.activeProfileId,
            media.stableKey,
            media.catalog?.videoId.orEmpty(),
            episode.season ?: return null,
            episode.number,
        ).joinToString("|")
    }

    private fun notFound() = TrackingMutationResult(attemptedCount = 1, notFoundCount = 1)
}

private fun TrackingMediaReference.ratingType(): TraktRatingType = when {
    episode != null -> TraktRatingType.EPISODE
    kind == TrackingMediaKind.MOVIE -> TraktRatingType.MOVIE
    else -> TraktRatingType.SHOW
}

private fun TrackingMediaReference.traktIds(): TraktSyncIds? =
    TraktSyncIds(
        trakt = ids.trakt?.toInt(),
        imdb = ids.imdb?.takeIf(String::isNotBlank),
        tmdb = ids.tmdb?.toInt(),
        tvdb = ids.tvdb?.toIntOrNull(),
    ).takeIf(TraktSyncIds::hasAnyId)

internal fun ratingRequest(
    type: TraktRatingType,
    ids: TraktSyncIdsDto,
    rating: Int?,
    episode: Pair<Int, Int>?,
): TraktRatingsRequestDto = when (type) {
    TraktRatingType.MOVIE -> TraktRatingsRequestDto(movies = listOf(TraktRatingMediaDto(ids = ids, rating = rating)))
    TraktRatingType.SHOW -> TraktRatingsRequestDto(shows = listOf(TraktRatingMediaDto(ids = ids, rating = rating)))
    TraktRatingType.EPISODE -> {
        val (season, number) = requireNotNull(episode)
        TraktRatingsRequestDto(
            shows = listOf(
                TraktRatingMediaDto(
                    ids = ids,
                    seasons = listOf(TraktRatingSeasonDto(season, listOf(TraktRatingEpisodeDto(number, rating)))),
                ),
            ),
        )
    }
}

@Serializable
internal data class TraktRatingsRequestDto(
    @SerialName("movies") val movies: List<TraktRatingMediaDto>? = null,
    @SerialName("shows") val shows: List<TraktRatingMediaDto>? = null,
)

@Serializable
internal data class TraktRatingMediaDto(
    @SerialName("ids") val ids: TraktSyncIdsDto,
    @SerialName("rating") val rating: Int? = null,
    @SerialName("seasons") val seasons: List<TraktRatingSeasonDto>? = null,
)

@Serializable
internal data class TraktRatingSeasonDto(
    @SerialName("number") val number: Int,
    @SerialName("episodes") val episodes: List<TraktRatingEpisodeDto>,
)

@Serializable
internal data class TraktRatingEpisodeDto(
    @SerialName("number") val number: Int,
    @SerialName("rating") val rating: Int? = null,
)
