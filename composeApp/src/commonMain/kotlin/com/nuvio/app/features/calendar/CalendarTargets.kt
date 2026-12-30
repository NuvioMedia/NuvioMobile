package com.nuvio.app.features.calendar

import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.mdblist.MDBLIST_DYNAMIC_LIST_KEY_PREFIX
import com.nuvio.app.features.mdblist.MDBLIST_EXTERNAL_LIST_KEY_PREFIX
import com.nuvio.app.features.mdblist.MDBLIST_LIKED_LIST_KEY_PREFIX
import com.nuvio.app.features.notifications.isSeriesLibraryType
import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.simkl.SimklListStatus
import com.nuvio.app.features.simkl.simklLibraryStatusDefinitions
import com.nuvio.app.features.tracking.TrackingListStatus
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watchprogress.WatchProgressEntry

internal const val CALENDAR_MAX_TARGETS = 150
internal const val CALENDAR_RECENT_PROGRESS_MS = 90L * CALENDAR_DAY_MS
private const val AMBIGUOUS_SIBLING = "__ambiguous__"
private val VIDEO_SERIES_NAMESPACES = setOf("kitsu", "mal", "anilist", "anidb", "tmdb", "tvdb", "trakt", "simkl")

internal fun calendarTargets(
    library: List<LibraryItem>,
    progress: List<WatchProgressEntry>,
    nowMs: Long,
    isDropped: (String) -> Boolean = { false },
    watched: List<WatchedItem> = emptyList(),
    siblings: Map<String, Set<String>> = emptyMap(),
    upcomingIds: Set<String> = emptySet(),
    limit: Int = CALENDAR_MAX_TARGETS,
): List<CalendarTarget> {
    val targets = ArrayList<CalendarTarget>()
    val followedIds = HashSet<String>()
    fun follow(target: CalendarTarget) {
        val ids = siblings.validSiblingIds(target.contentId)
        if (ids.any { it in followedIds }) return
        followedIds += ids
        targets += target
    }
    val recentCutoff = nowMs - CALENDAR_RECENT_PROGRESS_MS
    val droppedInLibrary = library.asSequence().filter { it.isPausedOrDropped() }.mapTo(HashSet()) { it.id }
    fun isLeftOut(contentId: String) = isDropped(contentId) || contentId in droppedInLibrary
    val progressHistory = progress.asSequence()
        .filter { isSeriesLibraryType(it.parentMetaType) && it.parentMetaId.isTrackable() }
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
    val watchHistory = watched.asSequence()
        .filter { isSeriesLibraryType(it.type) && it.id.isTrackable() }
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
    val history = (progressHistory + watchHistory)
        .filterNot { (_, target) -> isLeftOut(target.contentId) }
        .sortedByDescending { (watchedAt, _) -> watchedAt }
        .toList()
    history.asSequence()
        .filter { (watchedAt, _) -> watchedAt >= recentCutoff }
        .forEach { (_, target) -> follow(target) }
    val (completedLibrary, activeLibrary) = library.asSequence()
        .filter { isSeriesLibraryType(it.type) && it.id.isTrackable() && it.isFollowedList() }
        .filterNot { isDropped(it.id) || it.isPausedOrDropped() }
        .sortedWith(compareBy<LibraryItem> { it.followRank() }.thenByDescending { it.savedAtEpochMs })
        .partition { it.simklStatus() == SimklListStatus.COMPLETED }
    activeLibrary.forEach { follow(it.toCalendarTarget()) }
    history.forEach { (_, target) -> follow(target) }
    completedLibrary.forEach { follow(it.toCalendarTarget()) }
    val upcomingPastLimit = targets.drop(limit).filter { target ->
        siblings.validSiblingIds(target.contentId).any { it in upcomingIds }
    }
    return targets.take(limit) + upcomingPastLimit
}

private fun LibraryItem.toCalendarTarget(): CalendarTarget = CalendarTarget(
    contentId = id,
    contentType = type,
    name = name,
    poster = poster,
    background = banner,
    logo = logo,
)

internal fun Map<String, Set<String>>.validSiblingIds(id: String): Set<String> {
    val known = this[id] ?: return setOf(id)
    if (AMBIGUOUS_SIBLING in known) return setOf(id)
    return known.filterTo(HashSet()) { sibling -> this[sibling]?.contains(AMBIGUOUS_SIBLING) != true } + id
}

internal fun videoSeriesId(videoId: String): String? {
    val first = videoId.indexOf(':')
    if (first <= 0) return null
    if (videoId.startsWith("tt") && first > 2 && (2 until first).all { videoId[it].isDigit() }) {
        return videoId.substring(0, first)
    }
    val second = videoId.indexOf(':', first + 1)
    if (second <= first + 1) return null
    if (VIDEO_SERIES_NAMESPACES.none { it.length == first && videoId.regionMatches(0, it, 0, first, ignoreCase = true) }) {
        return null
    }
    return videoId.substring(0, second)
}

private val readOnlyMdbListPrefixes = listOf(
    MDBLIST_DYNAMIC_LIST_KEY_PREFIX,
    MDBLIST_EXTERNAL_LIST_KEY_PREFIX,
    MDBLIST_LIKED_LIST_KEY_PREFIX,
)

internal fun LibraryItem.isFollowedList(): Boolean =
    listKeys.isEmpty() || listKeys.any { key -> readOnlyMdbListPrefixes.none { key.startsWith(it) } }

private val simklStatusByListKey = simklLibraryStatusDefinitions.associate { it.key to it.status }

private fun LibraryItem.simklStatus(): SimklListStatus? = listKeys.firstNotNullOfOrNull(simklStatusByListKey::get)

internal fun LibraryItem.isPausedOrDropped(): Boolean =
    simklStatus() == SimklListStatus.DROPPED || simklStatus() == SimklListStatus.ON_HOLD ||
        status == TrackingListStatus.DROPPED || status == TrackingListStatus.ON_HOLD

private fun LibraryItem.followRank(): Int = when (simklStatus()) {
    SimklListStatus.WATCHING -> 0
    null -> 1
    SimklListStatus.PLAN_TO_WATCH -> 2
    else -> 3
}

private fun String.isTrackable(): Boolean = isNotBlank() && !ServerItemRef.isServerId(this)
