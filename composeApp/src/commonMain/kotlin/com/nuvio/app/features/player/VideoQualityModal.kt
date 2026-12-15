package com.nuvio.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import kotlin.math.roundToInt
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_player_quality_auto
import nuvio.composeapp.generated.resources.compose_player_quality_auto_desc
import nuvio.composeapp.generated.resources.compose_player_quality_best
import nuvio.composeapp.generated.resources.compose_player_video_quality
import org.jetbrains.compose.resources.stringResource

@Composable
fun VideoQualityModal(
    visible: Boolean,
    qualityTracks: List<VideoQualityTrack>,
    selectedIndex: Int,
    onQualitySelected: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val bestTrackIndex = qualityTracks.firstOrNull { !it.isAuto }?.index
    PlayerOverlayScaffold(
        visible = visible,
        onDismiss = onDismiss,
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isCompactHeight = maxHeight < 420.dp
            val railWidth = minOf(maxWidth - 32.dp, 420.dp).coerceAtLeast(240.dp)
            val verticalReserve = if (isCompactHeight) 80.dp else 168.dp
            val bottomPadding = if (isCompactHeight) 24.dp else 96.dp
            val railMaxHeight = (maxHeight - verticalReserve).coerceAtLeast(120.dp).coerceAtMost(480.dp)

            Column(
                modifier = Modifier
                    .width(railWidth)
                    .padding(start = 16.dp, end = 16.dp, bottom = bottomPadding)
                    .align(Alignment.BottomStart)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xDC0B0E13))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.Bottom,
            ) {
                Text(
                    text = stringResource(Res.string.compose_player_video_quality),
                    color = Color.White,
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = railMaxHeight),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    items(qualityTracks, key = { "${it.index}:${it.id}" }) { track ->
                        VideoQualityRow(
                            track = track,
                            isSelected = track.index == selectedIndex,
                            isBest = !track.isAuto && track.index == bestTrackIndex,
                            onClick = { onQualitySelected(track.index) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoQualityRow(
    track: VideoQualityTrack,
    isSelected: Boolean,
    isBest: Boolean,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val primaryColor = if (isSelected) tokens.colors.onAccent else Color.White
    val secondaryColor = if (isSelected) {
        tokens.colors.onAccent.copy(alpha = 0.82f)
    } else {
        Color.White.copy(alpha = 0.72f)
    }
    val title = if (track.isAuto) {
        stringResource(Res.string.compose_player_quality_auto)
    } else {
        track.label
    }
    val subtitle = if (track.isAuto) {
        stringResource(Res.string.compose_player_quality_auto_desc)
    } else {
        formatQualitySubtitle(track)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isSelected) tokens.colors.accent else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        text = title,
                        color = primaryColor,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (isBest) {
                    Text(
                        text = stringResource(Res.string.compose_player_quality_best),
                        color = if (isSelected) tokens.colors.onAccent else tokens.colors.accent,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (isSelected) tokens.colors.onAccent.copy(alpha = 0.16f)
                                else tokens.colors.accent.copy(alpha = 0.18f)
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            if (!subtitle.isNullOrBlank()) {
                if (track.isAuto) {
                    Text(
                        text = subtitle,
                        color = secondaryColor,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = subtitle,
                            color = secondaryColor,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (isSelected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = tokens.colors.onAccent,
                modifier = Modifier
                    .padding(start = 8.dp)
                    .size(20.dp),
            )
        }
    }
}

private fun formatQualitySubtitle(track: VideoQualityTrack): String? {
    val parts = buildList {
        if (track.width > 0 && track.height > 0) {
            add("${track.width}×${track.height}")
        }
        if (track.bitrate > 0) {
            val mbps = track.bitrate / 1_000_000.0
            if (mbps >= 1.0) {
                val rounded = (mbps * 10.0).roundToInt() / 10.0
                add("$rounded Mbps")
            } else {
                add("${track.bitrate / 1000} kbps")
            }
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}
