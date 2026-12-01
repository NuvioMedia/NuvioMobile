package com.nuvio.app.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.ReorderableLazyListState
import sh.calvin.reorderable.rememberReorderableLazyListState

val LocalNuvioReorderableListState = staticCompositionLocalOf<ReorderableLazyListState?> { null }

val LocalNuvioListItemSpacing = staticCompositionLocalOf<Dp?> { null }

val LocalNuvioReorderSession = staticCompositionLocalOf<NuvioReorderSession?> { null }

class NuvioReorderSession internal constructor() {
    var isCompact by mutableStateOf(false)
        private set
    internal var draggedKey: Any? = null
        private set

    internal fun start(key: Any) {
        draggedKey = key
        isCompact = true
    }

    internal fun finish() {
        draggedKey = null
        isCompact = false
    }
}

@Composable
fun ProvideNuvioReorderableList(
    listState: LazyListState,
    onMove: ((fromKey: Any, toKey: Any) -> Boolean)?,
    itemSpacing: Dp,
    scrollThresholdPadding: PaddingValues = PaddingValues(),
    content: @Composable () -> Unit,
) {
    if (onMove == null) {
        content()
        return
    }
    val hapticFeedback = LocalHapticFeedback.current
    val currentOnMove by rememberUpdatedState(onMove)
    val reorderableState = rememberReorderableLazyListState(
        lazyListState = listState,
        scrollThresholdPadding = scrollThresholdPadding,
    ) { from, to ->
        if (currentOnMove(from.key, to.key)) {
            hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    val session = remember { NuvioReorderSession() }
    LaunchedEffect(reorderableState, session) {
        snapshotFlow { reorderableState.isAnyItemDragging }.collect { dragging ->
            if (dragging || !session.isCompact) return@collect
            val droppedItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == session.draggedKey }
            if (droppedItem != null) {
                listState.requestScrollToItem(droppedItem.index, -droppedItem.offset)
            }
            session.finish()
        }
    }
    CompositionLocalProvider(
        LocalNuvioReorderableListState provides reorderableState,
        LocalNuvioListItemSpacing provides itemSpacing,
        LocalNuvioReorderSession provides session,
        content = content,
    )
}

@Composable
fun ReorderableCollectionItemScope.NuvioDragHandle(
    contentDescription: String,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val hapticFeedback = LocalHapticFeedback.current
    IconButton(
        modifier = modifier.draggableHandle(
            onDragStarted = {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
            },
            onDragStopped = {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            },
        ),
        onClick = {},
    ) {
        Icon(
            imageVector = Icons.Rounded.Menu,
            contentDescription = contentDescription,
            tint = tint,
        )
    }
}

@Composable
fun NuvioReorderableLazyColumn(
    state: LazyListState,
    onReorder: ((fromKey: Any, toKey: Any) -> Boolean)?,
    itemSpacing: Dp,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    scrollThresholdPadding: PaddingValues = PaddingValues(),
    content: LazyListScope.() -> Unit,
) {
    ProvideNuvioReorderableList(
        listState = state,
        onMove = onReorder,
        itemSpacing = itemSpacing,
        scrollThresholdPadding = scrollThresholdPadding,
    ) {
        LazyColumn(
            state = state,
            modifier = modifier,
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(itemSpacing),
            content = content,
        )
    }
}


@Composable
fun LazyItemScope.NuvioReorderableItem(
    key: Any,
    enabled: Boolean = true,
    content: @Composable (dragHandleScope: ReorderableCollectionItemScope?, isDragging: Boolean) -> Unit,
) {
    val reorderableState = LocalNuvioReorderableListState.current
    val session = LocalNuvioReorderSession.current
    if (reorderableState == null) {
        content(null, false)
        return
    }
    ReorderableItem(reorderableState, key = key, enabled = enabled) { isDragging ->
        if (isDragging && session != null) {
            LaunchedEffect(Unit) {
                if (reorderableState.isAnyItemDragging) session.start(key)
            }
        }
        content(this, isDragging)
    }
}
