package com.nuvio.app.features.library

import com.nuvio.app.features.tracking.TrackingListStatus
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.watchedItemKeys
import com.nuvio.app.features.watchprogress.WatchProgressEntry

internal object LibraryStatusRules {
    fun changes(
        items: List<LibraryItem>,
        progress: List<WatchProgressEntry>,
        watched: List<WatchedItem>,
        fullyWatchedSeriesKeys: Set<String>,
    ): List<LibraryStatusChange> {
        if (items.isEmpty()) return emptyList()
        val progressById = progress.groupBy(WatchProgressEntry::parentMetaId)
        val watchedById = watched.groupBy(WatchedItem::id)
        return items.mapNotNull { item ->
            change(
                item = item,
                progress = progressById[item.id].orEmpty(),
                watched = watchedById[item.id].orEmpty(),
                isSeriesFullyWatched = watchedItemKeys(type = item.type, id = item.id).any(fullyWatchedSeriesKeys::contains),
            )
        }
    }

    fun initialStatus(
        item: LibraryItem,
        progress: List<WatchProgressEntry>,
        watched: List<WatchedItem>,
        fullyWatchedSeriesKeys: Set<String>,
    ): TrackingListStatus =
        changes(
            items = listOf(item.copy(status = null, statusUpdatedAt = 0L)),
            progress = progress,
            watched = watched,
            fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
        ).firstOrNull()?.status ?: TrackingListStatus.PLAN_TO_WATCH

    private fun change(
        item: LibraryItem,
        progress: List<WatchProgressEntry>,
        watched: List<WatchedItem>,
        isSeriesFullyWatched: Boolean,
    ): LibraryStatusChange? {
        val isMovie = item.type.equals("movie", ignoreCase = true)
        if (!isMovie && item.type.trim().lowercase() !in LibrarySeriesTypes) return null

        val lastCompletedAt = maxOf(
            watched.maxOfOrNull(WatchedItem::markedAtEpochMs) ?: 0L,
            progress.filter(WatchProgressEntry::isEffectivelyCompleted)
                .maxOfOrNull(WatchProgressEntry::lastUpdatedEpochMs) ?: 0L,
        )
        val lastPlayedAt = progress.filter { entry -> entry.isInProgress }
            .maxOfOrNull(WatchProgressEntry::lastUpdatedEpochMs) ?: 0L
        val lastActivityAt = maxOf(lastCompletedAt, lastPlayedAt)
        if (lastActivityAt <= 0L) return null

        val target = when {
            isMovie -> TrackingListStatus.COMPLETED.takeIf { lastCompletedAt >= lastPlayedAt }
            isSeriesFullyWatched -> TrackingListStatus.COMPLETED
            else -> TrackingListStatus.WATCHING
        } ?: return null
        if (target == item.effectiveStatus) return null

        val statusUpdatedAt = when {
            lastActivityAt > item.statusUpdatedAt -> lastActivityAt
            lastActivityAt == item.statusUpdatedAt &&
                item.effectiveStatus == TrackingListStatus.WATCHING &&
                target == TrackingListStatus.COMPLETED -> lastActivityAt + 1L
            else -> return null
        }
        return LibraryStatusChange(item.id, item.type, target, statusUpdatedAt)
    }
}

private val WatchProgressEntry.isInProgress: Boolean
    get() = !isEffectivelyCompleted && (lastPositionMs > 0L || (normalizedProgressPercent ?: 0f) > 0f)
