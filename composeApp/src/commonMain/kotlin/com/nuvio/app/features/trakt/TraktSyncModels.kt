package com.nuvio.app.features.trakt

import kotlinx.serialization.Serializable

@Serializable
data class TraktSyncIds(
    val trakt: Int? = null,
    val slug: String? = null,
    val imdb: String? = null,
    val tmdb: Int? = null,
    val tvdb: Int? = null
) {
    fun hasAnyId(): Boolean =
        trakt != null || !slug.isNullOrBlank() || !imdb.isNullOrBlank() || tmdb != null || tvdb != null

    fun matches(other: TraktSyncIds): Boolean =
        (trakt != null && trakt == other.trakt) ||
            (!imdb.isNullOrBlank() && imdb.equals(other.imdb, ignoreCase = true)) ||
            (tmdb != null && tmdb == other.tmdb) ||
            (!slug.isNullOrBlank() && slug.equals(other.slug, ignoreCase = true))
}

@Serializable
data class TraktSyncActivities(
    val all: String? = null,
    val moviesWatchedAt: String? = null,
    val moviesPausedAt: String? = null,
    val episodesWatchedAt: String? = null,
    val episodesPausedAt: String? = null,
    val showsHiddenAt: String? = null,
    val showsDroppedAt: String? = null,
    val watchlistUpdatedAt: String? = null,
    val listsUpdatedAt: String? = null,
    val moviesRatedAt: String? = null,
    val showsRatedAt: String? = null,
    val episodesRatedAt: String? = null
)

@Serializable
data class TraktSyncMedia(
    val ids: TraktSyncIds,
    val title: String? = null,
    val year: Int? = null,
    val runtimeMinutes: Int? = null
)

@Serializable
data class TraktSyncMovie(
    val media: TraktSyncMedia,
    val plays: Int = 0,
    val lastWatchedAtMs: Long? = null
)

@Serializable
data class TraktSyncEpisode(
    val season: Int,
    val number: Int,
    val plays: Int = 0,
    val lastWatchedAtMs: Long? = null
)

@Serializable
data class TraktSyncShow(
    val media: TraktSyncMedia,
    val plays: Int = 0,
    val lastWatchedAtMs: Long? = null,
    val resetAtMs: Long? = null,
    val episodes: List<TraktSyncEpisode> = emptyList()
) {
    fun countedEpisodes(): List<TraktSyncEpisode> = episodes.filter { episode ->
        episode.season > 0 &&
            episode.number > 0 &&
            episode.plays > 0 &&
            (resetAtMs == null || (episode.lastWatchedAtMs ?: 0L) > resetAtMs)
    }

    fun hasWatched(season: Int, number: Int): Boolean = episodes.any { episode ->
        episode.season == season &&
            episode.number == number &&
            episode.plays > 0 &&
            (resetAtMs == null || (episode.lastWatchedAtMs ?: 0L) > resetAtMs)
    }
}

@Serializable
data class TraktSyncPlaybackEpisode(
    val season: Int,
    val number: Int,
    val title: String? = null,
    val traktId: Int? = null
)

@Serializable
data class TraktSyncPlayback(
    val id: Long,
    val progress: Float,
    val pausedAtMs: Long,
    val movie: TraktSyncMedia? = null,
    val show: TraktSyncMedia? = null,
    val episode: TraktSyncPlaybackEpisode? = null
)

@Serializable
enum class TraktRatingType { MOVIE, SHOW, EPISODE }

@Serializable
data class TraktSyncRating(
    val type: TraktRatingType,
    val media: TraktSyncMedia,
    val rating: Int,
    val ratedAtMs: Long? = null,
    val season: Int? = null,
    val number: Int? = null
)

internal const val TRAKT_SNAPSHOT_SCHEMA_VERSION = 1

@Serializable
data class TraktSyncSnapshot(
    val schemaVersion: Int = 0,
    val isInitialized: Boolean = false,
    val activities: TraktSyncActivities? = null,
    val watchedMovies: List<TraktSyncMovie> = emptyList(),
    val watchedShows: List<TraktSyncShow> = emptyList(),
    val playback: List<TraktSyncPlayback> = emptyList(),
    val droppedShows: List<TraktSyncMedia> = emptyList(),
    val ratings: List<TraktSyncRating>? = null,
    val lastSyncedAtEpochMs: Long? = null,
    val lastCheckedAtEpochMs: Long? = null,
    val storageRevision: String? = null
)

data class TraktSyncState(
    val snapshot: TraktSyncSnapshot = TraktSyncSnapshot(),
    val isLoading: Boolean = false,
    val hasLoaded: Boolean = false,
    val errorMessage: String? = null,
    val failedAtEpochMs: Long? = null
)
