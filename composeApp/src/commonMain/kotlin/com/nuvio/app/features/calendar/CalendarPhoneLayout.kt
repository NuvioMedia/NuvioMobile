package com.nuvio.app.features.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioConsumePointerEvents
import com.nuvio.app.navigation.LocalNativeNavigationBarHidden
import com.nuvio.app.navigation.LocalUseNativeNavigation
import kotlinx.coroutines.flow.collectLatest

@Composable
internal fun CalendarPhoneLayout(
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
    val listState = rememberLazyListState()
    val collapse = remember { MonthCollapse() }
    var headerHeight by remember { mutableIntStateOf(0) }
    val showMonth = viewMode == CalendarViewMode.MONTH && state.daysByDate.isNotEmpty()
    val nativeBarTop = if (LocalUseNativeNavigation.current && !LocalNativeNavigationBarHidden.current) {
        WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    } else {
        null
    }

    LaunchedEffect(viewMode, state.days.isNotEmpty()) {
        when {
            viewMode == CalendarViewMode.MONTH -> {
                collapse.reset()
                listState.scrollToItem(0)
            }
            state.days.isNotEmpty() -> {
                listState.scrollToItem(1 + state.focusDayIndex)
                listState.scrollBy(-headerHeight.toFloat())
            }
        }
    }

    LaunchedEffect(showMonth) {
        if (showMonth) {
            snapshotFlow { listState.isScrollInProgress }.collectLatest { scrolling ->
                if (!scrolling) collapse.settle()
            }
        }
    }

    LaunchedEffect(selectedDay) {
        val pinned = listState.layoutInfo.beforeContentPadding
        if (viewMode == CalendarViewMode.MONTH &&
            (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > pinned)
        ) {
            listState.scrollToItem(0, pinned)
        }
    }

    NuvioScreen(
        listState = listState,
        topPadding = if (nativeBarTop != null) tokens.spacing.screenTop else null,
        modifier = Modifier
            .then(
                if (nativeBarTop != null) {
                    Modifier.background(tokens.colors.background).padding(top = nativeBarTop)
                } else {
                    Modifier
                },
            )
            .then(if (showMonth) Modifier.nestedScroll(collapse.connection) else Modifier),
    ) {
        stickyHeader(key = CALENDAR_HEADER_KEY) {
            Box(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(tokens.colors.background)
                        .nuvioConsumePointerEvents(),
                )
                Column(modifier = Modifier.fillMaxWidth()) {
                    CalendarHeader(
                        viewMode = viewMode,
                        onViewModeChange = onViewModeChange,
                        onBack = onBack,
                        modifier = Modifier.onSizeChanged { headerHeight = it.height },
                    )
                    if (showMonth) {
                        MonthPanel(
                            state = state,
                            month = month,
                            selectedDay = selectedDay,
                            firstDayOfWeek = firstDayOfWeek,
                            collapse = collapse,
                            onMonthChange = onMonthChange,
                            onDaySelected = onDaySelected,
                            modifier = Modifier.padding(top = 12.dp, bottom = 20.dp),
                        )
                    }
                }
            }
        }
        when {
            state.isLoading -> item(key = "calendar_loading") {
                Box(
                    modifier = Modifier.fillMaxWidth().height(320.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    NuvioLoadingIndicator()
                }
            }
            state.daysByDate.isEmpty() -> item(key = "calendar_empty") {
                CalendarEmptyState()
            }
            viewMode == CalendarViewMode.MONTH -> calendarMonthContent(
                state = state,
                selectedDay = selectedDay,
                onDaySelected = onDaySelected,
                onEntryClick = onEntryClick,
            )
            else -> calendarAgendaContent(state = state, listState = listState, onEntryClick = onEntryClick)
        }
    }
}
