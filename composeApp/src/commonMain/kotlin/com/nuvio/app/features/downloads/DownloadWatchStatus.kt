package com.nuvio.app.features.downloads

import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.WatchProgressUiState

internal data class DownloadWatchStatus(
    val isWatched: Boolean = false,
    val progress: Float = 0f,
    val remainingMs: Long = 0L,
    val updatedMs: Long = 0L,
)

internal fun DownloadItem.watchStatus(progressState: WatchProgressUiState): DownloadWatchStatus {
    val entry = progressState.progressForVideo(
        videoId = videoId,
        parentMetaId = parentMetaId,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
    )
    if (entry != null && !entry.isEffectivelyCompleted && entry.progressFraction > 0f) {
        return DownloadWatchStatus(
            progress = entry.progressFraction,
            updatedMs = entry.lastUpdatedEpochMs,
            remainingMs = if (entry.durationMs > 0L) {
                (entry.durationMs - entry.lastPositionMs).coerceAtLeast(0L)
            } else {
                0L
            },
        )
    }
    return DownloadWatchStatus(
        updatedMs = entry?.lastUpdatedEpochMs ?: 0L,
        isWatched = entry?.isEffectivelyCompleted == true || WatchedRepository.isWatched(
            id = parentMetaId,
            type = parentMetaType,
            season = seasonNumber,
            episode = episodeNumber,
        ),
    )
}

// Input is in episode order. Respect a deliberate rewatch and skip unavailable copies.
internal fun List<DownloadItem>.nextDownload(status: (DownloadItem) -> DownloadWatchStatus): DownloadItem? {
    val ready = filter { it.isPlayable }.map { it to status(it) }
    val recent = ready.filter { it.second.updatedMs > 0L }.maxByOrNull { it.second.updatedMs }
    if (recent != null) {
        if (recent.second.progress > 0f) return recent.first
        if (recent.second.isWatched) {
            val next = ready.dropWhile { it.first.id != recent.first.id }.drop(1)
                .firstOrNull { !it.second.isWatched && it.first.seasonNumber != 0 }
            if (next != null) return next.first
        }
    }
    return ready.filter { it.second.progress > 0f }.maxByOrNull { it.second.updatedMs }?.first
        ?: ready.firstOrNull { !it.second.isWatched && it.first.seasonNumber != 0 }?.first
        ?: ready.firstOrNull { !it.second.isWatched }?.first
}
