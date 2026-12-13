package com.nuvio.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioProgressBar
import com.nuvio.app.features.home.components.ContinueWatchingStylePreview
import com.nuvio.app.features.watchprogress.ContinueWatchingClickAction
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingSectionStyle
import com.nuvio.app.features.watchprogress.ContinueWatchingSortMode
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_continue_watching_click_action_description
import nuvio.composeapp.generated.resources.settings_continue_watching_click_action_details
import nuvio.composeapp.generated.resources.settings_continue_watching_click_action_details_desc
import nuvio.composeapp.generated.resources.settings_continue_watching_click_action_details_upcoming
import nuvio.composeapp.generated.resources.settings_continue_watching_click_action_details_upcoming_desc
import nuvio.composeapp.generated.resources.settings_continue_watching_click_action_stream
import nuvio.composeapp.generated.resources.settings_continue_watching_click_action_stream_desc
import nuvio.composeapp.generated.resources.settings_continue_watching_click_action_title
import nuvio.composeapp.generated.resources.settings_continue_watching_preview_blur_tag
import nuvio.composeapp.generated.resources.settings_continue_watching_preview_in_progress_badge
import nuvio.composeapp.generated.resources.settings_continue_watching_preview_sample_title
import nuvio.composeapp.generated.resources.settings_continue_watching_preview_thumb_ep
import nuvio.composeapp.generated.resources.settings_continue_watching_preview_thumb_poster
import nuvio.composeapp.generated.resources.settings_continue_watching_preview_title
import nuvio.composeapp.generated.resources.settings_continue_watching_preview_up_next_badge
import nuvio.composeapp.generated.resources.settings_continue_watching_preview_watched_tag
import nuvio.composeapp.generated.resources.settings_continue_watching_resume_prompt_description
import nuvio.composeapp.generated.resources.settings_continue_watching_resume_prompt_title
import nuvio.composeapp.generated.resources.settings_continue_watching_blur_calendar_title
import nuvio.composeapp.generated.resources.settings_continue_watching_blur_next_up_description
import nuvio.composeapp.generated.resources.settings_continue_watching_calendar_only_description
import nuvio.composeapp.generated.resources.settings_continue_watching_blur_next_up_title
import nuvio.composeapp.generated.resources.settings_continue_watching_show_unaired_next_up_description
import nuvio.composeapp.generated.resources.settings_continue_watching_show_unaired_next_up_title
import nuvio.composeapp.generated.resources.settings_continue_watching_section_card_style
import nuvio.composeapp.generated.resources.settings_continue_watching_section_on_launch
import nuvio.composeapp.generated.resources.settings_continue_watching_section_sort_order
import nuvio.composeapp.generated.resources.settings_continue_watching_section_up_next_behavior
import nuvio.composeapp.generated.resources.settings_continue_watching_section_visibility
import nuvio.composeapp.generated.resources.settings_continue_watching_show_description
import nuvio.composeapp.generated.resources.settings_continue_watching_show_title
import nuvio.composeapp.generated.resources.settings_continue_watching_sort_mode_default
import nuvio.composeapp.generated.resources.settings_continue_watching_sort_mode_default_desc
import nuvio.composeapp.generated.resources.settings_continue_watching_sort_mode_streaming
import nuvio.composeapp.generated.resources.settings_continue_watching_sort_mode_streaming_desc
import nuvio.composeapp.generated.resources.settings_continue_watching_sort_mode_split_upcoming
import nuvio.composeapp.generated.resources.settings_continue_watching_sort_mode_split_upcoming_desc
import nuvio.composeapp.generated.resources.settings_continue_watching_sort_mode_title
import nuvio.composeapp.generated.resources.settings_continue_watching_style_card
import nuvio.composeapp.generated.resources.settings_continue_watching_style_card_description
import nuvio.composeapp.generated.resources.settings_continue_watching_style_poster
import nuvio.composeapp.generated.resources.settings_continue_watching_style_poster_description
import nuvio.composeapp.generated.resources.settings_continue_watching_style_wide
import nuvio.composeapp.generated.resources.settings_continue_watching_style_wide_description
import nuvio.composeapp.generated.resources.settings_continue_watching_up_next_description
import nuvio.composeapp.generated.resources.settings_continue_watching_up_next_title
import nuvio.composeapp.generated.resources.settings_continue_watching_use_episode_thumbnails_calendar_title
import nuvio.composeapp.generated.resources.settings_continue_watching_use_episode_thumbnails_description
import nuvio.composeapp.generated.resources.settings_continue_watching_show_premieres_description
import nuvio.composeapp.generated.resources.settings_continue_watching_show_premieres_title
import nuvio.composeapp.generated.resources.settings_continue_watching_use_episode_thumbnails_title
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.continueWatchingSettingsContent(
    isTablet: Boolean,
    isVisible: Boolean,
    style: ContinueWatchingSectionStyle,
    upNextFromFurthestEpisode: Boolean,
    useEpisodeThumbnails: Boolean,
    showUnairedNextUp: Boolean,
    showPremieresInCw: Boolean,
    blurNextUp: Boolean,
    showResumePromptOnLaunch: Boolean,
    sortMode: ContinueWatchingSortMode,
    clickAction: ContinueWatchingClickAction,
) {
    item {
        SettingsSection(
            title = stringResource(Res.string.settings_continue_watching_section_visibility),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_continue_watching_show_title),
                    description = stringResource(Res.string.settings_continue_watching_show_description),
                    checked = isVisible,
                    isTablet = isTablet,
                    onCheckedChange = ContinueWatchingPreferencesRepository::setVisible,
                )
            }
        }
    }
    item {
        SettingsSection(
            title = stringResource(Res.string.settings_continue_watching_section_card_style),
            isTablet = isTablet,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ContinueWatchingInteractivePreview(
                    style = style,
                    useEpisodeThumbnails = useEpisodeThumbnails,
                    blurNextUp = blurNextUp,
                    isTablet = isTablet,
                )
                ContinueWatchingStyleSelector(
                    isTablet = isTablet,
                    selectedStyle = style,
                    onStyleSelected = ContinueWatchingPreferencesRepository::setStyle,
                )
            }
        }
    }
    item {
        var showClickActionSheet by remember { mutableStateOf(false) }
        SettingsSection(
            title = stringResource(Res.string.settings_continue_watching_section_up_next_behavior),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                val episodeThumbnailsApply = style != ContinueWatchingSectionStyle.Poster
                SettingsSwitchRow(
                    title = stringResource(
                        if (episodeThumbnailsApply) {
                            Res.string.settings_continue_watching_use_episode_thumbnails_title
                        } else {
                            Res.string.settings_continue_watching_use_episode_thumbnails_calendar_title
                        },
                    ),
                    description = stringResource(
                        if (episodeThumbnailsApply) {
                            Res.string.settings_continue_watching_use_episode_thumbnails_description
                        } else {
                            Res.string.settings_continue_watching_calendar_only_description
                        },
                    ),
                    checked = useEpisodeThumbnails,
                    isTablet = isTablet,
                    onCheckedChange = ContinueWatchingPreferencesRepository::setUseEpisodeThumbnails,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_continue_watching_up_next_title),
                    description = stringResource(Res.string.settings_continue_watching_up_next_description),
                    checked = upNextFromFurthestEpisode,
                    isTablet = isTablet,
                    onCheckedChange = ContinueWatchingPreferencesRepository::setUpNextFromFurthestEpisode,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_continue_watching_show_unaired_next_up_title),
                    description = stringResource(Res.string.settings_continue_watching_show_unaired_next_up_description),
                    checked = showUnairedNextUp,
                    isTablet = isTablet,
                    onCheckedChange = ContinueWatchingPreferencesRepository::setShowUnairedNextUp,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_continue_watching_show_premieres_title),
                    description = stringResource(Res.string.settings_continue_watching_show_premieres_description),
                    checked = showPremieresInCw,
                    isTablet = isTablet,
                    onCheckedChange = ContinueWatchingPreferencesRepository::setShowPremieresInCw,
                )
                if (useEpisodeThumbnails) {
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(
                            if (episodeThumbnailsApply) {
                                Res.string.settings_continue_watching_blur_next_up_title
                            } else {
                                Res.string.settings_continue_watching_blur_calendar_title
                            },
                        ),
                        description = stringResource(
                            if (episodeThumbnailsApply) {
                                Res.string.settings_continue_watching_blur_next_up_description
                            } else {
                                Res.string.settings_continue_watching_calendar_only_description
                            },
                        ),
                        checked = blurNextUp,
                        isTablet = isTablet,
                        onCheckedChange = ContinueWatchingPreferencesRepository::setBlurNextUp,
                    )
                }
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_continue_watching_click_action_title),
                    description = stringResource(clickAction.labelRes),
                    isTablet = isTablet,
                    onClick = { showClickActionSheet = true },
                )
            }
        }

        if (showClickActionSheet) {
            ContinueWatchingClickActionDialog(
                currentAction = clickAction,
                onActionSelected = { action ->
                    ContinueWatchingPreferencesRepository.setClickAction(action)
                    showClickActionSheet = false
                },
                onDismiss = { showClickActionSheet = false },
            )
        }
    }
    item {
        SettingsSection(
            title = stringResource(Res.string.settings_continue_watching_section_on_launch),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_continue_watching_resume_prompt_title),
                    description = stringResource(Res.string.settings_continue_watching_resume_prompt_description),
                    checked = showResumePromptOnLaunch,
                    isTablet = isTablet,
                    onCheckedChange = ContinueWatchingPreferencesRepository::setShowResumePromptOnLaunch,
                )
            }
        }
    }
    item {
        var showSortModeSheet by remember { mutableStateOf(false) }
        SettingsSection(
            title = stringResource(Res.string.settings_continue_watching_section_sort_order),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                val currentModeLabel = stringResource(
                    when (sortMode) {
                        ContinueWatchingSortMode.DEFAULT -> Res.string.settings_continue_watching_sort_mode_default
                        ContinueWatchingSortMode.STREAMING_STYLE -> Res.string.settings_continue_watching_sort_mode_streaming
                        ContinueWatchingSortMode.SPLIT_UPCOMING -> Res.string.settings_continue_watching_sort_mode_split_upcoming
                    }
                )
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_continue_watching_sort_mode_title),
                    description = currentModeLabel,
                    isTablet = isTablet,
                    onClick = { showSortModeSheet = true },
                )
            }
        }

        if (showSortModeSheet) {
            ContinueWatchingSortModeDialog(
                currentMode = sortMode,
                onModeSelected = { mode ->
                    ContinueWatchingPreferencesRepository.setSortMode(mode)
                    showSortModeSheet = false
                },
                onDismiss = { showSortModeSheet = false },
            )
        }
    }
}

@Composable
private fun ContinueWatchingStyleSelector(
    isTablet: Boolean,
    selectedStyle: ContinueWatchingSectionStyle,
    onStyleSelected: (ContinueWatchingSectionStyle) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(if (isTablet) 12.dp else 8.dp),
    ) {
        ContinueWatchingSectionStyle.entries.forEach { style ->
            Box(modifier = Modifier.weight(1f)) {
                ContinueWatchingStyleOption(
                    style = style,
                    selected = selectedStyle == style,
                    isTablet = isTablet,
                    onClick = { onStyleSelected(style) },
                )
            }
        }
    }
}

/** Live preview showing how the selected style, thumbnail source, and blur toggle look together. */
@Composable
private fun ContinueWatchingInteractivePreview(
    style: ContinueWatchingSectionStyle,
    useEpisodeThumbnails: Boolean,
    blurNextUp: Boolean,
    isTablet: Boolean,
) {
    val episodeThumbnailsApply = style != ContinueWatchingSectionStyle.Poster
    val useEpisodeArt = episodeThumbnailsApply && useEpisodeThumbnails
    val effectiveBlurred = useEpisodeArt && blurNextUp
    val colors = MaterialTheme.colorScheme
    val sampleTitle = stringResource(Res.string.settings_continue_watching_preview_sample_title)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.35f), RoundedCornerShape(14.dp)),
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (isTablet) 16.dp else 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(Res.string.settings_continue_watching_preview_title),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PreviewStatusPill(
                        label = stringResource(
                            if (useEpisodeArt) {
                                Res.string.settings_continue_watching_preview_thumb_ep
                            } else {
                                Res.string.settings_continue_watching_preview_thumb_poster
                            },
                        ),
                        highlighted = false,
                    )
                    if (effectiveBlurred) {
                        PreviewStatusPill(
                            label = stringResource(Res.string.settings_continue_watching_preview_blur_tag),
                            highlighted = true,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(if (isTablet) 14.dp else 10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                PreviewContinueWatchingCard(
                    modifier = Modifier.weight(1f),
                    style = style,
                    title = sampleTitle,
                    subtitle = "S1 · E4",
                    badgeText = stringResource(Res.string.settings_continue_watching_preview_in_progress_badge),
                    progress = 0.25f,
                    isWatched = false,
                    isBlurred = false,
                    useEpisodeArt = useEpisodeArt,
                )
                PreviewContinueWatchingCard(
                    modifier = Modifier.weight(1f),
                    style = style,
                    title = sampleTitle,
                    subtitle = "S1 · E5",
                    badgeText = stringResource(Res.string.settings_continue_watching_preview_up_next_badge),
                    progress = null,
                    isWatched = true,
                    isBlurred = effectiveBlurred,
                    useEpisodeArt = useEpisodeArt,
                )
            }
        }
    }
}

@Composable
private fun PreviewStatusPill(
    label: String,
    highlighted: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (highlighted) colors.primaryContainer else colors.surfaceContainerHigh,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            color = if (highlighted) colors.onPrimaryContainer else colors.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            maxLines = 1,
        )
    }
}

@Composable
private fun PreviewContinueWatchingCard(
    style: ContinueWatchingSectionStyle,
    title: String,
    subtitle: String,
    badgeText: String,
    progress: Float?,
    isWatched: Boolean,
    isBlurred: Boolean,
    useEpisodeArt: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val artBrush = if (useEpisodeArt) {
        Brush.linearGradient(
            listOf(Color(0xFF1D3557), Color(0xFF457B9D), Color(0xFF2B2D42)),
        )
    } else {
        Brush.linearGradient(
            listOf(Color(0xFF3A1C71), Color(0xFFD76D77), Color(0xFF2C1654)),
        )
    }
    when (style) {
        ContinueWatchingSectionStyle.Card -> {
            Box(
                modifier = modifier
                    .height(92.dp)
                    .clip(RoundedCornerShape(10.dp)),
            ) {
                PreviewArtworkLayer(
                    brush = artBrush,
                    isBlurred = isBlurred,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.85f),
                            ),
                        ),
                )
                PreviewTopBadge(
                    badgeText = badgeText,
                    isWatched = isWatched,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = Color.White.copy(alpha = 0.78f),
                        maxLines = 1,
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                progress?.let { fraction ->
                    NuvioProgressBar(
                        progress = fraction,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        height = 3.dp,
                        trackColor = Color.White.copy(alpha = 0.25f),
                    )
                }
            }
        }

        ContinueWatchingSectionStyle.Wide -> {
            Row(
                modifier = modifier
                    .height(82.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.surface),
            ) {
                Box(
                    modifier = Modifier
                        .width(66.dp)
                        .fillMaxHeight(),
                ) {
                    PreviewArtworkLayer(
                        brush = artBrush,
                        isBlurred = isBlurred,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (isWatched) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = stringResource(Res.string.settings_continue_watching_preview_watched_tag),
                            tint = colors.primary,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(4.dp)
                                .size(14.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(20.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurface,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                            color = if (progress != null) colors.primary else colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (progress != null) {
                        NuvioProgressBar(
                            progress = progress,
                            modifier = Modifier.fillMaxWidth(),
                            height = 3.dp,
                            trackColor = colors.surfaceVariant,
                        )
                    } else {
                        PreviewStatusPill(
                            label = stringResource(Res.string.settings_continue_watching_preview_watched_tag),
                            highlighted = true,
                        )
                    }
                }
            }
        }

        ContinueWatchingSectionStyle.Poster -> {
            Column(
                modifier = modifier,
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(74.dp)
                        .height(104.dp)
                        .clip(RoundedCornerShape(10.dp)),
                ) {
                    PreviewArtworkLayer(
                        brush = artBrush,
                        isBlurred = isBlurred,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (isWatched) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = stringResource(Res.string.settings_continue_watching_preview_watched_tag),
                            tint = colors.primary,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(5.dp)
                                .size(15.dp),
                        )
                    }
                    if (progress != null) {
                        Surface(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(6.dp),
                            shape = RoundedCornerShape(999.dp),
                            color = Color.Black.copy(alpha = 0.72f),
                        ) {
                            NuvioProgressBar(
                                progress = progress,
                                modifier = Modifier
                                    .width(48.dp)
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                height = 3.dp,
                                trackColor = Color.White.copy(alpha = 0.22f),
                            )
                        }
                    }
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (progress != null) badgeText else subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                    color = if (progress != null) colors.primary else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun PreviewArtworkLayer(
    brush: Brush,
    isBlurred: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (isBlurred) Modifier.blur(12.dp) else Modifier)
                .background(brush),
        )
        if (isBlurred) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.25f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.BlurOn,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun PreviewTopBadge(
    badgeText: String,
    isWatched: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = Color.Black.copy(alpha = 0.70f),
        ) {
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                color = Color.White,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
        if (isWatched) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = stringResource(Res.string.settings_continue_watching_preview_watched_tag),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@Composable
private fun ContinueWatchingStyleOption(
    style: ContinueWatchingSectionStyle,
    selected: Boolean,
    isTablet: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        color = if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (isTablet) 12.dp else 8.dp, vertical = if (isTablet) 14.dp else 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (isTablet) 8.dp else 6.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = if (isTablet) 4.dp else 0.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .size(if (isTablet) 24.dp else 18.dp)
                        .alpha(if (selected) 1f else 0f),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isTablet) 96.dp else 66.dp),
                contentAlignment = Alignment.Center,
            ) {
                ContinueWatchingStylePreview(
                    style = style,
                    isSelected = selected,
                )
            }
            Text(
                text = stringResource(style.labelRes),
                style = if (isTablet) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.labelMedium,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(style.descriptionRes),
                style = if (isTablet) MaterialTheme.typography.bodySmall else MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private val ContinueWatchingSectionStyle.labelRes: StringResource
    get() = when (this) {
        ContinueWatchingSectionStyle.Card -> Res.string.settings_continue_watching_style_card
        ContinueWatchingSectionStyle.Wide -> Res.string.settings_continue_watching_style_wide
        ContinueWatchingSectionStyle.Poster -> Res.string.settings_continue_watching_style_poster
    }

private val ContinueWatchingSectionStyle.descriptionRes: StringResource
    get() = when (this) {
        ContinueWatchingSectionStyle.Card -> Res.string.settings_continue_watching_style_card_description
        ContinueWatchingSectionStyle.Wide -> Res.string.settings_continue_watching_style_wide_description
        ContinueWatchingSectionStyle.Poster -> Res.string.settings_continue_watching_style_poster_description
    }

private val ContinueWatchingClickAction.labelRes: StringResource
    get() = when (this) {
        ContinueWatchingClickAction.STREAM -> Res.string.settings_continue_watching_click_action_stream
        ContinueWatchingClickAction.DETAILS -> Res.string.settings_continue_watching_click_action_details
        ContinueWatchingClickAction.DETAILS_FOR_UPCOMING -> Res.string.settings_continue_watching_click_action_details_upcoming
    }

private val ContinueWatchingClickAction.descriptionRes: StringResource
    get() = when (this) {
        ContinueWatchingClickAction.STREAM -> Res.string.settings_continue_watching_click_action_stream_desc
        ContinueWatchingClickAction.DETAILS -> Res.string.settings_continue_watching_click_action_details_desc
        ContinueWatchingClickAction.DETAILS_FOR_UPCOMING -> Res.string.settings_continue_watching_click_action_details_upcoming_desc
    }

@Composable
private fun ContinueWatchingClickActionDialog(
    currentAction: ContinueWatchingClickAction,
    onActionSelected: (ContinueWatchingClickAction) -> Unit,
    onDismiss: () -> Unit,
) {
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.settings_continue_watching_click_action_title),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ContinueWatchingClickAction.entries.forEach { action ->
                DialogOption(
                    text = stringResource(action.labelRes),
                    description = stringResource(action.descriptionRes),
                    selected = action == currentAction,
                    onClick = { onActionSelected(action) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ContinueWatchingSortModeDialog(
    currentMode: ContinueWatchingSortMode,
    onModeSelected: (ContinueWatchingSortMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val options = listOf(
        Triple(
            ContinueWatchingSortMode.DEFAULT,
            Res.string.settings_continue_watching_sort_mode_default,
            Res.string.settings_continue_watching_sort_mode_default_desc,
        ),
        Triple(
            ContinueWatchingSortMode.STREAMING_STYLE,
            Res.string.settings_continue_watching_sort_mode_streaming,
            Res.string.settings_continue_watching_sort_mode_streaming_desc,
        ),
        Triple(
            ContinueWatchingSortMode.SPLIT_UPCOMING,
            Res.string.settings_continue_watching_sort_mode_split_upcoming,
            Res.string.settings_continue_watching_sort_mode_split_upcoming_desc,
        ),
    )

    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.settings_continue_watching_sort_mode_title),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (mode, titleRes, descriptionRes) ->
                val isSelected = mode == currentMode
                DialogOption(
                    text = stringResource(titleRes),
                    description = stringResource(descriptionRes),
                    selected = isSelected,
                    onClick = { onModeSelected(mode) },
                )
            }
        }
    }
}
