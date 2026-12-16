package com.nuvio.app.features.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.streams.AccordionProviderCard
import com.nuvio.app.features.streams.BestMatchStreamCard
import com.nuvio.app.features.streams.LocalStreamSizeLabelFormat
import com.nuvio.app.features.streams.StreamBadgeSettingsRepository
import com.nuvio.app.features.streams.StreamCard
import com.nuvio.app.features.streams.StreamCardSkeleton
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamsUiState
import com.nuvio.app.features.streams.buildProviderAccordionItems
import com.nuvio.app.features.streams.isSelectableForPlayback
import com.nuvio.app.features.streams.rememberStreamSizeLabelFormat
import com.nuvio.app.features.streams.selectBestMatchStream
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_close
import nuvio.composeapp.generated.resources.compose_player_no_streams_found
import nuvio.composeapp.generated.resources.compose_player_sources_filter_empty
import nuvio.composeapp.generated.resources.compose_player_sources_show_all
import nuvio.composeapp.generated.resources.stream_dual_picker_title
import nuvio.composeapp.generated.resources.stream_dual_play_via
import nuvio.composeapp.generated.resources.stream_hdr_picker_title
import nuvio.composeapp.generated.resources.stream_hdr_picker_desc
import nuvio.composeapp.generated.resources.stream_hdr_play_dv
import nuvio.composeapp.generated.resources.stream_hdr_play_hdr
import nuvio.composeapp.generated.resources.streams_torrent_not_supported
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun PlayerStreamList(
    streamsUiState: StreamsUiState,
    onStreamSelected: (StreamItem) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(
        start = 8.dp,
        top = 14.dp,
        end = 8.dp,
        bottom = 8.dp,
    ),
    currentStream: PlayerCurrentStream? = null,
    currentLabel: String? = null,
    useAccordion: Boolean = false,
    showBestMatch: Boolean = false,
    onResetQualityFilter: (() -> Unit)? = null,
) {
    val debridSettings by remember {
        DebridSettingsRepository.ensureLoaded()
        DebridSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val streamBadgeSettings by remember {
        StreamBadgeSettingsRepository.ensureLoaded()
        StreamBadgeSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val streams = streamsUiState.allStreams
    val visibleGroups = streamsUiState.filteredGroups
    val listState = rememberLazyListState()
    var userScrolledList by remember { mutableStateOf(false) }
    var scrolledToCurrent by remember { mutableStateOf(false) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) userScrolledList = true
        }
    }
    // As on TV, picking another addon filter starts at the top of its results.
    var shownFilter by remember { mutableStateOf(streamsUiState.selectedFilter) }
    LaunchedEffect(streamsUiState.selectedFilter) {
        if (streamsUiState.selectedFilter == shownFilter) return@LaunchedEffect
        shownFilter = streamsUiState.selectedFilter
        scrolledToCurrent = true
        listState.scrollToItem(0)
    }

    when {
        streams.isEmpty() && streamsUiState.isAnyLoading -> {
            Column(
                modifier = modifier.padding(contentPadding),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                repeat(4) {
                    StreamCardSkeleton()
                }
            }
        }

        isPlayerQualityFilterEmptyState(streamsUiState, visibleGroups) -> {
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.Start,
            ) {
                Text(
                    text = stringResource(Res.string.compose_player_sources_filter_empty),
                    color = Color.White.copy(alpha = 0.8f),
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (onResetQualityFilter != null) {
                    PlayerDialogButton(
                        label = stringResource(Res.string.compose_player_sources_show_all),
                        onClick = onResetQualityFilter,
                    )
                }
            }
        }

        streams.isEmpty() -> {
            val error = visibleGroups.firstOrNull { it.error != null }?.error
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 24.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = error ?: stringResource(Res.string.compose_player_no_streams_found),
                    color = Color.White.copy(alpha = if (error == null) 0.7f else 0.85f),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }

        else -> {
            val streamKeys = remember(streams) { streams.stablePlayerKeys() }
            val currentStreamIndex = remember(streams, currentStream) {
                streams.currentPlayerStreamIndex(currentStream)
            }
            // The list opens on the stream playing now. Results keep arriving, so it may show up
            // after others; it is scrolled to then, unless the user has scrolled already.
            LaunchedEffect(currentStreamIndex, useAccordion) {
                if (useAccordion || currentStreamIndex < 0 || scrolledToCurrent || userScrolledList) return@LaunchedEffect
                scrolledToCurrent = true
                listState.scrollToItem(currentStreamIndex)
            }
            val formatStreamSize = rememberStreamSizeLabelFormat()
            val torrentNotSupportedText = stringResource(Res.string.streams_torrent_not_supported)
            var pendingDualProviderStream by remember { mutableStateOf<StreamItem?>(null) }
            var pendingHdrPickerStream by remember { mutableStateOf<StreamItem?>(null) }
            val selectOrPrompt: (StreamItem) -> Unit = { stream ->
                if (!stream.dualProviderOptions.isNullOrEmpty() && stream.dualProviderOptions.size > 1) {
                    pendingDualProviderStream = stream
                } else if (stream.isHybridDvAndHdr()) {
                    pendingHdrPickerStream = stream
                } else {
                    PlaybackDisplayModeOverride.forceHdrForNextPlay = false
                    onStreamSelected(stream)
                }
            }
            val dualPending = pendingDualProviderStream
            if (dualPending != null && !dualPending.dualProviderOptions.isNullOrEmpty()) {
                val options = dualPending.dualProviderOptions.orEmpty()
                    .sortedBy { if (it.debridCacheStatus?.state == com.nuvio.app.features.streams.StreamDebridCacheState.CACHED) 0 else 1 }
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { pendingDualProviderStream = null },
                    title = { Text(text = stringResource(Res.string.stream_dual_picker_title)) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            options.forEach { option ->
                                val providerId = option.debridCacheStatus?.providerId ?: option.clientResolve?.service
                                val providerName = com.nuvio.app.features.debrid.DebridProviders.displayName(providerId)
                                val cachedPrefix = if (option.debridCacheStatus?.state == com.nuvio.app.features.streams.StreamDebridCacheState.CACHED) "⚡ " else ""
                                com.nuvio.app.core.ui.NuvioPrimaryButton(
                                    text = cachedPrefix + stringResource(Res.string.stream_dual_play_via, providerName),
                                    onClick = {
                                        pendingDualProviderStream = null
                                        if (option.isHybridDvAndHdr()) {
                                            pendingHdrPickerStream = option
                                        } else {
                                            PlaybackDisplayModeOverride.forceHdrForNextPlay = false
                                            onStreamSelected(option)
                                        }
                                    },
                                )
                            }
                        }
                    },
                    confirmButton = {
                        androidx.compose.material3.TextButton(onClick = { pendingDualProviderStream = null }) {
                            Text(text = stringResource(Res.string.action_close))
                        }
                    },
                )
            }
            val hdrPending = pendingHdrPickerStream
            if (hdrPending != null) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { pendingHdrPickerStream = null },
                    title = { Text(text = stringResource(Res.string.stream_hdr_picker_title)) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(Res.string.stream_hdr_picker_desc),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            com.nuvio.app.core.ui.NuvioPrimaryButton(
                                text = stringResource(Res.string.stream_hdr_play_dv),
                                onClick = {
                                    pendingHdrPickerStream = null
                                    PlaybackDisplayModeOverride.forceHdrForNextPlay = false
                                    onStreamSelected(hdrPending)
                                },
                            )
                            com.nuvio.app.core.ui.NuvioPrimaryButton(
                                text = stringResource(Res.string.stream_hdr_play_hdr),
                                onClick = {
                                    pendingHdrPickerStream = null
                                    PlaybackDisplayModeOverride.forceHdrForNextPlay = true
                                    onStreamSelected(hdrPending)
                                },
                            )
                        }
                    },
                    confirmButton = {
                        androidx.compose.material3.TextButton(onClick = { pendingHdrPickerStream = null }) {
                            Text(text = stringResource(Res.string.action_close))
                        }
                    },
                )
            }
            CompositionLocalProvider(LocalStreamSizeLabelFormat provides formatStreamSize) {
            if (useAccordion) {
                val visibleStreams = remember(visibleGroups) { visibleGroups.flatMap { it.streams } }
                val matchedStream = remember(visibleStreams, currentStream) {
                    visibleStreams.getOrNull(visibleStreams.currentPlayerStreamIndex(currentStream))
                }
                val isCurrentPredicate: (StreamItem) -> Boolean = remember(matchedStream) {
                    { stream -> matchedStream != null && stream === matchedStream }
                }
                val accordionItems = remember(visibleGroups, matchedStream) {
                    buildProviderAccordionItems(
                        groups = visibleGroups,
                        episodeProgress = null,
                        isCurrentStream = isCurrentPredicate,
                    )
                }
                val bestMatch = remember(showBestMatch, visibleGroups, debridSettings.canResolvePlayableLinks, matchedStream) {
                    if (showBestMatch) {
                        selectBestMatchStream(
                            groups = visibleGroups,
                            debridEnabled = debridSettings.canResolvePlayableLinks,
                            episodeProgress = null,
                            isCurrentStream = isCurrentPredicate,
                            excludeStream = isCurrentPredicate,
                        )
                    } else {
                        null
                    }
                }
                val expandedState = remember { mutableStateMapOf<String, Boolean>() }
                val collapsedByUser = remember { mutableStateMapOf<String, Boolean>() }
                LaunchedEffect(accordionItems) {
                    autoExpandPlayerAccordionKeys(accordionItems, expandedState, collapsedByUser.keys)
                }
                val currentAccordionListIndex = remember(accordionItems, bestMatch != null) {
                    findCurrentAccordionIndex(accordionItems, hasBestMatch = bestMatch != null)
                }
                LaunchedEffect(currentAccordionListIndex) {
                    if (currentAccordionListIndex < 0 || scrolledToCurrent || userScrolledList) return@LaunchedEffect
                    scrolledToCurrent = true
                    listState.scrollToItem(currentAccordionListIndex)
                }
                LazyColumn(
                    state = listState,
                    modifier = modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = contentPadding,
                ) {
                    if (bestMatch != null) {
                        item(key = "player_best_match") {
                            BestMatchStreamCard(
                                stream = bestMatch,
                                onClick = { selectOrPrompt(bestMatch) },
                            )
                        }
                    }
                    items(
                        items = accordionItems,
                        key = { it.key },
                    ) { item ->
                        AccordionProviderCard(
                            item = item,
                            expanded = expandedState[item.key] == true,
                            onToggleExpand = {
                                val next = expandedState[item.key] != true
                                expandedState[item.key] = next
                                if (next) {
                                    collapsedByUser.remove(item.key)
                                } else {
                                    collapsedByUser[item.key] = true
                                }
                            },
                            debridEnabled = debridSettings.canResolvePlayableLinks,
                            appendInstantServiceToDefaultName = debridSettings.canResolvePlayableLinks &&
                                !debridSettings.hasCustomStreamFormatting,
                            showFileSizeBadges = streamBadgeSettings.showFileSizeBadges,
                            showAddonLogo = streamBadgeSettings.showAddonLogo,
                            badgePlacement = streamBadgeSettings.badgePlacement,
                            torrentNotSupportedText = torrentNotSupportedText,
                            episodeProgress = null,
                            lastPlayedLabel = currentLabel,
                            resumePositionMs = null,
                            resumeProgressFraction = null,
                            isCurrentStream = isCurrentPredicate,
                            onStreamSelected = { stream, _, _ -> selectOrPrompt(stream) },
                            onStreamLongPress = {},
                        )
                    }
                    if (streamsUiState.isAnyLoading) {
                        item(key = "player_loading_skeleton") {
                            StreamCardSkeleton()
                        }
                    }
                }
            } else {
            LazyColumn(
                state = listState,
                modifier = modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = contentPadding,
            ) {
                itemsIndexed(
                    items = streams,
                    key = { index, _ -> streamKeys[index] },
                ) { index, stream ->
                    StreamCard(
                        stream = stream,
                        enabled = stream.isSelectableForPlayback(debridSettings.canResolvePlayableLinks),
                        appendInstantServiceToDefaultName = debridSettings.canResolvePlayableLinks &&
                            !debridSettings.hasCustomStreamFormatting,
                        showFileSizeBadges = streamBadgeSettings.showFileSizeBadges,
                        showAddonLogo = streamBadgeSettings.showAddonLogo,
                        badgePlacement = streamBadgeSettings.badgePlacement,
                        isCurrent = index == currentStreamIndex,
                        currentLabel = currentLabel,
                        onClick = { selectOrPrompt(stream) },
                    )
                }
                if (streamsUiState.isAnyLoading) {
                    item {
                        StreamCardSkeleton()
                    }
                }
            }
            }
            }
        }
    }
}
