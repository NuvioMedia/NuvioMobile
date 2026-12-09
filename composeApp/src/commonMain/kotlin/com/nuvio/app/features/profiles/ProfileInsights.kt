package com.nuvio.app.features.profiles

import com.nuvio.app.features.calendar.CalendarUiState
import com.nuvio.app.features.library.LibraryUiState
import com.nuvio.app.features.watched.WatchedUiState
import com.nuvio.app.features.watchprogress.WatchProgressUiState

data class ProfileGenreInsight(
    val genre: String,
    val titleCount: Int,
    val share: Float,
)

data class ProfileInsights(
    val watchingCount: Int?,
    val savedCount: Int?,
    val upcomingCount: Int?,
    val watchedCount: Int?,
    val watchTimeMs: Long?,
    val genres: List<ProfileGenreInsight>,
)

fun calculateProfileInsights(
    library: LibraryUiState,
    watched: WatchedUiState,
    progress: WatchProgressUiState,
    calendar: CalendarUiState,
    nowEpochMs: Long,
): ProfileInsights {
    val libraryItems = library.items.distinctBy { it.type.lowercase() to it.id }
    val progressEntries = progress.entries.distinctBy { entry ->
        entry.progressKey?.takeIf(String::isNotBlank)
            ?: "${entry.parentMetaId}|${entry.videoId}|${entry.seasonNumber}|${entry.episodeNumber}"
    }

    val genreCounts = linkedMapOf<String, Pair<String, Int>>()
    libraryItems.forEach { item ->
        item.genres.map(String::trim).filter(String::isNotEmpty).distinctBy(String::lowercase).forEach { genre ->
            val key = genre.lowercase()
            val previous = genreCounts[key]
            genreCounts[key] = (previous?.first ?: genre) to ((previous?.second ?: 0) + 1)
        }
    }
    val totalGenreTags = genreCounts.values.sumOf { it.second }
    val genres = genreCounts.values
        .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first.lowercase() })
        .take(5)
        .map { (genre, count) ->
            ProfileGenreInsight(
                genre = genre,
                titleCount = count,
                share = if (totalGenreTags == 0) 0f else count.toFloat() / totalGenreTags,
            )
        }

    return ProfileInsights(
        watchingCount = if (progress.isLoaded) {
            progressEntries.asSequence()
                .filter { it.isResumable && it.parentMetaId !in progress.hiddenContentIds }
                .map { it.parentMetaType.lowercase() to it.parentMetaId }
                .distinct()
                .count()
        } else {
            null
        },
        savedCount = libraryItems.size.takeIf { library.isLoaded },
        upcomingCount = if (calendar.hasRefreshed) {
            calendar.days.asSequence()
                .flatMap { it.entries.asSequence() }
                .filter { it.releasedAt > nowEpochMs }
                .distinctBy { it.key }
                .count()
        } else {
            null
        },
        watchedCount = if (watched.isLoaded) {
            watched.items.map { it.type.lowercase() to it.id }.distinct().size
        } else {
            null
        },
        watchTimeMs = if (progress.isLoaded) {
            progressEntries.asSequence()
                .filter { it.durationMs > 0L && it.lastPositionMs > 0L }
                .sumOf { it.lastPositionMs.coerceIn(0L, it.durationMs) }
        } else {
            null
        },
        genres = if (library.isLoaded) genres else emptyList(),
    )
}
