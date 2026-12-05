package com.nuvio.app.features.home

import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import com.nuvio.app.features.calendar.CalendarSeries
import com.nuvio.app.features.calendar.PREMIERE_LEAD_MS
import com.nuvio.app.features.calendar.PREMIERE_WINDOW_MS
import com.nuvio.app.features.calendar.hasConflictingNamespaceId
import com.nuvio.app.features.calendar.isEpisodicPremiereType
import com.nuvio.app.features.calendar.normalizePremiereTitle
import com.nuvio.app.features.calendar.premiereEpisode
import com.nuvio.app.features.calendar.validSiblingIds
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.buildContinueWatchingEpisodeSubtitle
import com.nuvio.app.features.watchprogress.nextUpDismissKey
import com.nuvio.app.features.watchprogress.resolvedProgressKey

internal const val PREMIERE_REFRESH_DELAY_MS = 5_000L
internal const val PREMIERE_RECHECK_MARGIN_MS = 1_000L
internal const val PREMIERE_RECHECK_MAX_WAIT_MS = 6 * 60 * 60_000L

internal fun libraryPremiereItems(
    series: List<CalendarSeries>,
    nowMs: Long,
    dismissedNextUpKeys: Set<String>,
    showUnairedNextUp: Boolean,
): Map<String, Pair<Long, ContinueWatchingItem>> = series.mapNotNull { entry ->
    val premiere = entry.premiereEpisode() ?: return@mapNotNull null
    val releasedAt = parseEpisodeReleaseEpochMs(premiere.released) ?: return@mapNotNull null
    val hasAired = releasedAt <= nowMs
    val inWindow = if (hasAired) {
        nowMs - releasedAt <= PREMIERE_WINDOW_MS
    } else {
        showUnairedNextUp && releasedAt - nowMs <= PREMIERE_LEAD_MS
    }
    if (!inWindow) return@mapNotNull null
    if (nextUpDismissKey(entry.contentId, 1, 0) in dismissedNextUpKeys) return@mapNotNull null
    val item = ContinueWatchingItem(
        parentMetaId = entry.contentId,
        parentMetaType = entry.contentType,
        videoId = premiere.videoId,
        title = entry.name,
        subtitle = buildContinueWatchingEpisodeSubtitle(
            seasonNumber = 1,
            episodeNumber = 1,
            episodeTitle = premiere.title,
        ),
        imageUrl = premiere.thumbnail ?: entry.background ?: entry.poster,
        logo = entry.logo,
        poster = entry.poster,
        background = entry.background,
        seasonNumber = 1,
        episodeNumber = 1,
        episodeTitle = premiere.title,
        episodeThumbnail = premiere.thumbnail,
        released = premiere.released,
        isNextUp = true,
        nextUpSeedSeasonNumber = 1,
        nextUpSeedEpisodeNumber = 0,
        resumePositionMs = 0L,
        durationMs = 0L,
        progressFraction = 0f,
        isReleaseAlert = hasAired,
        isPremiere = true,
    )
    entry.contentId to ((if (hasAired) releasedAt else 0L) to item)
}.toMap()

internal fun Map<String, Pair<Long, ContinueWatchingItem>>.withLibraryPremieres(
    premieres: Map<String, Pair<Long, ContinueWatchingItem>>,
    inProgressEntries: List<WatchProgressEntry> = emptyList(),
    cachedInProgressByProgressKey: Map<String, ContinueWatchingItem> = emptyMap(),
    siblings: Map<String, Set<String>> = emptyMap(),
): Map<String, Pair<Long, ContinueWatchingItem>> {
    if (premieres.isEmpty()) return this
    val shownIds = HashSet<String>()
    val shownIdsByTitle = HashMap<String, MutableList<Set<String>>>()
    fun recordShown(contentId: String, title: String) {
        val ids = validSiblingIds(contentId, siblings)
        shownIds += ids
        val normalizedTitle = normalizePremiereTitle(title)
        if (normalizedTitle.isNotEmpty()) {
            shownIdsByTitle.getOrPut(normalizedTitle) { ArrayList() }.add(ids)
        }
    }
    for ((contentId, pair) in this) {
        recordShown(contentId, pair.second.title)
    }
    for (entry in inProgressEntries) {
        if (!entry.parentMetaType.isEpisodicPremiereType()) continue
        val resolvedTitle = entry.title
            .takeIf { it.isNotBlank() && !it.equals(entry.parentMetaId, ignoreCase = true) }
            ?: cachedInProgressByProgressKey[entry.resolvedProgressKey()]?.title
            ?: entry.title
        recordShown(entry.parentMetaId, resolvedTitle)
    }
    val added = LinkedHashMap<String, Pair<Long, ContinueWatchingItem>>()
    for ((contentId, pair) in premieres) {
        val ids = validSiblingIds(contentId, siblings)
        if (ids.any { it in shownIds }) continue
        val normalizedTitle = normalizePremiereTitle(pair.second.title)
        val matchesByTitle = normalizedTitle.isNotEmpty() &&
            shownIdsByTitle[normalizedTitle].orEmpty().any { existingIds ->
                !hasConflictingNamespaceId(ids, existingIds)
            }
        if (matchesByTitle) continue
        shownIds += ids
        if (normalizedTitle.isNotEmpty()) {
            shownIdsByTitle.getOrPut(normalizedTitle) { ArrayList() }.add(ids)
        }
        added[contentId] = pair
    }
    return if (added.isEmpty()) this else this + added
}

internal fun nextLibraryPremiereChangeMs(series: List<CalendarSeries>, nowMs: Long): Long? =
    series.asSequence()
        .mapNotNull { entry -> entry.premiereEpisode()?.released?.let(::parseEpisodeReleaseEpochMs) }
        .flatMap { releasedAt -> sequenceOf(releasedAt - PREMIERE_LEAD_MS, releasedAt, releasedAt + PREMIERE_WINDOW_MS) }
        .filter { it > nowMs }
        .minOrNull()
