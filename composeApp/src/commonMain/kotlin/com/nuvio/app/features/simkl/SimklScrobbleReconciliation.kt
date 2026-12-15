package com.nuvio.app.features.simkl

import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.tracking.TrackingExternalIds

internal fun SimklSyncSnapshot.applyScrobbleResult(
    result: SimklScrobbleResult,
    committedAtEpochMs: Long,
): SimklSyncSnapshot {
    val localCommittedAt = committedAtEpochMs.epochMsToUtcIso()
        ?: return this
    return when (result.outcome) {
        SimklScrobbleOutcome.START -> this
        SimklScrobbleOutcome.PAUSE -> withPausedScrobble(result, localCommittedAt)
        SimklScrobbleOutcome.SCROBBLE -> withCompletedScrobble(
            result = result,
            committedAt = result.watchedAt
                ?.takeIf { value -> parseSimklUtcEpochMs(value) != null }
                ?: localCommittedAt,
        )
    }.reconcileWatchedPlayback()
}

private fun SimklSyncSnapshot.withPausedScrobble(
    result: SimklScrobbleResult,
    committedAt: String,
): SimklSyncSnapshot {
    val existingEntry = entries.matchingEntry(result)
    val existingSession = playback.firstOrNull { session ->
        session.media?.matchesTarget(result.media) == true
    }
    val media = result.media
        .mergeMissing(existingEntry?.media)
        .mergeMissing(existingSession?.media)
    val mediaType = existingEntry?.mediaType ?: result.mediaType
    val isAnimeMovie = mediaType == SimklMediaType.ANIME &&
        (existingEntry?.animeType == "movie" || result.episode == null)
    val session = SimklPlaybackSession(
        id = result.playbackId ?: existingSession?.id,
        progress = result.progress,
        pausedAt = committedAt,
        type = if (mediaType == SimklMediaType.MOVIES || isAnimeMovie) "movie" else "episode",
        episode = result.episode?.mergeMissing(existingSession?.episode),
        show = media.takeIf { mediaType == SimklMediaType.SHOWS },
        anime = media.takeIf { mediaType == SimklMediaType.ANIME && !isAnimeMovie },
        movie = media.takeIf { mediaType == SimklMediaType.MOVIES || isAnimeMovie },
    )
    return copy(
        playback = playback.filterNot { candidate ->
            candidate.media?.matchesTarget(result.media) == true
        } + session,
    )
}

private fun SimklSyncSnapshot.withCompletedScrobble(
    result: SimklScrobbleResult,
    committedAt: String,
): SimklSyncSnapshot {
    val updatedEntries = entries.toMutableList()
    val index = updatedEntries.indexOfMatchingEntry(result)
    val existing = updatedEntries.getOrNull(index)
    val updated = when {
        result.mediaType == SimklMediaType.MOVIES ||
            (result.mediaType == SimklMediaType.ANIME &&
                (existing?.animeType == "movie" || result.episode == null)) -> existing
            ?.withWatchedMovie(result, committedAt)
            ?: result.toWatchedMovieEntry(committedAt)
        else -> existing
            ?.withWatchedEpisode(result, committedAt)
            ?: result.toWatchedSeriesEntry(committedAt)
    }
    if (index >= 0) {
        updatedEntries[index] = updated
    } else {
        updatedEntries += updated
    }
    return copy(
        entries = updatedEntries,
        playback = playback.filterNot { session ->
            session.media?.matchesTarget(result.media) == true
        },
    )
}

private fun SimklLibraryEntry.withWatchedMovie(
    result: SimklScrobbleResult,
    committedAt: String,
): SimklLibraryEntry = copy(
    mediaType = result.mediaType,
    animeType = if (result.mediaType == SimklMediaType.ANIME) "movie" else animeType,
    lastWatchedAt = committedAt,
    status = SimklListStatus.COMPLETED,
    movie = result.media.mergeMissing(media),
    show = null,
)

private fun SimklScrobbleResult.toWatchedMovieEntry(committedAt: String): SimklLibraryEntry =
    SimklLibraryEntry(
        mediaType = mediaType,
        animeType = if (mediaType == SimklMediaType.ANIME) "movie" else null,
        lastWatchedAt = committedAt,
        status = SimklListStatus.COMPLETED,
        movie = media,
    )

private fun SimklLibraryEntry.withWatchedEpisode(
    result: SimklScrobbleResult,
    committedAt: String,
): SimklLibraryEntry {
    val target = result.episode ?: return this
    val update = seasons.withWatchedEpisode(target, committedAt)
    return copy(
        lastWatchedAt = committedAt,
        watchedEpisodesCount = watchedEpisodesCount + if (update.wasAlreadyWatched) 0 else 1,
        show = result.media.mergeMissing(media),
        movie = null,
        seasons = update.seasons,
    )
}

private fun SimklScrobbleResult.toWatchedSeriesEntry(committedAt: String): SimklLibraryEntry {
    val target = episode
    val update = if (target == null) {
        EpisodeUpdate(emptyList(), wasAlreadyWatched = false)
    } else {
        emptyList<SimklSeason>().withWatchedEpisode(target, committedAt)
    }
    return SimklLibraryEntry(
        mediaType = mediaType,
        lastWatchedAt = committedAt,
        status = SimklListStatus.WATCHING,
        watchedEpisodesCount = if (target == null) 0 else 1,
        show = media,
        seasons = update.seasons,
    )
}

private data class EpisodeUpdate(
    val seasons: List<SimklSeason>,
    val wasAlreadyWatched: Boolean,
)

private fun List<SimklSeason>.withWatchedEpisode(
    target: SimklPlaybackEpisode,
    committedAt: String,
): EpisodeUpdate {
    val targetNumber = target.number ?: return EpisodeUpdate(this, wasAlreadyWatched = false)
    val targetSeason = target.season ?: 1
    val targetMapping = if (target.tvdbSeason != null && target.tvdbNumber != null) {
        SimklEpisodeMapping(target.tvdbSeason, target.tvdbNumber)
    } else {
        null
    }
    var matched = false
    var wasAlreadyWatched = false
    val updated = map { season ->
        val updatedEpisodes = season.episodes.map { episode ->
            if (!episode.matches(targetSeason, targetNumber, targetMapping, season.number)) {
                episode
            } else {
                matched = true
                wasAlreadyWatched = episode.watchedAt != null
                episode.copy(
                    watchedAt = committedAt,
                    tvdb = targetMapping ?: episode.tvdb,
                )
            }
        }
        if (matched || season.number != targetSeason) {
            season.copy(episodes = updatedEpisodes)
        } else {
            matched = true
            season.copy(
                episodes = updatedEpisodes + SimklEpisode(
                    number = targetNumber,
                    watchedAt = committedAt,
                    tvdb = targetMapping,
                ),
            )
        }
    }.toMutableList()
    if (!matched) {
        updated += SimklSeason(
            number = targetSeason,
            episodes = listOf(
                SimklEpisode(
                    number = targetNumber,
                    watchedAt = committedAt,
                    tvdb = targetMapping,
                ),
            ),
        )
    }
    return EpisodeUpdate(updated, wasAlreadyWatched)
}

private fun SimklEpisode.matches(
    targetSeason: Int,
    targetNumber: Int,
    targetMapping: SimklEpisodeMapping?,
    seasonNumber: Int?,
): Boolean {
    if (
        targetMapping?.season != null &&
        targetMapping.episode != null &&
        tvdb?.season == targetMapping.season &&
        tvdb.episode == targetMapping.episode
    ) {
        return true
    }
    return seasonNumber == targetSeason && number == targetNumber
}

private fun SimklPlaybackEpisode.mergeMissing(
    fallback: SimklPlaybackEpisode?,
): SimklPlaybackEpisode {
    if (fallback == null) return this
    return copy(
        season = season ?: fallback.season,
        number = number ?: fallback.number,
        title = title?.takeIf(String::isNotBlank) ?: fallback.title,
        tvdbSeason = tvdbSeason ?: fallback.tvdbSeason,
        tvdbNumber = tvdbNumber ?: fallback.tvdbNumber,
    )
}

private fun List<SimklLibraryEntry>.matchingEntry(
    result: SimklScrobbleResult,
): SimklLibraryEntry? = getOrNull(indexOfMatchingEntry(result))

/**
 * Reads the canonical history for the item a scrobble touched, so the caller can tell whether the
 * playback was a repeat viewing and how long ago the previous one was.
 *
 * The matcher that finds the scrobbled episode is file private, which is why this lives here and not
 * in `SimklRewatchMode.kt` with the policy that consumes it. A movie only counts as watched when the
 * account does not hold it as a plan to watch, and an episode Simkl has never marked has no prior
 * watch at all.
 */
internal fun SimklSyncSnapshot.priorWatchForScrobble(result: SimklScrobbleResult): SimklPriorWatch {
    val entry = entries.matchingEntry(result) ?: return SimklPriorWatch.None
    val isMovie = result.mediaType == SimklMediaType.MOVIES ||
        (result.mediaType == SimklMediaType.ANIME && (entry.animeType == "movie" || result.episode == null))
    if (isMovie) {
        if (entry.status == SimklListStatus.PLAN_TO_WATCH) return SimklPriorWatch.None
        return SimklPriorWatch(
            wasWatched = true,
            watchedAtEpochMs = entry.lastWatchedAt?.let(::parseSimklUtcEpochMs)
        )
    }
    val target = result.episode ?: return SimklPriorWatch.None
    val targetNumber = target.number ?: return SimklPriorWatch.None
    val targetSeasonNumber = target.season
    val targetSeason = targetSeasonNumber ?: 1
    // A scrobble response can name the episode's TVDB coordinates. A pre-play reference cannot:
    // it is built from the catalogue's season and episode. A flat Simkl anime row still carries the
    // catalogue's TVDB mapping (the library read asks for full_anime_seasons), so the catalogue
    // coordinates are used as the mapping when the response has none. This is the same rule the
    // watched projection uses, and it lets a seasoned catalogue episode match a flat Simkl row.
    val responseMapping = if (target.tvdbSeason != null && target.tvdbNumber != null) {
        SimklEpisodeMapping(target.tvdbSeason, target.tvdbNumber)
    } else {
        null
    }
    val catalogueMapping = if (
        responseMapping == null &&
        result.mediaType == SimklMediaType.ANIME &&
        targetSeasonNumber != null
    ) {
        SimklEpisodeMapping(targetSeasonNumber, targetNumber)
    } else {
        null
    }
    val targetMapping = responseMapping ?: catalogueMapping
    val watchedAt = entry.seasons
        .flatMap { season -> season.episodes.map { episode -> season.number to episode } }
        .firstOrNull { (seasonNumber, episode) ->
            episode.matches(targetSeason, targetNumber, targetMapping, seasonNumber)
        }
        ?.second
        ?.watchedAt
        ?: entry.flatAnimeEpisodeWatchedAt(
            mediaType = result.mediaType,
            targetSeason = targetSeasonNumber,
            targetNumber = targetNumber
        )
        ?: return SimklPriorWatch.None
    return SimklPriorWatch(
        wasWatched = true,
        watchedAtEpochMs = parseSimklUtcEpochMs(watchedAt)
    )
}

/**
 * The date of the only episode with this number in a flat anime entry.
 *
 * A flat anime can arrive with no season number while the playback reference carries the absolute
 * episode number, so the exact matcher cannot pair a null season with season 1. The number alone
 * decides here, and only a unique match is accepted: two seasons with the same number cannot be
 * told apart from the reference, and guessing would turn a first watch into a repeat.
 */
private fun SimklLibraryEntry.flatAnimeEpisodeWatchedAt(
    mediaType: SimklMediaType,
    targetSeason: Int?,
    targetNumber: Int
): String? {
    if (mediaType != SimklMediaType.ANIME) return null
    if (targetSeason != null) return null
    val matches = seasons
        .flatMap { season -> season.episodes }
        .filter { episode -> episode.number == targetNumber }
    return matches.singleOrNull()?.watchedAt
}

/**
 * The history the question before a playback is asked against.
 *
 * The scrobble path reads this after a start answer, but a question has to know it before the
 * player starts. The result is a read only view of the same matcher, so the pre-play gate and the
 * start gate cannot disagree about whether a title was already watched.
 */
internal fun SimklSyncSnapshot.priorWatchForPlayback(media: TrackingMediaReference): SimklPriorWatch {
    val episode = media.episode?.let { item ->
        SimklPlaybackEpisode(season = item.season, number = item.number, title = item.title)
    }
    return priorWatchForScrobble(
        SimklScrobbleResult(
            outcome = SimklScrobbleOutcome.START,
            playbackId = null,
            progress = 0.0,
            mediaType = media.kind.toSimklMediaType(),
            media = media.toSimklMedia(),
            episode = episode
        )
    )
}

/**
 * The prior watch for a manual mark, read from both the catalogue and the Simkl-native reference.
 *
 * The anime resolution rewrites the episode to Simkl's flat numbering, and the local canonical
 * history can be shaped either way. Try the native reference first; when that misses and the two
 * references differ, try the catalogue one. When the account returned no episode rows at all, the
 * summary markers decide instead. A missing watch everywhere stays a first watch.
 */
internal fun SimklSyncSnapshot.priorWatchForMark(
    catalogue: TrackingMediaReference,
    resolved: TrackingMediaReference
): SimklPriorWatch {
    val native = priorWatchForPlayback(resolved)
    if (native.wasWatched) return native
    if (resolved !== catalogue) {
        val catalogueWatch = priorWatchForPlayback(catalogue)
        if (catalogueWatch.wasWatched) return catalogueWatch
    }
    // The account sometimes answers a watched title with its count and summary markers but no
    // episode rows. The exact lookup cannot see the episode there, and a plain add of an already
    // watched item is dropped by the account, so the summary decides instead.
    val nativeSummary = summaryPriorWatchForMark(resolved)
    if (nativeSummary.wasWatched || resolved === catalogue) return nativeSummary
    return summaryPriorWatchForMark(catalogue)
}

/**
 * The prior watch a title summary can still tell when the account returned no episode rows.
 *
 * The summary names the last watched episode and the next one to watch as `SxxEyy`. Everything
 * before the next one was watched, and so was the last one itself. The fallback is deliberately
 * read only when no watched episode rows exist at all: with rows present, an episode missing from
 * them is a first watch and must not join a run.
 */
private fun SimklSyncSnapshot.summaryPriorWatchForMark(
    media: TrackingMediaReference
): SimklPriorWatch {
    val entry = entries.matchingEntry(
        SimklScrobbleResult(
            outcome = SimklScrobbleOutcome.START,
            playbackId = null,
            progress = 0.0,
            mediaType = media.kind.toSimklMediaType(),
            media = media.toSimklMedia(),
            episode = media.episode?.let { item ->
                SimklPlaybackEpisode(season = item.season, number = item.number, title = item.title)
            }
        )
    ) ?: return SimklPriorWatch.None
    if (entry.seasons.any { season -> season.episodes.any { episode -> episode.watchedAt != null } }) {
        return SimklPriorWatch.None
    }
    val target = media.episode ?: return SimklPriorWatch.None
    // A special sits outside the numbered watch position, so the summary cannot place it.
    val targetSeason = target.season
    if (targetSeason != null && targetSeason <= 0) return SimklPriorWatch.None
    val targetNumber = target.number
    val next = parseSummaryEpisode(entry.nextToWatch)
    val last = parseSummaryEpisode(entry.lastWatched)
    val watched = when {
        next != null -> compareEpisode(targetSeason, targetNumber, next)?.let { it < 0 } == true
        last != null -> compareEpisode(targetSeason, targetNumber, last)?.let { it <= 0 } == true
        else -> false
    }
    if (!watched) return SimklPriorWatch.None
    return SimklPriorWatch(
        wasWatched = true,
        watchedAtEpochMs = entry.lastWatchedAt?.let(::parseSimklUtcEpochMs)
    )
}

/** A summary marker the account reports next to a show, for example `S02E07` or `E7`. */
private fun parseSummaryEpisode(value: String?): Pair<Int?, Int>? {
    val match = value?.trim()?.let(SIMKL_SUMMARY_EPISODE::matchEntire) ?: return null
    val episode = match.groupValues[2].toIntOrNull() ?: return null
    return match.groupValues[1].takeIf(String::isNotEmpty)?.toIntOrNull() to episode
}

/**
 * Compares an episode against a summary marker, by season first where both name one.
 *
 * A missing season on either side makes the comparison unusable: the flat episode number of an
 * anime and a seasoned one cannot be told apart, so the caller stays with a first watch.
 */
private fun compareEpisode(
    targetSeason: Int?,
    targetNumber: Int,
    marker: Pair<Int?, Int>
): Int? {
    val markerSeason = marker.first
    if (targetSeason == null && markerSeason != null) return null
    if (targetSeason != null && markerSeason == null) return null
    if (targetSeason != null && markerSeason != null) {
        val bySeason = targetSeason.compareTo(markerSeason)
        if (bySeason != 0) return bySeason
    }
    return targetNumber.compareTo(marker.second)
}

private val SIMKL_SUMMARY_EPISODE = Regex("(?i)^(?:S(\\d+))?E(\\d+)$")

private fun List<SimklLibraryEntry>.indexOfMatchingEntry(
    result: SimklScrobbleResult,
): Int {
    val sameType = indexOfFirst { entry ->
        entry.mediaType == result.mediaType &&
            entry.media?.matchesTarget(result.media) == true
    }
    return if (sameType >= 0) {
        sameType
    } else {
        indexOfFirst { entry -> entry.media?.matchesTarget(result.media) == true }
    }
}

internal fun SimklMedia.matchesTarget(target: SimklMedia): Boolean {
    val candidateIds = toTrackingExternalIds()
    val targetIds = target.toTrackingExternalIds()
    candidateIds.comparableMatch(targetIds)?.let { return it }
    return title?.trim()?.equals(target.title?.trim(), ignoreCase = true) == true &&
        (year == null || target.year == null || year == target.year)
}

private fun TrackingExternalIds.comparableMatch(target: TrackingExternalIds): Boolean? {
    // The ids a row is judged on, most trustworthy first: the anime-side ids (mal, anidb, anilist,
    // kitsu) sit behind the tv ids because siblings of one show share them and a row could be
    // matched on the wrong one. Mirrors the TV's order.
    if (simkl != null && target.simkl != null) return simkl == target.simkl
    if (!imdb.isNullOrBlank() && !target.imdb.isNullOrBlank()) {
        return imdb.equals(target.imdb, ignoreCase = true)
    }
    if (tmdb != null && target.tmdb != null) return tmdb == target.tmdb
    if (!tvdb.isNullOrBlank() && !target.tvdb.isNullOrBlank()) {
        return tvdb.equals(target.tvdb, ignoreCase = true)
    }
    if (mal != null && target.mal != null) return mal == target.mal
    if (anidb != null && target.anidb != null) return anidb == target.anidb
    if (anilist != null && target.anilist != null) return anilist == target.anilist
    if (kitsu != null && target.kitsu != null) return kitsu == target.kitsu
    return null
}
