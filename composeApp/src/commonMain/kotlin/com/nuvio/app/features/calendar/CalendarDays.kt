package com.nuvio.app.features.calendar

import androidx.compose.runtime.Immutable
import com.nuvio.app.core.time.EpisodeReleaseDatePlatform
import com.nuvio.app.core.time.isoDateFromEpochDay
import com.nuvio.app.core.time.isoEpochDay
import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import com.nuvio.app.core.time.parseEpisodeReleaseLocalDate

internal const val CALENDAR_PAST_DAYS = 7L
internal const val CALENDAR_FUTURE_DAYS = 120L
internal const val CALENDAR_GRID_CELLS = 42

enum class CalendarViewMode {
    MONTH,
    AGENDA,
}

@Immutable
data class CalendarEntry(
    val key: String,
    val contentId: String,
    val contentType: String,
    val name: String,
    val poster: String?,
    val background: String?,
    val episode: CalendarEpisode,
    val releasedAt: Long,
)

@Immutable
data class CalendarDay(
    val epochDay: Long,
    val entries: List<CalendarEntry>,
)

@Immutable
data class CalendarMonth(val year: Int, val month: Int) : Comparable<CalendarMonth> {
    val index: Int get() = year * 12 + month - 1
    val firstDay: Long get() = isoEpochDay("${year.toString().padStart(4, '0')}-${month.toString().padStart(2, '0')}-01")
    val length: Int get() = (plus(1).firstDay - firstDay).toInt()

    fun plus(months: Int): CalendarMonth = fromIndex(index + months)

    override fun compareTo(other: CalendarMonth): Int = index.compareTo(other.index)

    companion object {
        fun fromIndex(index: Int): CalendarMonth = CalendarMonth(index.floorDiv(12), index.mod(12) + 1)

        fun of(epochDay: Long): CalendarMonth {
            val date = isoDateFromEpochDay(epochDay)
            return CalendarMonth(date.substring(0, 4).toInt(), date.substring(5, 7).toInt())
        }
    }
}

@Immutable
data class CalendarMonthCell(
    val epochDay: Long,
    val dayOfMonth: Int,
    val inMonth: Boolean,
    val isToday: Boolean,
    val poster: String?,
    val background: String?,
    val overflow: Int,
)

@Immutable
data class CalendarUiState(
    val days: List<CalendarDay> = emptyList(),
    val daysByDate: Map<Long, CalendarDay> = emptyMap(),
    val today: Long = 0L,
    val firstMonth: CalendarMonth = CalendarMonth(1970, 1),
    val lastMonth: CalendarMonth = CalendarMonth(1970, 1),
    val focusDayIndex: Int = 0,
    val hasRefreshed: Boolean = false,
    val isRefreshing: Boolean = false,
    val blurUnwatchedEpisodes: Boolean = false,
    val useEpisodeThumbnails: Boolean = true,
    val watchedKeys: Set<String> = emptySet(),
) {
    val isLoading: Boolean get() = daysByDate.isEmpty() && (isRefreshing || !hasRefreshed)
}

data class CalendarArtwork(
    val blurUnwatchedEpisodes: Boolean = false,
    val useEpisodeThumbnails: Boolean = true,
)

internal fun calendarToday(nowMs: Long = EpisodeReleaseDatePlatform.nowEpochMs()): Long =
    EpisodeReleaseDatePlatform.localIsoDateAtEpochMs(nowMs)?.let(::isoEpochDay)
        ?: nowMs.floorDiv(CALENDAR_DAY_MS)

internal fun isoDayOfWeek(epochDay: Long): Int = (epochDay + 3).mod(7L).toInt() + 1

internal fun buildCalendarUiState(
    series: List<CalendarSeries>,
    today: Long,
    isRefreshing: Boolean,
    hasRefreshed: Boolean,
    artwork: CalendarArtwork = CalendarArtwork(),
    isWatched: (CalendarEntry) -> Boolean = { false },
): CalendarUiState {
    val firstMonth = CalendarMonth.of(today).plus(-1)
    val allDays = buildCalendarDays(series, firstMonth.firstDay, today + CALENDAR_FUTURE_DAYS)
    val watchedKeys = if (artwork.blurUnwatchedEpisodes) {
        allDays.flatMap { it.entries }.filter(isWatched).mapTo(HashSet()) { it.key }
    } else {
        emptySet()
    }
    val days = allDays.filter { it.epochDay >= today - CALENDAR_PAST_DAYS }
    val lastDataMonth = allDays.lastOrNull()?.let { CalendarMonth.of(it.epochDay) }
    val focusDayIndex = days.indexOfFirst { it.epochDay >= today }.let { if (it >= 0) it else days.lastIndex.coerceAtLeast(0) }
    return CalendarUiState(
        days = days,
        daysByDate = allDays.associateBy { it.epochDay },
        today = today,
        firstMonth = firstMonth,
        lastMonth = listOfNotNull(CalendarMonth.of(today).plus(1), lastDataMonth).max(),
        focusDayIndex = focusDayIndex,
        hasRefreshed = hasRefreshed,
        isRefreshing = isRefreshing,
        blurUnwatchedEpisodes = artwork.blurUnwatchedEpisodes,
        useEpisodeThumbnails = artwork.useEpisodeThumbnails,
        watchedKeys = watchedKeys,
    )
}

internal fun buildCalendarDays(series: List<CalendarSeries>, from: Long, to: Long): List<CalendarDay> {
    val buckets = HashMap<Long, MutableList<CalendarEntry>>()
    val seen = HashSet<String>()
    for (show in series) {
        for (episode in show.episodes) {
            val date = parseEpisodeReleaseLocalDate(episode.released) ?: continue
            val epochDay = isoEpochDay(date)
            if (epochDay < from || epochDay > to) continue
            val releasedAt = parseEpisodeReleaseEpochMs(episode.released) ?: continue
            if (!seen.add("${show.name.lowercase()}|${episode.season}|${episode.episode}|${episode.released}")) continue
            buckets.getOrPut(epochDay) { ArrayList() } += CalendarEntry(
                key = "${show.contentId}|${episode.videoId}",
                contentId = show.contentId,
                contentType = show.contentType,
                name = show.name.ifBlank { show.contentId },
                poster = show.poster,
                background = show.background,
                episode = episode,
                releasedAt = releasedAt,
            )
        }
    }
    return buckets.entries.sortedBy { it.key }.map { (epochDay, entries) ->
        CalendarDay(
            epochDay = epochDay,
            entries = entries.sortedWith(
                compareBy<CalendarEntry> { it.releasedAt }
                    .thenBy { it.name.lowercase() }
                    .thenBy { it.episode.season }
                    .thenBy { it.episode.episode },
            ),
        )
    }
}

internal fun buildMonthGrid(
    month: CalendarMonth,
    firstDayOfWeek: Int,
    today: Long,
    daysByDate: Map<Long, CalendarDay>,
): List<CalendarMonthCell> {
    val first = month.firstDay
    val end = first + month.length
    val start = first - (isoDayOfWeek(first) - firstDayOfWeek + 7) % 7
    return List(CALENDAR_GRID_CELLS) { index ->
        val epochDay = start + index
        val shows = daysByDate[epochDay]?.entries?.distinctBy { it.contentId }.orEmpty()
        val lead = shows.firstOrNull()
        CalendarMonthCell(
            epochDay = epochDay,
            dayOfMonth = isoDateFromEpochDay(epochDay).substring(8, 10).toInt(),
            inMonth = epochDay in first until end,
            isToday = epochDay == today,
            poster = lead?.poster,
            background = lead?.background,
            overflow = (shows.size - 1).coerceAtLeast(0),
        )
    }
}

internal fun nextCalendarDayWithEpisodes(daysByDate: Map<Long, CalendarDay>, after: Long): Long? =
    daysByDate.keys.filter { it > after }.minOrNull()
