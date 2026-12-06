package com.nuvio.app.features.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.time.isoDateFromEpochDay
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioPlatformExtraTopPadding
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.core.ui.withVerticalBar

private val DayPanelWidth = 320.dp
private val PaneGap = 20.dp
private val ContentTop = 12.dp
private val AgendaDateWidth = 64.dp

@Composable
internal fun CalendarWideLayout(
    state: CalendarUiState,
    viewMode: CalendarViewMode,
    month: CalendarMonth,
    selectedDay: Long,
    firstDayOfWeek: Int,
    onViewModeChange: (CalendarViewMode) -> Unit,
    onMonthChange: (CalendarMonth) -> Unit,
    onDaySelected: (Long) -> Unit,
    onEntryClick: (CalendarEntry) -> Unit,
    onBack: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val horizontal = tokens.spacing.screenHorizontal
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = nuvioSafeBottomPadding(tokens.spacing.screenBottom)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.colors.background)
            .padding(top = tokens.spacing.screenTop + statusBarTop + nuvioPlatformExtraTopPadding)
            .padding(PaddingValues().withVerticalBar()),
    ) {
        CalendarHeader(
            viewMode = viewMode,
            onViewModeChange = onViewModeChange,
            onBack = onBack,
            modifier = Modifier.padding(horizontal = horizontal),
        )
        when {
            state.isLoading -> Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                NuvioLoadingIndicator()
            }
            state.daysByDate.isEmpty() -> CalendarEmptyState(
                modifier = Modifier.padding(start = horizontal, top = ContentTop, end = horizontal),
            )
            viewMode == CalendarViewMode.MONTH -> Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = horizontal, top = ContentTop, end = horizontal, bottom = bottom),
                horizontalArrangement = Arrangement.spacedBy(PaneGap),
            ) {
                MonthPanel(
                    state = state,
                    month = month,
                    selectedDay = selectedDay,
                    firstDayOfWeek = firstDayOfWeek,
                    collapse = null,
                    onMonthChange = onMonthChange,
                    onDaySelected = onDaySelected,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                DayPanel(
                    state = state,
                    selectedDay = selectedDay,
                    onDaySelected = onDaySelected,
                    onEntryClick = onEntryClick,
                    modifier = Modifier.width(DayPanelWidth).fillMaxHeight(),
                )
            }
            else -> AgendaRows(
                state = state,
                bottomPadding = bottom,
                onEntryClick = onEntryClick,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun DayPanel(
    state: CalendarUiState,
    selectedDay: Long,
    onDaySelected: (Long) -> Unit,
    onEntryClick: (CalendarEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    LazyColumn(
        modifier = modifier
            .clip(RoundedCornerShape(NuvioTokens.Radius.xl))
            .background(tokens.colors.surface),
        contentPadding = PaddingValues(NuvioTokens.Space.s16),
        verticalArrangement = Arrangement.spacedBy(tokens.spacing.listGap),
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
private fun AgendaRows(
    state: CalendarUiState,
    bottomPadding: Dp,
    onEntryClick: (CalendarEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val horizontal = MaterialTheme.nuvio.spacing.screenHorizontal
    val todayIso = remember(state.today) { isoDateFromEpochDay(state.today) }

    LaunchedEffect(state.days.isNotEmpty()) {
        if (state.days.isNotEmpty()) listState.scrollToItem(state.focusDayIndex)
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(top = ContentTop, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        items(state.days, key = { it.epochDay }) { day ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                DateBadge(
                    epochDay = day.epochDay,
                    today = state.today,
                    modifier = Modifier
                        .padding(start = horizontal)
                        .width(AgendaDateWidth),
                )
                LazyRow(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(start = 12.dp, end = horizontal),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(day.entries, key = { it.key }) { entry ->
                        CalendarEpisodeCard(
                            entry = entry,
                            todayIso = todayIso,
                            blurUnwatched = state.blurUnwatchedEpisodes && entry.key !in state.watchedKeys,
                            useEpisodeThumbnails = state.useEpisodeThumbnails,
                            onClick = { onEntryClick(entry) },
                        )
                    }
                }
            }
        }
    }
}
