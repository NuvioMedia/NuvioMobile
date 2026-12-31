package com.nuvio.app.features.calendar

import com.nuvio.app.features.simkl.SimklAnimeWatchedFallback
import com.nuvio.app.features.watched.watchedItemKeys
import com.nuvio.app.features.watchprogress.WatchProgressEntry

data class CalendarWatched(
    val watchedKeys: Set<String> = emptySet(),
    val completedEpisodes: Set<String> = emptySet(),
) {
    fun contains(entry: CalendarEntry): Boolean {
        val episode = entry.episode
        return watchedItemKeys(entry.contentType, entry.contentId, episode.season, episode.episode)
            .any(watchedKeys::contains) ||
            episodeKey(entry.contentId, episode.season, episode.episode) in completedEpisodes ||
            SimklAnimeWatchedFallback.isWatched(episode.videoId, episode.episode)
    }
}

internal fun completedCalendarEpisodes(entries: List<WatchProgressEntry>): Set<String> =
    entries.asSequence()
        .filter { it.isEffectivelyCompleted }
        .mapNotNull { entry ->
            val season = entry.seasonNumber ?: return@mapNotNull null
            val episode = entry.episodeNumber ?: return@mapNotNull null
            episodeKey(entry.parentMetaId, season, episode)
        }
        .toHashSet()

private fun episodeKey(contentId: String, season: Int, episode: Int) = "$contentId|$season|$episode"
