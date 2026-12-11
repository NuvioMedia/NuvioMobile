package com.nuvio.app.features.trakt

import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.watchedItemKey
import com.nuvio.app.features.watching.sync.TraktWatchedProjection
import com.nuvio.app.features.watching.sync.TraktWatchedProjectionCandidate
import com.nuvio.app.features.watching.sync.ambiguousTraktWatchedShowIds
import com.nuvio.app.features.watching.sync.buildTraktWatchedProjection
import com.nuvio.app.features.watching.sync.traktWatchedContentIds
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressSourceTraktHistory
import com.nuvio.app.features.watchprogress.WatchProgressSourceTraktPlayback
import com.nuvio.app.features.watchprogress.WatchProgressSourceTraktShowProgress
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId

internal class TraktSnapshotProjection private constructor(
    val progress: List<WatchProgressEntry>,
    val watchedItems: List<WatchedItem>,
    val extraWatchedKeys: Set<String>,
    val watchedMovieIds: Set<String>,
    val watchedShowEpisodes: Map<String, Set<Pair<Int, Int>>>,
    val showIdSiblings: Map<String, Set<String>>,
    private val recentNextUp: List<WatchProgressEntry>,
    private val furthestNextUp: List<WatchProgressEntry>,
    private val droppedKeys: Set<String>,
    private val watchedCandidates: List<TraktWatchedProjectionCandidate>,
    private val history: List<WatchProgressEntry>,
) {
    fun withUpdatedPlayback(snapshot: TraktSyncSnapshot): TraktSnapshotProjection =
        TraktSnapshotProjection(
            progress = mergedProgress(
                history,
                snapshot.playback.mapNotNull(TraktSyncPlayback::toProgressEntry),
                watchedMovieIds,
                watchedShowEpisodes,
                showIdSiblings,
                droppedKeys,
            ),
            watchedItems = watchedItems,
            extraWatchedKeys = extraWatchedKeys,
            watchedMovieIds = watchedMovieIds,
            watchedShowEpisodes = watchedShowEpisodes,
            showIdSiblings = showIdSiblings,
            recentNextUp = recentNextUp,
            furthestNextUp = furthestNextUp,
            droppedKeys = droppedKeys,
            watchedCandidates = watchedCandidates,
            history = history,
        )

    fun watchedInAddonNumbering(mappings: Map<String, Map<Pair<Int, Int>, EpisodeMappingEntry>>): TraktWatchedProjection {
        if (mappings.isEmpty()) return TraktWatchedProjection(watchedItems, extraWatchedKeys)
        return watchedProjection(watchedCandidates.map { it.inAddonNumbering(mappings) })
    }

    fun watchedShowKeys(contentId: String): Pair<Set<String>, Set<Pair<Int, Int>>>? {
        val key = contentId.trim()
        val candidates = listOf(key, traktCanonicalContentId(key))
        val keys = linkedSetOf<String>()
        candidates.filter(watchedShowEpisodes::containsKey).forEach { found ->
            keys += found
            showIdSiblings[found].orEmpty().filterTo(keys) { it != AMBIGUOUS_SIBLING }
        }
        if (keys.isEmpty()) return null
        val episodes = watchedCandidates.mapNotNullTo(linkedSetOf()) { candidate ->
            val season = candidate.item.season ?: return@mapNotNullTo null
            val episode = candidate.item.episode ?: return@mapNotNullTo null
            (season to episode).takeIf { candidate.contentIds.any(keys::contains) }
        }
        return keys to episodes
    }

    fun nextUp(preferFurthestEpisode: Boolean): List<WatchProgressEntry> =
        if (preferFurthestEpisode) furthestNextUp else recentNextUp

    fun isHidden(contentId: String): Boolean {
        if (droppedKeys.isEmpty()) return false
        val key = contentId.trim()
        if (key in droppedKeys || traktCanonicalContentId(key) in droppedKeys) return true
        return showIdSiblings[key].orEmpty().any { it != AMBIGUOUS_SIBLING && it in droppedKeys }
    }

    companion object {
        val Empty = create(TraktSyncSnapshot())

        fun create(snapshot: TraktSyncSnapshot): TraktSnapshotProjection {
            val siblings = linkedMapOf<String, MutableSet<String>>()
            snapshot.watchedShows.forEach { show ->
                val keys = show.media.ids.showKeys()
                if (keys.size <= 1) return@forEach
                keys.forEach { key ->
                    val existing = siblings[key]
                    if (existing != null) {
                        existing.clear()
                        existing.add(AMBIGUOUS_SIBLING)
                    } else {
                        siblings[key] = (keys - key).toMutableSet()
                    }
                }
            }
            val ambiguous = siblings.filterValues { AMBIGUOUS_SIBLING in it }.keys

            val episodesByKey = linkedMapOf<String, MutableSet<Pair<Int, Int>>>()
            snapshot.watchedShows.forEach { show ->
                val keys = show.media.ids.showKeys().filter { it !in ambiguous }
                if (keys.isEmpty()) return@forEach
                val episodes = show.countedEpisodes().mapTo(linkedSetOf()) { it.season to it.number }
                if (episodes.isNotEmpty()) {
                    keys.forEach { key -> episodesByKey.getOrPut(key) { linkedSetOf() }.addAll(episodes) }
                }
            }

            val droppedKeys = snapshot.droppedShows.flatMapTo(linkedSetOf()) { it.ids.showKeys() }
            val watchedMovies = snapshot.watchedMovies.filter { it.plays > 0 }
            val watchedMovieIds = watchedMovies.flatMapTo(linkedSetOf()) { it.media.ids.movieKeys() }

            val visibleShows = snapshot.watchedShows.filterNot { show ->
                show.media.ids.showKeys().any { it in droppedKeys }
            }
            val recentNextUp = visibleShows.mapNotNull { show -> show.nextUpSeed(false, siblings) }
                .sortedByDescending(WatchProgressEntry::lastUpdatedEpochMs)
            val furthestNextUp = visibleShows.mapNotNull { show -> show.nextUpSeed(true, siblings) }
                .sortedByDescending(WatchProgressEntry::lastUpdatedEpochMs)

            val playback = snapshot.playback.mapNotNull(TraktSyncPlayback::toProgressEntry)
            val history = visibleShows.mapNotNull(TraktSyncShow::latestWatchedEpisode)
            val progress = mergedProgress(history, playback, watchedMovieIds, episodesByKey, siblings, droppedKeys)

            val watchedCandidates = watchedCandidates(watchedMovies, snapshot.watchedShows)
            val watched = watchedProjection(watchedCandidates)

            return TraktSnapshotProjection(
                progress = progress,
                watchedItems = watched.items,
                extraWatchedKeys = watched.extraWatchedKeys,
                watchedMovieIds = watchedMovieIds,
                watchedShowEpisodes = episodesByKey,
                showIdSiblings = siblings,
                recentNextUp = recentNextUp,
                furthestNextUp = furthestNextUp,
                droppedKeys = droppedKeys,
                watchedCandidates = watchedCandidates,
                history = history,
            )
        }
    }
}

private fun mergedProgress(
    history: List<WatchProgressEntry>,
    playback: List<WatchProgressEntry>,
    watchedMovieIds: Set<String>,
    episodesByKey: Map<String, Set<Pair<Int, Int>>>,
    siblings: Map<String, Set<String>>,
    droppedKeys: Set<String>,
): List<WatchProgressEntry> = mergeProgress(history, playback)
    .filterNot { entry ->
        entry.source == WatchProgressSourceTraktPlayback &&
            entry.isKnownWatchedPlayback(watchedMovieIds, episodesByKey, siblings)
    }
    .filterNot { entry -> entry.parentMetaId in droppedKeys }
    .sortedByDescending(WatchProgressEntry::lastUpdatedEpochMs)

internal const val AMBIGUOUS_SIBLING = "__ambiguous__"
private const val TRAKT_PLAYBACK_COMPLETION_PERCENT = 90f

internal fun traktCanonicalContentId(contentId: String): String {
    val parsed = parseTraktContentIds(contentId)
    return parsed.imdb?.takeIf(String::isNotBlank)
        ?: parsed.tmdb?.let { "tmdb:$it" }
        ?: parsed.trakt?.let { "trakt:$it" }
        ?: contentId.trim()
}

internal fun TraktSyncIds.contentId(): String =
    imdb?.takeIf(String::isNotBlank)
        ?: tmdb?.let { "tmdb:$it" }
        ?: trakt?.let { "trakt:$it" }
        ?: ""

internal fun TraktSyncIds.showKeys(): List<String> = buildList {
    imdb?.takeIf(String::isNotBlank)?.let(::add)
    tmdb?.let { add("tmdb:$it") }
    trakt?.let { add("trakt:$it") }
}

private fun TraktSyncIds.movieKeys(): List<String> = buildList {
    addAll(showKeys())
    slug?.takeIf(String::isNotBlank)?.let(::add)
}

private fun TraktSyncIds.watchedContentIds(): List<String> =
    traktWatchedContentIds(imdb = imdb, tmdb = tmdb, tvdb = tvdb, trakt = trakt, slug = slug)

internal fun traktProgressKey(entry: WatchProgressEntry): String =
    if (entry.seasonNumber != null && entry.episodeNumber != null) {
        "${entry.parentMetaId}_s${entry.seasonNumber}e${entry.episodeNumber}"
    } else {
        entry.parentMetaId
    }

private fun watchedCandidates(
    movies: List<TraktSyncMovie>,
    shows: List<TraktSyncShow>,
): List<TraktWatchedProjectionCandidate> {
    val candidates = mutableListOf<TraktWatchedProjectionCandidate>()
    movies.forEach { movie ->
        val contentIds = movie.media.ids.watchedContentIds()
        val id = contentIds.firstOrNull() ?: return@forEach
        candidates += TraktWatchedProjectionCandidate(
            item = WatchedItem(
                id = id,
                type = "movie",
                name = movie.media.title ?: id,
                season = null,
                episode = null,
                markedAtEpochMs = movie.lastWatchedAtMs ?: 0L,
            ),
            contentIds = contentIds,
        )
    }
    val showIds = shows.map { show -> show to show.media.ids.watchedContentIds() }
    val ambiguous = ambiguousTraktWatchedShowIds(showIds.map { (_, ids) -> ids })
    showIds.forEach { (show, contentIds) ->
        val safeContentIds = contentIds.filterNot(ambiguous::contains)
        val id = safeContentIds.firstOrNull() ?: return@forEach
        show.episodes.filter { episode ->
            episode.plays > 0 && (show.resetAtMs == null || (episode.lastWatchedAtMs ?: 0L) > show.resetAtMs)
        }.forEach { episode ->
            candidates += TraktWatchedProjectionCandidate(
                item = WatchedItem(
                    id = id,
                    type = "series",
                    name = show.media.title ?: id,
                    season = episode.season,
                    episode = episode.number,
                    markedAtEpochMs = episode.lastWatchedAtMs ?: show.lastWatchedAtMs ?: 0L,
                ),
                contentIds = safeContentIds,
            )
        }
    }
    return candidates
}

private fun watchedProjection(candidates: List<TraktWatchedProjectionCandidate>): TraktWatchedProjection {
    val projection = buildTraktWatchedProjection(candidates)
    val keys = projection.extraWatchedKeys + projection.items.map { item ->
        watchedItemKey(item.type, item.id, item.season, item.episode)
    }
    return TraktWatchedProjection(projection.items, keys)
}

private fun TraktWatchedProjectionCandidate.inAddonNumbering(
    mappings: Map<String, Map<Pair<Int, Int>, EpisodeMappingEntry>>,
): TraktWatchedProjectionCandidate {
    val season = item.season ?: return this
    val episode = item.episode ?: return this
    val addon = contentIds.firstNotNullOfOrNull(mappings::get)?.get(season to episode) ?: return this
    return copy(
        item = item.copy(
            season = addon.season,
            episode = addon.episode,
            videoId = addon.videoId?.takeIf(String::isNotBlank)
                ?: buildPlaybackVideoId(item.id, addon.season, addon.episode),
        ),
    )
}

private fun mergeProgress(
    history: List<WatchProgressEntry>,
    playback: List<WatchProgressEntry>,
): List<WatchProgressEntry> {
    val merged = linkedMapOf<String, WatchProgressEntry>()
    history.sortedByDescending(WatchProgressEntry::lastUpdatedEpochMs).forEach { entry ->
        merged[traktProgressKey(entry)] = entry
    }
    playback.sortedByDescending(WatchProgressEntry::lastUpdatedEpochMs).forEach { entry ->
        val key = traktProgressKey(entry)
        val existing = merged[key]
        if (existing == null || (!entry.isCompleted && entry.lastUpdatedEpochMs >= existing.lastUpdatedEpochMs - 1_000L)) {
            merged[key] = entry
        }
    }
    val historyKeys = history.filter { it.seasonNumber != null && it.episodeNumber != null }
        .mapTo(hashSetOf(), ::traktProgressKey)
    merged.entries.removeAll { (key, entry) ->
        entry.source == WatchProgressSourceTraktPlayback &&
            entry.isCompleted &&
            entry.seasonNumber != null &&
            entry.episodeNumber != null &&
            key in historyKeys
    }
    return merged.values.toList()
}

private fun WatchProgressEntry.isKnownWatchedPlayback(
    watchedMovies: Set<String>,
    watchedEpisodes: Map<String, Set<Pair<Int, Int>>>,
    siblings: Map<String, Set<String>>,
): Boolean {
    if (!isCompleted) return false
    val keys = lookupKeys(siblings)
    if (contentType == "movie") return keys.any { it in watchedMovies }
    val episodeKey = (seasonNumber ?: return false) to (episodeNumber ?: return false)
    return keys.any { key -> watchedEpisodes[key]?.contains(episodeKey) == true }
}

private fun WatchProgressEntry.lookupKeys(siblings: Map<String, Set<String>>): Set<String> {
    val direct = linkedSetOf<String>()
    parentMetaId.trim().takeIf(String::isNotBlank)?.let { id ->
        direct += id
        direct += traktCanonicalContentId(id)
    }
    val expanded = linkedSetOf<String>()
    direct.forEach { key ->
        expanded += key
        val keySiblings = siblings[key].orEmpty()
        if (AMBIGUOUS_SIBLING !in keySiblings) expanded += keySiblings
    }
    return expanded.filterTo(linkedSetOf(), String::isNotBlank)
}

private fun TraktSyncShow.nextUpSeed(
    useFurthestEpisode: Boolean,
    siblings: Map<String, Set<String>>,
): WatchProgressEntry? {
    val contentId = media.ids.contentId().takeIf(String::isNotBlank) ?: return null
    val comparator = if (useFurthestEpisode) {
        compareBy<TraktSyncEpisode>({ it.season }, { it.number }, { it.lastWatchedAtMs ?: 0L })
    } else {
        compareBy<TraktSyncEpisode>({ it.lastWatchedAtMs ?: 0L }, { it.season }, { it.number })
    }
    val episode = countedEpisodes().maxWithOrNull(comparator) ?: return null
    val seedContentId = if (contentId.startsWith("tt")) {
        siblings[contentId]
            ?.takeIf { AMBIGUOUS_SIBLING in it }
            ?.let { media.ids.tmdb?.let { tmdb -> "tmdb:$tmdb" } }
            ?: contentId
    } else {
        contentId
    }
    return completedEpisodeEntry(seedContentId, this, episode, WatchProgressSourceTraktShowProgress)
}

private fun TraktSyncShow.latestWatchedEpisode(): WatchProgressEntry? {
    val contentId = media.ids.contentId().takeIf(String::isNotBlank) ?: return null
    val episode = countedEpisodes()
        .maxWithOrNull(compareBy({ it.lastWatchedAtMs ?: 0L }, { it.season }, { it.number }))
        ?: return null
    return completedEpisodeEntry(contentId, this, episode, WatchProgressSourceTraktHistory)
}

private fun completedEpisodeEntry(
    contentId: String,
    show: TraktSyncShow,
    episode: TraktSyncEpisode,
    source: String,
): WatchProgressEntry = WatchProgressEntry(
    contentType = "series",
    parentMetaId = contentId,
    parentMetaType = "series",
    videoId = buildPlaybackVideoId(contentId, episode.season, episode.number),
    title = show.media.title ?: contentId,
    seasonNumber = episode.season,
    episodeNumber = episode.number,
    lastPositionMs = 1L,
    durationMs = 1L,
    lastUpdatedEpochMs = episode.lastWatchedAtMs ?: show.lastWatchedAtMs ?: 0L,
    isCompleted = true,
    progressPercent = 100f,
    source = source,
)

private fun TraktSyncPlayback.toProgressEntry(): WatchProgressEntry? {
    if (progress <= 0f) return null
    val completed = progress >= TRAKT_PLAYBACK_COMPLETION_PERCENT
    movie?.let { media ->
        val contentId = media.ids.contentId().takeIf(String::isNotBlank) ?: return null
        return WatchProgressEntry(
            contentType = "movie",
            parentMetaId = contentId,
            parentMetaType = "movie",
            videoId = contentId,
            title = media.title ?: contentId,
            lastPositionMs = 0L,
            durationMs = 0L,
            lastUpdatedEpochMs = pausedAtMs,
            isCompleted = completed,
            progressPercent = progress,
            source = WatchProgressSourceTraktPlayback,
        )
    }
    val media = show ?: return null
    val episode = episode ?: return null
    val contentId = media.ids.contentId().takeIf(String::isNotBlank) ?: return null
    return WatchProgressEntry(
        contentType = "series",
        parentMetaId = contentId,
        parentMetaType = "series",
        videoId = buildPlaybackVideoId(
            parentMetaId = contentId,
            seasonNumber = episode.season,
            episodeNumber = episode.number,
            fallbackVideoId = episode.traktId?.let { "trakt:$it" },
        ),
        title = media.title ?: contentId,
        seasonNumber = episode.season,
        episodeNumber = episode.number,
        episodeTitle = episode.title,
        lastPositionMs = 0L,
        durationMs = 0L,
        lastUpdatedEpochMs = pausedAtMs,
        isCompleted = completed,
        progressPercent = progress,
        source = WatchProgressSourceTraktPlayback,
    )
}
