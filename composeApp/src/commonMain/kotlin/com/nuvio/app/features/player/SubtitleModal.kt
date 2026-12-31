package com.nuvio.app.features.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.nuvio.app.features.autosync.AutoSyncStatusIndicator
import com.nuvio.app.features.autosync.AutoSyncedChip
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.withDuplicateSafeLazyKeys
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.subtitle_preview
import nuvio.composeapp.generated.resources.subtitle_improve
import nuvio.composeapp.generated.resources.plus_library
import nuvio.composeapp.generated.resources.subtitle_reset_appearance
import nuvio.composeapp.generated.resources.secondary_subtitle_mpv
import nuvio.composeapp.generated.resources.subtitle_device_source
import nuvio.composeapp.generated.resources.compose_player_subtitle_delay
import nuvio.composeapp.generated.resources.addon_title
import nuvio.composeapp.generated.resources.compose_player_built_in
import nuvio.composeapp.generated.resources.compose_player_no_subtitles_found
import nuvio.composeapp.generated.resources.compose_player_languages
import nuvio.composeapp.generated.resources.compose_player_none
import nuvio.composeapp.generated.resources.compose_player_auto_sync
import nuvio.composeapp.generated.resources.compose_player_style
import nuvio.composeapp.generated.resources.compose_player_subtitles
import nuvio.composeapp.generated.resources.settings_playback_option_forced
import nuvio.composeapp.generated.resources.subtitle_language_unknown
import nuvio.composeapp.generated.resources.subtitle_load_from_device
import nuvio.composeapp.generated.resources.personal_subtitle_import
import org.jetbrains.compose.resources.stringResource

@Composable
fun SubtitleModal(
    visible: Boolean,
    subtitleTracks: List<SubtitleTrack>,
    selectedSubtitleIndex: Int,
    addonSubtitles: List<AddonSubtitle>,
    selectedAddonSubtitleId: String?,
    isLoadingAddonSubtitles: Boolean,
    preferredSubtitleLanguage: String,
    secondaryPreferredSubtitleLanguage: String?,
    subtitleStyle: SubtitleStyleState,
    subtitleDelayMs: Int,
    selectedAddonSubtitle: AddonSubtitle?,
    subtitleAutoSyncState: SubtitleAutoSyncUiState,
    onBuiltInTrackSelected: (Int) -> Unit,
    onAddonSubtitleSelected: (AddonSubtitle) -> Unit,
    onLoadFromDevice: (() -> Unit)? = null,
    onSubtitleLibrary: (() -> Unit)? = null,
    onImproveSubtitles: (() -> Unit)? = null,
    secondaryController: PlayerEngineController? = null,
    onQuickDelay: (() -> Unit)? = null,
    onStyleChanged: (SubtitleStyleState) -> Unit,
    onSubtitleDelayChanged: (Int) -> Unit,
    onSubtitleDelayReset: () -> Unit,
    onAutoSyncCapture: () -> Unit,
    onAutoSyncCueSelected: (SubtitleSyncCue) -> Unit,
    onAutoSyncReload: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    supportsAssStyleCustomization: Boolean = false,
    onImportSeasonSubtitles: (() -> Unit)? = null,
    smartSyncContent: (@Composable () -> Unit)? = null,
    autoSyncSubtitle: AddonSubtitle? = null,
) {
    var previewOpen by remember(visible) { mutableStateOf(false) }
    val effectiveSelectedAddonSubtitle = selectedAddonSubtitle
        ?: addonSubtitles.findSelectedAddon(selectedAddonSubtitleId)
    val effectiveAutoSyncSubtitle = autoSyncSubtitle ?: effectiveSelectedAddonSubtitle
    val playbackLanguageKey = selectedSubtitleLanguageKey(
        subtitleTracks = subtitleTracks,
        selectedSubtitleIndex = selectedSubtitleIndex,
        selectedAddonSubtitle = effectiveSelectedAddonSubtitle,
    )
    val playbackOptionId = selectedSubtitleOptionId(
        subtitleTracks = subtitleTracks,
        selectedSubtitleIndex = selectedSubtitleIndex,
        selectedAddonSubtitle = effectiveSelectedAddonSubtitle,
    )
    val preferredLanguages = remember(preferredSubtitleLanguage, secondaryPreferredSubtitleLanguage) {
        preferredSubtitleTargets(preferredSubtitleLanguage, secondaryPreferredSubtitleLanguage)
    }
    val filtersToPreferredLanguages = subtitleStyle.showOnlyPreferredLanguages && preferredLanguages.isNotEmpty()
    val subtitleStructureKey = subtitleTracksStructureKey(subtitleTracks)
    val addonStructureKey = addonSubtitlesStructureKey(addonSubtitles)
    val languageItems = remember(
        subtitleStructureKey,
        addonStructureKey,
        preferredLanguages,
        filtersToPreferredLanguages,
        playbackLanguageKey,
    ) {
        buildSubtitleLanguageItems(
            subtitleTracks = subtitleTracks,
            addonSubtitles = addonSubtitles,
            preferredLanguages = preferredLanguages,
            showOnlyPreferredLanguages = filtersToPreferredLanguages,
            selectedLanguageKey = playbackLanguageKey,
        )
    }
    var activeLanguageKey by remember(visible) {
        mutableStateOf(
            playbackLanguageKey.takeIf { key -> languageItems.any { it.key == key } }
                ?: languageItems.firstOrNull { it.key != SubtitleOffLanguageKey }?.key
                ?: SubtitleOffLanguageKey,
        )
    }
    var pendingOptionId by remember(visible) { mutableStateOf<String?>(playbackOptionId) }
    val deviceLabel = stringResource(Res.string.subtitle_device_source)
    val labeledTracks = remember(subtitleTracks, addonSubtitles, deviceLabel) {
        subtitlePickerLabels(subtitleTracks, addonSubtitles, deviceLabel)
    }
    val options = remember(activeLanguageKey, subtitleStructureKey, addonStructureKey, deviceLabel) {
        buildSubtitleSelectionOptions(activeLanguageKey, subtitleTracks, addonSubtitles).map { option ->
            if (option is SubtitleSelectionOption.BuiltIn) {
                option.copy(track = labeledTracks.first { it.index == option.track.index && it.id == option.track.id })
            } else option
        }
    }
    val keyedOptions = remember(options) { options.withDuplicateSafeLazyKeys { it.id } }
    val selectedOptionId = pendingOptionId ?: playbackOptionId
    val languageListState = rememberLazyListState()
    val optionsListState = rememberLazyListState()
    val styleVisible = activeLanguageKey != SubtitleOffLanguageKey &&
        selectedOptionId != null && options.any { it.id == selectedOptionId }

    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        val languageIndex = languageItems.indexOfFirst { it.key == activeLanguageKey }
        if (languageIndex >= 0) {
            languageListState.scrollItemIntoViewIfNeeded(languageIndex)
        }
        val optionId = selectedOptionId ?: return@LaunchedEffect
        val optionIndex = options.indexOfFirst { it.id == optionId }
        if (optionIndex >= 0) {
            optionsListState.scrollItemIntoViewIfNeeded(optionIndex)
        }
    }

    LaunchedEffect(languageItems) {
        if (languageItems.none { it.key == activeLanguageKey }) {
            activeLanguageKey = playbackLanguageKey.takeIf { key -> languageItems.any { it.key == key } }
                ?: languageItems.firstOrNull { it.key != SubtitleOffLanguageKey }?.key
                ?: SubtitleOffLanguageKey
        }
    }

    LaunchedEffect(playbackLanguageKey, playbackOptionId) {
        // A track reload can briefly report no selection. Leave the language rail where
        // the user was browsing, so the remaining tracks can still be selected.
        if (playbackOptionId != null) activeLanguageKey = playbackLanguageKey
        pendingOptionId = playbackOptionId
    }

    PlayerOverlayScaffold(
        visible = visible,
        onDismiss = onDismiss,
        modifier = modifier,
        contentPadding = PaddingValues(start = 52.dp, end = 52.dp, top = 36.dp, bottom = 76.dp),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val rails = rememberScrollState()
            val styleScroll = rememberScrollState()
            var syncRequested by remember(visible) { mutableStateOf(false) }
            LaunchedEffect(syncRequested, rails.maxValue) {
                if (syncRequested && rails.maxValue != Int.MAX_VALUE) {
                    styleScroll.scrollTo(0)
                    rails.animateScrollTo(rails.maxValue)
                }
            }
            val railMaxHeight = (maxHeight - 72.dp).coerceAtLeast(120.dp)

            Column(
                modifier = Modifier.align(Alignment.TopStart),
                verticalArrangement = Arrangement.Top,
            ) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(Res.string.compose_player_subtitles),
                        color = Color.White,
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    SubtitleTextAction(stringResource(Res.string.subtitle_preview), onClick = { previewOpen = !previewOpen })
                    if (smartSyncContent != null) {
                        SubtitleTextAction(
                            label = stringResource(Res.string.compose_player_auto_sync),
                            selected = syncRequested,
                            onClick = { syncRequested = !syncRequested },
                        )
                    }
                    if (onQuickDelay != null) {
                        SubtitleTextAction(stringResource(Res.string.compose_player_subtitle_delay), onClick = onQuickDelay)
                    }
                    if (onSubtitleLibrary != null) {
                        SubtitleTextAction(stringResource(Res.string.plus_library), onClick = onSubtitleLibrary)
                    }
                    if (onImproveSubtitles != null) {
                        SubtitleTextAction(stringResource(Res.string.subtitle_improve), onClick = onImproveSubtitles)
                    }
                    if (onLoadFromDevice != null) {
                        LoadSubtitleFromDeviceButton(onClick = onLoadFromDevice)
                    }
                    if (onImportSeasonSubtitles != null) {
                        SubtitleTextAction(stringResource(Res.string.personal_subtitle_import), onClick = onImportSeasonSubtitles)
                    }
                }

                Row(
                    modifier = Modifier.horizontalScroll(rails),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    if (previewOpen) {
                        SubtitleRail(title = stringResource(Res.string.subtitle_preview), width = 280.dp) {
                            SubtitlePositionPreview(subtitleStyle, onStyleChanged)
                            SubtitleTextAction(stringResource(Res.string.subtitle_reset_appearance), onClick = {
                                onStyleChanged(subtitleStyle.resetAppearance())
                            })
                        }
                    }
                    SubtitleRail(
                        title = stringResource(Res.string.compose_player_languages),
                        width = 200.dp,
                    ) {
                        LazyColumn(
                            state = languageListState,
                            modifier = Modifier.heightIn(max = railMaxHeight),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            contentPadding = PaddingValues(vertical = 8.dp),
                        ) {
                            items(languageItems, key = { it.key }) { item ->
                                SubtitleLanguageRow(
                                    item = item,
                                    selected = item.key == activeLanguageKey,
                                    onClick = {
                                        activeLanguageKey = item.key
                                        val availableOptions = buildSubtitleSelectionOptions(
                                            item.key,
                                            subtitleTracks,
                                            addonSubtitles,
                                        )
                                        pendingOptionId = playbackOptionId?.takeIf { id ->
                                            availableOptions.any { it.id == id }
                                        }
                                        if (item.key == SubtitleOffLanguageKey) {
                                            onBuiltInTrackSelected(-1)
                                        }
                                    },
                                )
                            }
                        }
                    }

                    SubtitleRail(
                        title = stringResource(Res.string.compose_player_subtitles),
                        width = 300.dp,
                    ) {
                        when {
                            options.isEmpty() -> {
                                when (
                                    subtitleOptionsRailEmptyContent(
                                        selectedLanguageKey = activeLanguageKey,
                                        hasAvailableLanguages = languageItems.size > 1,
                                        isLoadingAddonSubtitles = isLoadingAddonSubtitles,
                                    )
                                ) {
                                    SubtitleOptionsRailEmptyContent.NONE -> {
                                        SubtitleRailEmptyState(
                                            text = stringResource(Res.string.compose_player_none),
                                        )
                                    }

                                    SubtitleOptionsRailEmptyContent.LOADING -> {
                                        PlayerModalLoading(modifier = Modifier.padding(vertical = 24.dp))
                                    }

                                    SubtitleOptionsRailEmptyContent.NO_SUBTITLES -> {
                                        SubtitleRailEmptyState(
                                            text = stringResource(Res.string.compose_player_no_subtitles_found),
                                        )
                                    }
                                }
                            }

                            else -> {
                                LazyColumn(
                                    state = optionsListState,
                                    modifier = Modifier.heightIn(max = railMaxHeight),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    contentPadding = PaddingValues(vertical = 8.dp),
                                ) {
                                    items(keyedOptions, key = { it.lazyKey }) { keyedOption ->
                                        val option = keyedOption.value
                                        SubtitleOptionRow(
                                            option = option,
                                            selected = option.id == selectedOptionId,
                                            onClick = {
                                                pendingOptionId = option.id
                                                when (option) {
                                                    is SubtitleSelectionOption.BuiltIn -> {
                                                        onBuiltInTrackSelected(option.track.index)
                                                    }

                                                    is SubtitleSelectionOption.Addon -> {
                                                        onAddonSubtitleSelected(option.subtitle)
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (secondaryController != null) {
                        val tracks = labeledTracks
                        val secondaryId = secondaryController.secondarySubtitleId()
                        SubtitleRail(title = stringResource(Res.string.secondary_subtitle_mpv), width = 240.dp) {
                            LazyColumn(modifier = Modifier.heightIn(max = railMaxHeight),
                                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                item {
                                    SubtitleTextAction(stringResource(Res.string.compose_player_none), selected = secondaryId == null, onClick = {
                                        secondaryController.selectSecondarySubtitle(null)
                                    })
                                }
                                items(tracks.filterNot { it.isSelected }, key = { it.id }) { track ->
                                    SubtitleTextAction(track.label, selected = secondaryId == track.id, onClick = {
                                        secondaryController.selectSecondarySubtitle(track.id)
                                    })
                                }
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = styleVisible || syncRequested,
                        enter = fadeIn(),
                        exit = fadeOut(),
                    ) {
                        SubtitleRail(
                            title = stringResource(if (syncRequested) Res.string.compose_player_auto_sync else Res.string.compose_player_style),
                            width = 280.dp,
                        ) {
                            Column(
                                modifier = Modifier
                                    .heightIn(max = railMaxHeight)
                                    .verticalScroll(styleScroll),
                            ) {
                                if (syncRequested) smartSyncContent?.invoke()
                                else SubtitleStylePanel(
                                    style = subtitleStyle,
                                    subtitleDelayMs = subtitleDelayMs,
                                    selectedAddonSubtitle = effectiveAutoSyncSubtitle,
                                    subtitleAutoSyncState = subtitleAutoSyncState,
                                    isCompact = railMaxHeight < 420.dp,
                                    showHeader = false,
                                    supportsAssStyleCustomization = supportsAssStyleCustomization,
                                    onStyleChanged = onStyleChanged,
                                    onSubtitleDelayChanged = onSubtitleDelayChanged,
                                    onSubtitleDelayReset = onSubtitleDelayReset,
                                    onAutoSyncCapture = onAutoSyncCapture,
                                    onAutoSyncCueSelected = onAutoSyncCueSelected,
                                    onAutoSyncReload = onAutoSyncReload,
                                )
                            }
                        }
                    }
                }
            }

            AutoSyncStatusIndicator(
                subtitleUrl = effectiveSelectedAddonSubtitle?.url,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .offset(y = 40.dp),
            )
        }
    }
}

@Composable
private fun LoadSubtitleFromDeviceButton(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Color.White.copy(alpha = 0.12f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Folder,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = stringResource(Res.string.subtitle_load_from_device),
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
        )
    }
}

@Composable
private fun SubtitleRail(
    title: String,
    width: Dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = MaterialTheme.nuvio

    Column(
        modifier = Modifier.width(width),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            color = tokens.colors.textMuted,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        content()
    }
}

@Composable
private fun SubtitleLanguageRow(
    item: SubtitleLanguageItem,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val label = when (item.key) {
        SubtitleOffLanguageKey -> stringResource(Res.string.compose_player_none)
        SubtitleUnknownLanguageKey -> stringResource(Res.string.subtitle_language_unknown)
        else -> languageLabelForCode(item.key)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) tokens.colors.accent else Color.Transparent)
            .clickableIncludingFlingStop(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f, fill = false),
            color = if (selected) tokens.colors.onAccent else Color.White,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (item.count > 0) {
            Text(
                text = item.count.toString(),
                modifier = Modifier
                    .padding(start = 6.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        if (selected) Color.White.copy(alpha = 0.18f)
                        else tokens.colors.accent.copy(alpha = 0.85f),
                    )
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                color = tokens.colors.onAccent,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
private fun SubtitleOptionRow(
    option: SubtitleSelectionOption,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val sourceLabel: String
    val title: String
    val metadata: String?
    val formatBadge: SubtitleFormatBadge?

    when (option) {
        is SubtitleSelectionOption.BuiltIn -> {
            formatBadge = option.track.formatBadge
            sourceLabel = stringResource(Res.string.compose_player_built_in)
            title = localizedTrackDisplayName(
                option.track.label,
                option.track.language,
                option.track.index,
            )
            metadata = if (option.track.isForced) {
                stringResource(Res.string.settings_playback_option_forced)
            } else {
                null
            }
        }

        is SubtitleSelectionOption.Addon -> {
            formatBadge = option.subtitle.formatBadge
            sourceLabel = option.subtitle.addonName ?: stringResource(Res.string.addon_title)
            title = option.subtitle.title ?: languageLabelForCode(option.subtitle.language)
            metadata = (option.subtitle.label ?: option.subtitle.display).takeIf { it.isNotBlank() && it != title }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) tokens.colors.accent else Color.Transparent)
            .clickableIncludingFlingStop(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SubtitleSourceChip(
                    label = sourceLabel,
                    selected = selected,
                    modifier = Modifier.weight(1f, fill = false),
                )
                (option as? SubtitleSelectionOption.Addon)?.let {
                    AutoSyncedChip(it.subtitle.url, selected) // AutoSync hook
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f, fill = false),
                    color = if (selected) tokens.colors.onAccent else Color.White,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                formatBadge?.let {
                    SubtitleFormatChip(label = it.label, selected = selected)
                }
            }
            metadata?.let {
                Text(
                    text = it,
                    color = if (selected) tokens.colors.onAccent.copy(alpha = 0.72f) else tokens.colors.textMuted,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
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

@Composable
private fun SubtitleSourceChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    val shape = RoundedCornerShape(999.dp)

    Box(
        modifier = modifier
            .clip(shape)
            .background(
                if (selected) tokens.colors.onAccent.copy(alpha = 0.14f)
                else Color.White.copy(alpha = 0.08f),
            )
            .then(
                if (selected) {
                    Modifier.border(1.dp, tokens.colors.onAccent.copy(alpha = 0.22f), shape)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = label,
            color = if (selected) tokens.colors.onAccent.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.78f),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SubtitleFormatChip(
    label: String,
    selected: Boolean,
) {
    val tokens = MaterialTheme.nuvio

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (selected) tokens.colors.onAccent.copy(alpha = 0.14f)
                else Color.White.copy(alpha = 0.08f),
            )
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = label,
            color = if (selected) tokens.colors.onAccent.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.78f),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
        )
    }
}

@Composable
private fun SubtitleRailEmptyState(text: String) {
    Text(
        text = text,
        color = MaterialTheme.nuvio.colors.textMuted,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 10.dp),
    )
}

private suspend fun LazyListState.scrollItemIntoViewIfNeeded(targetIndex: Int) {
    if (targetIndex < 0) return
    if (layoutInfo.visibleItemsInfo.any { it.index == targetIndex }) return
    scrollToItem(targetIndex)
}
