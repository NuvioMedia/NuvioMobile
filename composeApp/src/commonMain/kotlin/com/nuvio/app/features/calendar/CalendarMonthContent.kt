package com.nuvio.app.features.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.nuvio.app.core.time.isoDateFromEpochDay
import com.nuvio.app.core.ui.Chip
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.calendar_day_empty
import nuvio.composeapp.generated.resources.calendar_episode_count
import nuvio.composeapp.generated.resources.calendar_next_airing
import nuvio.composeapp.generated.resources.calendar_next_month
import nuvio.composeapp.generated.resources.calendar_previous_month
import nuvio.composeapp.generated.resources.calendar_today
import nuvio.composeapp.generated.resources.calendar_updating
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

private val GridGap = 4.dp
private const val CELL_ASPECT = 0.72f

internal fun LazyListScope.calendarMonthContent(
    state: CalendarUiState,
    month: CalendarMonth,
    selectedDay: Long,
    firstDayOfWeek: Int,
    onMonthChange: (CalendarMonth) -> Unit,
    onDaySelected: (Long) -> Unit,
    onEntryClick: (CalendarEntry) -> Unit,
) {
    item(key = "calendar_month_nav") {
        MonthNavigation(
            month = month,
            canGoBack = month > state.firstMonth,
            canGoForward = month < state.lastMonth,
            showToday = selectedDay != state.today,
            onPrevious = { onMonthChange(month.plus(-1)) },
            onNext = { onMonthChange(month.plus(1)) },
            onToday = { onDaySelected(state.today) },
        )
    }
    item(key = "calendar_month_grid") {
        val cells = remember(month, firstDayOfWeek, state.today, state.daysByDate) {
            buildMonthGrid(month, firstDayOfWeek, state.today, state.daysByDate)
        }
        MonthGrid(
            cells = cells,
            firstDayOfWeek = firstDayOfWeek,
            selectedDay = selectedDay,
            onDayClick = { day ->
                if (CalendarMonth.of(day) in state.firstMonth..state.lastMonth) onDaySelected(day)
            },
        )
    }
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
            )
        }
    }
}

@Composable
private fun MonthNavigation(
    month: CalendarMonth,
    canGoBack: Boolean,
    canGoForward: Boolean,
    showToday: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToday: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = rememberDateText(month.firstDay, "MMMMy"),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.nuvio.colors.textPrimary,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        if (showToday) {
            Chip(
                label = stringResource(Res.string.calendar_today),
                selected = false,
                onClick = onToday,
            )
        }
        IconButton(onClick = onPrevious, enabled = canGoBack) {
            Icon(
                imageVector = Icons.Rounded.ChevronLeft,
                contentDescription = stringResource(Res.string.calendar_previous_month),
                tint = navigationTint(canGoBack),
            )
        }
        IconButton(onClick = onNext, enabled = canGoForward) {
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = stringResource(Res.string.calendar_next_month),
                tint = navigationTint(canGoForward),
            )
        }
    }
}

@Composable
private fun navigationTint(enabled: Boolean): Color {
    val colors = MaterialTheme.nuvio.colors
    return if (enabled) colors.textPrimary else colors.textMuted.copy(alpha = 0.4f)
}

@Composable
private fun MonthGrid(
    cells: List<CalendarMonthCell>,
    firstDayOfWeek: Int,
    selectedDay: Long,
    onDayClick: (Long) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(GridGap),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(GridGap)) {
            repeat(7) { offset ->
                val weekday = (firstDayOfWeek - 1 + offset) % 7 + 1
                Text(
                    text = rememberDateText(3L + weekday, "EEE"),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.nuvio.colors.textMuted,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        cells.chunked(7).filter { week -> week.any { it.inMonth } }.forEach { week ->
            Row(horizontalArrangement = Arrangement.spacedBy(GridGap)) {
                week.forEach { cell ->
                    MonthCell(
                        cell = cell,
                        selected = cell.epochDay == selectedDay,
                        onClick = { onDayClick(cell.epochDay) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun MonthCell(
    cell: CalendarMonthCell,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.nuvio.colors
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .aspectRatio(CELL_ASPECT)
            .clip(shape)
            .background(if (cell.inMonth) colors.surfaceCard else Color.Transparent)
            .then(if (selected) Modifier.border(2.dp, colors.accent, shape) else Modifier)
            .clickable(onClick = onClick),
    ) {
        if (cell.artwork != null) {
            AsyncImage(
                model = cell.artwork,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(if (cell.inMonth) 1f else 0.35f),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.65f), 0.55f to Color.Transparent)),
            )
        }
        Text(
            text = cell.dayOfMonth.toString(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (cell.isToday) FontWeight.Bold else FontWeight.SemiBold,
            color = when {
                cell.isToday -> colors.onAccent
                cell.inMonth -> colors.textPrimary
                else -> colors.textMuted
            },
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(4.dp)
                .then(if (cell.isToday) Modifier.clip(RoundedCornerShape(50)).background(colors.accent) else Modifier)
                .padding(horizontal = if (cell.isToday) 5.dp else 2.dp),
        )
        if (cell.overflow > 0) {
            Text(
                text = "+${cell.overflow}",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(3.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 4.dp),
            )
        }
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
