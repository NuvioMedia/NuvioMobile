package com.nuvio.app.features.calendar

import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.notifications.isSeriesLibraryType
import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.simkl.SimklListStatus
import com.nuvio.app.features.simkl.simklLibraryStatusDefinitions
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watchprogress.WatchProgressEntry

internal const val CALENDAR_MAX_TARGETS = 150
internal const val CALENDAR_RECENT_PROGRESS_MS = 90L * CALENDAR_DAY_MS

internal fun calendarTargets(
    library: List<LibraryItem>,
    progress: List<WatchProgressEntry>,
    nowMs: Long,
    isDropped: (String) -> Boolean = { false },
    watched: List<WatchedItem> = emptyList(),
    limit: Int = CALENDAR_MAX_TARGETS,
): List<CalendarTarget> {
    val targets = LinkedHashMap<String, CalendarTarget>()
    val recentCutoff = nowMs - CALENDAR_RECENT_PROGRESS_MS
    val droppedInLibrary = library.asSequence().filter { it.isPausedOrDropped() }.mapTo(HashSet()) { it.id }
    val recentProgress = progress.asSequence()
        .filter {
            isSeriesLibraryType(it.parentMetaType) &&
                it.lastUpdatedEpochMs >= recentCutoff &&
                it.parentMetaId.isTrackable()
        }
        .map { entry ->
            entry.lastUpdatedEpochMs to CalendarTarget(
                contentId = entry.parentMetaId,
                contentType = entry.parentMetaType,
                name = entry.title,
                poster = entry.poster,
                background = entry.background,
                logo = entry.logo,
            )
        }
    val recentWatches = watched.asSequence()
        .filter { isSeriesLibraryType(it.type) && it.markedAtEpochMs >= recentCutoff && it.id.isTrackable() }
        .map { item ->
            item.markedAtEpochMs to CalendarTarget(
                contentId = item.id,
                contentType = item.type,
                name = item.name,
                poster = item.poster,
                background = null,
                logo = null,
            )
        }
    (recentProgress + recentWatches)
        .filterNot { (_, target) -> isDropped(target.contentId) || target.contentId in droppedInLibrary }
        .sortedByDescending { (watchedAt, _) -> watchedAt }
        .forEach { (_, target) -> targets.getOrPut(target.contentId) { target } }
    library.asSequence()
        .filter { isSeriesLibraryType(it.type) && it.id.isTrackable() }
        .filterNot { isDropped(it.id) || it.isPausedOrDropped() }
        .sortedWith(compareBy<LibraryItem> { it.followRank() }.thenByDescending { it.savedAtEpochMs })
        .forEach { item ->
            targets.getOrPut(item.id) {
                CalendarTarget(
                    contentId = item.id,
                    contentType = item.type,
                    name = item.name,
                    poster = item.poster,
                    background = item.banner,
                    logo = item.logo,
                )
            }
        }
    return targets.values.take(limit)
}

private val simklStatusByListKey = simklLibraryStatusDefinitions.associate { it.key to it.status }

private fun LibraryItem.simklStatus(): SimklListStatus? = listKeys.firstNotNullOfOrNull(simklStatusByListKey::get)

internal fun LibraryItem.isPausedOrDropped(): Boolean =
    simklStatus() == SimklListStatus.DROPPED || simklStatus() == SimklListStatus.ON_HOLD

private fun LibraryItem.followRank(): Int = when (simklStatus()) {
    SimklListStatus.WATCHING -> 0
    null -> 1
    SimklListStatus.PLAN_TO_WATCH -> 2
    else -> 3
}

private fun String.isTrackable(): Boolean = isNotBlank() && !ServerItemRef.isServerId(this)
