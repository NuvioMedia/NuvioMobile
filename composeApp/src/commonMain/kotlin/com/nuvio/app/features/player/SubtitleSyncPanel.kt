package com.nuvio.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.autosync.AutoSyncDetails
import com.nuvio.app.features.autosync.AutoSyncOverride
import com.nuvio.app.features.autosync.AutoSyncState
import com.nuvio.app.features.autosync.AutoSyncStatusIndicator
import com.nuvio.app.features.autosync.AutoSyncSyncedSubtitle
import com.nuvio.app.features.autosync.AutoSyncVia
import kotlin.math.abs
import kotlin.math.roundToLong
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_close
import nuvio.composeapp.generated.resources.subtitle_sync_disable
import nuvio.composeapp.generated.resources.subtitle_sync_disable_desc
import nuvio.composeapp.generated.resources.subtitle_sync_enable
import nuvio.composeapp.generated.resources.subtitle_sync_enable_desc
import nuvio.composeapp.generated.resources.subtitle_sync_force_audio
import nuvio.composeapp.generated.resources.subtitle_sync_force_audio_desc
import nuvio.composeapp.generated.resources.subtitle_sync_panel_title
import nuvio.composeapp.generated.resources.subtitle_sync_source_audio
import nuvio.composeapp.generated.resources.subtitle_sync_source_embedded
import nuvio.composeapp.generated.resources.subtitle_sync_stat_coverage
import nuvio.composeapp.generated.resources.subtitle_sync_stat_offset
import nuvio.composeapp.generated.resources.subtitle_sync_stat_offset_kept
import nuvio.composeapp.generated.resources.subtitle_sync_stat_segments
import nuvio.composeapp.generated.resources.subtitle_sync_stat_source
import nuvio.composeapp.generated.resources.subtitle_sync_stat_speed
import nuvio.composeapp.generated.resources.subtitle_sync_stat_user_delay
import nuvio.composeapp.generated.resources.subtitle_sync_use_embedded
import nuvio.composeapp.generated.resources.subtitle_sync_use_embedded_desc
import org.jetbrains.compose.resources.stringResource

internal expect fun decimalSeparatorFor(languageTag: String): Char

internal enum class SubtitleSyncAction { FORCE_AUDIO, USE_EMBEDDED, DISABLE, ENABLE }

internal data class SubtitleSyncPanelState(
    val subtitleUrl: String,
    val audioSyncAvailable: Boolean,
    val override: AutoSyncOverride?,
)

internal fun subtitleSyncActions(
    panel: SubtitleSyncPanelState,
    state: AutoSyncState?,
    via: AutoSyncVia?,
    embeddedSynced: Boolean,
): List<SubtitleSyncAction> {
    if (panel.override == AutoSyncOverride.DISABLED) return listOf(SubtitleSyncAction.ENABLE)
    return buildList {
        val embeddedResult = via == AutoSyncVia.EMBEDDED &&
            (state == AutoSyncState.SYNCED || state == AutoSyncState.PARTIAL || state == AutoSyncState.NOT_NEEDED)
        if (panel.override != AutoSyncOverride.AUDIO && panel.audioSyncAvailable && embeddedResult) {
            add(SubtitleSyncAction.FORCE_AUDIO)
        }
        if (panel.override == AutoSyncOverride.AUDIO && embeddedSynced) {
            add(SubtitleSyncAction.USE_EMBEDDED)
        }
        add(SubtitleSyncAction.DISABLE)
    }
}

@Composable
internal fun SubtitleSyncPanel(
    panel: SubtitleSyncPanelState?,
    positionMs: Long,
    userDelayMs: Int,
    onAction: (SubtitleSyncAction) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val status by AutoSyncSyncedSubtitle.status.collectAsState()
    val embeddedSyncedUrls by AutoSyncSyncedSubtitle.embeddedSyncedUrls.collectAsState()
    val details by AutoSyncSyncedSubtitle.details.collectAsState()
    var lastPanel by remember { mutableStateOf(panel) }
    if (panel != null) lastPanel = panel

    PlayerSidePanel(
        visible = panel != null,
        onDismiss = onDismiss,
        modifier = modifier,
    ) {
        val shownPanel = lastPanel ?: return@PlayerSidePanel
        val currentStatus = status?.takeIf { it.url == shownPanel.subtitleUrl }
        val currentDetails = details?.takeIf { it.url == shownPanel.subtitleUrl && it.via == currentStatus?.via }
        val actions = subtitleSyncActions(
            panel = shownPanel,
            state = currentStatus?.state,
            via = currentStatus?.via,
            embeddedSynced = shownPanel.subtitleUrl in embeddedSyncedUrls,
        )
        val disabled = shownPanel.override == AutoSyncOverride.DISABLED

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
        ) {
            PlayerPanelHeader(title = stringResource(Res.string.subtitle_sync_panel_title)) {
                PlayerDialogButton(
                    label = stringResource(Res.string.action_close),
                    onClick = onDismiss,
                )
            }
            Spacer(Modifier.height(16.dp))
            AutoSyncStatusIndicator(subtitleUrl = shownPanel.subtitleUrl)
            Spacer(Modifier.height(16.dp))
            SubtitleSyncStats(
                via = currentStatus?.via?.takeIf { !disabled },
                details = currentDetails?.takeIf { !disabled },
                positionMs = positionMs,
                userDelayMs = userDelayMs,
            )
            Spacer(Modifier.height(16.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                actions.forEach { action ->
                    SubtitleSyncActionRow(action = action, onClick = { onAction(action) })
                }
            }
        }
    }
}

@Composable
private fun SubtitleSyncActionRow(
    action: SubtitleSyncAction,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val (title, description) = when (action) {
        SubtitleSyncAction.FORCE_AUDIO -> Res.string.subtitle_sync_force_audio to Res.string.subtitle_sync_force_audio_desc
        SubtitleSyncAction.USE_EMBEDDED -> Res.string.subtitle_sync_use_embedded to Res.string.subtitle_sync_use_embedded_desc
        SubtitleSyncAction.DISABLE -> Res.string.subtitle_sync_disable to Res.string.subtitle_sync_disable_desc
        SubtitleSyncAction.ENABLE -> Res.string.subtitle_sync_enable to Res.string.subtitle_sync_enable_desc
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(tokens.colors.surfaceCard)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.titleMedium,
            color = tokens.colors.textPrimary,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(description),
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.colors.textSecondary,
        )
    }
}

@Composable
private fun SubtitleSyncStats(
    via: AutoSyncVia?,
    details: AutoSyncDetails?,
    positionMs: Long,
    userDelayMs: Int,
) {
    val tokens = MaterialTheme.nuvio
    val languageTag = Locale.current.toLanguageTag()
    val separator = remember(languageTag) { decimalSeparatorFor(languageTag) }
    val rows = buildList {
        via?.let {
            add(
                stringResource(Res.string.subtitle_sync_stat_source) to stringResource(
                    if (it == AutoSyncVia.AUDIO) Res.string.subtitle_sync_source_audio else Res.string.subtitle_sync_source_embedded,
                ),
            )
        }
        details?.let { info ->
            add(
                stringResource(
                    if (info.applied) Res.string.subtitle_sync_stat_offset else Res.string.subtitle_sync_stat_offset_kept,
                ) to formatSyncOffset(info.offsetMsAt(positionMs), separator),
            )
            val speedPercent = (info.scaleAt(positionMs) - 1.0) * 100.0
            if (abs(speedPercent) >= 0.05) {
                add(stringResource(Res.string.subtitle_sync_stat_speed) to "${formatSignedHundredths(speedPercent, separator)}%")
            }
            if (info.segments.size > 1) {
                add(stringResource(Res.string.subtitle_sync_stat_segments) to info.segments.size.toString())
            }
            info.coveragePercent?.let {
                add(stringResource(Res.string.subtitle_sync_stat_coverage) to "$it%")
            }
        }
        if (userDelayMs != 0) {
            add(stringResource(Res.string.subtitle_sync_stat_user_delay) to formatSyncOffset(userDelayMs.toLong(), separator))
        }
    }
    if (rows.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(tokens.colors.surfaceCard)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        rows.forEach { (label, value) ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.textSecondary,
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.textPrimary,
                )
            }
        }
    }
}

internal fun formatSyncOffset(offsetMs: Long, decimalSeparator: Char = '.'): String =
    if (abs(offsetMs) < 1_000L) {
        "${if (offsetMs < 0) "-" else "+"}${abs(offsetMs)} ms"
    } else {
        "${formatSignedHundredths(offsetMs / 1_000.0, decimalSeparator)} s"
    }

private fun formatSignedHundredths(value: Double, decimalSeparator: Char): String {
    val hundredths = (abs(value) * 100).roundToLong()
    val sign = if (value < 0 && hundredths != 0L) "-" else "+"
    return "$sign${hundredths / 100}$decimalSeparator${(hundredths % 100).toString().padStart(2, '0')}"
}
