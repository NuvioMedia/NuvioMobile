package com.nuvio.app.features.trakt

internal data class TraktReceiptShow(
    val media: TraktSyncMedia,
    val episodes: List<Pair<Int, Int>>
)

internal sealed interface TraktMutationReceipt {
    data class HistoryAdded(
        val movies: List<TraktSyncMedia> = emptyList(),
        val shows: List<TraktReceiptShow> = emptyList(),
        val watchedAtMs: Long
    ) : TraktMutationReceipt

    data class HistoryRemoved(
        val movies: List<TraktSyncIds> = emptyList(),
        val shows: List<TraktReceiptShow> = emptyList()
    ) : TraktMutationReceipt

    data class PlaybackRemoved(val ids: Set<Long>) : TraktMutationReceipt

    data class PlaybackPaused(val playback: TraktSyncPlayback) : TraktMutationReceipt

    data class RatingChanged(
        val type: TraktRatingType,
        val media: TraktSyncMedia,
        val rating: Int?,
        val ratedAtMs: Long,
        val season: Int? = null,
        val number: Int? = null
    ) : TraktMutationReceipt
}

internal fun TraktSyncSnapshot.applyReceipt(receipt: TraktMutationReceipt): TraktSyncSnapshot = when (receipt) {
    is TraktMutationReceipt.HistoryAdded -> withHistoryAdded(receipt)
    is TraktMutationReceipt.HistoryRemoved -> withHistoryRemoved(receipt)
    is TraktMutationReceipt.PlaybackRemoved -> copy(playback = playback.filterNot { it.id in receipt.ids })
    is TraktMutationReceipt.PlaybackPaused -> copy(
        playback = playback.filterNot { it.isSameItem(receipt.playback) } + receipt.playback
    )
    is TraktMutationReceipt.RatingChanged -> ratings?.let { current ->
        copy(
            ratings = current.filterNot { it.matches(receipt.type, receipt.media.ids, receipt.season, receipt.number) } +
                listOfNotNull(
                    receipt.rating?.let { value ->
                        TraktSyncRating(receipt.type, receipt.media, value, receipt.ratedAtMs, receipt.season, receipt.number)
                    }
                )
        )
    } ?: this
}

internal fun TraktSyncRating.matches(type: TraktRatingType, ids: TraktSyncIds, season: Int?, number: Int?): Boolean =
    this.type == type && media.ids.matches(ids) &&
        (type != TraktRatingType.EPISODE || (this.season == season && this.number == number))

private fun TraktSyncSnapshot.withHistoryAdded(receipt: TraktMutationReceipt.HistoryAdded): TraktSyncSnapshot {
    var movies = watchedMovies
    receipt.movies.forEach { media ->
        val index = movies.indexOfFirst { it.media.ids.matches(media.ids) }
        movies = if (index >= 0) {
            movies.toMutableList().also { list ->
                val existing = list[index]
                list[index] = existing.copy(
                    plays = existing.plays + 1,
                    lastWatchedAtMs = maxOf(existing.lastWatchedAtMs ?: 0L, receipt.watchedAtMs)
                )
            }
        } else {
            movies + TraktSyncMovie(media = media, plays = 1, lastWatchedAtMs = receipt.watchedAtMs)
        }
    }
    var shows = watchedShows
    receipt.shows.forEach { change ->
        val index = shows.indexOfFirst { it.media.ids.matches(change.media.ids) }
        val existing = if (index >= 0) shows[index] else TraktSyncShow(media = change.media)
        val episodes = existing.episodes.associateBy { it.season to it.number }.toMutableMap()
        change.episodes.forEach { key ->
            val current = episodes[key]
            episodes[key] = TraktSyncEpisode(
                season = key.first,
                number = key.second,
                plays = (current?.plays ?: 0) + 1,
                lastWatchedAtMs = maxOf(current?.lastWatchedAtMs ?: 0L, receipt.watchedAtMs)
            )
        }
        val updated = existing.copy(
            plays = existing.plays + change.episodes.size,
            lastWatchedAtMs = maxOf(existing.lastWatchedAtMs ?: 0L, receipt.watchedAtMs),
            episodes = episodes.values.sortedWith(compareBy({ it.season }, { it.number }))
        )
        shows = if (index >= 0) shows.toMutableList().also { it[index] = updated } else shows + updated
    }
    val remainingPlayback = playback.filterNot { item ->
        receipt.movies.any { media -> item.movie?.ids?.matches(media.ids) == true } ||
            receipt.shows.any { change ->
                val episode = item.episode ?: return@any false
                item.show?.ids?.matches(change.media.ids) == true &&
                    (episode.season to episode.number) in change.episodes
            }
    }
    return copy(watchedMovies = movies, watchedShows = shows, playback = remainingPlayback)
}

private fun TraktSyncSnapshot.withHistoryRemoved(receipt: TraktMutationReceipt.HistoryRemoved): TraktSyncSnapshot {
    val movies = watchedMovies.filterNot { movie -> receipt.movies.any { ids -> movie.media.ids.matches(ids) } }
    val shows = watchedShows.mapNotNull { show ->
        val removed = receipt.shows
            .filter { change -> show.media.ids.matches(change.media.ids) }
            .flatMapTo(hashSetOf()) { it.episodes }
        if (removed.isEmpty()) return@mapNotNull show
        val episodes = show.episodes.filterNot { (it.season to it.number) in removed }
        if (episodes.isEmpty()) null else show.copy(episodes = episodes)
    }
    return copy(watchedMovies = movies, watchedShows = shows)
}

private fun TraktSyncPlayback.isSameItem(other: TraktSyncPlayback): Boolean {
    val movieIds = movie?.ids
    val otherMovieIds = other.movie?.ids
    if (movieIds != null && otherMovieIds != null) return movieIds.matches(otherMovieIds)
    val showIds = show?.ids ?: return false
    val otherShowIds = other.show?.ids ?: return false
    return showIds.matches(otherShowIds) &&
        episode?.season == other.episode?.season &&
        episode?.number == other.episode?.number
}
