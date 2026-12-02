package com.nuvio.app.features.watching.domain

import com.nuvio.app.core.i18n.localizedPlayLabel
import com.nuvio.app.core.i18n.localizedResumeLabel
import com.nuvio.app.core.i18n.localizedUpNextLabel
import com.nuvio.app.core.i18n.localizedWatchAgainLabel

const val DefaultContinueWatchingLimit = 20

private val watchingProgressRecencyComparator =
    compareBy<WatchingProgressRecord> { record -> record.lastUpdatedEpochMs }
        .thenBy { record -> record.seasonNumber ?: 0 }
        .thenBy { record -> record.episodeNumber ?: 0 }
        .thenBy(WatchingProgressRecord::lastPositionMs)
        .thenBy(WatchingProgressRecord::isCompleted)
        .thenBy(WatchingProgressRecord::identityKey)
        .thenBy(WatchingProgressRecord::videoId)

internal fun String?.isSeriesLikeWatchingContentType(): Boolean {
    val type = this?.trim() ?: return false
    return type.equals("series", ignoreCase = true) ||
        type.equals("tv", ignoreCase = true) ||
        type.equals("show", ignoreCase = true) ||
        type.equals("tvshow", ignoreCase = true)
}

private fun WatchingContentRef.matchesWatchingContent(content: WatchingContentRef): Boolean {
    val bothSeriesLike = type.isSeriesLikeWatchingContentType() &&
        content.type.isSeriesLikeWatchingContentType()
    return if (bothSeriesLike) {
        id.trim() == content.id.trim()
    } else {
        this == content
    }
}

fun resumeProgressForSeries(
    content: WatchingContentRef,
    progressRecords: List<WatchingProgressRecord>,
): WatchingProgressRecord? = progressRecords
    .filter { record -> record.content.matchesWatchingContent(content) }
    .maxWithOrNull(watchingProgressRecencyComparator)
    ?.takeUnless { record -> record.isCompleted }

fun continueWatchingProgressEntries(
    progressRecords: List<WatchingProgressRecord>,
    limit: Int = DefaultContinueWatchingLimit,
    preferFurthestEpisode: Boolean = true,
): List<WatchingProgressRecord> {
    val (seriesEntries, nonSeriesEntries) = progressRecords.partition { record ->
        record.content.type.isSeriesLikeWatchingContentType() ||
            (record.seasonNumber != null && record.episodeNumber != null)
    }
    val latestPerSeries = seriesEntries
        .groupBy { record -> record.content.id.trim() }
        .values
        .mapNotNull { entries -> selectSeriesResumeForContinueWatching(entries, preferFurthestEpisode) }

    return (nonSeriesEntries + latestPerSeries)
        .filterNot { record -> record.isCompleted }
        .sortedByDescending { record -> record.lastUpdatedEpochMs }
        .take(limit)
}

/**
 * Picks the representative progress record for a single series in the Continue Watching list.
 *
 * With [preferFurthestEpisode]=true (the default), a completion only makes an in-progress
 * resume stale when the completed episode is **at or after** the resume episode's position
 * AND was recorded **more recently** than the resume. A rewatch of an earlier episode
 * (completion behind the resume) leaves the resume intact.
 *
 * With [preferFurthestEpisode]=false, any newer completion in the series makes the resume
 * stale — recency alone decides (previous behaviour).
 */
private fun selectSeriesResumeForContinueWatching(
    entries: List<WatchingProgressRecord>,
    preferFurthestEpisode: Boolean,
): WatchingProgressRecord? {
    if (!preferFurthestEpisode) {
        return entries.maxWithOrNull(watchingProgressRecencyComparator)
    }

    // Find the best in-progress (non-completed) candidate that has episode coordinates.
    val bestIncomplete = entries
        .filter { !it.isCompleted && it.seasonNumber != null && it.episodeNumber != null }
        .maxWithOrNull(watchingProgressRecencyComparator)
        ?: return entries.maxWithOrNull(watchingProgressRecencyComparator)

    val resumeSeason = normalizeSeasonNumber(bestIncomplete.seasonNumber)
    val resumeEp = bestIncomplete.episodeNumber!!
    val resumeTime = bestIncomplete.lastUpdatedEpochMs

    // A completion makes the resume stale only when it is at or after the resume's
    // position (same episode or further in the series) AND newer than the resume.
    val hasStaleingCompletion = entries.any { completed ->
        if (!completed.isCompleted || completed.seasonNumber == null || completed.episodeNumber == null) {
            return@any false
        }
        val cs = normalizeSeasonNumber(completed.seasonNumber)
        val ce = completed.episodeNumber
        val atOrAfter = cs > resumeSeason || (cs == resumeSeason && ce >= resumeEp)
        atOrAfter && completed.lastUpdatedEpochMs > resumeTime
    }

    return if (hasStaleingCompletion) {
        // Resume is stale; fall back to the most-recent overall record so the
        // .filterNot(completed) step downstream removes it correctly.
        entries.maxWithOrNull(watchingProgressRecencyComparator)
    } else {
        bestIncomplete
    }
}

/**
 * Returns `true` when the in-progress [resumeRecord] should be presented to the user
 * rather than pivoting to Next Up from [latestCompletedEpisode].
 *
 * With [preferFurthestEpisode]=true (the default and the behaviour of the
 * "Up next from furthest episode" setting), a completion only makes the resume stale
 * when the completed episode is **at or after** the resume's position (same S/E or
 * later) **and** was recorded more recently than the resume. A rewatch of an earlier
 * episode (completion behind the resume's position) does not invalidate the resume.
 *
 * With [preferFurthestEpisode]=false (recency mode), any newer completion in the
 * series makes the resume stale, regardless of episode position.
 */
fun shouldPreferResume(
    resumeRecord: WatchingProgressRecord?,
    latestCompletedEpisode: WatchingCompletedEpisode?,
    preferFurthestEpisode: Boolean = true,
): Boolean {
    resumeRecord ?: return false
    latestCompletedEpisode ?: return true

    if (preferFurthestEpisode) {
        val resumeSeason = normalizeSeasonNumber(resumeRecord.seasonNumber)
        val resumeEp = resumeRecord.episodeNumber ?: 0
        val completedSeason = normalizeSeasonNumber(latestCompletedEpisode.seasonNumber)
        val completedEp = latestCompletedEpisode.episodeNumber

        // If the furthest completed episode is behind the resume's position, the
        // resume is not stale — the user is ahead of their last completion.
        val completionIsAtOrAfterResume =
            completedSeason > resumeSeason ||
                (completedSeason == resumeSeason && completedEp >= resumeEp)
        if (!completionIsAtOrAfterResume) return true
    }

    // Completion is at or after the resume position (preferFurthestEpisode=true), or we
    // are in recency mode (preferFurthestEpisode=false): apply the timestamp check.
    return resumeRecord.lastUpdatedEpochMs > latestCompletedEpisode.markedAtEpochMs
}

fun nextReleasedEpisodeAfter(
    content: WatchingContentRef,
    episodes: List<WatchingReleasedEpisode>,
    seasonNumber: Int?,
    episodeNumber: Int?,
    todayIsoDate: String,
    showUnairedNextUp: Boolean = false,
): WatchingReleasedEpisode? {
    val sortedEpisodes = episodes.sortedWith(
        compareBy<WatchingReleasedEpisode>({ normalizeSeasonNumber(it.seasonNumber) }, { it.episodeNumber ?: 0 }),
    )
    val watchedVideoId = buildPlaybackVideoId(content, seasonNumber, episodeNumber)
    var watchedIndex = sortedEpisodes.indexOfFirst { episode ->
        buildPlaybackVideoId(content, episode.seasonNumber, episode.episodeNumber, episode.videoId) == watchedVideoId
    }

    // Fallback: if the seed wasn't found by season+episode (anime with absolute
    // numbering on Trakt vs multi-season on addon), try global index matching.
    if (watchedIndex < 0 && seasonNumber != null && episodeNumber != null) {
        val mainEpisodes = sortedEpisodes.filter { episode -> normalizeSeasonNumber(episode.seasonNumber) > 0 }
        val addonSeasons = mainEpisodes.mapTo(mutableSetOf()) { episode ->
            normalizeSeasonNumber(episode.seasonNumber)
        }
        if (seasonNumber == 1 && addonSeasons.size > 1 && episodeNumber > 0) {
            val globalIndex = episodeNumber - 1
            if (globalIndex in mainEpisodes.indices) {
                watchedIndex = sortedEpisodes.indexOf(mainEpisodes[globalIndex])
            }
        }
    }

    if (watchedIndex < 0) return null

    val watchedEpisodeSeason = sortedEpisodes[watchedIndex].seasonNumber
    val candidates = sortedEpisodes
        .drop(watchedIndex + 1)
        .filter { episode ->
            shouldSurfaceNextEpisode(
                watchedSeasonNumber = watchedEpisodeSeason,
                candidateSeasonNumber = episode.seasonNumber,
                todayIsoDate = todayIsoDate,
                releasedDate = episode.releasedDate,
                showUnairedNextUp = showUnairedNextUp,
                available = episode.available,
            )
        }
    return candidates.firstOrNull { normalizeSeasonNumber(it.seasonNumber) > 0 }
}

fun decideSeriesPrimaryAction(
    content: WatchingContentRef,
    episodes: List<WatchingReleasedEpisode>,
    progressRecords: List<WatchingProgressRecord>,
    watchedRecords: List<WatchingWatchedRecord>,
    todayIsoDate: String,
    preferFurthestEpisode: Boolean = true,
    showUnairedNextUp: Boolean = false,
    defaultVideoId: String? = null,
    allowRewatch: Boolean = false,
    rewatchSeasonNumber: Int? = null,
    rewatchEpisodeNumber: Int? = null,
    rewatchMarkedAtEpochMs: Long = 0L,
): WatchingSeriesPrimaryAction? {
    val resumeRecord = resumeProgressForSeries(
        content = content,
        progressRecords = progressRecords,
    )
    val latestCompletedEpisode = latestCompletedSeriesEpisode(
        content = content,
        progressRecords = progressRecords,
        watchedRecords = watchedRecords,
        preferFurthestEpisode = preferFurthestEpisode,
    )

    // A rewatch run the user is following decides where Play goes while the canonical watch has not
    // moved past the run's next step. A local mark of that step is part of the run and moves it
    // forward, while an episode the user watched further after the run retires it. When the run has
    // no episode after it, or the account holds no run for this series, the canonical position
    // decides exactly as it does without a run.
    if (rewatchSeasonNumber != null && rewatchEpisodeNumber != null) {
        val expectedNext = nextReleasedEpisodeAfter(
            content = content,
            episodes = episodes,
            seasonNumber = rewatchSeasonNumber,
            episodeNumber = rewatchEpisodeNumber,
            todayIsoDate = todayIsoDate,
            showUnairedNextUp = showUnairedNextUp,
        )
        val latestMark = latestCompletedCanonicalMark(
            content = content,
            progressRecords = progressRecords,
            watchedRecords = watchedRecords,
        )
        val action = rewatchPlayActionFor(
            runMarkedAtEpochMs = rewatchMarkedAtEpochMs,
            expectedNextSeason = expectedNext?.seasonNumber,
            expectedNextEpisode = expectedNext?.episodeNumber,
            latestMarkSeason = latestMark?.first,
            latestMarkEpisode = latestMark?.second,
            latestMarkedAtEpochMs = latestMark?.third ?: 0L,
        )
        val runEpisode = when (action) {
            RewatchPlayAction.KEEP -> expectedNext
            RewatchPlayAction.ADVANCE -> expectedNext?.let { next ->
                nextReleasedEpisodeAfter(
                    content = content,
                    episodes = episodes,
                    seasonNumber = next.seasonNumber,
                    episodeNumber = next.episodeNumber,
                    todayIsoDate = todayIsoDate,
                    showUnairedNextUp = showUnairedNextUp,
                )
            }
            RewatchPlayAction.REJECT -> null
        }
        if (runEpisode != null) {
            val runProgress = progressRecords.firstOrNull { record ->
                record.content.matchesWatchingContent(content) &&
                    record.seasonNumber == runEpisode.seasonNumber &&
                    record.episodeNumber == runEpisode.episodeNumber &&
                    !record.isCompleted &&
                    record.lastPositionMs > 0L
            }
            return content.actionForEpisode(
                episode = runEpisode,
                label = if (runProgress != null) {
                    resumeLabel(runEpisode.seasonNumber, runEpisode.episodeNumber)
                } else {
                    upNextLabel(runEpisode.seasonNumber, runEpisode.episodeNumber)
                },
                resumePositionMs = runProgress?.lastPositionMs,
            )
        }
    }

    if (shouldPreferResume(
            resumeRecord = resumeRecord,
            latestCompletedEpisode = latestCompletedEpisode,
            preferFurthestEpisode = preferFurthestEpisode,
        )
    ) {
        return resumeRecord?.toResumeAction()
    }

    val nextEpisode = if (latestCompletedEpisode != null) {
        nextReleasedEpisodeAfter(
            content = content,
            episodes = episodes,
            seasonNumber = latestCompletedEpisode.seasonNumber,
            episodeNumber = latestCompletedEpisode.episodeNumber,
            todayIsoDate = todayIsoDate,
            showUnairedNextUp = showUnairedNextUp,
        )
    } else {
        firstReleasedEpisode(
            episodes = episodes,
            todayIsoDate = todayIsoDate,
            defaultVideoId = defaultVideoId,
        )
    }

    if (nextEpisode != null) {
        return content.actionForEpisode(
            episode = nextEpisode,
            label = if (latestCompletedEpisode != null) {
                upNextLabel(nextEpisode.seasonNumber, nextEpisode.episodeNumber)
            } else {
                playLabel(nextEpisode.seasonNumber, nextEpisode.episodeNumber)
            },
        )
    }

    // The series has been watched to its last episode, so there is no next one to offer. Watching it
    // again from the first episode keeps the button meaningful and, unlike a launch without an
    // episode, gives progress and tracking something real to record.
    if (latestCompletedEpisode == null || !allowRewatch) return null
    val firstEpisode = firstReleasedEpisode(
        episodes = episodes,
        todayIsoDate = todayIsoDate,
        defaultVideoId = null,
    )
    return firstEpisode?.let { episode ->
        content.actionForEpisode(
            episode = episode,
            label = watchAgainLabel(episode.seasonNumber, episode.episodeNumber),
            isWatchAgain = true,
        )
    }
}

/** What the detail Play action does with an open run. */
internal enum class RewatchPlayAction {
    KEEP,
    ADVANCE,
    REJECT,
}

/**
 * What the detail Play action does with an open run, read from the latest completed mark.
 *
 * The latest completed canonical mark is the last viewing the user made. When it is newer than the
 * run and sits on the run's own next step, the run advances to that step: the local mark is the
 * rewatch the user just made, and Play must offer the episode after it. A mark past that step is a
 * watch that moved beyond the run, so the run stops deciding. A mark inside the run, an older mark,
 * or a run with no date leaves the run in place.
 */
internal fun rewatchPlayActionFor(
    runMarkedAtEpochMs: Long,
    expectedNextSeason: Int?,
    expectedNextEpisode: Int?,
    latestMarkSeason: Int?,
    latestMarkEpisode: Int?,
    latestMarkedAtEpochMs: Long,
): RewatchPlayAction {
    val nextSeason = expectedNextSeason ?: return RewatchPlayAction.REJECT
    val nextEpisode = expectedNextEpisode ?: return RewatchPlayAction.REJECT
    val markSeason = latestMarkSeason ?: return RewatchPlayAction.KEEP
    val markEpisode = latestMarkEpisode ?: return RewatchPlayAction.KEEP
    if (runMarkedAtEpochMs <= 0L) return RewatchPlayAction.KEEP
    if (latestMarkedAtEpochMs <= runMarkedAtEpochMs) return RewatchPlayAction.KEEP
    val pastTheStep = markSeason > nextSeason ||
        (markSeason == nextSeason && markEpisode > nextEpisode)
    if (pastTheStep) return RewatchPlayAction.REJECT
    val onTheStep = markSeason == nextSeason && markEpisode == nextEpisode
    return if (onTheStep) RewatchPlayAction.ADVANCE else RewatchPlayAction.KEEP
}

/**
 * The last completed canonical mark, by time, or null when there is none.
 *
 * A mark inside the run and a mark past it both carry the time of the viewing, so the newest mark is
 * what tells the run where the user is now. The watched records cover batch marks that have not
 * reached the progress records yet, and the progress records cover playback marks.
 */
private fun latestCompletedCanonicalMark(
    content: WatchingContentRef,
    progressRecords: List<WatchingProgressRecord>,
    watchedRecords: List<WatchingWatchedRecord>,
): Triple<Int, Int, Long>? {
    val marks = buildMap<Pair<Int, Int>, Long> {
        watchedRecords.forEach { record ->
            if (!record.content.matchesWatchingContent(content)) return@forEach
            val season = record.seasonNumber ?: return@forEach
            val episode = record.episodeNumber ?: return@forEach
            val position = season to episode
            put(position, maxOf(get(position) ?: 0L, record.markedAtEpochMs))
        }
        progressRecords.forEach { record ->
            if (!record.isCompleted || !record.content.matchesWatchingContent(content)) return@forEach
            val season = record.seasonNumber ?: return@forEach
            val episode = record.episodeNumber ?: return@forEach
            val position = season to episode
            put(position, maxOf(get(position) ?: 0L, record.lastUpdatedEpochMs))
        }
    }
    val latest = marks.maxByOrNull { (_, watchedAt) -> watchedAt } ?: return null
    return Triple(latest.key.first, latest.key.second, latest.value)
}

private fun WatchingContentRef.actionForEpisode(
    episode: WatchingReleasedEpisode,
    label: String,
    isWatchAgain: Boolean = false,
    resumePositionMs: Long? = null,
): WatchingSeriesPrimaryAction =
    WatchingSeriesPrimaryAction(
        label = label,
        videoId = buildPlaybackVideoId(
            content = this,
            seasonNumber = episode.seasonNumber,
            episodeNumber = episode.episodeNumber,
            fallbackVideoId = episode.videoId,
        ),
        seasonNumber = episode.seasonNumber,
        episodeNumber = episode.episodeNumber,
        episodeTitle = episode.title,
        episodeThumbnail = episode.thumbnail,
        resumePositionMs = resumePositionMs,
        isWatchAgain = isWatchAgain,
    )

/** The first episode the catalogue can actually play, used when a series starts from scratch. */
private fun firstReleasedEpisode(
    episodes: List<WatchingReleasedEpisode>,
    todayIsoDate: String,
    defaultVideoId: String?,
): WatchingReleasedEpisode? {
    val sorted = episodes.sortedWith(
        compareBy<WatchingReleasedEpisode>(
            { normalizeSeasonNumber(it.seasonNumber) },
            { it.episodeNumber ?: 0 },
        ),
    )
    val released = sorted.filter { episode ->
        isReleasedBy(
            todayIsoDate = todayIsoDate,
            releasedDate = episode.releasedDate,
            available = episode.available,
        )
    }
    return defaultVideoId?.let { videoId -> released.firstOrNull { it.videoId == videoId } }
        ?: released.firstOrNull { normalizeSeasonNumber(it.seasonNumber) > 0 }
        ?: released.firstOrNull()
}

fun buildPlaybackVideoId(
    content: WatchingContentRef,
    seasonNumber: Int?,
    episodeNumber: Int?,
    fallbackVideoId: String? = null,
): String =
    if (seasonNumber != null && episodeNumber != null) {
        "${content.id}:$seasonNumber:$episodeNumber"
    } else {
        fallbackVideoId?.takeIf { it.isNotBlank() } ?: content.id
    }

fun playLabel(seasonNumber: Int?, episodeNumber: Int?): String =
    localizedPlayLabel(seasonNumber = seasonNumber, episodeNumber = episodeNumber)

fun upNextLabel(seasonNumber: Int?, episodeNumber: Int?): String =
    localizedUpNextLabel(seasonNumber = seasonNumber, episodeNumber = episodeNumber)

fun watchAgainLabel(seasonNumber: Int?, episodeNumber: Int?): String =
    localizedWatchAgainLabel(seasonNumber = seasonNumber, episodeNumber = episodeNumber)

fun resumeLabel(seasonNumber: Int?, episodeNumber: Int?): String =
    localizedResumeLabel(seasonNumber = seasonNumber, episodeNumber = episodeNumber)

private fun WatchingProgressRecord.toResumeAction(): WatchingSeriesPrimaryAction =
    WatchingSeriesPrimaryAction(
        label = resumeLabel(seasonNumber = seasonNumber, episodeNumber = episodeNumber),
        videoId = videoId,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
        episodeTitle = episodeTitle,
        episodeThumbnail = episodeThumbnail,
        resumePositionMs = lastPositionMs,
    )
