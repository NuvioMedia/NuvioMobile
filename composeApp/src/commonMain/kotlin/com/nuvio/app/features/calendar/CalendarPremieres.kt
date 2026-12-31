package com.nuvio.app.features.calendar

import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.notifications.isSeriesLibraryType
import com.nuvio.app.features.servers.ServerItemRef

internal const val PREMIERE_LEAD_MS = 7 * CALENDAR_DAY_MS
internal const val PREMIERE_WINDOW_MS = 7 * CALENDAR_DAY_MS
internal const val CALENDAR_MAX_PREMIERE_CANDIDATES = 50

private val YEAR_PATTERN = Regex("\\d{4}")

internal fun calendarPremiereCandidates(
    library: List<LibraryItem>,
    progressContentIds: Set<String>,
    progressSeriesIds: Set<String>,
    watchedContentIds: Set<String>,
    siblings: Map<String, Set<String>>,
    isDropped: (String) -> Boolean,
    currentYear: Int,
    limit: Int = CALENDAR_MAX_PREMIERE_CANDIDATES,
): List<CalendarTarget> = library.asSequence()
    .filter { item ->
        isSeriesLibraryType(item.type) &&
            item.id.isNotBlank() &&
            !ServerItemRef.isServerId(item.id) &&
            item.isFollowedList()
    }
    .filter { item -> releaseStartYear(item.releaseInfo)?.let { it >= currentYear - 1 } ?: true }
    .filterNot { item ->
        item.id in progressSeriesIds || siblings.validSiblingIds(item.id).any { id ->
            id in progressContentIds || id in watchedContentIds
        }
    }
    .filterNot { item -> isDropped(item.id) || item.isPausedOrDropped() }
    .distinctBy { it.id }
    .sortedByDescending { it.savedAtEpochMs }
    .take(limit)
    .map { item ->
        CalendarTarget(
            contentId = item.id,
            contentType = item.type,
            name = item.name,
            poster = item.poster,
            background = item.banner,
            logo = item.logo,
        )
    }
    .toList()

internal fun releaseStartYear(releaseInfo: String?): Int? =
    releaseInfo?.let { YEAR_PATTERN.find(it)?.value?.toIntOrNull() }

internal fun CalendarSeries.premiereEpisode(): CalendarEpisode? =
    episodes.firstOrNull { it.season == 1 && it.episode == 1 }

internal fun needsPremiereCheck(series: CalendarSeries?, nowMs: Long): Boolean {
    if (series == null || series.episodes.isEmpty()) return true
    val premiere = series.premiereEpisode() ?: return false
    val releasedAt = parseEpisodeReleaseEpochMs(premiere.released) ?: return true
    return releasedAt > nowMs - PREMIERE_WINDOW_MS
}
