package com.nuvio.app.features.calendar

import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.notifications.isSeriesLibraryType
import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.simkl.SimklListStatus

internal const val PREMIERE_LEAD_MS = 7 * CALENDAR_DAY_MS
internal const val PREMIERE_WINDOW_MS = 60 * CALENDAR_DAY_MS
internal const val CALENDAR_MAX_PREMIERE_CANDIDATES = 50

private val YEAR_PATTERN = Regex("\\d{4}")

internal fun String?.isEpisodicPremiereType(): Boolean =
    this != null && (isSeriesLibraryType(this) || equals("anime", ignoreCase = true))

internal fun validSiblingIds(id: String, siblings: Map<String, Set<String>>): Set<String> {
    val mapped = siblings[id] ?: return setOf(id)
    if (mapped.isEmpty() || mapped.any { it.startsWith("__") }) return setOf(id)
    return buildSet(mapped.size + 1) {
        add(id)
        for (sibling in mapped) {
            if (sibling.startsWith("__")) continue
            if (siblings[sibling]?.any { it.startsWith("__") } == true) continue
            add(sibling)
        }
    }
}

internal fun normalizePremiereTitle(title: String?): String {
    val raw = title?.trim().orEmpty()
    if (raw.isEmpty()) return ""
    val normalized = raw.lowercase()
    val sb = StringBuilder(normalized.length)
    var lastWasSpace = true
    for (ch in normalized) {
        if (ch.isLetterOrDigit() ||
            ch.isSurrogate() ||
            ch.category == CharCategory.NON_SPACING_MARK ||
            ch.category == CharCategory.COMBINING_SPACING_MARK ||
            ch.category == CharCategory.ENCLOSING_MARK
        ) {
            sb.append(ch)
            lastWasSpace = false
        } else if (!lastWasSpace) {
            sb.append(' ')
            lastWasSpace = true
        }
    }
    if (sb.isNotEmpty() && sb[sb.length - 1] == ' ') {
        sb.setLength(sb.length - 1)
    }
    return sb.toString()
}

private fun normalizeContentIdValue(id: String): String {
    val trimmed = id.trim()
    if (trimmed.startsWith("imdb:", ignoreCase = true) && trimmed.length > 5) {
        val bare = trimmed.substring(5).trim()
        if (bare.startsWith("tt", ignoreCase = true) && bare.length > 2 && bare[2].isDigit()) {
            return bare.lowercase()
        }
    }
    return trimmed.lowercase()
}

private fun contentIdNamespace(id: String): String? {
    val normalized = normalizeContentIdValue(id)
    if (normalized.isEmpty()) return null
    if (normalized.startsWith("tt") && normalized.length > 2 && normalized[2].isDigit()) {
        return "imdb"
    }
    val colonIndex = normalized.indexOf(':')
    if (colonIndex > 0) {
        return normalized.substring(0, colonIndex)
    }
    return null
}

internal fun hasConflictingNamespaceId(firstIds: Set<String>, secondIds: Set<String>): Boolean {
    if (firstIds.isEmpty() || secondIds.isEmpty()) return false
    val firstByNamespace = HashMap<String, MutableSet<String>>()
    for (id in firstIds) {
        val normalized = normalizeContentIdValue(id)
        val ns = contentIdNamespace(normalized) ?: continue
        firstByNamespace.getOrPut(ns) { HashSet() }.add(normalized)
    }
    if (firstByNamespace.isEmpty()) return false
    val secondByNamespace = HashMap<String, MutableSet<String>>()
    for (id in secondIds) {
        val normalized = normalizeContentIdValue(id)
        val ns = contentIdNamespace(normalized) ?: continue
        if (ns in firstByNamespace) {
            secondByNamespace.getOrPut(ns) { HashSet() }.add(normalized)
        }
    }
    for ((ns, secondNsIds) in secondByNamespace) {
        val firstNsIds = firstByNamespace[ns] ?: continue
        if (firstNsIds.none { it in secondNsIds }) {
            return true
        }
    }
    return false
}

private fun LibraryItem.premiereCandidateIds(siblings: Map<String, Set<String>>): Set<String> = buildSet {
    fun addWithSiblings(rawId: String?) {
        val candidate = rawId?.trim().orEmpty()
        if (candidate.isEmpty()) return
        addAll(validSiblingIds(candidate, siblings))
        val normalized = normalizeContentIdValue(candidate)
        if (normalized != candidate) {
            addAll(validSiblingIds(normalized, siblings))
        }
    }
    addWithSiblings(id)
    addWithSiblings(imdbId)
    addWithSiblings(tmdbId?.let { "tmdb:$it" })
    addWithSiblings(traktId?.let { "trakt:$it" })
    val providerItemId = trackingProviderItemId?.trim().orEmpty()
    if (providerItemId.isNotEmpty()) {
        if (trackingProviderId.equals("mdblist", ignoreCase = true) && ':' !in providerItemId) {
            addWithSiblings("mdblist:$providerItemId")
        } else {
            addWithSiblings(providerItemId)
        }
    }
}

internal fun calendarPremiereCandidates(
    library: List<LibraryItem>,
    progressContentIds: Set<String>,
    watchedContentIds: Set<String>,
    siblings: Map<String, Set<String>>,
    isDropped: (String) -> Boolean,
    currentYear: Int,
    limit: Int = CALENDAR_MAX_PREMIERE_CANDIDATES,
    watchedIdsByTitle: Map<String, List<Set<String>>> = emptyMap(),
): List<CalendarTarget> {
    val seenIds = HashSet<String>()
    val candidates = ArrayList<CalendarTarget>()
    library.asSequence()
        .filter { item ->
            item.type.isEpisodicPremiereType() &&
                item.id.isNotBlank() &&
                !ServerItemRef.isServerId(item.id) &&
                item.isFollowedList()
        }
        .filter { item -> releaseStartYear(item.releaseInfo)?.let { it >= currentYear - 1 } ?: true }
        .sortedByDescending { it.savedAtEpochMs }
        .forEach { item ->
            if (candidates.size >= limit) return@forEach
            val ids = item.premiereCandidateIds(siblings)
            if (ids.any { it in seenIds }) return@forEach
            val normalizedTitle = normalizePremiereTitle(item.name)
            val isWatchedOrDropped =
                item.simklStatus() == SimklListStatus.COMPLETED ||
                    item.isPausedOrDropped() ||
                    ids.any(isDropped) ||
                    ids.any { id -> id in progressContentIds || id in watchedContentIds } ||
                    (normalizedTitle.isNotEmpty() &&
                        watchedIdsByTitle[normalizedTitle].orEmpty().any { watchedIds ->
                            !hasConflictingNamespaceId(ids, watchedIds)
                        })
            if (isWatchedOrDropped) return@forEach
            seenIds += ids
            candidates += CalendarTarget(
                contentId = item.id,
                contentType = item.type,
                name = item.name,
                poster = item.poster,
                background = item.banner,
                logo = item.logo,
            )
        }
    return candidates
}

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
