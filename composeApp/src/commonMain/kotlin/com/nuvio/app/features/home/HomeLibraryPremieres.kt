package com.nuvio.app.features.home

import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import com.nuvio.app.features.calendar.CalendarSeries
import com.nuvio.app.features.calendar.PREMIERE_LEAD_MS
import com.nuvio.app.features.calendar.PREMIERE_WINDOW_MS
import com.nuvio.app.features.calendar.premiereEpisode
import com.nuvio.app.features.calendar.videoSeriesId
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import com.nuvio.app.features.watchprogress.buildContinueWatchingEpisodeSubtitle
import com.nuvio.app.features.watchprogress.nextUpDismissKey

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
): Map<String, Pair<Long, ContinueWatchingItem>> {
    val added = premieres.filterKeys { it !in this }
    return if (added.isEmpty()) this else this + added
}

internal fun List<ContinueWatchingItem>.withoutShownPremieres(): List<ContinueWatchingItem> {
    if (none { it.isPremiere }) return this
    val shown = filterNot { it.isPremiere }
    val shownIds = shown.flatMapTo(HashSet()) { it.premiereMatchIds() }
    val shownByName by lazy(LazyThreadSafetyMode.NONE) { shown.groupBy { normalizePremiereName(it.title) } }
    return filterNot { item ->
        if (!item.isPremiere) return@filterNot false
        val id = item.parentMetaId
        if (id in shownIds) return@filterNot true
        val name = normalizePremiereName(item.title)
        val namespace = idNamespace(id)
        name.isNotEmpty() && shownByName[name].orEmpty().any { other ->
            namespace == null || other.premiereMatchIds().none { it != id && idNamespace(it) == namespace }
        }
    }
}

private fun ContinueWatchingItem.premiereMatchIds(): Set<String> = setOfNotNull(parentMetaId, videoSeriesId(videoId))

private fun idNamespace(id: String): String? = when {
    id.startsWith("tt") -> "imdb"
    ':' in id -> id.substringBefore(':').lowercase()
    else -> null
}

internal fun normalizePremiereName(name: String?): String {
    val builder = StringBuilder()
    var pendingSpace = false
    name.orEmpty().lowercase().forEach { char ->
        if (char.isLetterOrDigit()) {
            if (pendingSpace && builder.isNotEmpty()) builder.append(' ')
            pendingSpace = false
            builder.append(char)
        } else {
            pendingSpace = true
        }
    }
    return builder.toString()
}

internal fun nextLibraryPremiereChangeMs(series: List<CalendarSeries>, nowMs: Long): Long? =
    series.asSequence()
        .mapNotNull { entry -> entry.premiereEpisode()?.released?.let(::parseEpisodeReleaseEpochMs) }
        .flatMap { releasedAt -> sequenceOf(releasedAt - PREMIERE_LEAD_MS, releasedAt, releasedAt + PREMIERE_WINDOW_MS) }
        .filter { it > nowMs }
        .minOrNull()
