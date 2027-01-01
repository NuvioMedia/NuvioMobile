package com.nuvio.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider

internal val PlaybackIssueReportAction.canSubmit: Boolean
    get() = status == PlaybackIssueReportStatus.Idle || status == PlaybackIssueReportStatus.Failed

internal val PlaybackIssueReportAction.visibleCode: String?
    get() = reportId?.takeIf { status == PlaybackIssueReportStatus.Sent && it.isNotBlank() }

@Composable
internal fun ReportCode(id: String, modifier: Modifier = Modifier) {
    Text(
        text = id,
        style = MaterialTheme.typography.labelSmall,
        color = Color.White,
        maxLines = 1,
        modifier = modifier
            .semantics { liveRegion = LiveRegionMode.Polite }
            .background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(5.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

// All player toolbars scroll horizontally. A non-focusable popup escapes the scroll clip
// without widening the icon or moving its neighbours when the server returns the code.
@Composable
internal fun ReportCodeAnchor(
    report: PlaybackIssueReportAction?,
    below: Boolean = false,
    spacing: Dp = 6.dp,
    content: @Composable () -> Unit,
) {
    if (report == null) {
        content()
        return
    }
    val requester = remember { BringIntoViewRequester() }
    Box(Modifier.bringIntoViewRequester(requester), contentAlignment = Alignment.Center) {
        content()
        report.visibleCode?.let { id ->
            LaunchedEffect(id) {
                // The row may just have been composed when playback replaced the loading screen.
                withFrameNanos { }
                requester.bringIntoView()
            }
            val gap = with(LocalDensity.current) { spacing.roundToPx() }
            val position = remember(gap, below) { ReportCodePosition(gap, below) }
            Popup(popupPositionProvider = position) { ReportCode(id) }
        }
    }
}

internal class ReportCodePosition(
    private val gap: Int,
    private val below: Boolean,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val aboveY = anchorBounds.top - popupContentSize.height - gap
        val belowY = anchorBounds.bottom + gap
        val roomBelow = belowY + popupContentSize.height <= windowSize.height
        val y = if (roomBelow && (below || aboveY < 0)) belowY else aboveY
        val x = anchorBounds.center.x - popupContentSize.width / 2
        return IntOffset(
            x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            y.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)),
        )
    }
}
