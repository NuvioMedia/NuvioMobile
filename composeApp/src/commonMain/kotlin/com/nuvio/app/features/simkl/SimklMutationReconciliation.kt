package com.nuvio.app.features.simkl

import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.tracking.TrackingMediaReference

internal fun SimklSyncSnapshot.applyMutationReceipt(
    receipt: SimklMutationReceipt,
    committedAtEpochMs: Long,
): SimklSyncSnapshot {
    val committedAt = committedAtEpochMs.epochMsToUtcIso() ?: return this
    return when (val mutation = receipt.mutation) {
        is SimklCommittedMutation.MoveToList -> withListMutations(mutation.items, committedAt)
        is SimklCommittedMutation.AddToHistory -> withHistoryMutations(
            mutation.items,
            committedAtEpochMs,
        )
        is SimklCommittedMutation.RemoveFromHistory -> if (mutation.rewatchId != null) {
            withRewatchRemoval(mutation.items, mutation.rewatchId)
        } else {
            withoutHistory(mutation.items)
        }
    }.reconcileWatchedPlayback()
}

private fun SimklSyncSnapshot.withListMutations(
    mutations: List<SimklResolvedListMutation>,
    committedAt: String,
): SimklSyncSnapshot {
    if (mutations.isEmpty()) return this
    val updated = entries.toMutableList()
    mutations.forEach { mutation ->
        val requestMedia = mutation.request.toSimklMedia()
        val media = mutation.responseMedia.mergeMissing(requestMedia)
        val index = updated.indexOfMatchingMedia(media)
        val existing = updated.getOrNull(index)
        val mediaType = existing?.mediaType
            ?: mutation.resolvedMediaType
            ?: mutation.request.kind.toSimklMediaType()
        val mergedMedia = media.mergeMissing(existing?.media)
        val entry = (existing ?: SimklLibraryEntry()).copy(
            mediaType = mediaType,
            animeType = mutation.animeType ?: existing?.animeType,
            localPosterUrl = existing?.localPosterUrl
                ?: mutation.request.posterUrl?.trim()?.takeIf(String::isNotBlank),
            addedToWatchlistAt = existing?.addedToWatchlistAt ?: committedAt,
            status = mutation.status,
            show = mergedMedia.takeIf { mediaType != SimklMediaType.MOVIES },
            movie = mergedMedia.takeIf { mediaType == SimklMediaType.MOVIES },
        )
        if (index >= 0) {
            updated[index] = entry
        } else {
            updated += entry
        }
    }
    return copy(entries = updated)
}

private fun SimklSyncSnapshot.withHistoryMutations(
    mutations: List<SimklResolvedHistoryMutation>,
    committedAtEpochMs: Long,
): SimklSyncSnapshot {
    var updated = this
    mutations.forEach { mutation ->
        val request = mutation.request
        val mediaType = mutation.mediaType ?: request.media.kind.toSimklMediaType()
        updated = updated.applyScrobbleResult(
            result = SimklScrobbleResult(
                outcome = SimklScrobbleOutcome.SCROBBLE,
                playbackId = null,
                progress = 100.0,
                mediaType = mediaType,
                media = request.media.toSimklMedia(),
                episode = request.media.episode?.let { episode ->
                    SimklPlaybackEpisode(
                        season = episode.season,
                        number = episode.number,
                        title = episode.title,
                    )
                },
                watchedAt = request.watchedAtEpochMs?.epochMsToUtcIso(),
            ),
            committedAtEpochMs = committedAtEpochMs,
        )
        updated = updated.withResolvedHistoryStatus(mutation)
    }
    return updated
}

private fun SimklSyncSnapshot.withResolvedHistoryStatus(
    mutation: SimklResolvedHistoryMutation,
): SimklSyncSnapshot {
    val target = mutation.request.media.toSimklMedia()
    val index = entries.indexOfMatchingMedia(target)
    val existing = entries.getOrNull(index) ?: return this
    val mediaType = mutation.mediaType ?: existing.mediaType
    val media = existing.media ?: target
    val updated = existing.copy(
        mediaType = mediaType,
        status = mutation.status ?: existing.status,
        animeType = mutation.animeType ?: existing.animeType,
        localPosterUrl = existing.localPosterUrl
            ?: mutation.request.media.posterUrl?.trim()?.takeIf(String::isNotBlank),
        show = media.takeIf { mediaType != SimklMediaType.MOVIES },
        movie = media.takeIf { mediaType == SimklMediaType.MOVIES },
    )
    return copy(entries = entries.toMutableList().apply { this[index] = updated })
}

/**
 * Drops one episode from the rewatch session that was named, and leaves the canonical watch alone.
 *
 * A canonical removal clears the watched episode from the library entries. A rewatch removal must
 * not: the original watch is what keeps the watched check while the run is open, and clearing the
 * entry would make the episode look unwatched.
 */
private fun SimklSyncSnapshot.withRewatchRemoval(
    mutations: List<TrackingMediaReference>,
    rewatchId: Long
): SimklSyncSnapshot {
    if (mutations.isEmpty()) return this
    var updatedSessions = rewatchSessions
    mutations.forEach { mutation ->
        val target = mutation.toSimklMedia()
        val season = mutation.episode?.season
        val number = mutation.episode?.number ?: return@forEach
        updatedSessions = updatedSessions.map { entry ->
            if (entry.rewatchId == rewatchId && entry.media?.matchesTarget(target) == true) {
                entry.withoutWatchedEpisode(season, number, dropFromList = true)
            } else {
                entry
            }
        }
    }
    return copy(
        rewatchSessions = updatedSessions,
        rewatchRuns = deriveSimklRewatchRuns(
            entries = updatedSessions,
            offerRuns = rewatchRuns.isNotEmpty()
        )
    )
}

private fun SimklSyncSnapshot.withoutHistory(
    mutations: List<TrackingMediaReference>,
): SimklSyncSnapshot {
    if (mutations.isEmpty()) return this
    var updated = entries
    mutations.forEach { mutation ->
        val target = mutation.toSimklMedia()
        if (mutation.kind == TrackingMediaKind.MOVIE || mutation.episode == null) {
            updated = updated.filterNot { entry -> entry.media?.matchesTarget(target) == true }
        } else {
            updated = updated.map { entry ->
                if (entry.media?.matchesTarget(target) == true) {
                    entry.withoutWatchedEpisode(
                        season = mutation.episode.season,
                        number = mutation.episode.number,
                    )
                } else {
                    entry
                }
            }
        }
    }
    return copy(entries = updated)
}

private fun SimklLibraryEntry.withoutWatchedEpisode(
    season: Int?,
    number: Int,
    dropFromList: Boolean = false
): SimklLibraryEntry {
    val updatedSeasons = seasons.map { candidateSeason ->
        candidateSeason.copy(
            episodes = candidateSeason.episodes.mapNotNull { episode ->
                // A flat anime session has no season number, and simkl may return it either as
                // null or as season 1. Match both so a removal also updates the local snapshot.
                val matchesCanonical = when (season) {
                    null -> (candidateSeason.number == null || candidateSeason.number == 1) &&
                        episode.number == number
                    else -> candidateSeason.number == season && episode.number == number
                }
                val matchesTvdb = when (season) {
                    null -> (episode.tvdb?.season == null || episode.tvdb?.season == 1) &&
                        episode.tvdb?.episode == number
                    else -> episode.tvdb?.season == season && episode.tvdb?.episode == number
                }
                when {
                    !(matchesCanonical || matchesTvdb) -> episode
                    // A rewatch removal removes the viewing from the session. Leaving the episode
                    // behind with a null date made rewatchedEpisodes fall back to the session date
                    // and draw the removed episode as rewatched again.
                    dropFromList -> null
                    else -> episode.copy(watchedAt = null)
                }
            }
        )
    }
    val watchedEpisodes = updatedSeasons.flatMap(SimklSeason::episodes)
        .filter { episode -> episode.watchedAt != null }
    return copy(
        lastWatchedAt = watchedEpisodes.maxOfOrNull { episode -> requireNotNull(episode.watchedAt) },
        watchedEpisodesCount = watchedEpisodes.size,
        seasons = updatedSeasons
    )
}

private fun List<SimklLibraryEntry>.indexOfMatchingMedia(target: SimklMedia): Int =
    indexOfFirst { entry -> entry.media?.matchesTarget(target) == true }
