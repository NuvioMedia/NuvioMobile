package com.nuvio.app.features.details

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistAddCheckCircle
import androidx.compose.material.icons.filled.Refresh

import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import com.nuvio.app.core.media.isEpisodicType
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.touchlab.kermit.Logger
import coil3.compose.AsyncImage
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.build.TrailerPlaybackMode
import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.core.network.NetworkStatusRepository
import com.nuvio.app.core.i18n.localizedEpisodeTitle
import com.nuvio.app.core.i18n.localizedSeasonEpisodeCode
import com.nuvio.app.core.ui.ArtworkBackdrop
import com.nuvio.app.core.ui.LocalOnBackdrop
import com.nuvio.app.core.ui.NuvioBackButton
import com.nuvio.app.core.ui.LocalVerticalBarPadding
import com.nuvio.app.core.ui.verticalBarWidth
import com.nuvio.app.core.ui.NuvioCardDepthSurface
import com.nuvio.app.core.ui.NuvioPosterZoomActionOverlay
import com.nuvio.app.core.ui.PosterZoomAnchor
import com.nuvio.app.core.ui.PosterZoomAnchorHolder
import com.nuvio.app.core.ui.PosterZoomOverlayAction
import com.nuvio.app.core.ui.ScreenActivityEffect
import com.nuvio.app.core.ui.TrackingListPickerDialog
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.core.ui.rememberArtworkBackdrop
import com.nuvio.app.core.ui.rememberHeroStretchState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import com.nuvio.app.features.details.components.DetailActions
import com.nuvio.app.features.details.components.CommentDetailSheet
import com.nuvio.app.features.details.components.DetailAdditionalInfoSection
import com.nuvio.app.features.details.components.DetailCastSection
import com.nuvio.app.features.details.components.DetailCommentsSection
import com.nuvio.app.features.details.components.CinematicHeaderBackdrop
import com.nuvio.app.features.details.components.DetailFloatingHeader
import com.nuvio.app.features.details.components.DetailHero
import com.nuvio.app.features.details.components.DetailMetaInfo
import com.nuvio.app.features.details.components.DetailPosterRailSection
import com.nuvio.app.features.details.components.DetailProductionSection
import com.nuvio.app.features.details.components.DetailSeriesContent
import com.nuvio.app.features.details.components.DetailSeriesListEpisode
import com.nuvio.app.features.details.components.DetailSeriesListHeader
import com.nuvio.app.features.details.components.DetailTrailersSection
import com.nuvio.app.features.details.components.EpisodeWatchedActionSheet
import com.nuvio.app.features.details.components.RatingSheet
import com.nuvio.app.features.details.components.formatRating
import com.nuvio.app.features.details.components.ratingReference
import com.nuvio.app.features.details.components.rememberRatingState
import com.nuvio.app.features.details.components.SeasonWatchedActionSheet
import com.nuvio.app.features.details.components.TabletArtworkBackdropAlignment
import com.nuvio.app.features.details.components.TabletDetailBackdrop
import com.nuvio.app.features.details.components.TabletDetailHero
import com.nuvio.app.features.details.components.TrailerPlayerPopup
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.mdblist.MdbListSettingsRepository
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.library.PendingTrackingMembershipRemoval
import com.nuvio.app.features.library.TrackingMembershipRemovalConfirmationHost
import com.nuvio.app.features.library.executeTrackingMembershipOperation
import com.nuvio.app.features.library.showTrackingMembershipRewriteFeedback
import com.nuvio.app.features.library.toLibraryItem
import com.nuvio.app.features.library.toggleLibraryWithFeedback
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.shuffle.EpisodeShuffleRepository
import com.nuvio.app.features.shuffle.EpisodeShuffleSheet
import com.nuvio.app.features.shuffle.ShuffleSurface
import com.nuvio.app.features.shuffle.rememberShuffleSave
import com.nuvio.app.features.shuffle.shufflePrimaryAction
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.streams.rememberPlaybackAvailability
import com.nuvio.app.features.streams.StreamAutoPlayPolicy
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.trakt.TraktAuthRepository
import com.nuvio.app.features.trakt.TraktCommentReview
import com.nuvio.app.features.trakt.TraktCommentsRepository
import com.nuvio.app.features.trakt.TraktCommentsSettings
import com.nuvio.app.features.trakt.TraktConnectionMode
import com.nuvio.app.features.simkl.SimklSyncRepository
import com.nuvio.app.features.simkl.rewatchedCatalogueEpisodesOf
import com.nuvio.app.features.tracking.TrackingLibraryTab
import com.nuvio.app.features.tracking.TrackingMembershipApplyResult
import com.nuvio.app.features.tracking.toggleTrackingLibraryMembership
import com.nuvio.app.features.tracking.TrackingSettingsRepository
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingRatings
import com.nuvio.app.features.tracking.providerId
import com.nuvio.app.features.trailer.TrailerPlaybackResolver
import com.nuvio.app.features.trailer.TrailerPlaybackSource
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watched.previousReleasedEpisodesBefore
import com.nuvio.app.features.watched.releasedPlayableEpisodes
import com.nuvio.app.features.watched.releasedEpisodesForSeason
import com.nuvio.app.features.watched.watchedItemKey
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressClock
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesRepository
import com.nuvio.app.features.watching.application.WatchingActions
import com.nuvio.app.features.watching.application.WatchingState
import com.nuvio.app.features.watching.domain.watchAgainLabel
import com.kmpalette.rememberDominantColorState
import com.kmpalette.extensions.painter.rememberPainterDominantColorState
import com.nuvio.app.core.ui.platformPhysicalTopInset
import com.nuvio.app.navigation.DetailEpisodeFocus
import com.nuvio.app.navigation.LocalUseNativeNavigation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

private val watchedMarkerDiagnosticLog = Logger.withTag("WatchedMarkerDiag")

@Composable
@OptIn(ExperimentalSharedTransitionApi::class)
fun MetaDetailsScreen(
    type: String,
    id: String,
    onBack: () -> Unit,
    onPlay: ((type: String, videoId: String, parentMetaId: String, parentMetaType: String, title: String, logo: String?, poster: String?, background: String?, seasonNumber: Int?, episodeNumber: Int?, episodeTitle: String?, episodeThumbnail: String?, pauseDescription: String?, resumePositionMs: Long?) -> Unit)? = null,
    onPlayManually: ((type: String, videoId: String, parentMetaId: String, parentMetaType: String, title: String, logo: String?, poster: String?, background: String?, seasonNumber: Int?, episodeNumber: Int?, episodeTitle: String?, episodeThumbnail: String?, pauseDescription: String?, resumePositionMs: Long?) -> Unit)? = null,
    onOpenMeta: ((MetaPreview) -> Unit)? = null,
    onCastClick: ((MetaPerson, String?) -> Unit)? = null,
    onCompanyClick: ((MetaCompany, String) -> Unit)? = null,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    modifier: Modifier = Modifier,
    episodeFocus: DetailEpisodeFocus? = null,
) {
    val playbackAvailability = rememberPlaybackAvailability()
    val shuffleProfile by remember {
        EpisodeShuffleRepository.ensureLoaded()
        EpisodeShuffleRepository.uiState
    }.collectAsStateWithLifecycle()
    val shuffleProfileId = ProfileRepository.activeProfileId
    var shuffleVisit by remember(type, id, shuffleProfileId) { mutableStateOf(WatchProgressClock.nowEpochMs()) }
    var shuffleWasInactive by remember(type, id, shuffleProfileId) { mutableStateOf(false) }
    var showShuffle by remember(type, id, shuffleProfileId) { mutableStateOf(false) }
    ScreenActivityEffect(type, id, shuffleProfileId) { active ->
        if (active && shuffleWasInactive) shuffleVisit += 1
        shuffleWasInactive = !active
    }
    val uiState by MetaDetailsRepository.uiState.collectAsStateWithLifecycle()
    val displayedMeta = uiState.meta?.takeIf { it.type == type && it.id == id }
        ?: MetaDetailsRepository.peek(type, id)
    val metaScreenSettingsUiState by remember {
        MetaScreenSettingsRepository.ensureLoaded()
        MetaScreenSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val mdbListSettings by remember {
        MdbListSettingsRepository.ensureLoaded()
        MdbListSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val traktAuthUiState by remember {
        TraktAuthRepository.ensureLoaded()
        TraktAuthRepository.uiState
    }.collectAsStateWithLifecycle()
    val trackingSettingsUiState by remember {
        TrackingSettingsRepository.ensureLoaded()
        TrackingSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val tmdbSettingsUiState by remember {
        TmdbSettingsRepository.ensureLoaded()
        TmdbSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val libraryUiState by remember {
        LibraryRepository.ensureLoaded()
        LibraryRepository.uiState
    }.collectAsStateWithLifecycle()
    val watchedUiState by remember {
        WatchedRepository.ensureLoaded()
        WatchedRepository.uiState
    }.collectAsStateWithLifecycle()
    val fullyWatchedSeriesKeys by WatchedRepository.fullyWatchedSeriesKeys.collectAsStateWithLifecycle()
    val watchProgressUiState by remember {
        WatchProgressRepository.ensureLoaded()
        WatchProgressRepository.uiState
    }.collectAsStateWithLifecycle()
    val progressByVideoId = remember(watchProgressUiState.entries, id) {
        watchProgressUiState.byVideoIdForContent(id)
    }
    val playerSettingsUiState by remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val networkStatusUiState by NetworkStatusRepository.uiState.collectAsStateWithLifecycle()
    var autoLoadAttempted by remember(type, id) { mutableStateOf(false) }
    var observedOfflineState by remember(type, id) { mutableStateOf(false) }
    var selectedEpisodeForActions by remember(type, id) { mutableStateOf<MetaVideo?>(null) }
    var selectedEpisodeZoomAnchor by remember(type, id) { mutableStateOf<PosterZoomAnchor?>(null) }
    var episodeToRate by remember(type, id) { mutableStateOf<MetaVideo?>(null) }
    val episodeOverlayHazeState = rememberHazeState()
    var selectedSeasonForActions by remember(type, id) { mutableStateOf<Int?>(null) }
    val downloadsUiState by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsStateWithLifecycle()
    var pendingEpisodeDownloadDelete by remember(type, id) { mutableStateOf<DownloadItem?>(null) }
    var pendingSeasonDownloadDelete by remember(type, id) { mutableStateOf<Pair<Int, Int>?>(null) }
    val commentsEnabled by remember {
        TraktCommentsSettings.ensureLoaded()
        TraktCommentsSettings.enabled
    }.collectAsStateWithLifecycle()
    var comments by remember(type, id) { mutableStateOf<List<TraktCommentReview>>(emptyList()) }
    var commentsCurrentPage by remember(type, id) { mutableIntStateOf(0) }
    var commentsPageCount by remember(type, id) { mutableIntStateOf(0) }
    var isCommentsLoading by remember(type, id) { mutableStateOf(false) }
    var isCommentsLoadingMore by remember(type, id) { mutableStateOf(false) }
    var commentsError by remember(type, id) { mutableStateOf<String?>(null) }
    var selectedComment by remember(type, id) { mutableStateOf<TraktCommentReview?>(null) }
    val detailsScope = rememberCoroutineScope()
    var showLibraryListPicker by remember(type, id) { mutableStateOf(false) }
    var pickerTabs by remember(type, id) { mutableStateOf<List<TrackingLibraryTab>>(emptyList()) }
    var pickerMembership by remember(type, id) { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var pickerPending by remember(type, id) { mutableStateOf(false) }
    var pickerError by remember(type, id) { mutableStateOf<String?>(null) }
    var pendingTrackingRemoval by remember(type, id) {
        mutableStateOf<PendingTrackingMembershipRemoval?>(null)
    }
    val trackingListsUpdateFailedMessage = stringResource(Res.string.tracking_lists_update_failed)
    var episodeImdbRatings by remember(type, id) { mutableStateOf<Map<Pair<Int, Int>, Double>>(emptyMap()) }
    var deferredMetaWorkAllowed by remember(type, id) { mutableStateOf(false) }

    LaunchedEffect(
        displayedMeta?.id,
        displayedMeta?.type,
        displayedMeta?.name,
        displayedMeta?.videos,
        watchedUiState.items,
        watchedUiState.isLoaded,
        watchedUiState.hasLoadedRemoteItems,
        fullyWatchedSeriesKeys,
        watchProgressUiState.entries,
        trackingSettingsUiState.watchProgressSource,
    ) {
        val meta = displayedMeta ?: return@LaunchedEffect
        val posterKey = watchedItemKey(meta.type, meta.id)
        val expectedEpisodeKeys = meta.videos.map { episode ->
            watchedItemKey(meta.type, meta.id, episode.season, episode.episode)
        }
        val matchedEpisodeKeys = expectedEpisodeKeys.filter(watchedUiState.watchedKeys::contains)
        val completedProgressMatches = meta.videos.count { episode ->
            val videoId = buildPlaybackVideoId(
                parentMetaId = meta.id,
                seasonNumber = episode.season,
                episodeNumber = episode.episode,
                fallbackVideoId = episode.id,
            )
            progressByVideoId[videoId]?.isEffectivelyCompleted == true
        }
        val directItemKeys = watchedUiState.items
            .asSequence()
            .filter { item -> item.id == meta.id }
            .take(10)
            .joinToString(separator = ",") { item ->
                watchedItemKey(item.type, item.id, item.season, item.episode)
            }
        val titleCandidateKeys = watchedUiState.items
            .asSequence()
            .filter { item -> item.name.equals(meta.name, ignoreCase = true) }
            .take(10)
            .joinToString(separator = ",") { item ->
                watchedItemKey(item.type, item.id, item.season, item.episode)
            }
        watchedMarkerDiagnosticLog.i {
            "marker state requestedSource=${trackingSettingsUiState.watchProgressSource} " +
                "content=${meta.type}:${meta.id} repositoryLoaded=${watchedUiState.isLoaded} " +
                "remoteLoaded=${watchedUiState.hasLoadedRemoteItems} repositoryItems=${watchedUiState.items.size} " +
                "posterKey=$posterKey posterInWatched=${posterKey in watchedUiState.watchedKeys} " +
                "posterInFullyWatched=${posterKey in fullyWatchedSeriesKeys} videos=${meta.videos.size} " +
                "episodeMarkerMatches=${matchedEpisodeKeys.size} completedProgressMatches=$completedProgressMatches " +
                "directItemKeys=[$directItemKeys] titleCandidateKeys=[$titleCandidateKeys] " +
                "expectedEpisodeKeys=[${expectedEpisodeKeys.take(10).joinToString(",")}] " +
                "repositoryKeySample=[${watchedUiState.watchedKeys.take(10).joinToString(",")}]"
        }
    }

    val shouldShowComments = commentsEnabled &&
        traktAuthUiState.mode == TraktConnectionMode.CONNECTED &&
        displayedMeta != null &&
        (displayedMeta.type.equals("movie", ignoreCase = true) || displayedMeta.type.isEpisodicType(includeAnime = false))

    LaunchedEffect(displayedMeta?.id) {
        deferredMetaWorkAllowed = false
        if (displayedMeta != null) {
            delay(250)
            deferredMetaWorkAllowed = true
        }
    }

    LaunchedEffect(displayedMeta?.id, shouldShowComments, deferredMetaWorkAllowed) {
        if (displayedMeta == null || !shouldShowComments) {
            comments = emptyList()
            commentsCurrentPage = 0
            commentsPageCount = 0
            commentsError = null
            return@LaunchedEffect
        }
        if (!deferredMetaWorkAllowed) return@LaunchedEffect
        isCommentsLoading = true
        commentsError = null
        try {
            val result = TraktCommentsRepository.getCommentsPage(displayedMeta, page = 1)
            comments = result.items
            commentsCurrentPage = result.currentPage
            commentsPageCount = result.pageCount
        } catch (e: Exception) {
            commentsError = e.message ?: getString(Res.string.details_comments_load_failed)
        }
        isCommentsLoading = false
    }

    LaunchedEffect(
        displayedMeta?.id,
        displayedMeta?.videos,
        deferredMetaWorkAllowed,
        metaScreenSettingsUiState.episodeRatingsVisibility,
    ) {
        if (!metaScreenSettingsUiState.episodeRatingsVisibility.showRatings) {
            episodeImdbRatings = emptyMap()
            return@LaunchedEffect
        }
        val metaForRatings = displayedMeta
        if (!deferredMetaWorkAllowed) return@LaunchedEffect
        if (metaForRatings == null || !metaForRatings.isSeriesLikeForEpisodeRatings()) {
            episodeImdbRatings = emptyMap()
            return@LaunchedEffect
        }

        val imdbId = extractImdbId(metaForRatings.id) ?: extractImdbId(id) ?: metaForRatings.imdbId
        val tmdbId = extractTmdbId(metaForRatings.id)
            ?: extractTmdbId(id)
            ?: TmdbService.ensureTmdbId(metaForRatings.id, metaForRatings.type, fallbackImdbId = metaForRatings.imdbId)?.toIntOrNull()
            ?: TmdbService.ensureTmdbId(id, type, fallbackImdbId = metaForRatings.imdbId)?.toIntOrNull()

        if (imdbId == null && tmdbId == null) {
            episodeImdbRatings = emptyMap()
            return@LaunchedEffect
        }

        episodeImdbRatings = ImdbEpisodeRatingsRepository.getEpisodeRatings(
            imdbId = imdbId,
            tmdbId = tmdbId,
            addonEpisodes = metaForRatings.videos.map { AddonEpisodeAirDate(it.season, it.episode, it.released) },
        )
    }

    LaunchedEffect(type, id, displayedMeta, uiState.isLoading, autoLoadAttempted) {
        if (!autoLoadAttempted && displayedMeta == null && !uiState.isLoading) {
            autoLoadAttempted = true
            MetaDetailsRepository.load(type, id)
        }
    }

    LaunchedEffect(
        type,
        id,
        displayedMeta?.id,
        uiState.isLoading,
        trackingSettingsUiState.moreLikeThisSource,
        traktAuthUiState.mode,
        tmdbSettingsUiState.enabled,
        tmdbSettingsUiState.useMoreLikeThis,
        tmdbSettingsUiState.language,
        mdbListSettings,
    ) {
        if (displayedMeta != null && !uiState.isLoading) {
            MetaDetailsRepository.load(type, id)
        }
    }

    LaunchedEffect(networkStatusUiState.condition, displayedMeta, uiState.isLoading, type, id) {
        when (networkStatusUiState.condition) {
            NetworkCondition.NoInternet,
            NetworkCondition.ServersUnreachable,
            -> {
                observedOfflineState = true
            }

            NetworkCondition.Online -> {
                if (!observedOfflineState) return@LaunchedEffect
                observedOfflineState = false
                if (displayedMeta == null && !uiState.isLoading) {
                    MetaDetailsRepository.load(type, id)
                }
            }

            NetworkCondition.Unknown,
            NetworkCondition.Checking,
            -> Unit
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (selectedEpisodeZoomAnchor != null) {
                        Modifier.hazeSource(state = episodeOverlayHazeState)
                    } else {
                        Modifier
                    },
                )
                .background(MaterialTheme.colorScheme.background),
        ) {
            when {
            displayedMeta == null && uiState.isLoading -> {
                NuvioLoadingIndicator(
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            displayedMeta == null && uiState.errorMessage != null -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.details_failed_to_load),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = when (networkStatusUiState.condition) {
                            NetworkCondition.NoInternet -> stringResource(Res.string.details_check_connection)
                            NetworkCondition.ServersUnreachable -> stringResource(Res.string.details_servers_unreachable)
                            else -> uiState.errorMessage.orEmpty()
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = {
                            NetworkStatusRepository.requestRefresh(force = true)
                            MetaDetailsRepository.load(type, id)
                        },
                    ) {
                        Text(stringResource(Res.string.action_retry))
                    }
                }
            }

            displayedMeta != null -> {
                val meta = displayedMeta
                val metaPreview = remember(meta) { meta.toMetaPreview() }
                val todayIsoDate = CurrentDateProvider.todayIsoDate()
                val isSaved = remember(
                    libraryUiState.items,
                    libraryUiState.sections,
                    libraryUiState.sourceMode,
                    meta.id,
                    meta.type,
                ) {
                    LibraryRepository.isSaved(meta.id, meta.type)
                }
                val isWatched = remember(watchedUiState.watchedKeys, fullyWatchedSeriesKeys, metaPreview) {
                    WatchingState.isPosterWatched(
                        watchedKeys = watchedUiState.watchedKeys,
                        item = metaPreview,
                        fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                    )
                }
                val openLibraryListPicker = remember(meta) {
                    {
                        val libraryItem = meta.toLibraryItem(savedAtEpochMs = 0L)
                        pickerTabs = LibraryRepository.libraryListTabs(libraryItem)
                        pickerMembership = pickerTabs.associate { it.key to false }
                        pickerPending = true
                        pickerError = null
                        showLibraryListPicker = true
                        detailsScope.launch {
                            runCatching {
                                val snapshot = LibraryRepository.getMembershipSnapshot(libraryItem)
                                val tabs = LibraryRepository.libraryListTabs(libraryItem)
                                pickerTabs = tabs
                                pickerMembership = tabs.associate { tab ->
                                    tab.key to (snapshot[tab.key] == true)
                                }
                            }.onFailure { error ->
                                pickerError = error.message ?: getString(Res.string.trakt_lists_load_failed)
                            }
                            pickerPending = false
                        }
                        Unit
                    }
                }
                val toggleSaved = remember(meta, trackingListsUpdateFailedMessage) {
                    {
                        detailsScope.launch {
                            toggleLibraryWithFeedback(
                                item = meta.toLibraryItem(savedAtEpochMs = 0L),
                                failureMessage = trackingListsUpdateFailedMessage,
                                onRemovalConfirmation = { pending -> pendingTrackingRemoval = pending },
                            )
                        }
                        Unit
                    }
                }
                val toggleWatched = remember(metaPreview) {
                    {
                        detailsScope.launch {
                            WatchingActions.togglePosterWatched(metaPreview)
                        }
                        Unit
                    }
                }
                LaunchedEffect(meta.id, meta.type, watchProgressUiState.hasLoadedRemoteProgress) {
                    if (meta.type.isEpisodicType()) {
                        WatchProgressRepository.refreshEpisodeProgress(meta.id)
                    }
                }
                LaunchedEffect(
                    meta.id,
                    meta.type,
                    todayIsoDate,
                    watchedUiState.isLoaded,
                    watchProgressUiState.hasLoadedRemoteProgress,
                    watchedUiState.watchedKeys,
                    watchProgressUiState.entries,
                ) {
                    if (watchedUiState.isLoaded && watchProgressUiState.hasLoadedRemoteProgress) {
                        WatchingActions.reconcileSeriesWatchedState(
                            meta = meta,
                            todayIsoDate = todayIsoDate,
                        )
                    }
                }
                val movieProgress = progressByVideoId[meta.id]
                    ?.takeUnless { it.isCompleted }
                val cwPrefs by ContinueWatchingPreferencesRepository.uiState.collectAsStateWithLifecycle()
                // A rewatch run the account is in the middle of decides which episode Play offers, so
                // the button keeps following the run instead of the old watch position.
                val simklSnapshot = SimklSyncRepository.state.collectAsStateWithLifecycle().value.snapshot
                val simklRewatchRuns = simklSnapshot.rewatchRuns
                val rewatchRun = remember(simklRewatchRuns, meta.id) {
                    simklRewatchRuns.firstOrNull { run -> run.matches(meta.id) }
                }
                // The episodes the running rewatch of the item has covered, for the marker the episode
                // list draws. Only a run's own episodes are collected; without a run the set is empty
                // and the list draws its marker exactly as it did before rewatches existed.
                val rewatchEpisodes = remember(rewatchRun, simklSnapshot.rewatchSessions) {
                    rewatchRun
                        ?.let { run -> simklSnapshot.rewatchSessions.rewatchedCatalogueEpisodesOf(run.contentId) }
                        .orEmpty()
                }
                val shuffleSettings = shuffleProfile.settings(meta.id, meta.type)
                val hasShuffleEpisodes = remember(meta.videos) {
                    meta.videos.any { (it.season ?: 0) > 0 && (it.episode ?: 0) > 0 }
                }
                val showShuffleButton = shuffleProfile.available &&
                    meta.type.lowercase() in setOf("series", "tv", "show", "tvshow") &&
                    (shuffleSettings.enabled || hasShuffleEpisodes)
                val saveShuffle = rememberShuffleSave(meta.id, shuffleProfileId, shuffleSettings)
                val onShuffleClick: (() -> Unit)? = if (showShuffleButton) {
                    {
                        if (shuffleSettings.enabled) saveShuffle(shuffleSettings.copy(enabled = false)) else showShuffle = true
                    }
                } else {
                    null
                }
                val seriesAction = remember(watchProgressUiState.entries, watchedUiState.items, meta, todayIsoDate, cwPrefs.upNextFromFurthestEpisode, cwPrefs.showUnairedNextUp, watchedUiState.watchedKeys, shuffleSettings, shuffleVisit, shuffleProfileId, rewatchRun) {
                    if (shuffleSettings.enabled) meta.shufflePrimaryAction(
                        profileId = shuffleProfileId,
                        settings = shuffleSettings,
                        entries = watchProgressUiState.entries,
                        watchedKeys = watchedUiState.watchedKeys,
                        visit = shuffleVisit,
                    ) else {
                        EpisodeShuffleRepository.shuffle.clearSelection(shuffleProfileId, meta.id, ShuffleSurface.DETAIL)
                        meta.seriesPrimaryAction(
                            entries = watchProgressUiState.entries,
                            watchedItems = watchedUiState.items,
                            todayIsoDate = todayIsoDate,
                            preferFurthestEpisode = cwPrefs.upNextFromFurthestEpisode,
                            showUnairedNextUp = cwPrefs.showUnairedNextUp,
                            watchedKeys = watchedUiState.watchedKeys,
                            allowRewatch = true,
                            rewatchSeasonNumber = rewatchRun?.seasonNumber,
                            rewatchEpisodeNumber = rewatchRun?.episodeNumber,
                            rewatchMarkedAtEpochMs = rewatchRun?.markedAtEpochMs ?: 0L,
                        )
                    }
                }
                val seriesActionVideo = remember(seriesAction, meta.id, meta.videos) {
                    val action = seriesAction ?: return@remember null
                    meta.videos.firstOrNull { video ->
                        if (action.seasonNumber != null && action.episodeNumber != null) {
                            video.season == action.seasonNumber &&
                                video.episode == action.episodeNumber
                        } else {
                            buildPlaybackVideoId(
                                parentMetaId = meta.id,
                                seasonNumber = video.season,
                                episodeNumber = video.episode,
                                fallbackVideoId = video.id,
                            ) == action.videoId || video.id == action.videoId
                        }
                    }
                }
                val seriesPauseDescription = remember(seriesActionVideo) {
                    seriesActionVideo?.overview
                }
                val seriesStreamVideoId = remember(seriesAction, seriesActionVideo) {
                    val action = seriesAction ?: return@remember null
                    seriesActionVideo?.id?.takeIf { it.isNotBlank() } ?: action.videoId
                }
                val hasEpisodes = meta.videos.any { it.season != null || it.episode != null }
                val focusedEpisode = remember(meta.videos, episodeFocus) {
                    episodeFocus?.let { focus ->
                        val episodes = meta.videos.filter { it.season != null || it.episode != null }
                        episodes.firstOrNull { focus.videoId.isNotBlank() && it.id == focus.videoId }
                            ?: focus.episodeNumber?.let { number ->
                                episodes.firstOrNull {
                                    it.episode == number &&
                                        normalizeSeasonNumber(it.season) == normalizeSeasonNumber(focus.seasonNumber)
                                }
                            }
                    }
                }
                val focusedSeason = focusedEpisode?.let { normalizeSeasonNumber(it.season) }
                val episodeListGroupedEpisodes = remember(
                    meta.videos,
                    meta.type,
                    metaScreenSettingsUiState.episodeCardStyle,
                ) {
                    if (metaScreenSettingsUiState.episodeCardStyle == MetaEpisodeCardStyle.List) {
                        meta.groupedEpisodesForDisplay()
                    } else {
                        emptyMap()
                    }
                }
                val episodeListSeasons = remember(episodeListGroupedEpisodes) {
                    episodeListGroupedEpisodes.keys.sortedBy(::seasonSortKey)
                }
                var selectedEpisodeListSeason by rememberSaveable(meta.id) {
                    mutableStateOf<Int?>(null)
                }
                val defaultEpisodeListSeason = (focusedSeason ?: seriesAction?.seasonNumber)
                    ?.takeIf { it in episodeListGroupedEpisodes }
                    ?: episodeListSeasons.firstOrNull()
                val currentEpisodeListSeason = selectedEpisodeListSeason
                    ?.takeIf { it in episodeListGroupedEpisodes }
                    ?: defaultEpisodeListSeason
                val hasProductionSection = remember(meta) {
                    meta.productionCompanies.isNotEmpty() || meta.networks.isNotEmpty()
                }
                val hasAdditionalInfoSection = remember(meta) {
                    meta.status != null ||
                        meta.releaseInfo != null ||
                        meta.runtime != null ||
                        meta.ageRating != null ||
                        meta.country != null ||
                        meta.language != null
                }
                val hasCollectionSection = remember(meta) {
                    meta.collectionName != null && meta.collectionItems.isNotEmpty()
                }
                val hasMoreLikeThisSection = remember(meta) {
                    meta.moreLikeThis.isNotEmpty()
                }
                val hasTrailersSection = remember(meta) {
                    meta.trailers.isNotEmpty()
                }
                val uriHandler = LocalUriHandler.current
                val inAppTrailerPlaybackEnabled = AppFeaturePolicy.trailerPlaybackMode == TrailerPlaybackMode.IN_APP
                val trailerScope = rememberCoroutineScope()
                var selectedTrailer by remember(meta.id) { mutableStateOf<MetaTrailer?>(null) }
                var trailerPlaybackSource by remember(meta.id) { mutableStateOf<TrailerPlaybackSource?>(null) }
                var trailerLoading by remember(meta.id) { mutableStateOf(false) }
                var trailerErrorMessage by remember(meta.id) { mutableStateOf<String?>(null) }
                var trailerRequestToken by remember(meta.id) { mutableIntStateOf(0) }
                var isLeavingDetails by remember(meta.id) { mutableStateOf(false) }
                val heroTrailerCandidate = remember(meta.trailers) {
                    selectHeroTrailer(
                        meta.trailers.filter { AppFeaturePolicy.youTubeTrailerPlaybackEnabled || it.url != null },
                    )
                }
                val heroTrailerPlaybackEnabled = AppFeaturePolicy.heroTrailerPlaybackSupported &&
                    inAppTrailerPlaybackEnabled &&
                    metaScreenSettingsUiState.heroTrailerPlayback
                var heroTrailerPlaybackSource by remember(meta.id, heroTrailerCandidate?.id) { mutableStateOf<TrailerPlaybackSource?>(null) }
                var heroTrailerReady by remember(meta.id, heroTrailerCandidate?.id) { mutableStateOf(false) }
                var heroTrailerFinished by remember(meta.id, heroTrailerCandidate?.id) { mutableStateOf(false) }
                val heroTrailerMuted by HeroTrailerAudioState.muted.collectAsStateWithLifecycle()
                LaunchedEffect(
                    heroTrailerPlaybackEnabled,
                    heroTrailerCandidate?.id,
                    heroTrailerCandidate?.key,
                    deferredMetaWorkAllowed,
                ) {
                    heroTrailerPlaybackSource = null
                    heroTrailerReady = false
                    heroTrailerFinished = false
                    if (!deferredMetaWorkAllowed || !heroTrailerPlaybackEnabled || heroTrailerCandidate == null) {
                        return@LaunchedEffect
                    }
                    val resolvedSource = heroTrailerCandidate.url?.let { url ->
                        TrailerPlaybackSource(videoUrl = url)
                    } ?: runCatching {
                        TrailerPlaybackResolver.resolveFromYouTubeUrl(heroTrailerCandidate.youtubePlaybackUrl())
                    }.getOrNull()
                    if (resolvedSource == null) {
                        heroTrailerFinished = true
                    } else {
                        heroTrailerPlaybackSource = resolvedSource
                    }
                }
                val onBackFromDetails: () -> Unit = {
                    isLeavingDetails = true
                    heroTrailerReady = false
                    heroTrailerFinished = true
                    onBack()
                }
                val resolveTrailer: (MetaTrailer) -> Unit = remember(meta.id, inAppTrailerPlaybackEnabled, uriHandler) {
                    { trailer ->
                        val youtubeUrl = trailer.youtubePlaybackUrl()
                        if (!inAppTrailerPlaybackEnabled || (trailer.url == null && !AppFeaturePolicy.youTubeTrailerPlaybackEnabled)) {
                            runCatching { uriHandler.openUri(youtubeUrl) }
                        } else if (trailer.url != null) {
                            selectedTrailer = trailer
                            trailerPlaybackSource = TrailerPlaybackSource(videoUrl = trailer.url)
                            trailerErrorMessage = null
                            trailerLoading = false
                            trailerRequestToken += 1
                        } else {
                            selectedTrailer = trailer
                            trailerPlaybackSource = null
                            trailerErrorMessage = null
                            trailerLoading = true
                            trailerRequestToken += 1
                            val currentRequestToken = trailerRequestToken
                            trailerScope.launch {
                                val resolvedSource = runCatching {
                                    TrailerPlaybackResolver.resolveFromYouTubeUrl(youtubeUrl)
                                }.getOrNull()
                                if (currentRequestToken != trailerRequestToken) {
                                    return@launch
                                }
                                trailerPlaybackSource = resolvedSource
                                trailerErrorMessage = if (resolvedSource == null) {
                                    getString(Res.string.trailer_no_playable_stream)
                                } else {
                                    null
                                }
                                trailerLoading = false
                            }
                        }
                    }
                }
                val primaryVideoId = seriesStreamVideoId ?: seriesAction?.videoId ?: meta.id
                val shufflePoolEmpty = shuffleSettings.enabled && seriesAction == null
                val isPrimaryPlayEnabled = shufflePoolEmpty || playbackAvailability.canPlay(
                    type = meta.type,
                    videoId = primaryVideoId,
                    parentMetaId = meta.id,
                    seasonNumber = seriesAction?.seasonNumber,
                    episodeNumber = seriesAction?.episodeNumber,
                )
                val playText = stringResource(Res.string.action_play)
                val resumeText = stringResource(Res.string.action_resume)
                val chooseEpisodesText = stringResource(Res.string.shuffle_change_selection)
                val watchAgainText = watchAgainLabel(seasonNumber = null, episodeNumber = null)
                val playButtonLabel = remember(
                    movieProgress,
                    seriesAction,
                    meta.type,
                    hasEpisodes,
                    playText,
                    resumeText,
                    shufflePoolEmpty,
                    chooseEpisodesText,
                    watchAgainText,
                    isWatched,
                ) {
                    when {
                        shufflePoolEmpty -> chooseEpisodesText
                        (meta.type == "series" || hasEpisodes) && seriesAction != null ->
                            seriesAction.label
                        meta.type != "series" && !hasEpisodes -> movieLikePlayLabel(
                            hasUnfinishedProgress = movieProgress != null,
                            isWatched = isWatched,
                            resumeLabel = resumeText,
                            watchAgainLabel = watchAgainText,
                            playLabel = playText,
                        )
                        else -> playText
                    }
                }
                val onPrimaryPlayClick: () -> Unit = {
                    when {
                        shufflePoolEmpty -> showShuffle = true
                        (meta.type == "series" || hasEpisodes) && seriesAction != null -> {
                            onPlay?.invoke(
                                meta.type,
                                seriesStreamVideoId ?: seriesAction.videoId,
                                meta.id,
                                meta.type,
                                meta.name,
                                meta.logo,
                                meta.poster,
                                meta.background,
                                seriesAction.seasonNumber,
                                seriesAction.episodeNumber,
                                seriesAction.episodeTitle,
                                seriesAction.episodeThumbnail,
                                seriesPauseDescription,
                                seriesAction.resumePositionMs,
                            )
                        }

                        else -> {
                            onPlay?.invoke(
                                meta.type,
                                meta.id,
                                meta.id,
                                meta.type,
                                meta.name,
                                meta.logo,
                                meta.poster,
                                meta.background,
                                null,
                                null,
                                null,
                                null,
                                meta.description,
                                movieProgress?.lastPositionMs,
                            )
                        }
                    }
                }
                val manualPlayHandler = onPlayManually
                val showManualPlayOption = manualPlayHandler != null && StreamAutoPlayPolicy.isEffectivelyEnabled(playerSettingsUiState)
                val onPrimaryPlayLongClick: (() -> Unit)? = manualPlayHandler
                    ?.takeIf { !shufflePoolEmpty && showManualPlayOption && playbackAvailability.canStream(meta.type, primaryVideoId) }
                    ?.let { manualPlay ->
                        {
                            when {
                                (meta.type == "series" || hasEpisodes) && seriesAction != null -> {
                                    manualPlay(
                                        meta.type,
                                        seriesStreamVideoId ?: seriesAction.videoId,
                                        meta.id,
                                        meta.type,
                                        meta.name,
                                        meta.logo,
                                        meta.poster,
                                        meta.background,
                                        seriesAction.seasonNumber,
                                        seriesAction.episodeNumber,
                                        seriesAction.episodeTitle,
                                        seriesAction.episodeThumbnail,
                                        seriesPauseDescription,
                                        seriesAction.resumePositionMs,
                                    )
                                }

                                else -> {
                                    manualPlay(
                                        meta.type,
                                        meta.id,
                                        meta.id,
                                        meta.type,
                                        meta.name,
                                        meta.logo,
                                        meta.poster,
                                        meta.background,
                                        null,
                                        null,
                                        null,
                                        null,
                                        meta.description,
                                        movieProgress?.lastPositionMs,
                                    )
                                }
                            }
                        }
                    }
                val onEpisodePlayClick: (MetaVideo) -> Unit = { video ->
                    val season = video.season
                    val episode = video.episode
                    val playbackVideoId = buildPlaybackVideoId(
                        parentMetaId = meta.id,
                        seasonNumber = season,
                        episodeNumber = episode,
                        fallbackVideoId = video.id,
                    )
                    val streamVideoId = video.id.takeIf { it.isNotBlank() } ?: playbackVideoId
                    val savedProgress = watchProgressUiState.progressForVideo(
                        videoId = streamVideoId,
                        parentMetaId = meta.id,
                        seasonNumber = season,
                        episodeNumber = episode,
                    )
                        ?.takeUnless { it.isCompleted }
                    onPlay?.invoke(
                        meta.type,
                        streamVideoId,
                        meta.id,
                        meta.type,
                        meta.name,
                        meta.logo,
                        meta.poster,
                        meta.background,
                        season,
                        episode,
                        video.title,
                        video.thumbnail,
                        video.overview,
                        savedProgress?.lastPositionMs,
                    )
                }
                val onEpisodeManualPlayClick: (MetaVideo) -> Unit = { video ->
                    val season = video.season
                    val episode = video.episode
                    val playbackVideoId = buildPlaybackVideoId(
                        parentMetaId = meta.id,
                        seasonNumber = season,
                        episodeNumber = episode,
                        fallbackVideoId = video.id,
                    )
                    val streamVideoId = video.id.takeIf { it.isNotBlank() } ?: playbackVideoId
                    val savedProgress = watchProgressUiState.progressForVideo(
                        videoId = streamVideoId,
                        parentMetaId = meta.id,
                        seasonNumber = season,
                        episodeNumber = episode,
                    )
                        ?.takeUnless { it.isCompleted }
                    onPlayManually?.invoke(
                        meta.type,
                        streamVideoId,
                        meta.id,
                        meta.type,
                        meta.name,
                        meta.logo,
                        meta.poster,
                        meta.background,
                        season,
                        episode,
                        video.title,
                        video.thumbnail,
                        video.overview,
                        savedProgress?.lastPositionMs,
                    )
                }
                if (showShuffle && showShuffleButton) {
                    EpisodeShuffleSheet(
                        meta = meta,
                        settings = shuffleSettings,
                        onSave = saveShuffle,
                        watchedKeys = watchedUiState.watchedKeys,
                        progressEntries = watchProgressUiState.entries,
                        blurUnwatchedEpisodes = metaScreenSettingsUiState.blurUnwatchedEpisodes,
                        onDismiss = { showShuffle = false },
                        onPlay = onEpisodePlayClick,
                        onPlayManually = onEpisodeManualPlayClick.takeIf { showManualPlayOption },
                        onStartFromBeginning = { video ->
                            onPlay?.invoke(meta.type, video.id, meta.id, meta.type, meta.name, meta.logo,
                                meta.poster, meta.background, video.season, video.episode, video.title,
                                video.thumbnail, video.overview, 0L)
                        },
                    )
                }
                val listState = rememberLazyListState()
                val heroStretchState = rememberHeroStretchState(listState)
                val density = LocalDensity.current
                val safeAreaTopPx = with(density) {
                    WindowInsets.statusBars
                        .asPaddingValues()
                        .calculateTopPadding()
                        .toPx()
                }
                val heroHeightPx = remember(meta.id) { mutableIntStateOf(0) }
                // Keep pixel-by-pixel list state reads out of this composition. Reading the
                // offset here would recompose every metadata section on every scroll frame.
                val detailScrollOffsetPx = remember(listState, heroHeightPx) {
                    {
                        if (listState.firstVisibleItemIndex == 0) {
                            listState.firstVisibleItemScrollOffset.toFloat()
                        } else {
                            heroHeightPx.intValue.toFloat() + listState.firstVisibleItemScrollOffset
                        }
                    }
                }
                val heroScrollOffset = remember(detailScrollOffsetPx) {
                    { detailScrollOffsetPx().toInt() }
                }
                val isHeroCollapsed = remember(listState, heroHeightPx, safeAreaTopPx) {
                    derivedStateOf {
                        val measuredHeroHeightPx = heroHeightPx.intValue
                        val thresholdPx = (measuredHeroHeightPx - safeAreaTopPx).coerceAtLeast(0f)
                        listState.firstVisibleItemIndex > 0 ||
                            (measuredHeroHeightPx > 0 && detailScrollOffsetPx() > thresholdPx)
                    }
                }
                val heroTrailerSourceUrl = heroTrailerPlaybackSource
                    ?.videoUrl
                    ?.takeIf { it.isNotBlank() && heroTrailerPlaybackEnabled && !heroTrailerFinished && !isLeavingDetails }
                val heroTrailerSourceAudioUrl = heroTrailerPlaybackSource
                    ?.audioUrl
                    ?.takeIf { heroTrailerSourceUrl != null && it.isNotBlank() }

                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val colorScheme = MaterialTheme.colorScheme
                    val useTabletLayout = minOf(maxWidth, maxHeight) >= 600.dp
                    val sectionSettings = if (useTabletLayout) {
                        metaScreenSettingsUiState.copy(
                            items = metaScreenSettingsUiState.items.filterNot { it.key in tabletHeroSectionKeys },
                        )
                    } else {
                        metaScreenSettingsUiState
                    }
                    val sectionGroups = configuredMetaSectionGroups(sectionSettings) { key ->
                        metaSectionHasContent(
                            key = key,
                            meta = meta,
                            hasProductionSection = hasProductionSection,
                            hasTrailersSection = hasTrailersSection,
                            hasEpisodes = hasEpisodes,
                            hasAdditionalInfoSection = hasAdditionalInfoSection,
                            hasCollectionSection = hasCollectionSection,
                            hasMoreLikeThisSection = hasMoreLikeThisSection,
                            shouldShowComments = shouldShowComments,
                            comments = comments,
                            isCommentsLoading = isCommentsLoading,
                            commentsError = commentsError,
                        )
                    }
                    val episodeSectionIndex = sectionGroups.indexOfFirst { group ->
                        group.sections.any { it.key == MetaScreenSectionKey.EPISODES }
                    }
                    val focusedItemIndex = if (focusedEpisode != null && episodeSectionIndex >= 0) {
                        // The hero occupies the first item. List-style episodes also have a season header.
                        val sectionIndex = episodeSectionIndex + 1
                        if (sectionSettings.episodeCardStyle == MetaEpisodeCardStyle.List) {
                            episodeListGroupedEpisodes[currentEpisodeListSeason]
                                ?.indexOf(focusedEpisode)
                                ?.takeIf { it >= 0 }
                                ?.let { sectionIndex + 1 + it }
                        } else {
                            sectionIndex
                        }
                    } else {
                        null
                    }
                    val screenTopInset = if (LocalUseNativeNavigation.current) {
                        platformPhysicalTopInset()
                    } else {
                        WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                    }
                    val detailHeaderInset = with(density) { (screenTopInset + 56.dp).roundToPx() }
                    val episodeFocusScroll = episodeFocus?.let {
                        rememberEpisodeFocusScroll(listState, it, focusedItemIndex, detailHeaderInset)
                    }
                    val screenHeight = maxHeight
                    val isTablet = useTabletLayout || maxWidth >= 720.dp
                    val contentHorizontalPadding = if (isTablet) 32.dp else 18.dp
                    val contentMaxWidth = detailTabletContentMaxWidth(maxWidth, isTablet)
                    val backdropUrl = meta.background ?: meta.poster
                    val backgroundMode = metaScreenSettingsUiState.backgroundMode
                    val cinematicBackground = backgroundMode == MetaScreenBackgroundMode.Cinematic &&
                        !backdropUrl.isNullOrBlank()
                    val cinematicBackdrop = rememberArtworkBackdrop(
                        imageUrl = backdropUrl.takeIf { cinematicBackground },
                        enabled = deferredMetaWorkAllowed,
                    )
                    val dominantColorEnabled = backgroundMode == MetaScreenBackgroundMode.DominantColor &&
                        deferredMetaWorkAllowed &&
                        !backdropUrl.isNullOrBlank()
                    var dominantBackdropPainter by remember(meta.id, backdropUrl) {
                        mutableStateOf<Painter?>(null)
                    }
                    var dominantBackdropImageBitmap by remember(meta.id, backdropUrl) {
                        mutableStateOf<ImageBitmap?>(null)
                    }
                    val dominantImageBitmapColorState = rememberDominantColorState(
                        defaultColor = colorScheme.background,
                        defaultOnColor = colorScheme.onBackground,
                    )
                    val dominantPainterColorState = rememberPainterDominantColorState(
                        defaultColor = colorScheme.background,
                        defaultOnColor = colorScheme.onBackground,
                    )
                    LaunchedEffect(dominantColorEnabled, dominantBackdropImageBitmap, dominantBackdropPainter) {
                        val imageBitmap = dominantBackdropImageBitmap
                        val painter = dominantBackdropPainter
                        if (dominantColorEnabled) {
                            when {
                                imageBitmap != null -> runCatching {
                                    dominantImageBitmapColorState.updateFrom(imageBitmap)
                                }
                                painter != null -> runCatching {
                                    dominantPainterColorState.updateFrom(painter)
                                }
                            }
                        }
                    }
                    val extractedDominantColor = if (dominantBackdropImageBitmap != null) {
                        dominantImageBitmapColorState.color
                    } else {
                        dominantPainterColorState.color
                    }
                    val dominantBackdropTargetColor = if (dominantColorEnabled) {
                        dominantBackdropBlendColor(extractedDominantColor, colorScheme.background)
                    } else {
                        colorScheme.background
                    }
                    val dominantBackdropColor by animateColorAsState(
                        targetValue = dominantBackdropTargetColor,
                        animationSpec = tween(
                            durationMillis = 320,
                            easing = LinearOutSlowInEasing,
                        ),
                        label = "detail_dominant_backdrop_color",
                    )
                    val heroGradientColor = dominantBackdropColor.takeIf { dominantColorEnabled }
                    val heroTrailerPlayWhenReady = {
                        heroTrailerSourceUrl != null &&
                            selectedTrailer == null &&
                            !isLeavingDetails &&
                            !isHeroCollapsed.value
                    }
                    val onBackdropLoaded: (Painter, ImageBitmap?) -> Unit = { painter, imageBitmap ->
                        dominantBackdropPainter = painter
                        dominantBackdropImageBitmap = imageBitmap
                    }
                    val onHeroTrailerReady: () -> Unit = {
                        if (!heroTrailerFinished) {
                            heroTrailerReady = true
                        }
                    }
                    val onHeroTrailerFinished: () -> Unit = {
                        heroTrailerReady = false
                        heroTrailerFinished = true
                    }
                    val isSectionEnabled = { key: MetaScreenSectionKey ->
                        metaScreenSettingsUiState.items.any { it.key == key && it.enabled }
                    }

                    Box(modifier = Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize().detailsContentReveal(metaScreenSettingsUiState.posterTransitionEnabled)) {
                            if (useTabletLayout) {
                                TabletDetailBackdrop(
                                    meta = meta,
                                    cinematic = cinematicBackground,
                                    backdropImage = cinematicBackdrop,
                                    scrollOffsetPx = detailScrollOffsetPx,
                                    heroHeightPx = { heroHeightPx.intValue },
                                    heroTrailerSourceUrl = heroTrailerSourceUrl,
                                    heroTrailerSourceAudioUrl = heroTrailerSourceAudioUrl,
                                    heroTrailerReady = heroTrailerReady,
                                    heroTrailerPlayWhenReady = heroTrailerPlayWhenReady,
                                    heroTrailerMuted = heroTrailerMuted,
                                    heroGradientColor = heroGradientColor,
                                    onBackdropLoaded = onBackdropLoaded,
                                    onHeroTrailerReady = onHeroTrailerReady,
                                    onHeroTrailerFinished = onHeroTrailerFinished,
                                )
                            } else when (backgroundMode) {
                                MetaScreenBackgroundMode.Normal -> Unit
                                MetaScreenBackgroundMode.Cinematic -> if (cinematicBackground) {
                                    ArtworkBackdrop(image = cinematicBackdrop)
                                }
                                MetaScreenBackgroundMode.DominantColor -> if (deferredMetaWorkAllowed) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(dominantBackdropColor),
                                    )
                                }
                            }
                            CompositionLocalProvider(LocalOnBackdrop provides backgroundMode.usesBackdropBackground) {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .then(episodeFocusScroll?.let { Modifier.nestedScroll(it) } ?: Modifier)
                                        .nestedScroll(heroStretchState.nestedScrollConnection)
                                        .zIndex(1f),
                                ) {
                                    item(key = "detail-hero") {
                                        if (useTabletLayout) {
                                            TabletDetailHero(
                                                meta = meta,
                                                showOverview = isSectionEnabled(MetaScreenSectionKey.OVERVIEW),
                                                showOverallRatings = metaScreenSettingsUiState.showOverallRatings,
                                                isMdbListActive = mdbListSettings.isActive,
                                                ratingOrder = mdbListSettings.ratingOrder,
                                                horizontalPadding = contentHorizontalPadding,
                                                heroTrailerSourceUrl = heroTrailerSourceUrl,
                                                heroTrailerReady = heroTrailerReady,
                                                heroTrailerMuted = heroTrailerMuted,
                                                onHeroTrailerMuteToggle = HeroTrailerAudioState::toggleMuted,
                                                onHeightChanged = { heroHeightPx.intValue = it },
                                                actions = if (isSectionEnabled(MetaScreenSectionKey.ACTIONS)) {
                                                    {
                                                        DetailActions(
                                                            playLabel = playButtonLabel,
                                                            playEnabled = isPrimaryPlayEnabled,
                                                            isSaved = isSaved,
                                                            isWatched = isWatched,
                                                            isTablet = true,
                                                            shuffleEnabled = shuffleSettings.enabled,
                                                            onPlayClick = onPrimaryPlayClick,
                                                            onPlayLongClick = if (showManualPlayOption) onPrimaryPlayLongClick else null,
                                                            onShuffleClick = onShuffleClick,
                                                            onWatchedClick = toggleWatched,
                                                            onSaveClick = toggleSaved,
                                                            onSaveLongClick = openLibraryListPicker,
                                                        )
                                                    }
                                                } else {
                                                    null
                                                },
                                            )
                                        } else {
                                            DetailHero(
                                                meta = meta,
                                                isTablet = isTablet,
                                                contentMaxWidth = contentMaxWidth,
                                                scrollOffset = heroScrollOffset,
                                                stretchPx = { heroStretchState.stretchPx },
                                                onHeightChanged = { heroHeightPx.intValue = it },
                                                heroTrailerSourceUrl = heroTrailerSourceUrl,
                                                heroTrailerSourceAudioUrl = heroTrailerSourceAudioUrl,
                                                heroTrailerReady = heroTrailerReady,
                                                heroTrailerPlayWhenReady = heroTrailerPlayWhenReady,
                                                heroTrailerMuted = heroTrailerMuted,
                                                heroGradientColor = heroGradientColor,
                                                cinematicBackground = cinematicBackground,
                                                onBackdropLoaded = onBackdropLoaded,
                                                onHeroTrailerMuteToggle = HeroTrailerAudioState::toggleMuted,
                                                onHeroTrailerReady = onHeroTrailerReady,
                                                onHeroTrailerEnded = onHeroTrailerFinished,
                                                onHeroTrailerError = onHeroTrailerFinished,
                                            )
                                        }
                                    }

                                    configuredMetaSectionItems(
                                        settings = sectionSettings,
                                        sectionGroups = sectionGroups,
                                        isMdbListActive = mdbListSettings.isActive,
                                        ratingOrder = mdbListSettings.ratingOrder,
                                        meta = meta,
                                        isTablet = isTablet,
                                        contentHorizontalPadding = contentHorizontalPadding,
                                        contentMaxWidth = if (isTablet && !useTabletLayout) contentMaxWidth else Dp.Unspecified,
                                        playButtonLabel = playButtonLabel,
                                        isPrimaryPlayEnabled = isPrimaryPlayEnabled,
                                        isSaved = isSaved,
                                        isWatched = isWatched,
                                        onPrimaryPlayClick = onPrimaryPlayClick,
                                        onShuffleClick = onShuffleClick,
                                        shuffleEnabled = shuffleSettings.enabled,
                                        onPrimaryPlayLongClick = onPrimaryPlayLongClick,
                                        onSaveClick = toggleSaved,
                                        onSaveLongClick = openLibraryListPicker,
                                        onWatchedClick = toggleWatched,
                                        showManualPlayOption = showManualPlayOption,
                                        preferredEpisodeSeasonNumber = seriesAction?.seasonNumber,
                                        preferredEpisodeNumber = seriesAction?.episodeNumber,
                                        rewatchedEpisodes = rewatchEpisodes,
                                        focusedEpisode = focusedEpisode,
                                        hasProductionSection = hasProductionSection,
                                        hasTrailersSection = hasTrailersSection,
                                        hasEpisodes = hasEpisodes,
                                        hasAdditionalInfoSection = hasAdditionalInfoSection,
                                        hasCollectionSection = hasCollectionSection,
                                        hasMoreLikeThisSection = hasMoreLikeThisSection,
                                        shouldShowComments = shouldShowComments,
                                        comments = comments,
                                        isCommentsLoading = isCommentsLoading,
                                        isCommentsLoadingMore = isCommentsLoadingMore,
                                        commentsCurrentPage = commentsCurrentPage,
                                        commentsPageCount = commentsPageCount,
                                        commentsError = commentsError,
                                        episodeImdbRatings = episodeImdbRatings,
                                        episodeListGroupedEpisodes = episodeListGroupedEpisodes,
                                        episodeListSeasons = episodeListSeasons,
                                        episodeListCurrentSeason = currentEpisodeListSeason,
                                        onEpisodeListSeasonSelect = { selectedEpisodeListSeason = it },
                                        onRetryComments = {
                                            detailsScope.launch {
                                                isCommentsLoading = true
                                                commentsError = null
                                                try {
                                                    val result = TraktCommentsRepository.getCommentsPage(meta, page = 1, forceRefresh = true)
                                                    comments = result.items
                                                    commentsCurrentPage = result.currentPage
                                                    commentsPageCount = result.pageCount
                                                } catch (e: Exception) {
                                                    commentsError = e.message ?: getString(Res.string.details_comments_load_failed)
                                                }
                                                isCommentsLoading = false
                                            }
                                        },
                                        onLoadMoreComments = {
                                            detailsScope.launch {
                                                isCommentsLoadingMore = true
                                                try {
                                                    val nextPage = commentsCurrentPage + 1
                                                    val result = TraktCommentsRepository.getCommentsPage(meta, page = nextPage)
                                                    val existingIds = comments.map { it.id }.toSet()
                                                    val newComments = result.items.filter { it.id !in existingIds }
                                                    comments = comments + newComments
                                                    commentsCurrentPage = result.currentPage
                                                    commentsPageCount = result.pageCount
                                                } catch (_: Exception) {
                                                    // The row asks again while more pages are left, so stop here.
                                                    commentsPageCount = commentsCurrentPage
                                                }
                                                isCommentsLoadingMore = false
                                            }
                                        },
                                        onCommentClick = { review -> selectedComment = review },
                                        onTrailerClick = resolveTrailer,
                                        progressByVideoId = progressByVideoId,
                                        watchedKeys = watchedUiState.watchedKeys,
                                        fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                                        blurUnwatchedEpisodes = metaScreenSettingsUiState.blurUnwatchedEpisodes,
                                        onEpisodeClick = onEpisodePlayClick,
                                        onEpisodeLongPress = { video ->
                                            selectedEpisodeZoomAnchor = PosterZoomAnchorHolder.consume()
                                            selectedEpisodeForActions = video
                                        },
                                        onSeasonLongPress = { season -> selectedSeasonForActions = season },
                                        onOpenMeta = onOpenMeta,
                                        onCastClick = onCastClick,
                                        onCompanyClick = onCompanyClick,
                                        sharedTransitionScope = sharedTransitionScope,
                                        animatedVisibilityScope = animatedVisibilityScope,
                                    )

                                    item(key = "detail-bottom-spacer") {
                                        Spacer(modifier = Modifier.height(nuvioSafeBottomPadding(32.dp)))
                                    }
                                }
                            }

                            if (!useTabletLayout && dominantColorEnabled && heroHeightPx.intValue > 0) {
                                val blendColor = dominantBackdropColor.takeIf { dominantColorEnabled }
                                    ?: colorScheme.background
                                Box(
                                    modifier = Modifier
                                        .zIndex(0.5f)
                                        .fillMaxWidth()
                                        .height(132.dp)
                                        .graphicsLayer {
                                            translationY = heroHeightPx.intValue.toFloat() - detailScrollOffsetPx()
                                        }
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(
                                                    blendColor.copy(alpha = 0.98f),
                                                    blendColor.copy(alpha = 0.84f),
                                                    blendColor.copy(alpha = 0.52f),
                                                    Color.Transparent,
                                                ),
                                            ),
                                        ),
                                )
                            }
                        }

                        DetailHeaderOverlay(
                            meta = meta,
                            isSaved = isSaved,
                            isHeroCollapsed = isHeroCollapsed,
                            backgroundColor = dominantBackdropColor.takeIf { dominantColorEnabled },
                            headerBackground = if (cinematicBackground) {
                                {
                                    CinematicHeaderBackdrop(
                                        image = cinematicBackdrop,
                                        screenHeight = screenHeight,
                                        alignment = if (useTabletLayout) {
                                            TabletArtworkBackdropAlignment
                                        } else {
                                            Alignment.Center
                                        },
                                    )
                                }
                            } else {
                                null
                            },
                            onBack = onBackFromDetails,
                            onToggleSaved = toggleSaved,
                        )

                        selectedEpisodeForActions
                            ?.takeIf { selectedEpisodeZoomAnchor == null }
                            ?.let { selectedEpisode ->
                            val isSelectedEpisodeWatched = remember(meta, selectedEpisode, watchedUiState.watchedKeys, progressByVideoId) {
                                isEpisodeWatchedForActions(
                                    meta = meta,
                                    episode = selectedEpisode,
                                    watchedKeys = watchedUiState.watchedKeys,
                                    progressByVideoId = progressByVideoId,
                                )
                            }
                            val previousEpisodes = remember(meta, selectedEpisode, todayIsoDate) {
                                meta.previousReleasedEpisodesBefore(
                                    target = selectedEpisode,
                                    todayIsoDate = todayIsoDate,
                                )
                            }
                            val seasonEpisodes = remember(meta, selectedEpisode, todayIsoDate) {
                                meta.releasedEpisodesForSeason(
                                    seasonNumber = selectedEpisode.season,
                                    todayIsoDate = todayIsoDate,
                                )
                            }
                            val arePreviousEpisodesWatched = remember(previousEpisodes, watchedUiState.watchedKeys, progressByVideoId) {
                                areEpisodesWatchedForActions(
                                    meta = meta,
                                    episodes = previousEpisodes,
                                    watchedKeys = watchedUiState.watchedKeys,
                                    progressByVideoId = progressByVideoId,
                                )
                            }
                            val isSeasonWatched = remember(seasonEpisodes, watchedUiState.watchedKeys, progressByVideoId) {
                                areEpisodesWatchedForActions(
                                    meta = meta,
                                    episodes = seasonEpisodes,
                                    watchedKeys = watchedUiState.watchedKeys,
                                    progressByVideoId = progressByVideoId,
                                )
                            }
                            val selectedEpisodeRewatches = rememberRewatchedEpisodes(meta.id)
                            val downloadedEpisodeItem = remember(downloadsUiState.items, downloadsUiState.localLibraryEnabled, meta.id, selectedEpisode) {
                                val allowLocal = downloadsUiState.localLibraryEnabled
                                downloadsUiState.items.firstOrNull { item ->
                                    item.status == DownloadStatus.Completed &&
                                        (allowLocal || !item.isLocalImport) &&
                                        (item.videoId == selectedEpisode.id ||
                                            (item.parentMetaId == meta.id &&
                                                item.seasonNumber == selectedEpisode.season &&
                                                item.episodeNumber == selectedEpisode.episode))
                                }
                            }
                            EpisodeWatchedActionSheet(
                                episode = selectedEpisode,
                                seasonLabel = selectedEpisode.season?.let {
                                    stringResource(Res.string.episodes_season, it)
                                } ?: stringResource(Res.string.episodes_specials),
                                isEpisodeWatched = isSelectedEpisodeWatched,
                                canMarkPreviousEpisodes = previousEpisodes.isNotEmpty(),
                                arePreviousEpisodesWatched = arePreviousEpisodesWatched,
                                isSeasonWatched = isSeasonWatched,
                                onDismiss = { selectedEpisodeForActions = null },
                                onToggleWatched = {
                                    WatchingActions.toggleEpisodeWatched(
                                        meta = meta,
                                        episode = selectedEpisode,
                                        isCurrentlyWatched = isSelectedEpisodeWatched,
                                    )
                                },
                                onTogglePreviousWatched = {
                                    WatchingActions.togglePreviousEpisodesWatched(
                                        meta = meta,
                                        episodes = previousEpisodes,
                                        areCurrentlyWatched = arePreviousEpisodesWatched,
                                    )
                                },
                                onToggleSeasonWatched = {
                                    WatchingActions.toggleSeasonWatched(
                                        meta = meta,
                                        episodes = seasonEpisodes,
                                        areCurrentlyWatched = isSeasonWatched,
                                    )
                                },
                                showPlayManually = showManualPlayOption && playbackAvailability.canStream(meta.type, selectedEpisode.id),
                                onPlayManually = {
                                    onEpisodeManualPlayClick(selectedEpisode)
                                },
                                ratingMedia = remember(meta, selectedEpisode) { meta.ratingReference(selectedEpisode) },
                                isEpisodeRewatched = selectedEpisodeRewatches.isRewatched(selectedEpisode),
                                hasActiveRewatch = selectedEpisodeRewatches.isNotEmpty(),
                                onMarkRewatched = { EpisodeRewatchActions.markRewatched(meta, selectedEpisode) },
                                onUnmarkRewatched = { EpisodeRewatchActions.unmarkRewatched(meta, selectedEpisode) },
                                onDeleteDownload = downloadedEpisodeItem?.let { item ->
                                    { pendingEpisodeDownloadDelete = item }
                                },
                            )
                        }

                        selectedSeasonForActions?.let { selectedSeason ->
                            val seasonLabel = selectedSeasonLabel(selectedSeason)
                            val seasonEpisodes = remember(meta, selectedSeason, todayIsoDate) {
                                meta.releasedEpisodesForSeason(
                                    seasonNumber = selectedSeason,
                                    todayIsoDate = todayIsoDate,
                                )
                            }
                            val previousSeasonEpisodes = remember(meta, selectedSeason, todayIsoDate) {
                                val normalizedSelectedSeason = selectedSeason.coerceAtLeast(0)
                                meta.releasedPlayableEpisodes(todayIsoDate)
                                    .filter { episode ->
                                        val season = episode.season?.coerceAtLeast(0) ?: 0
                                        season > 0 && season < normalizedSelectedSeason
                                    }
                            }
                            val isSeasonWatched = remember(seasonEpisodes, watchedUiState.watchedKeys, progressByVideoId) {
                                areEpisodesWatchedForActions(
                                    meta = meta,
                                    episodes = seasonEpisodes,
                                    watchedKeys = watchedUiState.watchedKeys,
                                    progressByVideoId = progressByVideoId,
                                )
                            }
                            val canMarkPreviousSeasons = remember(previousSeasonEpisodes, watchedUiState.watchedKeys, progressByVideoId) {
                                previousSeasonEpisodes.any { episode ->
                                    !isEpisodeWatchedForActions(
                                        meta = meta,
                                        episode = episode,
                                        watchedKeys = watchedUiState.watchedKeys,
                                        progressByVideoId = progressByVideoId,
                                    )
                                }
                            }
                            val downloadedSeasonCount = remember(downloadsUiState.items, downloadsUiState.localLibraryEnabled, meta.id, selectedSeason) {
                                val allowLocal = downloadsUiState.localLibraryEnabled
                                downloadsUiState.items.count { item ->
                                    item.status == DownloadStatus.Completed &&
                                        (allowLocal || !item.isLocalImport) &&
                                        item.parentMetaId == meta.id &&
                                        item.seasonNumber == selectedSeason
                                }
                            }
                            SeasonWatchedActionSheet(
                                seasonLabel = seasonLabel,
                                isSeasonWatched = isSeasonWatched,
                                canMarkPreviousSeasons = canMarkPreviousSeasons,
                                onDismiss = { selectedSeasonForActions = null },
                                onToggleSeasonWatched = {
                                    WatchingActions.toggleSeasonWatched(
                                        meta = meta,
                                        episodes = seasonEpisodes,
                                        areCurrentlyWatched = isSeasonWatched,
                                    )
                                },
                                onMarkPreviousSeasonsWatched = {
                                    WatchingActions.togglePreviousEpisodesWatched(
                                        meta = meta,
                                        episodes = previousSeasonEpisodes,
                                        areCurrentlyWatched = false,
                                    )
                                },
                                downloadedEpisodeCount = downloadedSeasonCount,
                                onDeleteSeasonDownloads = if (downloadedSeasonCount > 0) {
                                    { pendingSeasonDownloadDelete = selectedSeason to downloadedSeasonCount }
                                } else {
                                    null
                                },
                            )
                        }

                        pendingEpisodeDownloadDelete?.let { deleteItem ->
                            val epCode = if (deleteItem.seasonNumber != null && deleteItem.episodeNumber != null) {
                                "S${deleteItem.seasonNumber.toString().padStart(2, '0')}E${deleteItem.episodeNumber.toString().padStart(2, '0')}"
                            } else {
                                ""
                            }
                            val name = listOf(deleteItem.title, epCode).filter { it.isNotBlank() }.joinToString(" ")
                            com.nuvio.app.core.ui.NuvioStatusModal(
                                title = stringResource(Res.string.downloads_delete_title, name),
                                message = if (deleteItem.isLocalImport) {
                                    stringResource(Res.string.downloads_delete_local_message)
                                } else {
                                    stringResource(Res.string.action_delete_confirm_message)
                                },
                                isVisible = true,
                                destructive = true,
                                confirmText = stringResource(Res.string.action_delete),
                                dismissText = stringResource(Res.string.action_cancel),
                                onConfirm = {
                                    DownloadsRepository.cancelDownload(deleteItem.id)
                                    pendingEpisodeDownloadDelete = null
                                },
                                onDismiss = { pendingEpisodeDownloadDelete = null },
                            )
                        }

                        pendingSeasonDownloadDelete?.let { (seasonNumber, count) ->
                            val seasonLabel = selectedSeasonLabel(seasonNumber)
                            com.nuvio.app.core.ui.NuvioStatusModal(
                                title = stringResource(Res.string.downloads_delete_season_title, seasonLabel),
                                message = stringResource(Res.string.downloads_delete_season_message, count),
                                isVisible = true,
                                destructive = true,
                                confirmText = stringResource(Res.string.action_delete),
                                dismissText = stringResource(Res.string.action_cancel),
                                onConfirm = {
                                    val removed = DownloadsRepository.cancelDownloadsForSeason(meta.id, seasonNumber)
                                    pendingSeasonDownloadDelete = null
                                    if (removed > 0) {
                                        detailsScope.launch {
                                            com.nuvio.app.core.ui.NuvioToastController.show(
                                                getString(Res.string.downloads_delete_season_done, removed),
                                            )
                                        }
                                    }
                                },
                                onDismiss = { pendingSeasonDownloadDelete = null },
                            )
                        }

                        if (inAppTrailerPlaybackEnabled) {
                            TrailerPlayerPopup(
                                visible = selectedTrailer != null,
                                trailerTitle = selectedTrailer?.displayName ?: selectedTrailer?.name.orEmpty(),
                                trailerType = selectedTrailer?.type.orEmpty(),
                                contentTitle = meta.name,
                                playbackSource = trailerPlaybackSource,
                                isLoading = trailerLoading,
                                errorMessage = trailerErrorMessage,
                                onDismiss = {
                                    trailerRequestToken += 1
                                    trailerLoading = false
                                    trailerPlaybackSource = null
                                    trailerErrorMessage = null
                                    selectedTrailer = null
                                },
                                onRetry = selectedTrailer?.let { trailer ->
                                    { resolveTrailer(trailer) }
                                },
                            )
                        }

                        TrackingListPickerDialog(
                            visible = showLibraryListPicker,
                            preferredProviderId = libraryUiState.sourceMode.providerId,
                            title = meta.name,
                            tabs = pickerTabs,
                            membership = pickerMembership,
                            isPending = pickerPending,
                            errorMessage = pickerError,
                            onToggle = { listKey ->
                                pickerMembership = toggleTrackingLibraryMembership(
                                    tabs = pickerTabs,
                                    membership = pickerMembership,
                                    key = listKey,
                                )
                            },
                            onDismiss = {
                                if (!pickerPending) {
                                    showLibraryListPicker = false
                                }
                            },
                            onSave = {
                                detailsScope.launch {
                                    pickerPending = true
                                    pickerError = null
                                    val item = meta.toLibraryItem(savedAtEpochMs = 0L)
                                    val desiredMembership = pickerMembership.toMap()
                                    val applyMembership: suspend (Set<TrackingProviderId>) ->
                                        TrackingMembershipApplyResult = { confirmedProviders ->
                                        LibraryRepository.applyMembershipChanges(
                                            item = item,
                                            desiredMembership = desiredMembership,
                                            confirmedRemovalProviders = confirmedProviders,
                                        )
                                    }
                                    val completeMembershipUpdate: suspend (TrackingMembershipApplyResult) -> Unit = { result ->
                                        showTrackingMembershipRewriteFeedback(result)
                                        showLibraryListPicker = false
                                    }
                                    executeTrackingMembershipOperation(
                                        operation = { applyMembership(emptySet()) },
                                        onSuccess = { result ->
                                            if (result.requiresRemovalConfirmation) {
                                                pendingTrackingRemoval = PendingTrackingMembershipRemoval(
                                                    itemTitle = item.name,
                                                    confirmations = result.requiredRemovalConfirmations,
                                                    retry = applyMembership,
                                                    onApplied = completeMembershipUpdate,
                                                    onFailure = { error ->
                                                        pickerError = error.message
                                                            ?: trackingListsUpdateFailedMessage
                                                    },
                                                )
                                            } else {
                                                completeMembershipUpdate(result)
                                            }
                                        },
                                        onFailure = { error ->
                                            pickerError = error.message ?: trackingListsUpdateFailedMessage
                                        },
                                    )
                                    pickerPending = false
                                }
                            },
                        )

                        TrackingMembershipRemovalConfirmationHost(
                            pending = pendingTrackingRemoval,
                            onPendingChange = { pendingTrackingRemoval = it },
                        )

                        selectedComment?.let { comment ->
                            val commentIndex = comments.indexOfFirst { it.id == comment.id }.coerceAtLeast(0)
                            CommentDetailSheet(
                                comment = comment,
                                currentIndex = commentIndex,
                                totalCount = comments.size,
                                canGoBack = commentIndex > 0,
                                canGoForward = commentIndex < comments.size - 1,
                                onPrevious = {
                                    if (commentIndex > 0) {
                                        selectedComment = comments[commentIndex - 1]
                                    }
                                },
                                onNext = {
                                    val nextIndex = commentIndex + 1
                                    if (nextIndex < comments.size) {
                                        selectedComment = comments[nextIndex]
                                    }
                                    if (
                                        nextIndex >= comments.size - 3 &&
                                        commentsCurrentPage < commentsPageCount &&
                                        !isCommentsLoadingMore
                                    ) {
                                        detailsScope.launch {
                                            isCommentsLoadingMore = true
                                            try {
                                                val nextPage = commentsCurrentPage + 1
                                                val result = TraktCommentsRepository.getCommentsPage(meta, page = nextPage)
                                                val existingIds = comments.map { it.id }.toSet()
                                                val newComments = result.items.filter { it.id !in existingIds }
                                                comments = comments + newComments
                                                commentsCurrentPage = result.currentPage
                                                commentsPageCount = result.pageCount
                                            } catch (_: Exception) {
                                                commentsPageCount = commentsCurrentPage
                                            }
                                            isCommentsLoadingMore = false
                                        }
                                    }
                                },
                                onDismiss = { selectedComment = null },
                            )
                        }
                    }
                }
            }
        }

        if (displayedMeta == null) {
            NuvioBackButton(
                onClick = onBack,
                modifier = Modifier.padding(
                    start = 12.dp,
                    top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 8.dp,
                ),
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onBackground,
            )
        }
        }

        val meta = displayedMeta
        val selectedEpisode = selectedEpisodeForActions
        val zoomAnchor = selectedEpisodeZoomAnchor
        if (meta != null && selectedEpisode != null && zoomAnchor != null) {
            val todayIsoDate = CurrentDateProvider.todayIsoDate()
            val isSelectedEpisodeWatched = remember(meta, selectedEpisode, watchedUiState.watchedKeys, progressByVideoId) {
                isEpisodeWatchedForActions(
                    meta = meta,
                    episode = selectedEpisode,
                    watchedKeys = watchedUiState.watchedKeys,
                    progressByVideoId = progressByVideoId,
                )
            }
            val previousEpisodes = remember(meta, selectedEpisode, todayIsoDate) {
                meta.previousReleasedEpisodesBefore(
                    target = selectedEpisode,
                    todayIsoDate = todayIsoDate,
                )
            }
            val seasonEpisodes = remember(meta, selectedEpisode, todayIsoDate) {
                meta.releasedEpisodesForSeason(
                    seasonNumber = selectedEpisode.season,
                    todayIsoDate = todayIsoDate,
                )
            }
            val arePreviousEpisodesWatched = remember(previousEpisodes, watchedUiState.watchedKeys, progressByVideoId) {
                areEpisodesWatchedForActions(
                    meta = meta,
                    episodes = previousEpisodes,
                    watchedKeys = watchedUiState.watchedKeys,
                    progressByVideoId = progressByVideoId,
                )
            }
            val isSeasonWatched = remember(seasonEpisodes, watchedUiState.watchedKeys, progressByVideoId) {
                areEpisodesWatchedForActions(
                    meta = meta,
                    episodes = seasonEpisodes,
                    watchedKeys = watchedUiState.watchedKeys,
                    progressByVideoId = progressByVideoId,
                )
            }
            val seasonLabel = selectedEpisode.season?.let {
                stringResource(Res.string.episodes_season, it)
            } ?: stringResource(Res.string.episodes_specials)
            val episodeRating = remember(meta, selectedEpisode) {
                TrackingRatings.current(meta.ratingReference(selectedEpisode))
            }
            val zoomEpisodeRewatches = rememberRewatchedEpisodes(meta.id)
            val isSelectedEpisodeRewatched = zoomEpisodeRewatches.isRewatched(selectedEpisode)
            NuvioPosterZoomActionOverlay(
                imageUrl = zoomAnchor.imageUrl ?: selectedEpisode.thumbnail ?: meta.background ?: meta.poster,
                title = selectedEpisode.title,
                subtitle = localizedSeasonEpisodeCode(selectedEpisode.season, selectedEpisode.episode) ?: seasonLabel,
                isWatched = isSelectedEpisodeWatched,
                blurred = metaScreenSettingsUiState.blurUnwatchedEpisodes && !isSelectedEpisodeWatched,
                depthSurface = NuvioCardDepthSurface.EpisodeCards,
                anchor = zoomAnchor,
                actions = buildList {
                    if (isSelectedEpisodeWatched && zoomEpisodeRewatches.isNotEmpty()) {
                        add(
                            PosterZoomOverlayAction(
                                icon = Icons.Default.Refresh,
                                label = if (isSelectedEpisodeRewatched) {
                                    stringResource(Res.string.episode_mark_not_rewatched)
                                } else {
                                    stringResource(Res.string.episode_mark_rewatched)
                                },
                                onSelected = {
                                    if (isSelectedEpisodeRewatched) {
                                        EpisodeRewatchActions.unmarkRewatched(meta, selectedEpisode)
                                    } else {
                                        EpisodeRewatchActions.markRewatched(meta, selectedEpisode)
                                    }
                                },
                            ),
                        )
                    }
                    // A recorded rewatch owns the episode until it is removed: only the rewatch
                    // action shows, and the original watch can be cleared after the rewatch is gone.
                    if (!isSelectedEpisodeRewatched) {
                        add(
                            PosterZoomOverlayAction(
                                icon = Icons.Default.CheckCircle,
                                label = if (isSelectedEpisodeWatched) {
                                    stringResource(Res.string.episode_mark_unwatched)
                                } else {
                                    stringResource(Res.string.episode_mark_watched)
                                },
                                onSelected = {
                                    WatchingActions.toggleEpisodeWatched(
                                        meta = meta,
                                        episode = selectedEpisode,
                                        isCurrentlyWatched = isSelectedEpisodeWatched,
                                    )
                                },
                            ),
                        )
                    }
                    if (previousEpisodes.isNotEmpty()) {
                        add(
                            PosterZoomOverlayAction(
                                icon = Icons.Default.DoneAll,
                                label = if (arePreviousEpisodesWatched) {
                                    stringResource(Res.string.episode_mark_previous_unwatched)
                                } else {
                                    stringResource(Res.string.episode_mark_previous_watched)
                                },
                                onSelected = {
                                    WatchingActions.togglePreviousEpisodesWatched(
                                        meta = meta,
                                        episodes = previousEpisodes,
                                        areCurrentlyWatched = arePreviousEpisodesWatched,
                                    )
                                },
                            ),
                        )
                    }
                    add(
                        PosterZoomOverlayAction(
                            icon = Icons.Default.PlaylistAddCheckCircle,
                            label = if (isSeasonWatched) {
                                stringResource(Res.string.episode_mark_season_unwatched, seasonLabel)
                            } else {
                                stringResource(Res.string.episode_mark_season_watched, seasonLabel)
                            },
                            onSelected = {
                                WatchingActions.toggleSeasonWatched(
                                    meta = meta,
                                    episodes = seasonEpisodes,
                                    areCurrentlyWatched = isSeasonWatched,
                                )
                            },
                        ),
                    )
                    if (episodeRating.isAvailable) {
                        val rated = episodeRating.rating
                        add(
                            PosterZoomOverlayAction(
                                icon = if (rated != null) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                                label = if (rated != null) {
                                    stringResource(Res.string.rating_rated, formatRating(rated))
                                } else {
                                    stringResource(Res.string.rating_rate_episode)
                                },
                                onSelected = { episodeToRate = selectedEpisode },
                            ),
                        )
                    }
                    if (
                        onPlayManually != null &&
                        StreamAutoPlayPolicy.isEffectivelyEnabled(playerSettingsUiState) &&
                        playbackAvailability.canStream(meta.type, selectedEpisode.id)
                    ) {
                        add(
                            PosterZoomOverlayAction(
                                icon = Icons.Default.PlayArrow,
                                label = stringResource(Res.string.play_manually),
                                onSelected = {
                                    val playbackVideoId = buildPlaybackVideoId(
                                        parentMetaId = meta.id,
                                        seasonNumber = selectedEpisode.season,
                                        episodeNumber = selectedEpisode.episode,
                                        fallbackVideoId = selectedEpisode.id,
                                    )
                                    val streamVideoId = selectedEpisode.id.takeIf { it.isNotBlank() } ?: playbackVideoId
                                    val savedProgress = progressByVideoId[streamVideoId]
                                        ?.takeUnless { it.isCompleted }
                                    onPlayManually.invoke(
                                        meta.type,
                                        streamVideoId,
                                        meta.id,
                                        meta.type,
                                        meta.name,
                                        meta.logo,
                                        meta.poster,
                                        meta.background,
                                        selectedEpisode.season,
                                        selectedEpisode.episode,
                                        selectedEpisode.title,
                                        selectedEpisode.thumbnail,
                                        selectedEpisode.overview,
                                        savedProgress?.lastPositionMs,
                                    )
                                },
                            ),
                        )
                    }
                },
                hazeState = episodeOverlayHazeState,
                onDismissed = {
                    selectedEpisodeForActions = null
                    selectedEpisodeZoomAnchor = null
                },
            )
        }

        val ratedEpisode = episodeToRate
        if (meta != null && ratedEpisode != null) {
            val ratingMedia = remember(meta, ratedEpisode) { meta.ratingReference(ratedEpisode) }
            val ratingState by rememberRatingState(ratingMedia)
            RatingSheet(
                media = ratingMedia,
                title = localizedEpisodeTitle(ratedEpisode.title, ratedEpisode.episode) ?: ratedEpisode.title,
                subtitle = localizedSeasonEpisodeCode(ratedEpisode.season, ratedEpisode.episode),
                state = ratingState,
                onDismiss = { episodeToRate = null },
            )
        }
    }
}

private fun MetaDetails.isSeriesLikeForEpisodeRatings(): Boolean {
    val hasNumberedEpisodes = videos.any { it.season != null && it.episode != null }
    return hasNumberedEpisodes && type.isEpisodicType(includeAnime = false)
}

@Composable
private fun DetailHeaderOverlay(
    meta: MetaDetails,
    isSaved: Boolean,
    isHeroCollapsed: State<Boolean>,
    backgroundColor: Color?,
    headerBackground: (@Composable () -> Unit)?,
    onBack: () -> Unit,
    onToggleSaved: () -> Unit,
) {
    val headerTarget = if (isHeroCollapsed.value) 1f else 0f
    val headerProgress by animateFloatAsState(
        targetValue = headerTarget,
        animationSpec = tween(
            durationMillis = if (headerTarget > 0f) 150 else 100,
            easing = LinearOutSlowInEasing,
        ),
        label = "detail_floating_header_progress",
    )

    if (headerProgress <= 0.05f) {
        NuvioBackButton(
            onClick = onBack,
            modifier = Modifier
                .padding(LocalVerticalBarPadding.current)
                .padding(
                    start = 12.dp,
                    top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 8.dp,
                )
                .zIndex(2f),
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onBackground,
        )
    }

    if (verticalBarWidth() == 0.dp) {
        DetailFloatingHeader(
            meta = meta,
            isSaved = isSaved,
            progress = headerProgress,
            backgroundColor = backgroundColor,
            background = headerBackground,
            onBack = onBack,
            onToggleSaved = onToggleSaved,
            modifier = Modifier.zIndex(2f),
        )
    }
}

@Composable
private fun selectedSeasonLabel(season: Int): String =
    if (season == 0) {
        stringResource(Res.string.episodes_specials)
    } else {
        stringResource(Res.string.episodes_season, season)
    }

private fun isEpisodeWatchedForActions(
    meta: MetaDetails,
    episode: MetaVideo,
    watchedKeys: Set<String>,
    progressByVideoId: Map<String, WatchProgressEntry>,
): Boolean {
    val episodeVideoId = buildPlaybackVideoId(
        parentMetaId = meta.id,
        seasonNumber = episode.season,
        episodeNumber = episode.episode,
        fallbackVideoId = episode.id,
    )
    return progressByVideoId[episodeVideoId]?.isEffectivelyCompleted == true ||
        WatchingState.isEpisodeWatched(
            watchedKeys = watchedKeys,
            metaType = meta.type,
            metaId = meta.id,
            episode = episode,
        )
}

private fun areEpisodesWatchedForActions(
    meta: MetaDetails,
    episodes: Collection<MetaVideo>,
    watchedKeys: Set<String>,
    progressByVideoId: Map<String, WatchProgressEntry>,
): Boolean = episodes.isNotEmpty() && episodes.all { episode ->
    isEpisodeWatchedForActions(
        meta = meta,
        episode = episode,
        watchedKeys = watchedKeys,
        progressByVideoId = progressByVideoId,
    )
}

private fun extractImdbId(value: String?): String? =
    value
        ?.trim()
        ?.split(':', '/', '?', '&')
        ?.firstOrNull { part -> part.startsWith("tt", ignoreCase = true) }
        ?.takeIf { it.length > 2 }

private fun extractTmdbId(value: String?): Int? {
    val trimmed = value?.trim().orEmpty()
    if (trimmed.isBlank()) return null
    return trimmed
        .takeIf { it.startsWith("tmdb:", ignoreCase = true) }
        ?.substringAfter(':')
        ?.substringBefore(':')
        ?.substringBefore('/')
        ?.toIntOrNull()
}

private fun MetaDetails.toMetaPreview(): MetaPreview =
    MetaPreview(
        id = id,
        type = type,
        name = name,
        poster = poster,
        banner = background,
        logo = logo,
        description = description,
        releaseInfo = releaseInfo,
        imdbRating = imdbRating,
        genres = genres,
    )

@Composable
private fun rememberEpisodeFocusScroll(
    listState: LazyListState,
    episodeFocus: DetailEpisodeFocus,
    itemIndex: Int?,
    headerInset: Int,
): NestedScrollConnection {
    var didFocus by rememberSaveable(episodeFocus) { mutableStateOf(false) }
    var keepInView by remember(listState, episodeFocus) { mutableStateOf(!didFocus) }
    val scrollObserver = remember(listState, episodeFocus) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    keepInView = false
                }
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(listState, episodeFocus, itemIndex, headerInset, keepInView) {
        if (itemIndex == null || !keepInView) return@LaunchedEffect
        fun focusedOffset(): Int? =
            listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == itemIndex }?.offset

        listState.scrollToItem(itemIndex, scrollOffset = -headerInset)
        didFocus = true
        var positionedOffset = focusedOffset()
        // Section insertions and remeasurement can move the target before the user starts browsing.
        snapshotFlow { focusedOffset() }.collect { offset ->
            if (keepInView && offset != positionedOffset) {
                if (listState.isScrollInProgress) {
                    keepInView = false
                } else {
                    listState.scrollToItem(itemIndex, scrollOffset = -headerInset)
                    positionedOffset = focusedOffset()
                }
            }
        }
    }
    return scrollObserver
}

private data class DetailSectionGroup(val key: String, val sections: List<MetaScreenSectionItem>)

private fun configuredMetaSectionGroups(
    settings: MetaScreenSettingsUiState,
    sectionHasContent: (MetaScreenSectionKey) -> Boolean,
): List<DetailSectionGroup> = buildList {
    val enabledItems = settings.items.filter { it.enabled }
    val processedGroups = mutableSetOf<Int>()
    enabledItems.forEach { section ->
        val groupId = if (settings.tabLayout) section.tabGroupForRendering(settings.episodeCardStyle) else null
        if (groupId == null) {
            if (sectionHasContent(section.key)) {
                add(DetailSectionGroup("detail-section-${section.key.name}", listOf(section)))
            }
        } else if (processedGroups.add(groupId)) {
            val members = enabledItems.filter {
                it.tabGroupForRendering(settings.episodeCardStyle) == groupId && sectionHasContent(it.key)
            }
            if (members.isNotEmpty()) {
                add(DetailSectionGroup("detail-section-group-$groupId", members))
            }
        }
    }
}

private fun LazyListScope.configuredMetaSectionItems(
    settings: MetaScreenSettingsUiState,
    sectionGroups: List<DetailSectionGroup>,
    isMdbListActive: Boolean,
    ratingOrder: List<String>,
    meta: MetaDetails,
    isTablet: Boolean,
    contentHorizontalPadding: Dp,
    contentMaxWidth: Dp,
    playButtonLabel: String,
    isPrimaryPlayEnabled: Boolean,
    isSaved: Boolean,
    isWatched: Boolean,
    onPrimaryPlayClick: () -> Unit,
    onShuffleClick: (() -> Unit)?,
    shuffleEnabled: Boolean,
    onPrimaryPlayLongClick: (() -> Unit)?,
    onSaveClick: () -> Unit,
    onSaveLongClick: (() -> Unit)?,
    onWatchedClick: () -> Unit,
    showManualPlayOption: Boolean,
    preferredEpisodeSeasonNumber: Int?,
    preferredEpisodeNumber: Int?,
    focusedEpisode: MetaVideo?,
    hasProductionSection: Boolean,
    hasTrailersSection: Boolean,
    hasEpisodes: Boolean,
    hasAdditionalInfoSection: Boolean,
    hasCollectionSection: Boolean,
    hasMoreLikeThisSection: Boolean,
    shouldShowComments: Boolean,
    comments: List<TraktCommentReview>,
    isCommentsLoading: Boolean,
    isCommentsLoadingMore: Boolean,
    commentsCurrentPage: Int,
    commentsPageCount: Int,
    commentsError: String?,
    episodeImdbRatings: Map<Pair<Int, Int>, Double>,
    episodeListGroupedEpisodes: Map<Int, List<MetaVideo>>,
    episodeListSeasons: List<Int>,
    episodeListCurrentSeason: Int?,
    onEpisodeListSeasonSelect: (Int) -> Unit,
    onRetryComments: () -> Unit,
    onLoadMoreComments: () -> Unit,
    onCommentClick: (TraktCommentReview) -> Unit,
    onTrailerClick: (MetaTrailer) -> Unit,
    progressByVideoId: Map<String, WatchProgressEntry>,
    watchedKeys: Set<String>,
    fullyWatchedSeriesKeys: Set<String> = emptySet(),
    blurUnwatchedEpisodes: Boolean,
    rewatchedEpisodes: Set<Pair<Int, Int>> = emptySet(),
    onEpisodeClick: (MetaVideo) -> Unit,
    onEpisodeLongPress: (MetaVideo) -> Unit,
    onSeasonLongPress: (Int) -> Unit,
    onOpenMeta: ((MetaPreview) -> Unit)?,
    onCastClick: ((MetaPerson, String?) -> Unit)?,
    onCompanyClick: ((MetaCompany, String) -> Unit)?,
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: AnimatedVisibilityScope?,
) {
    fun addSectionItem(group: DetailSectionGroup) {
        item(key = group.key) {
            DetailSectionContainer(
                horizontalPadding = contentHorizontalPadding,
                contentMaxWidth = contentMaxWidth,
            ) {
                ConfiguredMetaSections(
                    settings = settings,
                    sections = group.sections,
                    isMdbListActive = isMdbListActive,
                    ratingOrder = ratingOrder,
                    meta = meta,
                    isTablet = isTablet,
                    horizontalScrollPadding = contentHorizontalPadding,
                    playButtonLabel = playButtonLabel,
                    isPrimaryPlayEnabled = isPrimaryPlayEnabled,
                    isSaved = isSaved,
                    isWatched = isWatched,
                    onPrimaryPlayClick = onPrimaryPlayClick,
                    onShuffleClick = onShuffleClick,
                    shuffleEnabled = shuffleEnabled,
                    onPrimaryPlayLongClick = onPrimaryPlayLongClick,
                    onSaveClick = onSaveClick,
                    onSaveLongClick = onSaveLongClick,
                    onWatchedClick = onWatchedClick,
                    showManualPlayOption = showManualPlayOption,
                    preferredEpisodeSeasonNumber = preferredEpisodeSeasonNumber,
                    preferredEpisodeNumber = preferredEpisodeNumber,
                    focusedEpisode = focusedEpisode,
                    hasProductionSection = hasProductionSection,
                    hasTrailersSection = hasTrailersSection,
                    hasEpisodes = hasEpisodes,
                    hasAdditionalInfoSection = hasAdditionalInfoSection,
                    hasCollectionSection = hasCollectionSection,
                    hasMoreLikeThisSection = hasMoreLikeThisSection,
                    shouldShowComments = shouldShowComments,
                    comments = comments,
                    isCommentsLoading = isCommentsLoading,
                    isCommentsLoadingMore = isCommentsLoadingMore,
                    commentsCurrentPage = commentsCurrentPage,
                    commentsPageCount = commentsPageCount,
                    commentsError = commentsError,
                    episodeImdbRatings = episodeImdbRatings,
                    onRetryComments = onRetryComments,
                    onLoadMoreComments = onLoadMoreComments,
                    onCommentClick = onCommentClick,
                    onTrailerClick = onTrailerClick,
                    progressByVideoId = progressByVideoId,
                    watchedKeys = watchedKeys,
                    fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                    blurUnwatchedEpisodes = blurUnwatchedEpisodes,
                    rewatchedEpisodes = rewatchedEpisodes,
                    onEpisodeClick = onEpisodeClick,
                    onEpisodeLongPress = onEpisodeLongPress,
                    onSeasonLongPress = onSeasonLongPress,
                    onOpenMeta = onOpenMeta,
                    onCastClick = onCastClick,
                    onCompanyClick = onCompanyClick,
                    sharedTransitionScope = sharedTransitionScope,
                    animatedVisibilityScope = animatedVisibilityScope,
                )
            }
        }
    }

    fun addLazyEpisodeListItems(key: String) {
        val currentSeason = episodeListCurrentSeason ?: return
        val episodes = episodeListGroupedEpisodes[currentSeason].orEmpty()
        if (episodes.isEmpty()) return

        item(
            key = "$key-header",
            contentType = "detail-episode-header",
        ) {
            DetailSectionContainer(
                horizontalPadding = contentHorizontalPadding,
                contentMaxWidth = contentMaxWidth,
                bottomPadding = 12.dp,
            ) {
                DetailSeriesListHeader(
                    meta = meta,
                    groupedEpisodes = episodeListGroupedEpisodes,
                    seasons = episodeListSeasons,
                    currentSeason = currentSeason,
                    horizontalScrollPadding = contentHorizontalPadding,
                    onSeasonSelect = onEpisodeListSeasonSelect,
                    onSeasonLongPress = onSeasonLongPress,
                )
            }
        }
        itemsIndexed(
            items = episodes,
            key = { index, episode ->
                "$key-episode-$currentSeason-${episode.episode}-${episode.id}-$index"
            },
            contentType = { _, _ -> "detail-episode" },
        ) { index, episode ->
            DetailSectionContainer(
                horizontalPadding = contentHorizontalPadding,
                contentMaxWidth = contentMaxWidth,
                bottomPadding = if (index == episodes.lastIndex) 20.dp else 12.dp,
            ) {
                DetailSeriesListEpisode(
                    meta = meta,
                    episode = episode,
                    progressByVideoId = progressByVideoId,
                    watchedKeys = watchedKeys,
                    episodeRatings = episodeImdbRatings,
                    episodeRatingsVisibility = settings.episodeRatingsVisibility,
                    blurUnwatchedEpisodes = blurUnwatchedEpisodes,
                    rewatchedEpisodes = rewatchedEpisodes,
                    onEpisodeClick = onEpisodeClick,
                    onEpisodeLongPress = onEpisodeLongPress,
                )
            }
        }
    }

    sectionGroups.forEach { group ->
        if (settings.episodeCardStyle == MetaEpisodeCardStyle.List &&
            group.sections.singleOrNull()?.key == MetaScreenSectionKey.EPISODES
        ) {
            addLazyEpisodeListItems(group.key)
        } else {
            addSectionItem(group)
        }
    }
}

@Composable
private fun DetailSectionContainer(
    horizontalPadding: Dp,
    contentMaxWidth: Dp,
    bottomPadding: Dp = 20.dp,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding)
            .padding(bottom = bottomPadding),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (contentMaxWidth == Dp.Unspecified) {
                        Modifier
                    } else {
                        Modifier.widthIn(max = contentMaxWidth)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalVerticalBarPadding provides PaddingValues(), content)
        }
    }
}

private fun metaSectionHasContent(
    key: MetaScreenSectionKey,
    meta: MetaDetails,
    hasProductionSection: Boolean,
    hasTrailersSection: Boolean,
    hasEpisodes: Boolean,
    hasAdditionalInfoSection: Boolean,
    hasCollectionSection: Boolean,
    hasMoreLikeThisSection: Boolean,
    shouldShowComments: Boolean,
    comments: List<TraktCommentReview>,
    isCommentsLoading: Boolean,
    commentsError: String?,
): Boolean =
    when (key) {
        MetaScreenSectionKey.ACTIONS -> true
        MetaScreenSectionKey.OVERVIEW -> true
        MetaScreenSectionKey.PRODUCTION -> hasProductionSection
        MetaScreenSectionKey.CAST -> meta.cast.isNotEmpty()
        MetaScreenSectionKey.COMMENTS -> shouldShowComments && (isCommentsLoading || comments.isNotEmpty() || !commentsError.isNullOrBlank())
        MetaScreenSectionKey.TRAILERS -> hasTrailersSection
        MetaScreenSectionKey.EPISODES -> hasEpisodes
        MetaScreenSectionKey.DETAILS -> hasAdditionalInfoSection
        MetaScreenSectionKey.COLLECTION -> !hasEpisodes && hasCollectionSection
        MetaScreenSectionKey.MORE_LIKE_THIS -> hasMoreLikeThisSection
    }

@Composable
@OptIn(ExperimentalSharedTransitionApi::class)
private fun ConfiguredMetaSections(
    settings: MetaScreenSettingsUiState,
    sections: List<MetaScreenSectionItem>,
    isMdbListActive: Boolean,
    ratingOrder: List<String>,
    meta: MetaDetails,
    isTablet: Boolean,
    horizontalScrollPadding: Dp,
    playButtonLabel: String,
    isPrimaryPlayEnabled: Boolean,
    isSaved: Boolean,
    isWatched: Boolean,
    onPrimaryPlayClick: () -> Unit,
    onShuffleClick: (() -> Unit)?,
    shuffleEnabled: Boolean,
    onPrimaryPlayLongClick: (() -> Unit)?,
    onSaveClick: () -> Unit,
    onSaveLongClick: (() -> Unit)?,
    onWatchedClick: () -> Unit,
    showManualPlayOption: Boolean,
    preferredEpisodeSeasonNumber: Int?,
    preferredEpisodeNumber: Int?,
    focusedEpisode: MetaVideo?,
    hasProductionSection: Boolean,
    hasTrailersSection: Boolean,
    hasEpisodes: Boolean,
    hasAdditionalInfoSection: Boolean,
    hasCollectionSection: Boolean,
    hasMoreLikeThisSection: Boolean,
    shouldShowComments: Boolean,
    comments: List<TraktCommentReview>,
    isCommentsLoading: Boolean,
    isCommentsLoadingMore: Boolean,
    commentsCurrentPage: Int,
    commentsPageCount: Int,
    commentsError: String?,
    episodeImdbRatings: Map<Pair<Int, Int>, Double>,
    onRetryComments: () -> Unit,
    onLoadMoreComments: () -> Unit,
    onCommentClick: (TraktCommentReview) -> Unit,
    onTrailerClick: (MetaTrailer) -> Unit,
    progressByVideoId: Map<String, WatchProgressEntry>,
    watchedKeys: Set<String>,
    fullyWatchedSeriesKeys: Set<String> = emptySet(),
    blurUnwatchedEpisodes: Boolean,
    rewatchedEpisodes: Set<Pair<Int, Int>> = emptySet(),
    onEpisodeClick: (MetaVideo) -> Unit,
    onEpisodeLongPress: (MetaVideo) -> Unit,
    onSeasonLongPress: (Int) -> Unit,
    onOpenMeta: ((MetaPreview) -> Unit)?,
    onCastClick: ((MetaPerson, String?) -> Unit)?,
    onCompanyClick: ((MetaCompany, String) -> Unit)?,
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: AnimatedVisibilityScope?,
) {
    @Composable
    fun RenderSection(key: MetaScreenSectionKey, showHeader: Boolean = true) {
        when (key) {
            MetaScreenSectionKey.ACTIONS -> {
                DetailActions(
                    playLabel = playButtonLabel,
                    playEnabled = isPrimaryPlayEnabled,
                    isSaved = isSaved,
                    isWatched = isWatched,
                    isTablet = isTablet,
                    shuffleEnabled = shuffleEnabled,
                    onPlayClick = onPrimaryPlayClick,
                    onPlayLongClick = if (showManualPlayOption) onPrimaryPlayLongClick else null,
                    onShuffleClick = onShuffleClick,
                    onWatchedClick = onWatchedClick,
                    onSaveClick = onSaveClick,
                    onSaveLongClick = onSaveLongClick,
                )
            }
            MetaScreenSectionKey.OVERVIEW -> {
                DetailMetaInfo(
                    meta = meta,
                    showOverallRatings = settings.showOverallRatings,
                    isMdbListActive = isMdbListActive,
                    ratingOrder = ratingOrder,
                    horizontalScrollPadding = horizontalScrollPadding,
                )
            }
            MetaScreenSectionKey.PRODUCTION -> {
                if (hasProductionSection) {
                    DetailProductionSection(meta = meta, showHeader = showHeader, onCompanyClick = onCompanyClick)
                }
            }
            MetaScreenSectionKey.CAST -> {
                DetailCastSection(
                    cast = meta.cast,
                    showHeader = showHeader,
                    horizontalScrollPadding = horizontalScrollPadding,
                    onCastClick = onCastClick,
                    sharedTransitionScope = sharedTransitionScope,
                    animatedVisibilityScope = animatedVisibilityScope,
                )
            }
            MetaScreenSectionKey.COMMENTS -> {
                if (shouldShowComments && (isCommentsLoading || comments.isNotEmpty() || !commentsError.isNullOrBlank())) {
                    DetailCommentsSection(
                        comments = comments,
                        isLoading = isCommentsLoading,
                        isLoadingMore = isCommentsLoadingMore,
                        canLoadMore = commentsCurrentPage < commentsPageCount,
                        error = commentsError,
                        onRetry = onRetryComments,
                        onLoadMore = onLoadMoreComments,
                        onCommentClick = onCommentClick,
                        showHeader = showHeader,
                        horizontalScrollPadding = horizontalScrollPadding,
                    )
                }
            }
            MetaScreenSectionKey.TRAILERS -> {
                if (hasTrailersSection) {
                    DetailTrailersSection(
                        trailers = meta.trailers,
                        onTrailerClick = onTrailerClick,
                        showHeader = showHeader,
                        horizontalScrollPadding = horizontalScrollPadding,
                        fallbackThumbnail = meta.background ?: meta.poster,
                    )
                }
            }
            MetaScreenSectionKey.EPISODES -> {
                if (hasEpisodes) {
                    DetailSeriesContent(
                        meta = meta,
                        showHeader = showHeader,
                        horizontalScrollPadding = horizontalScrollPadding,
                        preferredSeasonNumber = preferredEpisodeSeasonNumber,
                        preferredEpisodeNumber = preferredEpisodeNumber,
                        focusedEpisode = focusedEpisode,
                        episodeCardStyle = settings.episodeCardStyle,
                        progressByVideoId = progressByVideoId,
                        watchedKeys = watchedKeys,
                        episodeRatings = episodeImdbRatings,
                        episodeRatingsVisibility = settings.episodeRatingsVisibility,
                        blurUnwatchedEpisodes = blurUnwatchedEpisodes,
                        rewatchedEpisodes = rewatchedEpisodes,
                        onEpisodeClick = onEpisodeClick,
                        onEpisodeLongPress = onEpisodeLongPress,
                        onSeasonLongPress = onSeasonLongPress,
                    )
                }
            }
            MetaScreenSectionKey.DETAILS -> {
                if (hasAdditionalInfoSection) {
                    DetailAdditionalInfoSection(meta = meta, showHeader = showHeader)
                }
            }
            MetaScreenSectionKey.COLLECTION -> {
                if (!hasEpisodes && hasCollectionSection) {
                    DetailPosterRailSection(
                        title = meta.collectionName.orEmpty(),
                        items = meta.collectionItems,
                        watchedKeys = watchedKeys,
                        fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                        showHeader = showHeader,
                        horizontalScrollPadding = horizontalScrollPadding,
                        onPosterClick = onOpenMeta,
                    )
                }
            }
            MetaScreenSectionKey.MORE_LIKE_THIS -> {
                if (hasMoreLikeThisSection) {
                    val sourceLabel = when (meta.moreLikeThisSource) {
                        MoreLikeThisSource.TMDB -> stringResource(Res.string.detail_more_like_this_powered_by_tmdb)
                        MoreLikeThisSource.TRAKT -> stringResource(Res.string.detail_more_like_this_powered_by_trakt)
                        MoreLikeThisSource.SIMKL -> stringResource(Res.string.detail_more_like_this_powered_by_simkl)
                        null -> null
                    }
                    DetailPosterRailSection(
                        title = stringResource(Res.string.details_more_like_this),
                        items = meta.moreLikeThis,
                        watchedKeys = watchedKeys,
                        fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                        showHeader = showHeader,
                        horizontalScrollPadding = horizontalScrollPadding,
                        sourceLabel = sourceLabel,
                        onPosterClick = onOpenMeta,
                    )
                }
            }
        }
    }

    if (sections.size == 1) {
        RenderSection(sections.single().key)
    } else {
        TabbedSectionGroup(
            tabs = sections.map { it.key to it.title },
            initialTab = MetaScreenSectionKey.EPISODES.takeIf { key ->
                focusedEpisode != null && sections.any { it.key == key }
            },
        ) { activeKey ->
            RenderSection(activeKey, showHeader = false)
        }
    }
}

@Composable
private fun TabbedSectionGroup(
    tabs: List<Pair<MetaScreenSectionKey, String>>,
    initialTab: MetaScreenSectionKey?,
    content: @Composable (MetaScreenSectionKey) -> Unit,
) {
    if (tabs.isEmpty()) return

    var selectedTab by rememberSaveable { mutableStateOf<String?>(null) }
    val activeTab = selectedTab ?: initialTab?.name
    val selectedIndex = tabs.indexOfFirst { it.first.name == activeTab }.coerceAtLeast(0)

    val headerColor = MaterialTheme.colorScheme.onBackground

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Tab row using the same style as DetailSectionTitle
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val titleSize = if (maxWidth >= 720.dp) 22.sp else 20.sp
            val headerStyle = MaterialTheme.typography.titleLarge.copy(
                fontSize = titleSize,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                tabs.forEachIndexed { index, (key, title) ->
                    if (index > 0) {
                        Text(
                            text = "|",
                            style = headerStyle,
                            color = headerColor.copy(alpha = 0.45f),
                            modifier = Modifier.padding(horizontal = 10.dp),
                        )
                    }

                    Text(
                        text = title,
                        style = headerStyle,
                        color = if (index == selectedIndex) {
                            headerColor
                        } else {
                            headerColor.copy(alpha = 0.55f)
                        },
                        maxLines = 1,
                        modifier = Modifier
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { selectedTab = key.name },
                    )
                }
            }
        }

        // Content with crossfade
        Crossfade(
            targetState = tabs[selectedIndex].first,
            animationSpec = tween(durationMillis = 200),
            label = "tabbedSectionCrossfade",
        ) { activeKey ->
            content(activeKey)
        }
    }
}

private val tabletHeroSectionKeys = setOf(
    MetaScreenSectionKey.ACTIONS,
    MetaScreenSectionKey.OVERVIEW,
)

private fun detailTabletContentMaxWidth(maxWidth: Dp, isTablet: Boolean): Dp =
    if (!isTablet) {
        maxWidth
    } else {
        (maxWidth * 0.6f).coerceIn(520.dp, 680.dp)
    }

private fun dominantBackdropBlendColor(dominantColor: Color, backgroundColor: Color): Color =
    backgroundColor.blendTowards(dominantColor, fraction = 0.42f)

private fun Color.blendTowards(target: Color, fraction: Float): Color {
    val clamped = fraction.coerceIn(0f, 1f)
    return Color(
        red = red + (target.red - red) * clamped,
        green = green + (target.green - green) * clamped,
        blue = blue + (target.blue - blue) * clamped,
        alpha = alpha + (target.alpha - alpha) * clamped,
    )
}
