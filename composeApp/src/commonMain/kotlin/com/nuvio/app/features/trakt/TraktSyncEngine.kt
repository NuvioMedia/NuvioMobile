package com.nuvio.app.features.trakt

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

internal class TraktSyncEngine(
    private val remote: TraktSyncRemote,
    private val nowEpochMs: () -> Long,
) {
    suspend fun synchronize(current: TraktSyncSnapshot): TraktSyncSnapshot = coroutineScope {
        val activities = remote.fetchActivities()
        val previous = current.activities
        if (!current.isInitialized || previous == null || current.schemaVersion < TRAKT_SNAPSHOT_SCHEMA_VERSION) {
            return@coroutineScope initialSync(activities)
        }
        if (activities.all != null && activities.all == previous.all && current.ratings != null) {
            return@coroutineScope current.copy(activities = activities, lastCheckedAtEpochMs = nowEpochMs())
        }

        val moviesChanged = activities.moviesWatchedAt != previous.moviesWatchedAt
        val episodesChanged = activities.episodesWatchedAt != previous.episodesWatchedAt
        val playbackChanged = moviesChanged ||
            episodesChanged ||
            activities.moviesPausedAt != previous.moviesPausedAt ||
            activities.episodesPausedAt != previous.episodesPausedAt
        val droppedChanged = activities.showsDroppedAt != previous.showsDroppedAt ||
            activities.showsHiddenAt != previous.showsHiddenAt
        val ratingsChanged = current.ratings == null ||
            activities.moviesRatedAt != previous.moviesRatedAt ||
            activities.showsRatedAt != previous.showsRatedAt ||
            activities.episodesRatedAt != previous.episodesRatedAt

        val watchedMovies = async { if (moviesChanged) remote.fetchWatchedMovies() else current.watchedMovies }
        val watchedShows = async { if (episodesChanged) remote.fetchWatchedShows() else current.watchedShows }
        val playback = async { if (playbackChanged) remote.fetchPlayback() else current.playback }
        val droppedShows = async { if (droppedChanged) remote.fetchDroppedShows() else current.droppedShows }
        val ratings = async { if (ratingsChanged) remote.fetchRatings() else current.ratings }
        val updated = current.copy(
            activities = activities,
            watchedMovies = watchedMovies.await(),
            watchedShows = watchedShows.await(),
            playback = playback.await(),
            droppedShows = droppedShows.await(),
            ratings = ratings.await(),
        )
        val now = nowEpochMs()
        updated.copy(lastSyncedAtEpochMs = now, lastCheckedAtEpochMs = now)
    }

    private suspend fun initialSync(activities: TraktSyncActivities): TraktSyncSnapshot = coroutineScope {
        val watchedMovies = async { remote.fetchWatchedMovies() }
        val watchedShows = async { remote.fetchWatchedShows() }
        val playback = async { remote.fetchPlayback() }
        val droppedShows = async { remote.fetchDroppedShows() }
        val ratings = async { remote.fetchRatings() }
        val fetchedMovies = watchedMovies.await()
        val fetchedShows = watchedShows.await()
        val fetchedPlayback = playback.await()
        val fetchedDropped = droppedShows.await()
        val fetchedRatings = ratings.await()
        val now = nowEpochMs()
        TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            activities = activities,
            watchedMovies = fetchedMovies,
            watchedShows = fetchedShows,
            playback = fetchedPlayback,
            droppedShows = fetchedDropped,
            ratings = fetchedRatings,
            lastSyncedAtEpochMs = now,
            lastCheckedAtEpochMs = now,
        )
    }
}
