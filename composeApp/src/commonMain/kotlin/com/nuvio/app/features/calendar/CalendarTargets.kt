package com.nuvio.app.features.calendar

import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.notifications.isSeriesLibraryType
import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.watchprogress.WatchProgressEntry

internal const val CALENDAR_MAX_TARGETS = 150
internal const val CALENDAR_RECENT_PROGRESS_MS = 90L * CALENDAR_DAY_MS

internal fun calendarTargets(
    library: List<LibraryItem>,
    progress: List<WatchProgressEntry>,
    nowMs: Long,
    isDropped: (String) -> Boolean = { false },
    limit: Int = CALENDAR_MAX_TARGETS,
): List<CalendarTarget> {
    val targets = LinkedHashMap<String, CalendarTarget>()
    val recentCutoff = nowMs - CALENDAR_RECENT_PROGRESS_MS
    progress.asSequence()
        .filter {
            isSeriesLibraryType(it.parentMetaType) &&
                it.lastUpdatedEpochMs >= recentCutoff &&
                it.parentMetaId.isTrackable()
        }
        .filterNot { isDropped(it.parentMetaId) }
        .sortedByDescending { it.lastUpdatedEpochMs }
        .forEach { entry ->
            targets.getOrPut(entry.parentMetaId) {
                CalendarTarget(
                    contentId = entry.parentMetaId,
                    contentType = entry.parentMetaType,
                    name = entry.title,
                    poster = entry.poster,
                    background = entry.background,
                    logo = entry.logo,
                )
            }
        }
    library.asSequence()
        .filter { isSeriesLibraryType(it.type) && it.id.isTrackable() }
        .filterNot { isDropped(it.id) }
        .sortedByDescending { it.savedAtEpochMs }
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

private fun String.isTrackable(): Boolean = isNotBlank() && !ServerItemRef.isServerId(this)
