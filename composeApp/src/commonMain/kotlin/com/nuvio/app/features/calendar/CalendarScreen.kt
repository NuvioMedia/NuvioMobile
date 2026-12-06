package com.nuvio.app.features.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.format.firstDayOfWeek
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioConsumePointerEvents
import com.nuvio.app.features.home.components.HomeEmptyStateCard
import kotlinx.coroutines.flow.collectLatest
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.calendar_empty_subtitle
import nuvio.composeapp.generated.resources.calendar_empty_title
import nuvio.composeapp.generated.resources.calendar_title
import nuvio.composeapp.generated.resources.calendar_view_agenda
import nuvio.composeapp.generated.resources.calendar_view_month
import org.jetbrains.compose.resources.stringResource

internal const val CALENDAR_HEADER_KEY = "calendar_header"

@Composable
fun CalendarScreen(
    onBack: () -> Unit,
    onOpenSeries: (CalendarEntry) -> Unit,
) {
    val state by remember {
        CalendarRepository.ensureSourcesLoaded()
        CalendarRepository.uiState
    }.collectAsStateWithLifecycle()
    var viewMode by remember { mutableStateOf(CalendarRepository.viewMode()) }
    var monthIndex by rememberSaveable { mutableIntStateOf(CalendarMonth.of(state.today).index) }
    var selectedDay by rememberSaveable { mutableLongStateOf(state.today) }
    val firstDayOfWeek = remember { firstDayOfWeek() }

    LaunchedEffect(Unit) {
        CalendarRepository.refreshOnTargetChanges()
    }

    val month = CalendarMonth.fromIndex(monthIndex)
    val changeViewMode: (CalendarViewMode) -> Unit = { mode ->
        viewMode = mode
        CalendarRepository.setViewMode(mode)
    }
    val changeMonth: (CalendarMonth) -> Unit = { target ->
        monthIndex = target.index
        selectedDay = if (target == CalendarMonth.of(state.today)) state.today else target.firstDay
    }
    val selectDay: (Long) -> Unit = { day ->
        selectedDay = day
        monthIndex = CalendarMonth.of(day).index
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val landscape = maxWidth >= 600.dp && maxWidth > maxHeight
        val tabletAgenda = maxWidth >= 768.dp && viewMode == CalendarViewMode.AGENDA
        if (landscape || tabletAgenda) {
            CalendarWideLayout(
                state = state,
                viewMode = viewMode,
                month = month,
                selectedDay = selectedDay,
                firstDayOfWeek = firstDayOfWeek,
                onViewModeChange = changeViewMode,
                onMonthChange = changeMonth,
                onDaySelected = selectDay,
                onEntryClick = onOpenSeries,
                onBack = onBack,
            )
        } else {
            CalendarPhoneLayout(
                state = state,
                viewMode = viewMode,
                month = month,
                selectedDay = selectedDay,
                firstDayOfWeek = firstDayOfWeek,
                onViewModeChange = changeViewMode,
                onMonthChange = changeMonth,
                onDaySelected = selectDay,
                onEntryClick = onOpenSeries,
                onBack = onBack,
            )
        }
    }
}

@Composable
private fun CalendarPhoneLayout(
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
    val listState = rememberLazyListState()
    val collapse = remember { MonthCollapse() }
    var headerHeight by remember { mutableIntStateOf(0) }
    val showMonth = viewMode == CalendarViewMode.MONTH && state.daysByDate.isNotEmpty()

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
        modifier = if (showMonth) Modifier.nestedScroll(collapse.connection) else Modifier,
    ) {
        stickyHeader(key = CALENDAR_HEADER_KEY) {
            Box(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(MaterialTheme.nuvio.colors.background)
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

@Composable
internal fun CalendarHeader(
    viewMode: CalendarViewMode,
    onViewModeChange: (CalendarViewMode) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    NuvioScreenHeader(
        title = stringResource(Res.string.calendar_title),
        modifier = modifier,
        onBack = onBack,
        actions = { ViewModeButton(viewMode, onViewModeChange) },
    )
}

@Composable
internal fun CalendarEmptyState(modifier: Modifier = Modifier) {
    HomeEmptyStateCard(
        title = stringResource(Res.string.calendar_empty_title),
        message = stringResource(Res.string.calendar_empty_subtitle),
        modifier = modifier,
    )
}

@Composable
private fun ViewModeButton(mode: CalendarViewMode, onChange: (CalendarViewMode) -> Unit) {
    val target = if (mode == CalendarViewMode.MONTH) CalendarViewMode.AGENDA else CalendarViewMode.MONTH
    IconButton(onClick = { onChange(target) }) {
        Icon(
            imageVector = if (target == CalendarViewMode.AGENDA) Icons.Rounded.ViewAgenda else Icons.Rounded.CalendarMonth,
            contentDescription = stringResource(
                if (target == CalendarViewMode.AGENDA) Res.string.calendar_view_agenda else Res.string.calendar_view_month,
            ),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
