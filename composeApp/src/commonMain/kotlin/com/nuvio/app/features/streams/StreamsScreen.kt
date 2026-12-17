package com.nuvio.app.features.streams

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.ui.ArtworkBackdrop
import com.nuvio.app.core.ui.LocalOnBackdrop
import com.nuvio.app.core.ui.NuvioBackButton
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.backdropControlColor
import com.nuvio.app.core.ui.orderedArtworkCandidates
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.featherArtwork
import com.nuvio.app.core.ui.rememberArtworkBackdrop
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.details.MetaScreenSettingsRepository
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.plugins.PluginSearchSummary
import com.nuvio.app.features.plugins.pluginSearchKey
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.core.ui.shimmer
import com.nuvio.app.core.ui.LocalVerticalBarPadding
import com.nuvio.app.core.ui.centeredVerticalBarPadding
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.debrid.toastMessage
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.isHybridDvAndHdr
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watched.watchedItemKeys
import com.nuvio.app.navigation.LocalUseNativeNavigation
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import com.nuvio.app.core.i18n.localizedEpisodeTitle

// ---------------------------------------------------------------------------
// Streams Screen
// ---------------------------------------------------------------------------

@Composable
fun StreamsScreen(
    type: String,
    videoId: String,
    parentMetaId: String,
    parentMetaType: String,
    title: String,
    logo: String? = null,
    poster: String? = null,
    background: String? = null,
    seasonNumber: Int? = null,
    episodeNumber: Int? = null,
    episodeTitle: String? = null,
    episodeThumbnail: String? = null,
    resumePositionMs: Long? = null,
    resumeProgressFraction: Float? = null,
    manualSelection: Boolean = false,
    startFromBeginning: Boolean = false,
    showLoadingScreen: Boolean = false,
    onStreamSelected: (stream: StreamItem, resumePositionMs: Long?, resumeProgressFraction: Float?) -> Unit = { _, _, _ -> },
    onStreamActionOpen: (
        stream: StreamItem,
        openExternally: Boolean,
        resumePositionMs: Long?,
        resumeProgressFraction: Float?,
    ) -> Unit = { _, _, _, _ -> },
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val useNativeNavigation = LocalUseNativeNavigation.current
    val uiState by StreamsRepository.uiState.collectAsStateWithLifecycle()
    val retryingPluginIds by StreamsRepository.retryingPluginIds.collectAsStateWithLifecycle()
    val pluginUiState by PluginRepository.uiState.collectAsStateWithLifecycle()
    val searchSummaries by PluginRepository.searchSummaries.collectAsStateWithLifecycle()
    val summaryKey = remember(type, videoId, seasonNumber, episodeNumber) {
        pluginSearchKey(type, videoId, seasonNumber, episodeNumber)
    }
    val pluginSearchSummary = searchSummaries[summaryKey]
    val pluginNames = remember(pluginUiState.scrapers) {
        pluginUiState.scrapers.associate { it.id to it.name }
    }
    val scraperVersionsByAddonId = remember(pluginUiState.scrapers) {
        buildScraperVersionLabelsByAddonId(pluginUiState.scrapers)
    }
    val scraperVersionsByRepoSource = remember(pluginUiState.scrapers) {
        buildScraperVersionLabelsByRepoSource(pluginUiState.scrapers)
    }
    var showPluginBreakdown by remember { mutableStateOf(false) }
    val streamDisplaySettings by remember {
        StreamBadgeSettingsRepository.ensureLoaded()
        StreamBadgeSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val playerSettings by remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val debridSettings by remember {
        DebridSettingsRepository.ensureLoaded()
        DebridSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val watchProgressUiState by remember {
        WatchProgressRepository.ensureLoaded()
        WatchProgressRepository.uiState
    }.collectAsStateWithLifecycle()
    val metaScreenSettings by remember {
        MetaScreenSettingsRepository.ensureLoaded()
        MetaScreenSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val watchedUiState by remember {
        WatchedRepository.ensureLoaded()
        WatchedRepository.uiState
    }.collectAsStateWithLifecycle()
    remember {
        DownloadsRepository.ensureLoaded()
    }
    val isEpisode = seasonNumber != null && episodeNumber != null
    val clipboardManager = LocalClipboardManager.current
    val streamLinkCopiedText = stringResource(Res.string.streams_link_copied)
    val noDirectStreamLinkText = stringResource(Res.string.streams_no_direct_link)
    var streamActionsTarget by remember(videoId) { mutableStateOf<StreamItem?>(null) }
    var pendingDualProviderStream by remember(videoId) { mutableStateOf<Pair<StreamItem, Pair<Long?, Float?>>?>(null) }
    var pendingHdrPickerStream by remember(videoId) { mutableStateOf<Pair<StreamItem, Pair<Long?, Float?>>?>(null) }
    val downloadScope = rememberCoroutineScope()
    var preferredFilterApplied by remember(videoId) { mutableStateOf(false) }
    val episodeProgress = watchProgressUiState.progressForVideo(
        videoId = videoId,
        parentMetaId = parentMetaId,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
    )
    val storedProgress = if (startFromBeginning) {
        null
    } else {
        episodeProgress
    }
    val resumeState = resolveStreamResumeState(
        progress = episodeProgress,
        initialPositionMs = resumePositionMs,
        initialProgressFraction = resumeProgressFraction,
        startFromBeginning = startFromBeginning,
    )
    val effectiveResumePositionMs = resumeState.positionMs
    val effectiveResumeProgressFraction = resumeState.progressFraction

    LaunchedEffect(type, videoId, seasonNumber, episodeNumber, manualSelection) {
        StreamsRepository.load(
            type = type,
            videoId = videoId,
            parentMetaId = parentMetaId,
            season = seasonNumber,
            episode = episodeNumber,
            manualSelection = manualSelection,
        )
    }

    LaunchedEffect(uiState.groups, storedProgress?.providerAddonId, preferredFilterApplied) {
        if (preferredFilterApplied) return@LaunchedEffect
        val preferredAddonId = storedProgress?.providerAddonId ?: return@LaunchedEffect
        if (uiState.groups.any { it.addonId == preferredAddonId }) {
            StreamsRepository.selectFilter(preferredAddonId)
            preferredFilterApplied = true
        }
    }

    val heroArtworkCandidates = orderedArtworkCandidates(
        episodeThumbnail?.takeIf { isEpisode },
        background,
        poster,
    )
    val heroArtwork = heroArtworkCandidates.firstOrNull()
    val isEpisodeWatched = episodeProgress?.isEffectivelyCompleted == true || watchedItemKeys(
        type = parentMetaType,
        id = parentMetaId,
        season = seasonNumber,
        episode = episodeNumber,
    ).any(watchedUiState.watchedKeys::contains)
    val blurEpisodeThumbnail = metaScreenSettings.blurUnwatchedEpisodes &&
        isEpisode &&
        !isEpisodeWatched &&
        !episodeThumbnail.isNullOrBlank()
    val reloadStreams: () -> Unit = {
        StreamsRepository.reload(
            type = type,
            videoId = videoId,
            parentMetaId = parentMetaId,
            season = seasonNumber,
            episode = episodeNumber,
            manualSelection = manualSelection,
        )
    }

    if (showLoadingScreen) return

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        val isTabletLayout = maxWidth >= 768.dp

        if (isTabletLayout) {
            TabletStreamsLayout(
                isEpisode = isEpisode,
                title = title,
                logo = logo,
                poster = poster,
                background = background,
                episodeThumbnail = episodeThumbnail,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                episodeTitle = episodeTitle,
                uiState = uiState,
                debridEnabled = debridSettings.canResolvePlayableLinks,
                appendInstantServiceToDefaultName = debridSettings.canResolvePlayableLinks && !debridSettings.hasCustomStreamFormatting,
                resumePositionMs = effectiveResumePositionMs,
                resumeProgressFraction = effectiveResumeProgressFraction,
                onStreamSelected = { stream, positionMs, progressFraction ->
                    fun launchStreamWithHdrCheck(chosen: StreamItem) {
                        if (chosen.isHybridDvAndHdr()) {
                            pendingHdrPickerStream = chosen to (positionMs to progressFraction)
                        } else {
                            com.nuvio.app.features.player.PlaybackDisplayModeOverride.forceHdrForNextPlay = false
                            onStreamSelected(chosen, positionMs, progressFraction)
                        }
                    }
                    if (!stream.dualProviderOptions.isNullOrEmpty() && stream.dualProviderOptions.size > 1) {
                        pendingDualProviderStream = stream to (positionMs to progressFraction)
                    } else {
                        launchStreamWithHdrCheck(stream)
                    }
                },
                onStreamLongPress = { stream -> streamActionsTarget = stream },
                onRefresh = reloadStreams,
            )
        } else {
            MobileStreamsLayout(
                isEpisode = isEpisode,
                backgroundMode = streamDisplaySettings.backgroundMode,
                title = title,
                logo = logo,
                heroArtwork = heroArtwork,
                heroArtworkCandidates = heroArtworkCandidates,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                episodeTitle = episodeTitle,
                blurEpisodeThumbnail = blurEpisodeThumbnail,
                uiState = uiState,
                debridEnabled = debridSettings.canResolvePlayableLinks,
                appendInstantServiceToDefaultName = debridSettings.canResolvePlayableLinks && !debridSettings.hasCustomStreamFormatting,
                resumePositionMs = effectiveResumePositionMs,
                resumeProgressFraction = effectiveResumeProgressFraction,
                onStreamSelected = { stream, positionMs, progressFraction ->
                    fun launchStreamWithHdrCheck(chosen: StreamItem) {
                        if (chosen.isHybridDvAndHdr()) {
                            pendingHdrPickerStream = chosen to (positionMs to progressFraction)
                        } else {
                            com.nuvio.app.features.player.PlaybackDisplayModeOverride.forceHdrForNextPlay = false
                            onStreamSelected(chosen, positionMs, progressFraction)
                        }
                    }
                    if (!stream.dualProviderOptions.isNullOrEmpty() && stream.dualProviderOptions.size > 1) {
                        pendingDualProviderStream = stream to (positionMs to progressFraction)
                    } else {
                        launchStreamWithHdrCheck(stream)
                    }
                },
                onStreamLongPress = { stream -> streamActionsTarget = stream },
                onRefresh = reloadStreams,
                episodeProgress = episodeProgress,
                pluginSearchSummary = pluginSearchSummary,
                onShowPluginBreakdown = { showPluginBreakdown = true },
                scraperVersionsByAddonId = scraperVersionsByAddonId,
                scraperVersionsByRepoSource = scraperVersionsByRepoSource,
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(LocalVerticalBarPadding.current)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .padding(start = 12.dp, top = if (useNativeNavigation) 52.dp else 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NuvioBackButton(
                onClick = onBack,
                modifier = Modifier
                    .size(40.dp),
                containerColor = MaterialTheme.colorScheme.background.copy(alpha = 0.45f),
                contentColor = MaterialTheme.colorScheme.onBackground,
            )
        }


        val dualPending = pendingDualProviderStream
        if (dualPending != null && !dualPending.first.dualProviderOptions.isNullOrEmpty()) {
            val (dualStream, resumeCoords) = dualPending
            val options = dualStream.dualProviderOptions.orEmpty()
                .sortedBy { if (it.debridCacheStatus?.state == StreamDebridCacheState.CACHED) 0 else 1 }
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { pendingDualProviderStream = null },
                title = { Text(text = stringResource(Res.string.stream_dual_picker_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        options.forEach { option ->
                            val providerId = option.debridCacheStatus?.providerId ?: option.clientResolve?.service
                            val providerName = com.nuvio.app.features.debrid.DebridProviders.displayName(providerId)
                            val cachedPrefix = if (option.debridCacheStatus?.state == StreamDebridCacheState.CACHED) "⚡ " else ""
                            com.nuvio.app.core.ui.NuvioPrimaryButton(
                                text = cachedPrefix + stringResource(Res.string.stream_dual_play_via, providerName),
                                onClick = {
                                    pendingDualProviderStream = null
                                    if (option.isHybridDvAndHdr()) {
                                        pendingHdrPickerStream = option to resumeCoords
                                    } else {
                                        com.nuvio.app.features.player.PlaybackDisplayModeOverride.forceHdrForNextPlay = false
                                        onStreamSelected(option, resumeCoords.first, resumeCoords.second)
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
            val (chosenStream, resumeCoords) = hdrPending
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
                                com.nuvio.app.features.player.PlaybackDisplayModeOverride.forceHdrForNextPlay = false
                                onStreamSelected(chosenStream, resumeCoords.first, resumeCoords.second)
                            },
                        )
                        com.nuvio.app.core.ui.NuvioPrimaryButton(
                            text = stringResource(Res.string.stream_hdr_play_hdr),
                            onClick = {
                                pendingHdrPickerStream = null
                                com.nuvio.app.features.player.PlaybackDisplayModeOverride.forceHdrForNextPlay = true
                                onStreamSelected(chosenStream, resumeCoords.first, resumeCoords.second)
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

        if (showPluginBreakdown && pluginSearchSummary != null) {
            PluginSearchBreakdownDialog(
                summary = pluginSearchSummary,
                names = pluginNames,
                retryingIds = retryingPluginIds,
                onRetryPlugin = { scraperId ->
                    StreamsRepository.retryPluginScraper(
                        type = type,
                        videoId = videoId,
                        season = seasonNumber,
                        episode = episodeNumber,
                        scraperId = scraperId,
                    )
                },
                onDismiss = { showPluginBreakdown = false },
            )
        }

        StreamActionsSheet(
            stream = streamActionsTarget,
            externalPlayerEnabled = playerSettings.externalPlayerEnabled,
            onDismiss = { streamActionsTarget = null },
            onCopyLink = { stream ->
                val directUrl = stream.playableDirectUrl ?: stream.externalOpenUrl
                if (!directUrl.isNullOrBlank()) {
                    clipboardManager.setText(AnnotatedString(directUrl))
                    NuvioToastController.show(streamLinkCopiedText)
                } else if (DirectDebridPlaybackResolver.shouldResolveToPlayableStream(stream)) {
                    downloadScope.launch {
                        val resolved = DirectDebridPlaybackResolver.resolveToPlayableStream(
                            stream = stream,
                            season = seasonNumber,
                            episode = episodeNumber,
                        )
                        when (resolved) {
                            is DirectDebridPlayableResult.Success -> {
                                val resolvedUrl = resolved.stream.playableDirectUrl
                                if (!resolvedUrl.isNullOrBlank()) {
                                    clipboardManager.setText(AnnotatedString(resolvedUrl))
                                    NuvioToastController.show(streamLinkCopiedText)
                                } else {
                                    NuvioToastController.show(noDirectStreamLinkText)
                                }
                            }
                            else -> {
                                val message = resolved.toastMessage()
                                if (message != null) {
                                    NuvioToastController.show(message)
                                }
                            }
                        }
                    }
                } else {
                    NuvioToastController.show(noDirectStreamLinkText)
                }
            },
            onDownload = { stream ->
                if (DirectDebridPlaybackResolver.shouldResolveToPlayableStream(stream)) {
                    downloadScope.launch {
                        val resolved = DirectDebridPlaybackResolver.resolveToPlayableStream(
                            stream = stream,
                            season = seasonNumber,
                            episode = episodeNumber,
                        )
                        when (resolved) {
                            is DirectDebridPlayableResult.Success -> {
                                val result = DownloadsRepository.enqueueFromStream(
                                    contentType = type,
                                    videoId = videoId,
                                    parentMetaId = parentMetaId,
                                    parentMetaType = parentMetaType,
                                    title = title,
                                    logo = logo,
                                    poster = poster,
                                    background = background,
                                    seasonNumber = seasonNumber,
                                    episodeNumber = episodeNumber,
                                    episodeTitle = episodeTitle,
                                    episodeThumbnail = episodeThumbnail,
                                    stream = resolved.stream,
                                )
                                NuvioToastController.show(result.toastMessage())
                            }
                            else -> {
                                val message = resolved.toastMessage()
                                if (message != null) {
                                    NuvioToastController.show(message)
                                }
                            }
                        }
                    }
                } else {
                    val result = DownloadsRepository.enqueueFromStream(
                        contentType = type,
                        videoId = videoId,
                        parentMetaId = parentMetaId,
                        parentMetaType = parentMetaType,
                        title = title,
                        logo = logo,
                        poster = poster,
                        background = background,
                        seasonNumber = seasonNumber,
                        episodeNumber = episodeNumber,
                        episodeTitle = episodeTitle,
                        episodeThumbnail = episodeThumbnail,
                        stream = stream,
                    )
                    NuvioToastController.show(result.toastMessage())
                }
            },
            onOpen = { stream, openExternally ->
                onStreamActionOpen(
                    stream,
                    openExternally,
                    effectiveResumePositionMs,
                    effectiveResumeProgressFraction,
                )
            },
        )
    }
}

@Composable
private fun MobileStreamsLayout(
    isEpisode: Boolean,
    backgroundMode: StreamBackgroundMode,
    title: String,
    logo: String?,
    heroArtwork: String?,
    heroArtworkCandidates: List<String> = listOfNotNull(heroArtwork),
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
    blurEpisodeThumbnail: Boolean,
    uiState: StreamsUiState,
    debridEnabled: Boolean,
    appendInstantServiceToDefaultName: Boolean,
    resumePositionMs: Long?,
    resumeProgressFraction: Float?,
    onStreamSelected: (stream: StreamItem, resumePositionMs: Long?, resumeProgressFraction: Float?) -> Unit,
    onStreamLongPress: (StreamItem) -> Unit,
    onRefresh: () -> Unit,
    episodeProgress: com.nuvio.app.features.watchprogress.WatchProgressEntry? = null,
    pluginSearchSummary: PluginSearchSummary? = null,
    onShowPluginBreakdown: () -> Unit = {},
    scraperVersionsByAddonId: Map<String, String> = emptyMap(),
    scraperVersionsByRepoSource: Map<Pair<String, String>, String> = emptyMap(),
    modifier: Modifier = Modifier,
) {
    val cinematic = backgroundMode == StreamBackgroundMode.Cinematic && heroArtwork != null
    val listState = rememberLazyListState()
    var heroCollapsed by remember { mutableStateOf(false) }
    val nestedScrollConnection = remember(listState) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < -10f && !heroCollapsed) {
                    heroCollapsed = true
                } else if (available.y > 10f && heroCollapsed &&
                    listState.firstVisibleItemIndex == 0 &&
                    listState.firstVisibleItemScrollOffset == 0
                ) {
                    heroCollapsed = false
                }
                return Offset.Zero
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (cinematic) {
            ArtworkBackdrop(image = rememberArtworkBackdrop(heroArtwork))
        }

        CompositionLocalProvider(LocalOnBackdrop provides cinematic) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(nestedScrollConnection),
            ) {
                AnimatedVisibility(
                    visible = !heroCollapsed,
                    enter = expandVertically(tween(220)) + fadeIn(tween(180)),
                    exit = shrinkVertically(tween(200)) + fadeOut(tween(150)),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (isEpisode && seasonNumber != null && episodeNumber != null) {
                            Box(modifier = Modifier.fillMaxWidth()) {
                                EpisodeHeaderArtwork(
                                    imageCandidates = heroArtworkCandidates,
                                    cinematic = cinematic,
                                    blurred = blurEpisodeThumbnail,
                                    modifier = Modifier.matchParentSize(),
                                )
                                EpisodeHeroBlock(
                                    seasonNumber = seasonNumber,
                                    episodeNumber = episodeNumber,
                                    episodeTitle = episodeTitle ?: title,
                                    showTitle = title,
                                )
                            }
                        } else {
                            MovieHeroBlock(
                                title = title,
                                logo = logo,
                            )
                        }
                        if ((resumePositionMs != null && resumePositionMs > 0L) || (resumeProgressFraction != null && resumeProgressFraction > 0f)) {
                            ResumeBanner(
                                positionMs = resumePositionMs,
                                progressFraction = resumeProgressFraction,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                            )
                        }
                        val bestMatch = remember(uiState.filteredGroups, debridEnabled, episodeProgress) {
                            selectBestMatchStream(
                                groups = uiState.filteredGroups,
                                debridEnabled = debridEnabled,
                                episodeProgress = episodeProgress,
                            )
                        }
                        if (bestMatch != null) {
                            BestMatchStreamCard(
                                stream = bestMatch,
                                onClick = {
                                    onStreamSelected(bestMatch, resumePositionMs, resumeProgressFraction)
                                },
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                AnimatedVisibility(
                    visible = heroCollapsed,
                    enter = expandVertically(tween(200)) + fadeIn(tween(180)),
                    exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                            .padding(start = 64.dp, end = 16.dp, top = 12.dp, bottom = 6.dp)
                            .clickable { heroCollapsed = false },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (isEpisode && seasonNumber != null && episodeNumber != null) {
                            Text(
                                text = stringResource(Res.string.streams_episode_badge, seasonNumber, episodeNumber),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = localizedEpisodeTitle(episodeTitle ?: title, episodeNumber) ?: (episodeTitle ?: title),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                ProviderFilterRow(
                    groups = uiState.groups,
                    selectedFilter = uiState.selectedFilter,
                    onFilterSelected = { addonId -> StreamsRepository.selectFilter(addonId) },
                    onRefresh = onRefresh,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                )
                QualityFilterRow(
                    groups = uiState.groups,
                    selectedAddonFilter = uiState.selectedFilter,
                    selectedQualityFilter = uiState.selectedQualityFilter,
                    onQualityFilterSelected = { filter -> StreamsRepository.selectQualityFilter(filter) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 3.dp),
                )
                if (pluginSearchSummary != null && pluginSearchSummary.total > 0) {
                    PluginSearchSummaryRow(
                        summary = pluginSearchSummary,
                        onClick = onShowPluginBreakdown,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
                if (uiState.fallbackScraperCount > 0 || uiState.isLoadingFallback) {
                    val fallbackLabel = if (uiState.isLoadingFallback) {
                        stringResource(Res.string.streams_searching_fallback)
                    } else {
                        stringResource(Res.string.streams_more_results_count, uiState.fallbackScraperCount)
                    }
                    Surface(
                        onClick = { StreamsRepository.loadMoreFallbackStreams() },
                        enabled = !uiState.isLoadingFallback,
                        modifier = Modifier
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                            .defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.9f),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = fallbackLabel,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                            )
                        }
                    }
                }
                StreamList(
                    uiState = uiState,
                    debridEnabled = debridEnabled,
                    appendInstantServiceToDefaultName = appendInstantServiceToDefaultName,
                    episodeProgress = episodeProgress,
                    onStreamSelected = onStreamSelected,
                    onStreamLongPress = onStreamLongPress,
                    resumePositionMs = resumePositionMs,
                    resumeProgressFraction = resumeProgressFraction,
                    listState = listState,
                    scraperVersionsByAddonId = scraperVersionsByAddonId,
                    scraperVersionsByRepoSource = scraperVersionsByRepoSource,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

internal data class StreamResumeState(
    val positionMs: Long? = null,
    val progressFraction: Float? = null,
)

internal fun resolveStreamResumeState(
    progress: WatchProgressEntry?,
    initialPositionMs: Long?,
    initialProgressFraction: Float?,
    startFromBeginning: Boolean,
): StreamResumeState {
    if (startFromBeginning || progress?.isResumable == false) return StreamResumeState()
    val fraction = (if (progress != null) progress.progressPercent?.div(100f) else initialProgressFraction)
        ?.takeIf { it > 0f }?.coerceIn(0f, 1f)
    val position = if (fraction != null) null
        else (progress?.lastPositionMs ?: initialPositionMs)?.takeIf { it > 0L }
    return StreamResumeState(positionMs = position, progressFraction = fraction)
}

@Composable
internal fun ResumeBanner(
    positionMs: Long?,
    progressFraction: Float? = null,
    modifier: Modifier = Modifier,
) {
    val resumeText = when {
        progressFraction != null && progressFraction > 0f -> stringResource(
            Res.string.streams_resume_from_percent,
            (progressFraction * 100f).roundToInt(),
        )
        positionMs != null && positionMs > 0L -> stringResource(
            Res.string.streams_resume_from_time,
            positionMs.toPlaybackClock(),
        )
        else -> null
    } ?: return

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = resumeText,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Movie Hero
// ---------------------------------------------------------------------------

@Composable
private fun MovieHeroBlock(
    title: String,
    logo: String?,
    modifier: Modifier = Modifier,
) {
    var logoLoadError by remember(logo) { mutableStateOf(false) }
    val logoUrl = logo?.takeIf { it.isNotBlank() }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(centeredVerticalBarPadding())
            .height(140.dp)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
        contentAlignment = Alignment.Center,
    ) {
        if (logoUrl != null && !logoLoadError) {
            AsyncImage(
                model = logoUrl,
                contentDescription = title,
                modifier = Modifier
                    .height(80.dp)
                    .fillMaxWidth(0.85f),
                contentScale = ContentScale.Fit,
                onError = { logoLoadError = true },
            )
        } else {
            Text(
                text = title,
                style = MaterialTheme.typography.displayLarge.copy(
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.5).sp,
                ),
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
    }
}

@Composable
private fun EpisodeHeaderArtwork(
    imageCandidates: List<String>,
    cinematic: Boolean,
    blurred: Boolean,
    modifier: Modifier,
) {
    if (cinematic && blurred) return
    var candidateIndex by remember(imageCandidates) { mutableIntStateOf(0) }
    val imageUrl = imageCandidates.getOrNull(candidateIndex)
    Box(modifier = if (cinematic) modifier.featherArtwork() else modifier) {
        if (imageUrl != null) {
            AsyncImage(
                model = imageUrl,
                contentDescription = null,
                onError = {
                    if (candidateIndex + 1 < imageCandidates.size) {
                        candidateIndex++
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (blurred) Modifier.blur(18.dp) else Modifier),
                contentScale = ContentScale.Crop,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = if (cinematic) 0.34f else 0.1f)),
        )

        if (!cinematic) {
            val background = MaterialTheme.colorScheme.background
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.58f to Color.Transparent,
                            0.8f to Color.Black.copy(alpha = 0.42f),
                            0.93f to background.copy(alpha = 0.84f),
                            1.0f to background,
                        ),
                    ),
            )
        }
    }
}

@Composable
private fun EpisodeHeroBlock(
    seasonNumber: Int,
    episodeNumber: Int,
    episodeTitle: String,
    showTitle: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(180.dp)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
            .padding(LocalVerticalBarPadding.current)
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
        verticalArrangement = Arrangement.Bottom,
    ) {
        Text(
            text = stringResource(Res.string.streams_episode_badge, seasonNumber, episodeNumber),
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = localizedEpisodeTitle(episodeTitle, episodeNumber) ?: episodeTitle,
            style = MaterialTheme.typography.titleLarge.copy(
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = showTitle,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ---------------------------------------------------------------------------
// Stream List
// ---------------------------------------------------------------------------

@Composable
internal fun StreamList(
    uiState: StreamsUiState,
    debridEnabled: Boolean,
    appendInstantServiceToDefaultName: Boolean,
    episodeProgress: com.nuvio.app.features.watchprogress.WatchProgressEntry? = null,
    onStreamSelected: (stream: StreamItem, resumePositionMs: Long?, resumeProgressFraction: Float?) -> Unit,
    onStreamLongPress: (StreamItem) -> Unit,
    resumePositionMs: Long?,
    resumeProgressFraction: Float?,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    scraperVersionsByAddonId: Map<String, String> = emptyMap(),
    scraperVersionsByRepoSource: Map<Pair<String, String>, String> = emptyMap(),
) {
    val filteredGroups = uiState.filteredGroups
    val hasGroups = filteredGroups.isNotEmpty()
    val hasAnyStreams = filteredGroups.any { it.streams.isNotEmpty() }
    val anyLoading = filteredGroups.any { it.isLoading }
    val torrentNotSupportedText = stringResource(Res.string.streams_torrent_not_supported)
    val fetchingText = stringResource(Res.string.streams_fetching)
    val lastPlayedLabel = stringResource(Res.string.stream_last_played)
    val findingStreamsText = stringResource(Res.string.streams_finding_streams)
    val checkingMoreAddonsText = stringResource(Res.string.streams_checking_more_addons)
    val formatStreamSize = rememberStreamSizeLabelFormat()
    val sharedStream = LocalSharedStream.current
    val streamBadgeSettings by remember {
        StreamBadgeSettingsRepository.ensureLoaded()
        StreamBadgeSettingsRepository.uiState
    }.collectAsStateWithLifecycle()

    // As on TV, picking another addon filter starts at the top of its results. Only a change of
    // filter does it, so the position kept when coming back from the player stays.
    var shownFilter by remember { mutableStateOf(uiState.selectedFilter) }
    LaunchedEffect(uiState.selectedFilter) {
        if (uiState.selectedFilter == shownFilter) return@LaunchedEffect
        shownFilter = uiState.selectedFilter
        listState.scrollToItem(0)
    }

    val accordionItems = remember(filteredGroups, episodeProgress) {
        buildProviderAccordionItems(
            groups = filteredGroups,
            episodeProgress = episodeProgress,
        )
    }
    val expandedState = remember { mutableStateMapOf<String, Boolean>() }

    CompositionLocalProvider(LocalStreamSizeLabelFormat provides formatStreamSize) {
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(
            horizontal = 12.dp,
            vertical = 12.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        sharedStream?.let { shared ->
            item(key = "shared_stream") {
                Column {
                    StreamSectionHeader(
                        addonName = shared.label,
                        isLoading = false,
                        fetchingText = fetchingText,
                    )
                    StreamCard(
                        stream = shared.stream,
                        enabled = true,
                        appendInstantServiceToDefaultName = false,
                        showFileSizeBadges = streamBadgeSettings.showFileSizeBadges,
                        showAddonLogo = streamBadgeSettings.showAddonLogo,
                        badgePlacement = streamBadgeSettings.badgePlacement,
                        onClick = { onStreamSelected(shared.stream, resumePositionMs, resumeProgressFraction) },
                        outlined = true,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }
            }
        }
        when {
            hasGroups && anyLoading && !hasAnyStreams -> {
                item {
                    LoadingStateBlock(findingStreamsText = findingStreamsText)
                }
            }

            !hasAnyStreams && !uiState.isAnyLoading -> {
                item {
                    EmptyStateBlock(reason = uiState.emptyStateReason)
                }
            }

            else -> {
                itemsIndexed(
                    items = accordionItems,
                    key = { _, item -> "accordion_${item.key}" },
                ) { index, accordionItem ->
                    val isExpanded = expandedState[accordionItem.key] ?: (index == 0)
                    AccordionProviderCard(
                        item = accordionItem,
                        expanded = isExpanded,
                        onToggleExpand = {
                            expandedState[accordionItem.key] = !isExpanded
                        },
                        debridEnabled = debridEnabled,
                        appendInstantServiceToDefaultName = appendInstantServiceToDefaultName,
                        showFileSizeBadges = streamBadgeSettings.showFileSizeBadges,
                        showAddonLogo = streamBadgeSettings.showAddonLogo,
                        badgePlacement = streamBadgeSettings.badgePlacement,
                        torrentNotSupportedText = torrentNotSupportedText,
                        episodeProgress = episodeProgress,
                        lastPlayedLabel = lastPlayedLabel,
                        resumePositionMs = resumePositionMs,
                        resumeProgressFraction = resumeProgressFraction,
                        onStreamSelected = onStreamSelected,
                        onStreamLongPress = onStreamLongPress,
                        versionLabel = scraperVersionsByAddonId[accordionItem.addonId]
                            ?: scraperVersionsByRepoSource[accordionItem.addonId to accordionItem.sourceName],
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }
                if (anyLoading) {
                    item {
                        FooterLoadingBlock(checkingMoreAddonsText = checkingMoreAddonsText)
                    }
                }
                item {
                    Spacer(modifier = Modifier.height(nuvioSafeBottomPadding(80.dp)))
                }
            }
        }
    }
    }
}

private fun LazyListScope.streamSection(
    sectionKey: String,
    group: AddonStreamGroup,
    showHeader: Boolean,
    debridEnabled: Boolean,
    appendInstantServiceToDefaultName: Boolean,
    showFileSizeBadges: Boolean,
    showAddonLogo: Boolean,
    badgePlacement: StreamBadgePlacement,
    torrentNotSupportedText: String,
    fetchingText: String,
    episodeProgress: com.nuvio.app.features.watchprogress.WatchProgressEntry? = null,
    lastPlayedLabel: String? = null,
    onStreamSelected: (stream: StreamItem, resumePositionMs: Long?, resumeProgressFraction: Float?) -> Unit,
    onStreamLongPress: (StreamItem) -> Unit,
    resumePositionMs: Long?,
    resumeProgressFraction: Float?,
) {
    if (group.streams.isEmpty() && !group.isLoading) return

    if (showHeader) {
        item(key = "header_$sectionKey") {
            StreamSectionHeader(
                addonName = group.addonName,
                isLoading = group.isLoading,
                fetchingText = fetchingText,
            )
        }
    }

    val streamsBySource = group.streams.groupBy { stream ->
        stream.sourceName?.takeIf { it.isNotBlank() } ?: stream.addonName
    }
    val sortedSources = streamsBySource.keys.sortedBy { it.lowercase() }
    val showSourceHeaders = sortedSources.size > 1

    sortedSources.forEachIndexed { sourceIndex, sourceName ->
        val sourceStreams = streamsBySource[sourceName].orEmpty()
        if (showSourceHeaders) {
            item(key = "source_${sectionKey}_$sourceIndex") {
                StreamSourceHeader(sourceName = sourceName)
            }
        }

        itemsIndexed(
            items = sourceStreams,
            key = { index, stream ->
                streamCardRenderKey(
                    sectionKey = sectionKey,
                    sourceIndex = sourceIndex,
                    itemIndex = index,
                    stream = stream,
                )
            },
        ) { _, stream ->
            val isSelectable = stream.isSelectableForPlayback(debridEnabled)
            val isUnsupportedTorrentStream =
                stream.needsLocalDebridResolve &&
                    !AppFeaturePolicy.p2pEnabled &&
                    !(debridEnabled && stream.isAddonDebridCandidate)
            val isLastPlayed = matchesWatchProgress(stream, episodeProgress)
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
                    if (stream.playableDirectUrl != null || stream.shouldOpenExternally || stream.isAddonDebridCandidate) {
                        onStreamLongPress(stream)
                    }
                },
            )
            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

internal fun streamSectionRenderKey(
    groupIndex: Int,
    group: AddonStreamGroup,
): String = "$groupIndex:${group.addonId}"

internal fun streamCardRenderKey(
    sectionKey: String,
    sourceIndex: Int,
    itemIndex: Int,
    stream: StreamItem,
): String = buildString {
    append(sectionKey)
    append(':')
    append(sourceIndex)
    append(':')
    append(itemIndex)
    append(':')
    append(stream.url ?: stream.infoHash ?: stream.clientResolve?.infoHash ?: stream.streamLabel)
    stream.externalUrl?.let {
        append(':')
        append(it)
    }
}

// ---------------------------------------------------------------------------
// Stream Section Header
// ---------------------------------------------------------------------------

@Composable
private fun StreamSectionHeader(
    addonName: String,
    isLoading: Boolean,
    fetchingText: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = addonName,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.9f),
        )
        AnimatedVisibility(visible = isLoading, enter = fadeIn(), exit = fadeOut()) {
            Text(
                text = fetchingText,
                modifier = Modifier.shimmer(),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun StreamSourceHeader(
    sourceName: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = sourceName,
        modifier = modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelLarge.copy(
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.2.sp,
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StreamActionsSheet(
    stream: StreamItem?,
    externalPlayerEnabled: Boolean,
    onDismiss: () -> Unit,
    onCopyLink: (StreamItem) -> Unit,
    onDownload: (StreamItem) -> Unit,
    onOpen: (StreamItem, openExternally: Boolean) -> Unit,
) {
    if (stream == null) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()

    NuvioModalBottomSheet(
        onDismissRequest = {
            coroutineScope.launch {
                dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
            }
        },
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = nuvioSafeBottomPadding(16.dp)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stream.streamLabel,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                stream.streamSubtitle
                    ?.takeIf { it.isNotBlank() }
                    ?.let { subtitle ->
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
            }

            NuvioBottomSheetDivider()
            NuvioBottomSheetActionRow(
                icon = Icons.Rounded.ContentCopy,
                title = stringResource(Res.string.streams_copy_link),
                onClick = {
                    onCopyLink(stream)
                    coroutineScope.launch {
                        dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
                    }
                },
            )
            NuvioBottomSheetActionRow(
                icon = Icons.AutoMirrored.Rounded.OpenInNew,
                title = stringResource(
                    if (externalPlayerEnabled) {
                        Res.string.streams_open_internal_player
                    } else {
                        Res.string.streams_open_external_player
                    },
                ),
                onClick = {
                    onOpen(stream, !externalPlayerEnabled)
                    coroutineScope.launch {
                        dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
                    }
                },
            )
            NuvioBottomSheetActionRow(
                icon = Icons.Rounded.Download,
                title = stringResource(Res.string.streams_download_file),
                onClick = {
                    onDownload(stream)
                    coroutineScope.launch {
                        dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
                    }
                },
            )
        }
    }
}

private fun Long.toPlaybackClock(): String {
    val totalSeconds = (this / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        buildString {
            append(hours)
            append(':')
            append(minutes.toString().padStart(2, '0'))
            append(':')
            append(seconds.toString().padStart(2, '0'))
        }
    } else {
        buildString {
            append(minutes)
            append(':')
            append(seconds.toString().padStart(2, '0'))
        }
    }
}

// ---------------------------------------------------------------------------
// State blocks
// ---------------------------------------------------------------------------

@Composable
private fun LoadingStateBlock(
    findingStreamsText: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = findingStreamsText,
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .shimmer(),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            color = MaterialTheme.colorScheme.primary,
        )
        repeat(4) {
            StreamCardSkeleton()
        }
    }
}

@Composable
private fun EmptyStateBlock(
    reason: StreamsEmptyStateReason?,
    modifier: Modifier = Modifier,
) {
    val title: String
    val message: String

    when (reason) {
        StreamsEmptyStateReason.NoAddonsInstalled,
        StreamsEmptyStateReason.NoCompatibleAddons -> {
            title = stringResource(Res.string.playback_unavailable)
            message = stringResource(Res.string.playback_unavailable_message)
        }

        StreamsEmptyStateReason.StreamFetchFailed -> {
            title = stringResource(Res.string.streams_empty_load_failed_title)
            message = stringResource(Res.string.streams_empty_load_failed_message)
        }

        StreamsEmptyStateReason.NoStreamsFound, null -> {
            title = stringResource(Res.string.compose_player_no_streams_found)
            message = stringResource(Res.string.streams_empty_no_streams_message)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.SearchOff,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun FooterLoadingBlock(
    checkingMoreAddonsText: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = checkingMoreAddonsText,
            modifier = Modifier.shimmer(),
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

internal fun matchesWatchProgress(
    stream: StreamItem,
    progress: WatchProgressEntry?,
): Boolean {
    if (progress == null) return false
    if (matchesSingleStreamProgress(stream, progress)) return true
    return stream.dualProviderOptions.orEmpty().any { option ->
        matchesSingleStreamProgress(option, progress)
    }
}

private fun matchesSingleStreamProgress(
    stream: StreamItem,
    progress: WatchProgressEntry,
): Boolean {
    val savedUrl = progress.lastSourceUrl?.trim().orEmpty()
    val streamUrl = stream.playableDirectUrl?.trim().orEmpty()
    if (savedUrl.isNotEmpty() && streamUrl.isNotEmpty() && savedUrl == streamUrl) {
        return true
    }
    val savedTitle = progress.lastStreamTitle?.trim().orEmpty()
    if (savedTitle.isEmpty()) return false
    val titleMatches = stream.streamLabel.trim() == savedTitle || stream.title?.trim() == savedTitle
    if (!titleMatches) return false
    val savedSubtitle = progress.lastStreamSubtitle?.trim().orEmpty()
    if (savedSubtitle.isNotEmpty() && stream.streamSubtitle?.trim() == savedSubtitle) {
        return true
    }
    val savedAddon = progress.providerAddonId?.trim().orEmpty()
    if (savedAddon.isNotEmpty() && stream.addonId.trim() == savedAddon) {
        return true
    }
    return savedSubtitle.isEmpty() && savedAddon.isEmpty()
}
