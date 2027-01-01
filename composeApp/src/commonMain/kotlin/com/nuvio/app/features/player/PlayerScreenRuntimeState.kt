package com.nuvio.app.features.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.addons.AddonPlayerAction
import com.nuvio.app.features.addons.AddonPlayerEventTarget
import com.nuvio.app.features.addons.AddonsUiState
import com.nuvio.app.features.autosync.AutoSyncOverride
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsUiState
import com.nuvio.app.features.details.MetaScreenSettingsUiState
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.p2p.P2pSettingsUiState
import com.nuvio.app.features.p2p.P2pStreamingState
import com.nuvio.app.features.player.skip.NextEpisodeInfo
import com.nuvio.app.features.player.skip.SkipInterval
import com.nuvio.app.features.streams.StreamsUiState
import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.watched.WatchedUiState
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.WatchProgressUiState
import kotlinx.coroutines.CoroutineScope
import com.nuvio.app.features.usenet.UsenetFallbackSession
import kotlinx.coroutines.Job
import kotlin.time.TimeMark

/**
 * Audio/subtitle selection captured right before the playback engine changes, together with the
 * engine expected to take over. Re-applied as soon as the new engine exposes its track list.
 */
internal data class PendingEngineSwitchTrackPreference(
    val sourceIdentity: String,
    val capturedController: PlayerEngineController?,
    val targetEngine: AndroidPlaybackEngine,
    val preference: PersistedPlayerTrackPreference,
    val hasAudioSelection: Boolean,
    val hasSubtitleSelection: Boolean,
    val audioApplied: Boolean = false,
    val subtitleApplied: Boolean = false,
)

internal class PlayerScreenRuntime(
    args: PlayerScreenArgs,
) {
    var args by mutableStateOf(args)

    val title: String get() = args.title
    val profileId: Int get() = args.profileId
    val sourceUrl: String get() = args.sourceUrl
    val sourceAudioUrl: String? get() = args.sourceAudioUrl
    val sourceHeaders: Map<String, String> get() = args.sourceHeaders
    val sourceResponseHeaders: Map<String, String> get() = args.sourceResponseHeaders
    val streamType: String? get() = args.streamType
    val providerName: String get() = args.providerName
    val streamTitle: String get() = args.streamTitle
    val streamSubtitle: String? get() = args.streamSubtitle
    val initialBingeGroup: String? get() = args.initialBingeGroup
    val pauseDescription: String? get() = args.pauseDescription
    val logo: String? get() = args.logo
    val poster: String? get() = args.poster
    val background: String? get() = args.background
    val seasonNumber: Int? get() = args.seasonNumber
    val episodeNumber: Int? get() = args.episodeNumber
    val episodeTitle: String? get() = args.episodeTitle
    val episodeThumbnail: String? get() = args.episodeThumbnail
    val contentType: String? get() = args.contentType
    val videoId: String? get() = args.videoId
    val parentMetaId: String get() = args.parentMetaId
    val parentMetaType: String get() = args.parentMetaType
    val providerAddonId: String? get() = args.providerAddonId
    val torrentInfoHash: String? get() = args.torrentInfoHash
    val torrentFileIdx: Int? get() = args.torrentFileIdx
    val torrentFilename: String? get() = args.torrentFilename
    val torrentTrackers: List<String> get() = args.torrentTrackers
    val initialPositionMs: Long get() = args.initialPositionMs
    val initialProgressFraction: Float? get() = args.initialProgressFraction
    var externalSubtitles by mutableStateOf(args.externalSubtitles)
    val isSeries: Boolean get() = parentMetaType == "series"

    lateinit var scope: CoroutineScope
    lateinit var hapticFeedback: HapticFeedback

    var playerSettingsUiState by mutableStateOf(PlayerSettingsUiState())
    var p2pSettingsUiState by mutableStateOf(P2pSettingsUiState())
    var p2pStreamingState by mutableStateOf<P2pStreamingState>(P2pStreamingState.Idle)
    var metaScreenSettingsUiState: MetaScreenSettingsUiState = MetaScreenSettingsUiState()
    var watchedUiState: WatchedUiState = WatchedUiState()
    var watchProgressUiState: WatchProgressUiState = WatchProgressUiState()
    var sourceStreamsState by mutableStateOf(StreamsUiState())
    var episodeStreamsRepoState by mutableStateOf(StreamsUiState())
    var metaUiState: MetaDetailsUiState = MetaDetailsUiState()
    var addonsUiState by mutableStateOf(AddonsUiState())
    var addonSubtitles by mutableStateOf<List<AddonSubtitle>>(emptyList())
    var isLoadingAddonSubtitles by mutableStateOf(false)

    var horizontalSafePadding: Dp = 0.dp
    var metrics: PlayerLayoutMetrics = PlayerLayoutMetrics.fromWidth(0.dp)
    var sliderEdgePadding: Dp = 0.dp
    var overlayBottomPadding: Dp = 0.dp
    var sideGestureSystemEdgeExclusionPx: Float = 0f
    var horizontalSeekSystemEdgeExclusionPx: Float = 0f
    var resizeModeFitLabel: String = ""
    var resizeModeFillLabel: String = ""
    var resizeModeZoomLabel: String = ""
    var downloadedLabel: String = ""
    var airsPrefix: String = ""
    var tbaLabel: String = ""
    var genericUnknownLabel: String = ""
    var parentalGuideLabels: ParentalGuideLabels = ParentalGuideLabels("", "", "", "", "", "", "", "")

    var gestureController: PlayerGestureController? = null

    var controlsActivityTick by mutableStateOf(0)
    var controlsVisible by mutableStateOf(false)
    var showRemainingTime by mutableStateOf(false)
    var playerControlsLocked by mutableStateOf(false)
    var activeSourceUrl by mutableStateOf(sourceUrl)
    var activeSourceAudioUrl by mutableStateOf(sourceAudioUrl)
    var activeSourceHeaders by mutableStateOf(sanitizePlaybackHeaders(sourceHeaders))
    var activeSourceResponseHeaders by mutableStateOf(sanitizePlaybackResponseHeaders(sourceResponseHeaders))
    var activeStreamType by mutableStateOf(streamType)
    var activeTorrentInfoHash by mutableStateOf(torrentInfoHash)
    var activeTorrentFileIdx by mutableStateOf(torrentFileIdx)
    var activeTorrentFilename by mutableStateOf(torrentFilename)
    var activeSourceFilename by mutableStateOf(args.sourceFilename ?: torrentFilename)
    var activeTorrentTrackers by mutableStateOf(torrentTrackers)
    var p2pResolvedSourceUrl by mutableStateOf<String?>(null)
    var activeSourceIdentityKey by mutableStateOf(
        torrentInfoHash?.trim()?.lowercase()?.takeIf { it.isNotBlank() }?.let { hash ->
            "torrent:$hash:${torrentFileIdx ?: -1}"
        } ?: sourceUrl.trim().takeIf { it.isNotBlank() }?.let { url -> "url:$url" },
    )
    var activeStreamTitle by mutableStateOf(streamTitle)
    var activeStreamSubtitle by mutableStateOf(streamSubtitle)
    // behaviorHints filename (or URL basename) for the auto engine resolver's HDR/DV detection.
    var activeStreamFilename by mutableStateOf(sourceFilenameFromUrl(sourceUrl))
    var activeProviderName by mutableStateOf(providerName)
    var activeProviderAddonId by mutableStateOf(providerAddonId)
    var activeStream by mutableStateOf(args.stream)
    var currentStreamBingeGroup by mutableStateOf(initialBingeGroup)
    var currentStreamFilename by mutableStateOf(args.stream?.behaviorHints?.filename)
    var currentStreamInfoHash by mutableStateOf(args.stream?.infoHash)
    var activeSeasonNumber by mutableStateOf(seasonNumber)
    var activeEpisodeNumber by mutableStateOf(episodeNumber)
    var activeEpisodeTitle by mutableStateOf(episodeTitle)
    var activeEpisodeThumbnail by mutableStateOf(episodeThumbnail)
    var activePauseDescription by mutableStateOf(pauseDescription)
    var activeVideoId by mutableStateOf(videoId)
    var activeSubtitleExtras by mutableStateOf(args.subtitleExtras)
    // A launch position made from a provider's runtime is replaced by the percentage it stands for,
    // which the first seek places on the stream's own duration.
    private val percentOnlyResumeFraction = WatchProgressRepository.progressForVideo(
        videoId = videoId ?: parentMetaId,
        parentMetaId = parentMetaId,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
    ).percentOnlyResumeFraction(initialPositionMs)
    var activeInitialPositionMs by mutableStateOf(
        if (percentOnlyResumeFraction != null) 0L else initialPositionMs,
    )
    var activeInitialProgressFraction by mutableStateOf(percentOnlyResumeFraction ?: initialProgressFraction)
    var shouldPlay by mutableStateOf(true)
    var resizeMode by mutableStateOf(playerSettingsUiState.resizeMode)
    var layoutSize by mutableStateOf(IntSize.Zero)
    var playbackSnapshot by mutableStateOf(PlayerPlaybackSnapshot())
    var playbackSnapshotKey by mutableStateOf<PlaybackKey?>(null)
    var playerController by mutableStateOf<PlayerEngineController?>(null)
    var playerControllerSourceUrl by mutableStateOf<String?>(null)
    var errorMessage by mutableStateOf<String?>(null)
    var isScrubbingTimeline by mutableStateOf(false)
    var scrubbingPositionMs by mutableStateOf<Long?>(null)
    var pausedOverlayVisible by mutableStateOf(false)
    var gestureFeedback by mutableStateOf<GestureFeedbackState?>(null)
    var liveGestureFeedback by mutableStateOf<GestureFeedbackState?>(null)
    var renderedGestureFeedback by mutableStateOf<GestureFeedbackState?>(null)
    var lockedOverlayVisible by mutableStateOf(false)
    var gestureMessageJob by mutableStateOf<Job?>(null)
    var accumulatedSeekResetJob by mutableStateOf<Job?>(null)
    var seekProgressSyncJob by mutableStateOf<Job?>(null)
    var accumulatedSeekState by mutableStateOf<PlayerAccumulatedSeekState?>(null)
    var initialLoadCompleted by mutableStateOf(false)
    var speedBoostRestoreSpeed by mutableStateOf<Float?>(null)
    var isHoldToSpeedGestureActive by mutableStateOf(false)
    var initialSeekApplied by mutableStateOf(
        initialPositionMs <= 0L && ((initialProgressFraction ?: 0f) <= 0f),
    )
    var lastProgressPersistEpochMs by mutableStateOf(0L)
    var previousIsPlaying by mutableStateOf(false)
    var hasRequestedScrobbleStartForCurrentItem by mutableStateOf(false)
    /** A start was sent for this item while the playback was already past the completion bar. */
    var hasSentStartAboveCompletionBarForCurrentItem by mutableStateOf(false)
    var scrobbleStartRequestGeneration by mutableStateOf(0L)
    var pendingSeekScrobbleRestart by mutableStateOf(false)
    var hasSentCompletionScrobbleForCurrentItem by mutableStateOf(false)
    /** A playback session was opened for this item, even if a pause has since closed it. */
    var hasOpenedScrobbleSessionForCurrentItem by mutableStateOf(false)
    var scrobblePlaybackId by mutableStateOf(0L)
    var scrobbleStartProgressPercent by mutableStateOf<Double?>(null)
    var currentTrackingMedia by mutableStateOf<TrackingMediaReference?>(null)
    var activeAddonPlayerEventTarget: AddonPlayerEventTarget? = null
    var lastAddonPlayerAction: AddonPlayerAction? = null

    var showSourcesPanel by mutableStateOf(false)
    var showEpisodesPanel by mutableStateOf(false)
    var showChaptersPanel by mutableStateOf(false)
    /** The file's chapters, sorted; empty when it has fewer than two. */
    var chapters by mutableStateOf<List<PlayerChapter>>(emptyList())
    /** The source whose chapters [chapters] holds, so a rebuffer does not read them again. */
    var chaptersLoadedForSourceUrl: String? = null
    var showSubmitIntroModal by mutableStateOf(false)
    var showSwitchEngineConfirm by mutableStateOf(false)
    var submitIntroSegmentType by mutableStateOf("intro")
    var submitIntroStartTimeStr by mutableStateOf("00:00")
    var submitIntroEndTimeStr by mutableStateOf("00:00")
    var episodeStreamsPanelState by mutableStateOf(EpisodeStreamsPanelState())
    var playerMetaVideos by mutableStateOf<List<MetaVideo>>(emptyList())
    var playerMeta by mutableStateOf<MetaDetails?>(null)
    var skipIntervals by mutableStateOf<List<SkipInterval>>(emptyList())
    /**
     * The credits marker of the current item, resolved even when the skip buttons are turned off.
     *
     * It answers a second question, where a playback really ends, so that the tracker does not have to
     * rely on a percentage alone. The repository caches what it finds, so with skipping on this is the
     * same answer the skip button asked for, not another request.
     */
    var contentEndIntervals by mutableStateOf<List<SkipInterval>>(emptyList())
    var chapterSkipIntervals: List<SkipInterval> = emptyList()
    var apiSkipIntervals: List<SkipInterval> = emptyList()
    var skipDetectionChapters: List<PlayerChapter> = emptyList()
    var skipChaptersComputedForDuration: Long = 0L
    val autoSkippedIntervals = mutableSetOf<SkipInterval>()
    var lastManualSkipSeekPositions by mutableStateOf<Pair<Long, Long>?>(null)
    var activeSkipInterval by mutableStateOf<SkipInterval?>(null)
    var skipIntervalDismissed by mutableStateOf(false)
    var parentalWarnings by mutableStateOf<List<ParentalWarning>>(emptyList())
    var showParentalGuide by mutableStateOf(false)
    var parentalGuideHasShown by mutableStateOf(false)
    var playbackStartedForParentalGuide by mutableStateOf(false)
    var nextEpisodeInfo by mutableStateOf<NextEpisodeInfo?>(null)
    var showNextEpisodeCard by mutableStateOf(false)
    var nextEpisodeCardDismissed by mutableStateOf(false)
    var nextEpisodeAutoPlaySearching by mutableStateOf(false)
    var nextEpisodeAutoPlaySourceName by mutableStateOf<String?>(null)
    var nextEpisodeAutoPlayCountdown by mutableStateOf<Int?>(null)
    var nextEpisodeAutoPlayJob by mutableStateOf<Job?>(null)
    var nextEpisodeAutoPlayAutomatic by mutableStateOf(false)
    var nextEpisodePreloadJob by mutableStateOf<Job?>(null)
    var nextEpisodePreloadTriggered by mutableStateOf(false)
    var consecutiveAutoPlayCount by mutableStateOf(0)
    var stillWatchingCountdown by mutableStateOf<Int?>(null)
    var stillWatchingJob by mutableStateOf<Job?>(null)
    var stillWatchingPlaybackPaused by mutableStateOf(false)
    var pendingP2pSwitch by mutableStateOf<PendingPlayerP2pSwitch?>(null)
    var credentialRefreshJob by mutableStateOf<Job?>(null)
    var credentialRefreshAttemptedSourceUrl by mutableStateOf<String?>(null)
    /** URL opened from the reuse-last-link cache; it is refreshed after a playback error even without a token. */
    var linkCacheSourceUrl: String? = args.sourceUrl.takeIf { args.sourceFromLinkCache && it.isNotBlank() }
    /** URL picked by auto source selection; only this source falls back to the next match on failure. */
    var autoSelectedSourceUrl: String? = args.sourceUrl.takeIf { args.sourceAutoSelected && it.isNotBlank() }
    var sourceFallbackAttempts = 0
    val sourceFallbackTriedKeys = mutableSetOf<String>()
    var sourceFallbackJob: Job? = null
    /** Automatic Usenet fallback of the release playing now, from the stream screen or a source switch. */
    var usenetFallbackSession: UsenetFallbackSession? = null
    var usenetFallbackJob: Job? = null

    var showAudioModal by mutableStateOf(false)
    var showSubtitleModal by mutableStateOf(false)
    var showVideoSettingsModal by mutableStateOf(false)
    var showStreamInfo by mutableStateOf(false)
    var showPartyPanel by mutableStateOf(false)
    var showPartyChat by mutableStateOf(false)
    val isPanelOpen: Boolean
        get() = showAudioModal || showSubtitleModal || showVideoSettingsModal || showStreamInfo ||
            showPartyPanel || showSourcesPanel || showEpisodesPanel || showSubmitIntroModal
    var partyBehind by mutableStateOf(false)
    var partyBehindMs by mutableStateOf<Long?>(null)
    var partyRateNudge: Float? = null
    var partyPreviousKey: String? = null
    var partyAppInBackground = false
    var playbackSnapshotMark: TimeMark? = null
    val reachedPosition = ReachedPlaybackPosition()
    var pendingSeekTarget: Pair<Long, TimeMark>? = null
    var streamMediaInfo by mutableStateOf(PlayerMediaInfo())
    var playbackEngineOverride by mutableStateOf<AndroidPlaybackEngine?>(null)
    var engineFailoverTriggered by mutableStateOf(false)
    var engineFailoverDisarmed by mutableStateOf(false)
    var engineFailoverSourceIdentity: String? = null
    var pendingEngineSwitchTrackPreference by mutableStateOf<PendingEngineSwitchTrackPreference?>(null)
    var audioTracks by mutableStateOf<List<AudioTrack>>(emptyList())
    var serverAudioTracks by mutableStateOf<List<AudioTrack>>(emptyList())
    var serverSubtitleTracks by mutableStateOf<List<SubtitleTrack>>(emptyList())
    var serverTrackSwitchJob by mutableStateOf<Job?>(null)
    var serverAudioPreferenceKey: String? = null
    var subtitleTracks by mutableStateOf<List<SubtitleTrack>>(emptyList())
    var selectedAudioIndex by mutableStateOf(-1)
    var selectedSubtitleIndex by mutableStateOf(-1)
    var selectedAddonSubtitleId by mutableStateOf<String?>(null)
    var useCustomSubtitles by mutableStateOf(false)
    var preferredAudioSelectionApplied by mutableStateOf(false)
    var appliedAudioPreferences: AppliedAudioPreferences? = null
    var preferredSubtitleSelectionApplied by mutableStateOf(false)
    var isUserExplicitAudioSelection by mutableStateOf(false)
    var isUserExplicitSubtitleSelection by mutableStateOf(false)
    var hasScannedTextTracksOnce by mutableStateOf(false)
    var autoFetchedAddonSubtitlesForKey by mutableStateOf<String?>(null)
    var trackPreferenceRestoreApplied by mutableStateOf(false)
    var subtitleDelayMs by mutableStateOf(0)
    var audioDelayParts by mutableStateOf(AudioDelayParts())
    val audioDelayMs: Int get() = audioDelayParts.totalMs
    /** Offset of the selected embedded subtitle, kept apart from the user's delay, which is saved per video. */
    var streamSubtitleOffsetMs by mutableStateOf(0)
    /** Output the audio delay is remembered for; null while that setting is off. */
    var audioOutputKey: String? = null
    var audioAmplificationDb by mutableStateOf(0)
    var centerMixLevelDb by mutableStateOf(0)
    var centerMixAvailable by mutableStateOf(false)
    var subtitleAutoSyncState by mutableStateOf(SubtitleAutoSyncUiState())
    var subtitleSyncPanel by mutableStateOf<SubtitleSyncPanelState?>(null)
    val autoSyncOverrides = mutableMapOf<String, AutoSyncOverride>()
    var subtitleBeforeToggleOff: SubtitleBeforeToggleOff? = null

    var lastSyncedSettingsResizeMode: PlayerResizeMode? = null
    var lastResetPlaybackIdentity: PlaybackKey? = null
    var lastResetSourcePlaybackIdentity: PlaybackKey? = null
    var lastAddonSubtitleSourceIdentity: PlaybackKey? = null
    var lastResetVideoIdentity: String? = null
}
