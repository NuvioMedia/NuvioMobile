package com.nuvio.app.features.streams

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.stream_last_played
import nuvio.composeapp.generated.resources.streams_best_for_you
import nuvio.composeapp.generated.resources.streams_best_match_reason
import nuvio.composeapp.generated.resources.streams_links_count
import nuvio.composeapp.generated.resources.streams_working_count
import org.jetbrains.compose.resources.stringResource

internal data class StreamProviderAccordionItem(
    val key: String,
    val addonId: String,
    val addonName: String,
    val sourceName: String,
    val streams: List<StreamItem>,
    val isLoading: Boolean,
    val bestQualityScore: Int,
    val bestQualityBadge: StreamBadge?,
    val workingCount: Int,
    val hasChecking: Boolean,
    val hasLastPlayed: Boolean,
)

internal fun buildProviderAccordionItems(
    groups: List<AddonStreamGroup>,
    episodeProgress: WatchProgressEntry? = null,
    isCurrentStream: (StreamItem) -> Boolean = { matchesWatchProgress(it, episodeProgress) },
): List<StreamProviderAccordionItem> {
    val result = mutableListOf<StreamProviderAccordionItem>()
    groups.forEach { group ->
        if (group.streams.isEmpty()) return@forEach
        val bySource = group.streams.groupBy { stream ->
            stream.sourceName?.takeIf { it.isNotBlank() } ?: group.addonName
        }
        bySource.forEach { (sourceName, streams) ->
            val bestScore = streams.maxOfOrNull { it.qualityRankScore() } ?: 0
            val bestBadge = streams
                .sortedByDescending { it.qualityRankScore() }
                .firstNotNullOfOrNull { it.primaryQualityBadge() }
            val workingCount = streams.count { it.healthStatus == StreamHealthStatus.WORKING }
            val hasChecking = streams.any { it.healthStatus == StreamHealthStatus.CHECKING }
            val hasLastPlayed = streams.any(isCurrentStream)
            result += StreamProviderAccordionItem(
                key = "${group.addonId}:$sourceName",
                addonId = group.addonId,
                addonName = group.addonName,
                sourceName = sourceName,
                streams = streams,
                isLoading = group.isLoading,
                bestQualityScore = bestScore,
                bestQualityBadge = bestBadge,
                workingCount = workingCount,
                hasChecking = hasChecking,
                hasLastPlayed = hasLastPlayed,
            )
        }
    }
    return result.sortedWith(
        compareByDescending<StreamProviderAccordionItem> { it.workingCount > 0 }
            .thenByDescending { it.hasLastPlayed }
            .thenByDescending { it.bestQualityScore },
    )
}

internal fun selectBestMatchStream(
    groups: List<AddonStreamGroup>,
    debridEnabled: Boolean,
    episodeProgress: WatchProgressEntry? = null,
    isCurrentStream: (StreamItem) -> Boolean = { matchesWatchProgress(it, episodeProgress) },
    excludeStream: (StreamItem) -> Boolean = { false },
): StreamItem? {
    val candidates = groups.flatMap { it.streams }
        .filter { !excludeStream(it) && it.healthStatus != StreamHealthStatus.BROKEN && it.isSelectableForPlayback(debridEnabled) }
    if (candidates.size < 2) return null
    return candidates.maxWithOrNull(
        compareBy<StreamItem> { it.healthStatus == StreamHealthStatus.WORKING }
            .thenBy { isCurrentStream(it) }
            .thenBy { it.qualityRankScore() }
            .thenBy { it.hasArabicTag() },
    )
}

@Composable
internal fun BestMatchStreamCard(
    stream: StreamItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val qualityBadge = stream.primaryQualityBadge()
    val rawSourceTitle = stream.sourceName?.takeIf { it.isNotBlank() } ?: stream.addonName
    val sourceTitle = cleanProviderDisplayName(rawSourceTitle)
    val subBadges = buildList {
        stream.badges.filter { !it.isResolutionBadge() }.take(2).forEach { add(it.name) }
        if (isEmpty()) add(stringResource(Res.string.streams_best_match_reason))
    }.joinToString(" • ")

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
        border = BorderStroke(1.2.dp, primaryColor.copy(alpha = 0.65f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (qualityBadge != null) {
                QualityBadgeChip(badge = qualityBadge)
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = primaryColor,
                    ) {
                        Text(
                            text = stringResource(Res.string.streams_best_for_you),
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimary,
                            maxLines = 1,
                        )
                    }
                    Text(
                        text = sourceTitle,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = subBadges,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (stream.healthStatus == StreamHealthStatus.WORKING) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = Color(0xFF22C55E),
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(primaryColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
internal fun AccordionProviderCard(
    item: StreamProviderAccordionItem,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    debridEnabled: Boolean,
    appendInstantServiceToDefaultName: Boolean,
    showFileSizeBadges: Boolean,
    showAddonLogo: Boolean,
    badgePlacement: StreamBadgePlacement,
    torrentNotSupportedText: String,
    episodeProgress: WatchProgressEntry?,
    lastPlayedLabel: String?,
    resumePositionMs: Long?,
    resumeProgressFraction: Float?,
    onStreamSelected: (StreamItem, Long?, Float?) -> Unit,
    onStreamLongPress: (StreamItem) -> Unit,
    modifier: Modifier = Modifier,
    isCurrentStream: (StreamItem) -> Boolean = { matchesWatchProgress(it, episodeProgress) },
    versionLabel: String? = null,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = tween(220)),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
        border = BorderStroke(
            width = 1.dp,
            color = if (expanded) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)
            },
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ProviderMonogramAvatar(name = item.sourceName)

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val displayName = cleanProviderDisplayName(item.sourceName)
                    val headerTitle = if (!versionLabel.isNullOrBlank()) "$displayName ($versionLabel)" else displayName
                    Text(
                        text = headerTitle,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val showWorkingCount = item.streams.any { it.healthStatus != StreamHealthStatus.UNCHECKED } && item.workingCount > 0
                        val countLabel = if (showWorkingCount) {
                            stringResource(Res.string.streams_working_count, item.workingCount)
                        } else {
                            stringResource(Res.string.streams_links_count, item.streams.size)
                        }
                        val metaLine = if (item.addonName.equals(item.sourceName, ignoreCase = true)) {
                            countLabel
                        } else {
                            "${item.addonName} • $countLabel"
                        }
                        Text(
                            text = metaLine,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (showWorkingCount) {
                                Color(0xFF4ADE80)
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (item.hasLastPlayed && lastPlayedLabel != null) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                            ) {
                                Text(
                                    text = lastPlayedLabel,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }

                item.bestQualityBadge?.let { badge ->
                    QualityBadgeChip(badge = badge)
                }

                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(200)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    item.streams.forEachIndexed { index, stream ->
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.18f),
                            thickness = 0.8.dp,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        )
                        val isSelectable = stream.isSelectableForPlayback(debridEnabled)
                        val isUnsupportedTorrentStream =
                            stream.needsLocalDebridResolve &&
                                !AppFeaturePolicy.p2pEnabled &&
                                !(debridEnabled && stream.isAddonDebridCandidate)
                        val isLastPlayed = isCurrentStream(stream)
                        Box(modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
                            StreamCard(
                                stream = stream,
                                enabled = isSelectable || isUnsupportedTorrentStream,
                                isCurrent = isLastPlayed,
                                currentLabel = if (isLastPlayed) lastPlayedLabel else null,
                                appendInstantServiceToDefaultName = appendInstantServiceToDefaultName,
                                showFileSizeBadges = showFileSizeBadges,
                                showAddonLogo = showAddonLogo,
                                badgePlacement = badgePlacement,
                                onClick = {
                                    if (isSelectable) {
                                        onStreamSelected(stream, resumePositionMs, resumeProgressFraction)
                                    } else if (isUnsupportedTorrentStream) {
                                        NuvioToastController.show(torrentNotSupportedText)
                                    }
                                },
                                onLongClick = {
                                    if (stream.playableDirectUrl != null ||
                                        stream.shouldOpenExternally ||
                                        stream.isAddonDebridCandidate
                                    ) {
                                        onStreamLongPress(stream)
                                    }
                                },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                }
            }
        }
    }
}

@Composable
private fun ProviderMonogramAvatar(name: String) {
    val letters = providerMonogram(name)
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = letters,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun QualityBadgeChip(badge: StreamBadge) {
    val parsedColor = parseBadgeHexColor(badge.tagColor)
    val bgColor = parsedColor ?: MaterialTheme.colorScheme.primary
    Surface(
        shape = RoundedCornerShape(7.dp),
        color = bgColor.copy(alpha = 0.92f),
    ) {
        Text(
            text = badge.name,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
            maxLines = 1,
        )
    }
}

private fun parseBadgeHexColor(hex: String): Color? {
    val cleaned = hex.trim().removePrefix("#")
    if (cleaned.length != 6 && cleaned.length != 8) return null
    val raw = cleaned.toLongOrNull(16) ?: return null
    val argb = if (cleaned.length == 6) (0xFF000000L or raw) else raw
    return Color(argb)
}

private fun cleanProviderDisplayName(name: String): String {
    return name
        .replace(Regex("""\s*\(v[^)]*\)""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""Provider$""", RegexOption.IGNORE_CASE), "")
        .trim()
        .ifBlank { name.trim() }
}

private fun providerMonogram(name: String): String {
    val cleaned = cleanProviderDisplayName(name)
    val words = cleaned.split(Regex("""[\s\-_]+"""))
        .map { it.filter(Char::isLetterOrDigit) }
        .filter { it.isNotBlank() }
    if (words.size >= 2) {
        return "${words[0].first()}${words[1].first()}".uppercase()
    }
    val single = words.firstOrNull().orEmpty()
    val camelCapitals = single.filterIndexed { idx, ch -> idx == 0 || ch.isUpperCase() || ch.isDigit() }
    return when {
        camelCapitals.length >= 2 -> camelCapitals.take(2).uppercase()
        single.length >= 2 -> single.take(2).uppercase()
        single.isNotBlank() -> single.uppercase()
        else -> "?"
    }
}

private fun StreamBadge.isResolutionBadge(): Boolean {
    val n = name.uppercase()
    return n.contains("4K") || n.contains("2160") || n.contains("1440") ||
        n.contains("1080") || n.contains("720") || n.contains("480") || n.contains("360")
}

private fun StreamItem.primaryQualityBadge(): StreamBadge? =
    badges.firstOrNull { it.isResolutionBadge() }

private fun StreamItem.qualityRankScore(): Int {
    val text = "${badges.joinToString(" ") { it.name }} ${streamLabel} ${name.orEmpty()}".uppercase()
    return when {
        text.contains("4K") || text.contains("2160") -> 2160
        text.contains("1440") || text.contains("2K") -> 1440
        text.contains("1080") -> 1080
        text.contains("720") -> 720
        text.contains("480") -> 480
        text.contains("360") -> 360
        else -> 0
    }
}

internal fun StreamItem.hasArabicTag(): Boolean {
    val text = "${badges.joinToString(" ") { it.name }} $streamLabel ${description.orEmpty()}"
        .replace("بدون ترجمة عربية", "")
    return text.contains("مترجم") ||
        text.contains("مدبلج") ||
        text.contains("ترجمة عربية") ||
        text.contains("arabic", ignoreCase = true)
}
