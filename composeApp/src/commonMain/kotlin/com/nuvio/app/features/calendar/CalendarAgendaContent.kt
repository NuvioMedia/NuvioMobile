package com.nuvio.app.features.calendar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.time.isoDateFromEpochDay
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.calendar_today
import org.jetbrains.compose.resources.stringResource

private const val PAST_DAY_ALPHA = 0.55f
private val DayPadding = 10.dp

internal fun LazyListScope.calendarAgendaContent(
    state: CalendarUiState,
    listState: LazyListState,
    onEntryClick: (CalendarEntry) -> Unit,
    columns: Int = 1,
) {
    val todayIso = isoDateFromEpochDay(state.today)
    items(state.days, key = { agendaKey(it.epochDay) }) { day ->
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = DayPadding),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DateBadge(
                epochDay = day.epochDay,
                today = state.today,
                modifier = Modifier
                    .width(52.dp)
                    .pinnedInDay(listState, agendaKey(day.epochDay))
                    .padding(top = 4.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                day.entries.chunked(columns).forEach { line ->
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        line.forEach { entry ->
                            key(entry.key) {
                                CalendarEpisodeRow(
                                    entry = entry,
                                    todayIso = todayIso,
                                    blurUnwatched = state.blurUnwatchedEpisodes && entry.key !in state.watchedKeys,
                                    useEpisodeThumbnails = state.useEpisodeThumbnails,
                                    onClick = { onEntryClick(entry) },
                                    modifier = Modifier.weight(1f),
                                    thumbnailWidth = 104.dp,
                                )
                            }
                        }
                        repeat(columns - line.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

private fun agendaKey(epochDay: Long): String = "calendar_agenda_$epochDay"

private fun LazyListLayoutInfo.contentTop(): Int =
    visibleItemsInfo.firstOrNull { it.key == CALENDAR_HEADER_KEY }?.let { it.offset + it.size } ?: viewportStartOffset

private fun Modifier.pinnedInDay(listState: LazyListState, key: Any): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) {
        val info = listState.layoutInfo
        val day = info.visibleItemsInfo.firstOrNull { it.key == key }
        val offset = if (day == null) {
            0
        } else {
            val room = (day.size - DayPadding.roundToPx() * 2 - placeable.height).coerceAtLeast(0)
            (info.contentTop() - day.offset).coerceIn(0, room)
        }
        placeable.placeRelative(0, offset)
    }
}

@Composable
internal fun DateBadge(epochDay: Long, today: Long, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.nuvio.colors
    val isToday = epochDay == today
    val weekday = if (isToday) stringResource(Res.string.calendar_today) else rememberDateText(epochDay, "EEE")
    val month = rememberDateText(epochDay, "MMM")
    val dayNumber = remember(epochDay) { isoDateFromEpochDay(epochDay).substring(8, 10).trimStart('0') }
    Column(
        modifier = modifier.alpha(if (epochDay < today) PAST_DAY_ALPHA else 1f),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = weekday.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = if (isToday) colors.accent else colors.textMuted,
            maxLines = 1,
        )
        Text(
            text = dayNumber,
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            color = if (isToday) colors.accent else colors.textPrimary,
            maxLines = 1,
        )
        Text(
            text = month.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = colors.textMuted,
            maxLines = 1,
        )
    }
}
