package com.nuvio.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

@Composable
internal fun StreamInfoOverlay(
    visible: Boolean,
    addonName: String,
    addonLogo: String?,
    streamName: String,
    streamDescription: String?,
    playbackEngine: AndroidPlaybackEngine?,
    serverPlayback: String?,
    mediaInfo: PlayerMediaInfo,
    audioTrack: AudioTrack?,
    subtitleTrack: SubtitleTrack?,
    addonSubtitle: AddonSubtitle?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PlayerOverlayScaffold(
        visible = visible,
        onDismiss = onDismiss,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 20.dp),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .widthIn(max = 560.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xDC0B0E13))
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(20.dp))
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StreamInfoSection(stringResource(Res.string.stream_info_section_source)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!addonLogo.isNullOrBlank()) {
                            AsyncImage(
                                model = addonLogo,
                                contentDescription = addonName,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(32.dp).clip(RoundedCornerShape(6.dp)),
                            )
                            Spacer(Modifier.width(12.dp))
                        }
                        Column {
                            Text(
                                text = addonName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (streamName.isNotBlank() && streamName != addonName) {
                                StreamInfoSecondaryText(streamName)
                            }
                        }
                    }
                    if (!streamDescription.isNullOrBlank()) {
                        StreamInfoSecondaryText(streamDescription, Modifier.padding(top = 2.dp))
                    }
                    if (
                        playbackEngine != null ||
                        serverPlayback != null ||
                        mediaInfo.containerFormat != null ||
                        mediaInfo.bufferedAheadMs != null ||
                        mediaInfo.droppedFrames != null
                    ) {
                        Spacer(Modifier.height(6.dp))
                        StreamInfoRow {
                            StreamInfoItem(stringResource(Res.string.stream_info_player_engine), playbackEngine?.label)
                            StreamInfoItem(stringResource(Res.string.stream_info_server), serverPlayback)
                            StreamInfoItem(stringResource(Res.string.stream_info_container), mediaInfo.containerFormat, forceLtr = true)
                            mediaInfo.bufferedAheadMs?.let { bufferedMs ->
                                val sec = formatDecimal(bufferedMs / 1000.0, 1)
                                val bufferColor = when {
                                    bufferedMs >= 5_000L -> Color(0xFF4ADE80)
                                    bufferedMs >= 1_500L -> Color(0xFFFACC15)
                                    else -> Color(0xFFF87171)
                                }
                                StreamInfoItem(
                                    label = stringResource(Res.string.stream_info_buffered),
                                    value = "$sec s",
                                    valueColor = bufferColor,
                                    forceLtr = true,
                                )
                            }
                            mediaInfo.droppedFrames?.let { dropped ->
                                StreamInfoItem(
                                    label = stringResource(Res.string.stream_info_dropped_frames),
                                    value = dropped.toString(),
                                    valueColor = if (dropped > 0) Color(0xFFFACC15) else Color.White,
                                    forceLtr = true,
                                )
                            }
                        }
                    }
                }

                if (mediaInfo.videoCodec != null || mediaInfo.videoWidth != null || mediaInfo.videoFrameRate != null) {
                    val dynamicRange = buildList {
                        addAll(mediaInfo.hdr.ifEmpty { listOf("SDR") })
                        mediaInfo.bitDepth?.let { add("${it}-bit") }
                    }.joinToString(" · ")
                    StreamInfoSection(stringResource(Res.string.stream_info_section_video)) {
                        StreamInfoRow {
                            StreamInfoItem(stringResource(Res.string.stream_info_codec), mediaInfo.videoCodec, forceLtr = true)
                            StreamInfoItem(
                                stringResource(Res.string.stream_info_resolution),
                                if (mediaInfo.videoWidth != null && mediaInfo.videoHeight != null) {
                                    formatResolution(mediaInfo.videoWidth, mediaInfo.videoHeight)
                                } else null,
                                forceLtr = true,
                            )
                            StreamInfoItem(
                                stringResource(Res.string.stream_info_dynamic_range),
                                dynamicRange.takeIf { it.isNotBlank() },
                                forceLtr = true,
                            )
                            StreamInfoItem(
                                stringResource(Res.string.stream_info_frame_rate),
                                mediaInfo.videoFrameRate?.let { "${formatDecimal(it.toDouble(), 3)} fps" },
                                forceLtr = true,
                            )
                            StreamInfoItem(
                                stringResource(Res.string.stream_info_bitrate),
                                mediaInfo.videoBitrate?.let(::formatBitrate),
                                forceLtr = true,
                            )
                        }
                    }
                }

                if (mediaInfo.audioCodec != null || mediaInfo.audioChannels != null || audioTrack?.language != null) {
                    StreamInfoSection(stringResource(Res.string.stream_info_section_audio)) {
                        StreamInfoRow {
                            StreamInfoItem(stringResource(Res.string.stream_info_codec), mediaInfo.audioCodec, forceLtr = true)
                            StreamInfoItem(
                                stringResource(Res.string.stream_info_channels),
                                mediaInfo.audioChannels?.let(::formatChannelLayout),
                                forceLtr = true,
                            )
                            StreamInfoItem(
                                stringResource(Res.string.stream_info_sample_rate),
                                mediaInfo.audioSampleRate?.let { "${formatDecimal(it / 1000.0, 1)} kHz" },
                                forceLtr = true,
                            )
                            StreamInfoItem(
                                stringResource(Res.string.stream_info_bitrate),
                                mediaInfo.audioBitrate?.let(::formatBitrate),
                                forceLtr = true,
                            )
                            StreamInfoItem(
                                stringResource(Res.string.stream_info_language),
                                audioTrack?.language?.takeIf { it.isNotBlank() }?.let { languageLabelForCode(it) },
                            )
                        }
                    }
                }

                if (addonSubtitle != null || subtitleTrack != null) {
                    StreamInfoSection(stringResource(Res.string.stream_info_section_subtitle)) {
                        StreamInfoRow {
                            StreamInfoItem(
                                stringResource(Res.string.stream_info_name),
                                addonSubtitle?.display ?: subtitleTrack?.let {
                                    localizedTrackDisplayName(it.label, it.language, it.index)
                                },
                            )
                            StreamInfoItem(
                                stringResource(Res.string.stream_info_language),
                                (addonSubtitle?.language ?: subtitleTrack?.language)
                                    ?.takeIf { it.isNotBlank() }
                                    ?.let { languageLabelForCode(it) },
                            )
                            StreamInfoItem(
                                stringResource(Res.string.stream_info_source),
                                stringResource(
                                    if (addonSubtitle != null) {
                                        Res.string.stream_info_subtitle_source_addon
                                    } else {
                                        Res.string.stream_info_subtitle_source_embedded
                                    },
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamInfoSection(
    title: String,
    content: @Composable () -> Unit,
) {
    Column {
        Text(
            text = title.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = Color.White.copy(alpha = 0.5f),
        )
        Spacer(Modifier.height(4.dp))
        content()
    }
}

@Composable
private fun StreamInfoRow(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
    }
}

@Composable
private fun StreamInfoItem(
    label: String,
    value: String?,
    modifier: Modifier = Modifier,
    valueColor: Color = Color.White,
    forceLtr: Boolean = false,
) {
    if (value == null) return
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.55f),
        )
        if (forceLtr) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.titleMedium,
                    color = valueColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StreamInfoSecondaryText(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text.replace("\n", " · "),
        style = MaterialTheme.typography.bodyMedium,
        color = Color.White.copy(alpha = 0.7f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

private fun formatResolution(width: Int, height: Int): String {
    val maxDimension = maxOf(width, height)
    val label = when {
        maxDimension >= 3600 -> "4K"
        maxDimension >= 2400 -> "1440p"
        maxDimension >= 1800 -> "1080p"
        maxDimension >= 1200 -> "720p"
        maxDimension >= 800 -> "480p"
        else -> "${minOf(width, height)}p"
    }
    return "$width × $height ($label)"
}

private fun formatBitrate(bitsPerSecond: Int): String =
    when {
        bitsPerSecond >= 1_000_000 -> "${formatDecimal(bitsPerSecond / 1_000_000.0, 1)} Mbps"
        bitsPerSecond >= 1_000 -> "${(bitsPerSecond / 1_000.0).roundToInt()} kbps"
        else -> "$bitsPerSecond bps"
    }

private fun formatChannelLayout(channels: Int): String =
    when (channels) {
        1 -> "Mono"
        2 -> "Stereo"
        6 -> "5.1"
        8 -> "7.1"
        else -> "${channels}ch"
    }

private fun formatDecimal(value: Double, decimals: Int): String {
    var factor = 1.0
    repeat(decimals) { factor *= 10 }
    return ((value * factor).roundToInt() / factor).toString().removeSuffix(".0")
}
