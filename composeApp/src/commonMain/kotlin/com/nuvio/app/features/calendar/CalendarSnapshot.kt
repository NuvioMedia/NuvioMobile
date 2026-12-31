package com.nuvio.app.features.calendar

import com.nuvio.app.core.time.isoUtcTimestamp
import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import com.nuvio.app.core.time.parseZonedIsoDateTimeToEpochMs
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

internal const val CALENDAR_PULL_OVERLAP_MS = 120_000L

@Serializable
data class CalendarRetry(
    val failures: Int,
    @SerialName("retry_at") val retryAt: Long,
)

@Serializable
data class CalendarSnapshot(
    val series: List<CalendarSeries> = emptyList(),
    val cursor: Long? = null,
    val pending: Set<String> = emptySet(),
    val retries: Map<String, CalendarRetry> = emptyMap(),
)

internal fun CalendarSnapshot.withResults(
    results: List<Pair<CalendarTarget, EpisodeScheduleResult>>,
    nowMs: Long,
): CalendarSnapshot {
    if (results.isEmpty()) return this
    val byId = series.associateByTo(LinkedHashMap()) { it.contentId }
    val nextPending = pending.toMutableSet()
    val nextRetries = retries.toMutableMap()
    for ((target, result) in results) {
        val id = target.contentId
        when (result) {
            is EpisodeScheduleResult.Found -> {
                val schedule = result.schedule
                val episodes = trimCalendarEpisodes(schedule.episodes, nowMs)
                byId[id] = CalendarSeries(
                    contentId = id,
                    contentType = target.contentType,
                    name = schedule.name ?: target.name,
                    poster = schedule.poster ?: target.poster,
                    background = schedule.background ?: target.background,
                    logo = schedule.logo ?: target.logo,
                    episodes = episodes,
                    fetchedAt = nowMs,
                    nextRefreshAt = nextCalendarRefreshAt(
                        episodes,
                        nowMs,
                        hasOlderEpisodes = episodes.isEmpty() &&
                            schedule.episodes.any { parseEpisodeReleaseEpochMs(it.released) != null },
                    ),
                )
                nextPending += id
                nextRetries -= id
            }
            EpisodeScheduleResult.Failed -> {
                val failures = (nextRetries[id]?.failures ?: 0) + 1
                nextRetries[id] = CalendarRetry(failures, calendarRetryAt(failures, nowMs))
            }
        }
    }
    return copy(series = byId.values.toList(), pending = nextPending, retries = nextRetries)
}

internal fun CalendarSnapshot.withRemote(rows: List<CalendarRemoteSeries>): CalendarSnapshot {
    if (rows.isEmpty()) return this
    val byId = series.associateByTo(LinkedHashMap()) { it.contentId }
    val superseded = HashSet<String>()
    for (row in rows) {
        val local = byId[row.contentId]
        if (local == null || row.fetchedAt > local.fetchedAt) {
            byId[row.contentId] = row.toCalendarSeries()
            superseded += row.contentId
        }
    }
    val newestCursor = (rows.mapNotNull { parseZonedIsoDateTimeToEpochMs(it.updatedAt) } + listOfNotNull(cursor))
        .maxOrNull()
    return copy(
        series = byId.values.toList(),
        cursor = newestCursor,
        pending = pending.filterTo(LinkedHashSet()) { it !in superseded },
    )
}

internal fun CalendarSnapshot.pruned(trackedIds: Set<String>, nowMs: Long): CalendarSnapshot {
    val kept = series.filter { it.contentId in trackedIds || !isCalendarStale(it, nowMs) }
    if (kept.size == series.size && retries.keys.all { it in trackedIds }) return this
    val keptIds = kept.mapTo(HashSet()) { it.contentId }
    return copy(
        series = kept,
        pending = pending.filterTo(LinkedHashSet()) { it in keptIds },
        retries = retries.filterKeys { it in trackedIds },
    )
}

internal fun calendarPullSince(cursor: Long?): String? =
    cursor?.let { isoUtcTimestamp(it - CALENDAR_PULL_OVERLAP_MS) }
