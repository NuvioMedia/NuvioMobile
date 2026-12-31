package com.nuvio.app.features.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.format.firstDayOfWeek
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioPlatformExtraTopPadding
import com.nuvio.app.core.ui.withVerticalBar
import com.nuvio.app.features.home.components.HomeEmptyStateCard
import com.nuvio.app.navigation.nativeNavigationBarVisible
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

    LaunchedEffect(Unit) {
        CalendarRepository.viewModeChanges.collect { viewMode = it }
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
        val landscape = maxWidth > maxHeight
        val largeScreen = minOf(maxWidth, maxHeight) >= 600.dp
        when {
            largeScreen && (landscape || viewMode == CalendarViewMode.AGENDA) -> CalendarWideLayout(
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
            landscape -> CalendarCompactLayout(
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
            else -> CalendarPhoneLayout(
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
internal fun CalendarPage(
    state: CalendarUiState,
    header: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val horizontal = tokens.spacing.screenHorizontal
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val top = if (nativeNavigationBarVisible()) {
        statusBarTop
    } else {
        tokens.spacing.screenTop + statusBarTop + nuvioPlatformExtraTopPadding
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.colors.background)
            .padding(top = top)
            .padding(PaddingValues().withVerticalBar()),
    ) {
        header()
        when {
            state.isLoading -> Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                NuvioLoadingIndicator()
            }
            state.daysByDate.isEmpty() -> CalendarEmptyState(
                modifier = Modifier.padding(start = horizontal, top = 12.dp, end = horizontal),
            )
            else -> content()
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
    if (nativeNavigationBarVisible()) return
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
internal fun ViewModeButton(mode: CalendarViewMode, onChange: (CalendarViewMode) -> Unit) {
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
