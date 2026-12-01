package com.nuvio.app.features.calendar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.time.isoDateFromEpochDay
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.calendar_today
import org.jetbrains.compose.resources.stringResource

private const val PAST_DAY_ALPHA = 0.55f

internal fun LazyListScope.calendarAgendaContent(
    state: CalendarUiState,
    onEntryClick: (CalendarEntry) -> Unit,
) {
    val todayIso = isoDateFromEpochDay(state.today)
    items(state.days, key = { "calendar_agenda_${it.epochDay}" }) { day ->
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DateBadge(
                epochDay = day.epochDay,
                today = state.today,
                modifier = Modifier.width(52.dp).padding(top = 4.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                day.entries.forEach { entry ->
                    key(entry.key) {
                        CalendarEpisodeRow(
                            entry = entry,
                            todayIso = todayIso,
                            blurUnwatched = state.blurUnwatchedEpisodes && entry.key !in state.watchedKeys,
                            useEpisodeThumbnails = state.useEpisodeThumbnails,
                            onClick = { onEntryClick(entry) },
                            thumbnailWidth = 104.dp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DateBadge(epochDay: Long, today: Long, modifier: Modifier = Modifier) {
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
