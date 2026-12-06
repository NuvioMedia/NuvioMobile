package com.nuvio.app.features.calendar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.navigation.LocalNativeNavigationBarHidden
import com.nuvio.app.navigation.LocalUseNativeNavigation
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_back
import nuvio.composeapp.generated.resources.calendar_title
import org.jetbrains.compose.resources.stringResource

private val PaneGap = 16.dp
private val ContentTop = 8.dp

@Composable
internal fun CalendarCompactLayout(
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
    val bottom = nuvioSafeBottomPadding(tokens.spacing.screenBottom)
    CalendarPage(
        state = state,
        header = {
            CompactToolbar(
                state = state,
                viewMode = viewMode,
                month = month,
                selectedDay = selectedDay,
                onViewModeChange = onViewModeChange,
                onMonthChange = onMonthChange,
                onDaySelected = onDaySelected,
                onBack = onBack,
                modifier = Modifier.padding(horizontal = horizontal),
            )
        },
    ) {
        if (viewMode == CalendarViewMode.MONTH) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = horizontal, top = ContentTop, end = horizontal),
                horizontalArrangement = Arrangement.spacedBy(PaneGap),
            ) {
                MonthDays(
                    state = state,
                    month = month,
                    selectedDay = selectedDay,
                    firstDayOfWeek = firstDayOfWeek,
                    collapse = null,
                    onDaySelected = onDaySelected,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(bottom = bottom),
                )
                DayList(
                    state = state,
                    selectedDay = selectedDay,
                    onDaySelected = onDaySelected,
                    onEntryClick = onEntryClick,
                    contentPadding = PaddingValues(bottom = bottom),
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        } else {
            CompactAgenda(
                state = state,
                bottomPadding = bottom,
                onEntryClick = onEntryClick,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun CompactToolbar(
    state: CalendarUiState,
    viewMode: CalendarViewMode,
    month: CalendarMonth,
    selectedDay: Long,
    onViewModeChange: (CalendarViewMode) -> Unit,
    onMonthChange: (CalendarMonth) -> Unit,
    onDaySelected: (Long) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.nuvio.colors
    val nativeBar = LocalUseNativeNavigation.current && !LocalNativeNavigationBarHidden.current
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (!nativeBar) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(Res.string.action_back),
                    tint = colors.textPrimary,
                )
            }
        }
        when {
            viewMode == CalendarViewMode.MONTH && state.daysByDate.isNotEmpty() -> MonthNavigation(
                state = state,
                month = month,
                selectedDay = selectedDay,
                onMonthChange = onMonthChange,
                onDaySelected = onDaySelected,
                modifier = Modifier.weight(1f),
            )
            nativeBar -> Spacer(modifier = Modifier.weight(1f))
            else -> Text(
                text = stringResource(Res.string.calendar_title),
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
        }
        ViewModeButton(viewMode, onViewModeChange)
    }
}

@Composable
private fun CompactAgenda(
    state: CalendarUiState,
    bottomPadding: Dp,
    onEntryClick: (CalendarEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val tokens = MaterialTheme.nuvio

    LaunchedEffect(state.days.isNotEmpty()) {
        if (state.days.isNotEmpty()) listState.scrollToItem(state.focusDayIndex)
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(
            start = tokens.spacing.screenHorizontal,
            top = ContentTop,
            end = tokens.spacing.screenHorizontal,
            bottom = bottomPadding,
        ),
        verticalArrangement = Arrangement.spacedBy(tokens.spacing.listGap),
    ) {
        calendarAgendaContent(
            state = state,
            listState = listState,
            onEntryClick = onEntryClick,
            columns = 2,
        )
    }
}
