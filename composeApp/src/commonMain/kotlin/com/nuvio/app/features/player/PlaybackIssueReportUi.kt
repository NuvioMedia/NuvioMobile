package com.nuvio.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import com.nuvio.app.core.ui.themePalette
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_report_issue
import nuvio.composeapp.generated.resources.player_report_issue_failed
import nuvio.composeapp.generated.resources.player_report_issue_sending
import nuvio.composeapp.generated.resources.player_report_issue_sending_button
import nuvio.composeapp.generated.resources.player_report_issue_sent
import nuvio.composeapp.generated.resources.player_report_issue_sent_button
import nuvio.composeapp.generated.resources.player_report_loading_issue
import nuvio.composeapp.generated.resources.player_report_loading_issue_prompt
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

internal val PlaybackIssueReportAction.canSubmit: Boolean
    get() = status == PlaybackIssueReportStatus.Idle || status == PlaybackIssueReportStatus.Failed

@Composable
internal fun PlaybackIssueReportAction.buttonLabel(loading: Boolean = false): String =
    stringResource(
        when {
            status == PlaybackIssueReportStatus.Sending -> Res.string.player_report_issue_sending_button
            status == PlaybackIssueReportStatus.Sent -> Res.string.player_report_issue_sent_button
            loading -> Res.string.player_report_loading_issue
            else -> Res.string.player_report_issue
        },
    )

@Composable
internal fun PlaybackIssueReportAction.message(): String? = when (status) {
    PlaybackIssueReportStatus.Idle -> null
    PlaybackIssueReportStatus.Sent -> stringResource(Res.string.player_report_issue_sent, reportId.orEmpty())
    PlaybackIssueReportStatus.Sending -> stringResource(Res.string.player_report_issue_sending)
    PlaybackIssueReportStatus.Failed -> reportError?.takeIf { it.isNotBlank() }
        ?: stringResource(Res.string.player_report_issue_failed)
}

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

internal val playbackOverlayTitleStyle: TextStyle
    @Composable get() = MaterialTheme.typography.titleLarge.copy(
        fontSize = 24.sp, lineHeight = 32.sp,
        fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp,
    )

internal val playbackOverlayMessageStyle: TextStyle
    @Composable get() = MaterialTheme.typography.bodyLarge.copy(
        fontSize = 16.sp, lineHeight = 24.sp,
        fontWeight = FontWeight.Normal, letterSpacing = 0.5.sp,
    )

internal val playbackOverlayStatusStyle: TextStyle
    @Composable get() = MaterialTheme.typography.bodyMedium.copy(
        fontSize = 14.sp, lineHeight = 20.sp,
        fontWeight = FontWeight.Normal, letterSpacing = 0.25.sp,
    )

internal val PlaybackReportSecondary: Color
    @Composable get() = MaterialTheme.themePalette.secondary

@Composable
internal fun PlayerOverlayButton(
    text: String,
    onClick: () -> Unit,
    primary: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loadingDialog: Boolean = false,
) {
    val palette = MaterialTheme.themePalette
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val shape = RoundedCornerShape(if (loadingDialog) 12.dp else 32.dp)
    val background = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        primary -> Color.White
        focused && loadingDialog -> palette.focusBackground
        focused -> palette.secondary
        else -> palette.backgroundCard
    }
    val foreground = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
        primary -> Color.Black
        focused && loadingDialog -> Color(0xFF9E9E9E)
        focused -> palette.onSecondary
        loadingDialog -> Color(0xFFB3B3B3)
        else -> Color.White
    }
    val scale = if (enabled && focused && !loadingDialog) 1.1f else 1f
    Box(
        modifier = modifier
            .scale(scale)
            .defaultMinSize(minWidth = 58.dp, minHeight = 40.dp)
            .clip(shape)
            .background(background)
            .then(if (enabled && focused) Modifier.border(2.dp, palette.focusRing, shape) else Modifier)
            .clickable(
                interactionSource = interactions,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = if (loadingDialog) 10.dp else 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.1.sp,
            ),
            color = foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun LoadingIssueReportButton(report: PlaybackIssueReportAction) {
    val seconds = report.loadingSeconds ?: return
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (report.canSubmit) focusRequester.requestFocus()
    }
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Black.copy(alpha = 0.72f))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = report.message()
                ?: pluralStringResource(Res.plurals.player_report_loading_issue_prompt, seconds, seconds),
            style = playbackOverlayStatusStyle,
            color = Color.White.copy(alpha = 0.86f),
            textAlign = TextAlign.Center,
        )
        PlayerOverlayButton(
            text = report.buttonLabel(loading = true),
            onClick = report.onSubmit,
            primary = false,
            enabled = report.canSubmit,
            loadingDialog = true,
            modifier = Modifier.focusRequester(focusRequester),
        )
    }
}
