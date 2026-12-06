package com.nuvio.app.features.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.Chip
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.calendar_next_month
import nuvio.composeapp.generated.resources.calendar_previous_month
import nuvio.composeapp.generated.resources.calendar_today
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs
import kotlin.math.roundToInt

private val GridGap = 4.dp
private const val CELL_ASPECT = 0.72f
private const val FOLDED_ROW_ALPHA = 0.35f

@Composable
internal fun MonthPanel(
    state: CalendarUiState,
    month: CalendarMonth,
    selectedDay: Long,
    firstDayOfWeek: Int,
    collapse: MonthCollapse?,
    onMonthChange: (CalendarMonth) -> Unit,
    onDaySelected: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        MonthNavigation(
            state = state,
            month = month,
            selectedDay = selectedDay,
            onMonthChange = onMonthChange,
            onDaySelected = onDaySelected,
            modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp),
        )
        MonthDays(
            state = state,
            month = month,
            selectedDay = selectedDay,
            firstDayOfWeek = firstDayOfWeek,
            collapse = collapse,
            onDaySelected = onDaySelected,
            modifier = if (collapse == null) Modifier.weight(1f) else Modifier,
        )
    }
}

@Composable
internal fun MonthDays(
    state: CalendarUiState,
    month: CalendarMonth,
    selectedDay: Long,
    firstDayOfWeek: Int,
    collapse: MonthCollapse?,
    onDaySelected: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val weeks = remember(month, firstDayOfWeek, state.today, state.daysByDate) {
        buildMonthGrid(month, firstDayOfWeek, state.today, state.daysByDate)
            .chunked(7)
            .filter { week -> week.any { it.inMonth } }
    }
    val onDayClick: (Long) -> Unit = { day ->
        if (CalendarMonth.of(day) in state.firstMonth..state.lastMonth) onDaySelected(day)
    }
    Column(modifier = modifier.fillMaxWidth()) {
        WeekdayRow(firstDayOfWeek)
        Spacer(modifier = Modifier.height(GridGap))
        if (collapse != null) {
            MonthGrid(
                weeks = weeks,
                selectedDay = selectedDay,
                collapse = collapse,
                wideArtwork = false,
                onDayClick = onDayClick,
            )
        } else {
            BoxWithConstraints(modifier = Modifier.weight(1f)) {
                val cellWidth = (maxWidth - GridGap * 6) / 7
                val cellHeight = (maxHeight - GridGap * (weeks.size - 1)) / weeks.size
                MonthGrid(
                    weeks = weeks,
                    selectedDay = selectedDay,
                    collapse = null,
                    wideArtwork = cellWidth > cellHeight,
                    onDayClick = onDayClick,
                )
            }
        }
    }
}

@Composable
internal fun MonthNavigation(
    state: CalendarUiState,
    month: CalendarMonth,
    selectedDay: Long,
    onMonthChange: (CalendarMonth) -> Unit,
    onDaySelected: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val canGoBack = month > state.firstMonth
    val canGoForward = month < state.lastMonth
    Row(
        modifier = modifier,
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
        if (selectedDay != state.today) {
            Chip(
                label = stringResource(Res.string.calendar_today),
                selected = false,
                onClick = { onDaySelected(state.today) },
            )
        }
        IconButton(onClick = { onMonthChange(month.plus(-1)) }, enabled = canGoBack) {
            Icon(
                imageVector = Icons.Rounded.ChevronLeft,
                contentDescription = stringResource(Res.string.calendar_previous_month),
                tint = navigationTint(canGoBack),
            )
        }
        IconButton(onClick = { onMonthChange(month.plus(1)) }, enabled = canGoForward) {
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
private fun WeekdayRow(firstDayOfWeek: Int) {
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
}

@Composable
private fun MonthGrid(
    weeks: List<List<CalendarMonthCell>>,
    selectedDay: Long,
    collapse: MonthCollapse?,
    wideArtwork: Boolean,
    onDayClick: (Long) -> Unit,
) {
    val selectedRow = weeks.indexOfFirst { week -> week.any { it.epochDay == selectedDay } }.coerceAtLeast(0)
    Layout(
        content = {
            weeks.forEach { week ->
                week.forEach { cell ->
                    key(cell.epochDay) {
                        MonthCell(
                            cell = cell,
                            selected = cell.epochDay == selectedDay,
                            wideArtwork = wideArtwork,
                            onClick = { onDayClick(cell.epochDay) },
                        )
                    }
                }
            }
        },
        modifier = Modifier.fillMaxWidth().clipToBounds(),
    ) { measurables, constraints ->
        val gap = GridGap.toPx()
        val cellWidth = (constraints.maxWidth - gap * 6f) / 7f
        val cellHeight = if (collapse == null) {
            (constraints.maxHeight - gap * (weeks.size - 1)) / weeks.size
        } else {
            cellWidth / CELL_ASPECT
        }
        val metrics = GridMetrics(cellWidth, cellHeight, gap)
        val fraction = collapse?.fraction ?: 0f
        val range = (weeks.size - 1).coerceAtLeast(0) * metrics.rowStride
        collapse?.range = range
        val shift = minOf(fraction * range, selectedRow * metrics.rowStride).roundToInt()
        val height = (weeks.size * metrics.rowStride - metrics.gap - fraction * range).roundToInt()
        val placeables = measurables.mapIndexed { index, measurable ->
            val column = index % 7
            val row = index / 7
            measurable.measure(
                Constraints.fixed(
                    width = metrics.right(column) - metrics.left(column),
                    height = metrics.bottom(row) - metrics.top(row),
                ),
            )
        }
        layout(constraints.maxWidth, height.coerceAtLeast(0)) {
            placeables.forEachIndexed { index, placeable ->
                val row = index / 7
                placeable.placeRelativeWithLayer(metrics.left(index % 7), metrics.top(row) - shift) {
                    alpha = 1f - fraction * abs(row - selectedRow).coerceAtMost(1) * (1f - FOLDED_ROW_ALPHA)
                }
            }
        }
    }
}

@Composable
private fun MonthCell(cell: CalendarMonthCell, selected: Boolean, wideArtwork: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.nuvio.colors
    val shape = RoundedCornerShape(10.dp)
    val artwork = if (wideArtwork) cell.background ?: cell.poster else cell.poster ?: cell.background
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (cell.inMonth) colors.surfaceCard else Color.Transparent)
            .then(if (selected) Modifier.border(2.dp, colors.accent, shape) else Modifier)
            .clickable(onClick = onClick),
    ) {
        if (artwork != null) {
            AsyncImage(
                model = artwork,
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

private class GridMetrics(private val cellWidth: Float, private val cellHeight: Float, val gap: Float) {
    private val columnStride = cellWidth + gap
    val rowStride = cellHeight + gap

    fun left(column: Int): Int = (column * columnStride).roundToInt()

    fun right(column: Int): Int = (column * columnStride + cellWidth).roundToInt()

    fun top(row: Int): Int = (row * rowStride).roundToInt()

    fun bottom(row: Int): Int = (row * rowStride + cellHeight).roundToInt()
}
