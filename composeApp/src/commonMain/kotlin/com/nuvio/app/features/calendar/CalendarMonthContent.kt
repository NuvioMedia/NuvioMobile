package com.nuvio.app.features.calendar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.time.isoDateFromEpochDay
import com.nuvio.app.core.ui.Chip
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.calendar_day_empty
import nuvio.composeapp.generated.resources.calendar_episode_count
import nuvio.composeapp.generated.resources.calendar_next_airing
import nuvio.composeapp.generated.resources.calendar_updating
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.calendarMonthContent(
    state: CalendarUiState,
    selectedDay: Long,
    onDaySelected: (Long) -> Unit,
    onEntryClick: (CalendarEntry) -> Unit,
    thumbnailWidth: Dp = 128.dp,
) {
    val entries = state.daysByDate[selectedDay]?.entries.orEmpty()
    item(key = "calendar_day_header") {
        DayHeader(
            epochDay = selectedDay,
            today = state.today,
            count = entries.size,
            isRefreshing = state.isRefreshing,
        )
    }
    if (entries.isEmpty()) {
        val next = nextCalendarDayWithEpisodes(state.daysByDate, selectedDay)
        if (next != null) {
            item(key = "calendar_day_next") {
                Chip(
                    label = stringResource(Res.string.calendar_next_airing, rememberDateText(next, "EEEMMMd")),
                    selected = false,
                    onClick = { onDaySelected(next) },
                )
            }
        }
    } else {
        val todayIso = isoDateFromEpochDay(state.today)
        items(entries, key = { it.key }) { entry ->
            CalendarEpisodeRow(
                entry = entry,
                todayIso = todayIso,
                blurUnwatched = state.blurUnwatchedEpisodes && entry.key !in state.watchedKeys,
                useEpisodeThumbnails = state.useEpisodeThumbnails,
                onClick = { onEntryClick(entry) },
                modifier = Modifier.padding(vertical = 4.dp),
                thumbnailWidth = thumbnailWidth,
            )
        }
    }
}

@Composable
internal fun DayList(
    state: CalendarUiState,
    selectedDay: Long,
    onDaySelected: (Long) -> Unit,
    onEntryClick: (CalendarEntry) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(selectedDay) {
        listState.scrollToItem(0)
    }
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.nuvio.spacing.listGap),
    ) {
        calendarMonthContent(
            state = state,
            selectedDay = selectedDay,
            onDaySelected = onDaySelected,
            onEntryClick = onEntryClick,
            thumbnailWidth = 104.dp,
        )
    }
}

@Composable
private fun DayHeader(epochDay: Long, today: Long, count: Int, isRefreshing: Boolean) {
    val colors = MaterialTheme.nuvio.colors
    val countText = when {
        count > 0 -> pluralStringResource(Res.plurals.calendar_episode_count, count, count)
        isRefreshing -> stringResource(Res.string.calendar_updating)
        else -> stringResource(Res.string.calendar_day_empty)
    }
    val relative = relativeDayLabel(epochDay, today)
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Text(
            text = rememberDateText(epochDay, "EEEEMMMMd"),
            style = MaterialTheme.typography.titleMedium,
            color = colors.textPrimary,
            maxLines = 1,
        )
        Text(
            text = relative?.let { "$it · $countText" } ?: countText,
            style = MaterialTheme.typography.labelMedium,
            color = if (epochDay == today) colors.accent else colors.textMuted,
            maxLines = 1,
        )
    }
}
