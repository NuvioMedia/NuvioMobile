package com.nuvio.app.features.player

import com.nuvio.app.features.addons.AddonEventDispatcher
import com.nuvio.app.features.addons.AddonPlayerAction
import com.nuvio.app.features.addons.AddonPlayerEventTarget
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.player.skip.ContentEndToleranceSeconds
import com.nuvio.app.features.player.skip.contentEndPercent
import com.nuvio.app.features.player.skip.contentEndWithTolerance
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.tracking.TRACKING_COMPLETION_BAR_PERCENT
import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.tracking.TrackingScrobbleCoordinator
import com.nuvio.app.features.tracking.TrackingScrobbleEvent
import com.nuvio.app.features.tracking.buildTrackingMediaReference
import com.nuvio.app.features.watchprogress.WatchProgressClock
import com.nuvio.app.features.watchprogress.WatchProgressPlaybackSession
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId
import com.nuvio.app.features.watching.domain.isShortPlaceholderDuration
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_engine_switching_automatic_message
import nuvio.composeapp.generated.resources.player_engine_switching_manual_message
import kotlin.math.abs
import kotlin.time.TimeSource

internal fun PlayerScreenRuntime.finishTimelineScrub(positionMs: Long) {
    lastManualSkipSeekPositions = playbackSnapshot.positionMs to positionMs
    isScrubbingTimeline = false
    scrubbingPositionMs = positionMs.takeIf { playbackSnapshot.isLoading }
}

internal fun PlayerScreenRuntime.updatePlaybackSnapshot(
    snapshot: PlayerPlaybackSnapshot,
    playbackKey: PlaybackKey = activePlaybackKey,
): Boolean {
    if (playbackKey != activePlaybackKey) return false
    val reported = if (partyRateNudge != null) snapshot.copy(playbackSpeed = partyBaseRate()) else snapshot
    val timed = if (reported.durationMs <= 0L && playbackSnapshotKey == playbackKey) {
        reported.copy(durationMs = playbackSnapshot.durationMs)
    } else {
        reported
    }
    if (playbackSnapshotKey != playbackKey) {
        val startMs = activeInitialPositionMs.coerceAtLeast(0L)
        reachedPosition.onLoad(startMs)
        // A reload of the same video keeps what this player saved, which may be behind the reload position.
        val videoId = playbackSession.videoId
        if (savedPosition?.first != videoId) savedPosition = videoId to startMs
    }
    playbackSnapshot = reachedPosition.resolve(timed)
    playbackSnapshotKey = playbackKey
    playbackSnapshotMark = TimeSource.Monotonic.markNow()
    val targetPositionMs = scrubbingPositionMs ?: return true
    if (!isScrubbingTimeline && (
            !snapshot.isLoading || snapshot.isEnded ||
                abs(snapshot.positionMs - targetPositionMs) <= 1_000L
            )
    ) {
        scrubbingPositionMs = null
    }
    return true
}

internal val PlayerScreenRuntime.activePlaybackIdentity: String
    get() = activeTorrentInfoHash
        ?.let { hash -> "torrent:$hash:${activeTorrentFileIdx ?: -1}" }
        ?: activeSourceUrl

internal val PlayerScreenRuntime.activePlaybackKey: PlaybackKey
    get() = PlaybackKey(
        sourceIdentity = activePlaybackIdentity,
        videoId = activeVideoId,
        seasonNumber = activeSeasonNumber,
        episodeNumber = activeEpisodeNumber,
        playbackEngine = playbackEngineOverride,
    )

internal val PlayerScreenRuntime.sourcePlaybackKey: PlaybackKey
    get() = PlaybackKey(
        sourceIdentity = activePlaybackIdentity,
        videoId = activeVideoId,
        seasonNumber = activeSeasonNumber,
        episodeNumber = activeEpisodeNumber,
    )

internal val PlayerScreenRuntime.playbackSession: WatchProgressPlaybackSession
    get() = WatchProgressPlaybackSession(
        profileId = profileId,
        contentType = contentType ?: parentMetaType,
        parentMetaId = parentMetaId,
        parentMetaType = parentMetaType,
        videoId = activeVideoId?.takeIf { it.isNotBlank() } ?: buildPlaybackVideoId(
            parentMetaId = parentMetaId,
            seasonNumber = activeSeasonNumber,
            episodeNumber = activeEpisodeNumber,
            fallbackVideoId = activeVideoId,
        ),
        title = title,
        logo = logo,
        poster = poster,
        background = background,
        seasonNumber = activeSeasonNumber,
        episodeNumber = activeEpisodeNumber,
        episodeTitle = activeEpisodeTitle,
        episodeThumbnail = activeEpisodeThumbnail,
        providerName = activeProviderName,
        providerAddonId = activeProviderAddonId,
        lastStreamTitle = activeStreamTitle,
        lastStreamSubtitle = activeStreamSubtitle,
        pauseDescription = activePauseDescription,
        lastSourceUrl = activeSourceUrl.takeUnless { ServerStreams.isServerSourceId(activeProviderAddonId) },
    )

/**
 * Position the current source has reached, or null while it is still opening. The initial seek alone
 * does not tell: Android marks it as applied before the video has loaded.
 */
internal fun PlayerScreenRuntime.reachedPositionMs(): Long? = playbackSnapshot.positionMs.takeIf {
    it > 0L && initialSeekApplied && playbackSnapshotKey == activePlaybackKey
}

/** Starts the next source or engine at [reachedPositionMs], or at the pending resume position if it is null. */
internal fun PlayerScreenRuntime.continueFrom(reachedPositionMs: Long?) {
    if (reachedPositionMs == null) return
    activeInitialPositionMs = reachedPositionMs
    activeInitialProgressFraction = null
}

internal fun PlayerScreenRuntime.currentLaunch(launch: PlayerLaunch): PlayerLaunch {
    val positionMs = reachedPositionMs()
    return launch.copy(
        sourceUrl = activeSourceUrl,
        sourceAudioUrl = activeSourceAudioUrl,
        sourceHeaders = activeSourceHeaders,
        sourceResponseHeaders = activeSourceResponseHeaders,
        externalSubtitles = externalSubtitles,
        streamType = activeStreamType,
        seasonNumber = activeSeasonNumber,
        episodeNumber = activeEpisodeNumber,
        episodeTitle = activeEpisodeTitle,
        episodeThumbnail = activeEpisodeThumbnail,
        streamTitle = activeStreamTitle,
        streamSubtitle = activeStreamSubtitle,
        bingeGroup = currentStreamBingeGroup,
        pauseDescription = activePauseDescription,
        providerName = activeProviderName,
        providerAddonId = activeProviderAddonId,
        videoId = activeVideoId,
        torrentInfoHash = activeTorrentInfoHash,
        torrentFileIdx = activeTorrentFileIdx,
        torrentFilename = activeTorrentFilename,
        torrentTrackers = activeTorrentTrackers,
        sourceFilename = activeSourceFilename,
        initialPositionMs = positionMs ?: activeInitialPositionMs,
        initialProgressFraction = activeInitialProgressFraction.takeIf { positionMs == null },
    )
}

/** How far a paused engine's position may move and still count as the saved one. */
private const val SAVED_POSITION_TOLERANCE_MS = 1_000L

private var lastIssuedScrobblePlaybackId = 0L

/**
 * A run id that a tracker can use to collapse the completions of one playback without touching a
 * later, separate viewing. The clock keeps it unique across player runtimes; the guard keeps two
 * runs started in the same millisecond apart.
 */
internal fun nextScrobblePlaybackId(): Long {
    val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
    lastIssuedScrobblePlaybackId =
        if (now > lastIssuedScrobblePlaybackId) now else lastIssuedScrobblePlaybackId + 1L
    return lastIssuedScrobblePlaybackId
}

internal fun PlayerScreenRuntime.resetIdentityStateIfNeeded() {
    val sourceIdentity = sourcePlaybackKey
    if (lastResetSourcePlaybackIdentity != sourceIdentity) {
        lastResetSourcePlaybackIdentity = sourceIdentity
        engineFailoverTriggered = false
        engineFailoverDisarmed = false
        engineFailoverSourceIdentity = null
        playbackEngineOverride = null
        autoFetchedAddonSubtitlesForKey = null
    }

    val identity = activePlaybackKey
    if (lastResetPlaybackIdentity != identity) {
        lastResetPlaybackIdentity = identity
        shouldPlay = true
        initialLoadCompleted = false
        speedBoostRestoreSpeed = null
        isHoldToSpeedGestureActive = false
        initialSeekApplied = activeInitialPositionMs <= 0L &&
            (activeInitialProgressFraction == null || activeInitialProgressFraction!! <= 0f)
        lastProgressPersistEpochMs = 0L
        previousIsPlaying = false
        pendingSeekScrobbleRestart = false
        trackPreferenceRestoreApplied = false
        preferredAudioSelectionApplied = false
        appliedAudioPreferences = null
        preferredSubtitleSelectionApplied = false
        isUserExplicitAudioSelection = false
        isUserExplicitSubtitleSelection = false
        hasScannedTextTracksOnce = false
    }

    val videoIdentity = "$identity:$activeVideoId:$activeSeasonNumber:$activeEpisodeNumber"
    if (lastResetVideoIdentity != videoIdentity) {
        lastResetVideoIdentity = videoIdentity
        hasRequestedScrobbleStartForCurrentItem = false
        hasSentStartAboveCompletionBarForCurrentItem = false
        scrobbleStartRequestGeneration = 0L
        pendingSeekScrobbleRestart = false
        hasSentCompletionScrobbleForCurrentItem = false
        hasOpenedScrobbleSessionForCurrentItem = false
        currentTrackingMedia = null
        scrobbleStartProgressPercent = null
        scrobblePlaybackId = nextScrobblePlaybackId()
    }
}

internal fun PlayerScreenRuntime.resetAddonSubtitlesIfSourceChanged() {
    val sourceIdentity = sourcePlaybackKey
    if (lastAddonSubtitleSourceIdentity == sourceIdentity) return
    lastAddonSubtitleSourceIdentity = sourceIdentity
    SubtitleRepository.clear()
    autoFetchedAddonSubtitlesForKey = null
}

/** The snapshot to save or to report as watched. [playbackSnapshot] is at a seek's target before it shows. */
internal val PlayerScreenRuntime.reachedSnapshot: PlayerPlaybackSnapshot
    get() = reachedPosition.reached(playbackSnapshot)

internal fun PlayerScreenRuntime.currentPlaybackProgressPercent(
    snapshot: PlayerPlaybackSnapshot = reachedSnapshot,
): Float {
    val duration = snapshot.durationMs.takeIf { it > 0L } ?: return 0f
    return ((snapshot.positionMs.toFloat() / duration.toFloat()) * 100f)
        .coerceIn(0f, 100f)
}

internal data class TrackingScrobbleItemInputs(
    val contentType: String,
    val parentMetaId: String,
    val videoId: String?,
    val title: String,
    val seasonNumber: Int?,
    val episodeNumber: Int?,
    val episodeTitle: String?,
)

internal fun PlayerScreenRuntime.snapshotTrackingScrobbleItemInputs(): TrackingScrobbleItemInputs {
    val inputs = TrackingScrobbleItemInputs(
        contentType = contentType ?: parentMetaType,
        parentMetaId = parentMetaId,
        videoId = activeVideoId,
        title = title,
        seasonNumber = activeSeasonNumber,
        episodeNumber = activeEpisodeNumber,
        episodeTitle = activeEpisodeTitle,
    )
    if (!ServerItemRef.isServerId(parentMetaId)) return inputs
    val imdbId = (metaUiState.meta ?: playerMeta)
        ?.takeIf { it.id == parentMetaId }
        ?.imdbId
        ?.takeIf { it.startsWith("tt") }
    return if (imdbId != null) inputs.copy(parentMetaId = imdbId, videoId = null) else inputs.copy(title = "")
}

private fun TrackingScrobbleItemInputs.buildMedia(): TrackingMediaReference =
    buildTrackingMediaReference(
        contentType = contentType,
        parentMetaId = parentMetaId,
        videoId = videoId,
        title = title,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
        episodeTitle = episodeTitle,
    )

internal fun PlayerScreenRuntime.currentTrackingMedia(): TrackingMediaReference =
    snapshotTrackingScrobbleItemInputs().buildMedia()

internal fun PlayerScreenRuntime.emitTrackingScrobbleStart() {
    if (isShortPlaceholderDuration(playbackSnapshot.durationMs)) return
    val currentProgress = currentPlaybackProgressPercent()
    /*
     * A playback that begins above the completion bar gets its start too, so the trackers that show
     * the user as watching can report it. That start opens nothing here, and Trakt skips it on its
     * own side, where a start and the stop that follows would record the same viewing twice.
     */
    if (currentProgress >= TRACKING_COMPLETION_BAR_PERCENT.toFloat()) {
        emitTrackingScrobbleStartAboveCompletionBar(currentProgress)
        return
    }
    // Under the bar again (a fresh playback, or one seeked back): the session below owns the item,
    // and a start already sent above the bar does not stand in its way.
    hasSentStartAboveCompletionBarForCurrentItem = false
    // The run has a session from here on, even if a pause later closes the one that is open.
    hasOpenedScrobbleSessionForCurrentItem = true
    scrobbleStartProgressPercent = currentProgress.toDouble()
    if (hasRequestedScrobbleStartForCurrentItem) return
    // A new session is a new viewing: the completion latch of the run that ended before this one
    // must not suppress this run's own end.
    if (hasSentCompletionScrobbleForCurrentItem) {
        scrobblePlaybackId = nextScrobblePlaybackId()
    }
    hasSentCompletionScrobbleForCurrentItem = false
    hasRequestedScrobbleStartForCurrentItem = true
    val requestGeneration = scrobbleStartRequestGeneration + 1L
    scrobbleStartRequestGeneration = requestGeneration

    scope.launch {
        if (isShortPlaceholderDuration(playbackSnapshot.durationMs)) return@launch
        val media = currentTrackingMedia()
        if (!media.hasResolvableIdentity) {
            hasRequestedScrobbleStartForCurrentItem = false
            return@launch
        }
        if (requestGeneration != scrobbleStartRequestGeneration || !hasRequestedScrobbleStartForCurrentItem) {
            return@launch
        }
        currentTrackingMedia = media
        TrackingScrobbleCoordinator.scrobble(
            profileId = profileId,
            action = TrackingScrobbleAction.START,
            event = TrackingScrobbleEvent(
                media = media,
                progressPercent = currentPlaybackProgressPercent().toDouble(),
                hasPlaybackSession = true,
                playbackId = scrobblePlaybackId,
            ),
        )
    }
}

/*
 * The start of a playback that begins above the completion bar.
 *
 * The trackers that keep a "watching now" state of their own want to hear about the playback whatever
 * position it starts from, so the start goes out here instead of being dropped. It opens nothing
 * locally: it never arms the pause and stop policy, which is what keeps every other event exactly as
 * it is for a playback that was already past the bar. The provider that cannot take such a start,
 * Trakt, skips it in its own scrobbler.
 *
 * One start per playback stretch: the pause that ends it clears the mark, so the resume after the
 * pause reports the watching state again, and a seek back under the bar hands the item to the path
 * above.
 */
private fun PlayerScreenRuntime.emitTrackingScrobbleStartAboveCompletionBar(progressPercent: Float) {
    if (!shouldSendStartAboveCompletionBar(hasSentStartAboveCompletionBarForCurrentItem, progressPercent)) {
        return
    }
    hasSentStartAboveCompletionBarForCurrentItem = true
    scrobbleStartProgressPercent = progressPercent.toDouble()
    // A new stretch of the playback has its own end, so a completion of the stretch before it does
    // not suppress this one. It still opens no session: the stop above the bar must not ask for a
    // rewatch for a viewing that was already past the bar when it began.
    hasSentCompletionScrobbleForCurrentItem = false
    val media = currentTrackingMedia()
    if (!media.hasResolvableIdentity) {
        hasSentStartAboveCompletionBarForCurrentItem = false
        return
    }
    currentTrackingMedia = media
    scope.launch {
        TrackingScrobbleCoordinator.scrobble(
            profileId = profileId,
            action = TrackingScrobbleAction.START,
            event = TrackingScrobbleEvent(
                media = media,
                progressPercent = progressPercent.toDouble(),
                sessionless = true,
                hasPlaybackSession = false,
                playbackId = scrobblePlaybackId,
            ),
        )
    }
}

internal fun PlayerScreenRuntime.emitTrackingScrobblePause(progressPercent: Float? = null) {
    emitTrackingScrobbleTerminal(
        action = TrackingScrobbleAction.PAUSE,
        progressPercent = progressPercent,
    )
}

internal fun PlayerScreenRuntime.emitTrackingScrobbleStop(progressPercent: Float? = null) {
    emitTrackingScrobbleTerminal(
        action = TrackingScrobbleAction.STOP,
        progressPercent = progressPercent,
    )
}

private fun PlayerScreenRuntime.emitTrackingScrobbleTerminal(
    action: TrackingScrobbleAction,
    progressPercent: Float?,
) {
    if (isShortPlaceholderDuration(playbackSnapshot.durationMs)) return
    val percent = progressPercent ?: currentPlaybackProgressPercent()
    // A pause stands on a session or on the start above the bar; a stop also stands on the bar itself,
    // which is where a viewing ends and its finish has to reach the trackers.
    val allowed = if (action == TrackingScrobbleAction.PAUSE) {
        shouldSendPauseScrobble(
            hasActiveScrobble = hasRequestedScrobbleStartForCurrentItem,
            progressPercent = percent,
            hasStartAboveCompletionBar = hasSentStartAboveCompletionBarForCurrentItem,
        )
    } else {
        shouldSendStopScrobble(
            hasActiveScrobble = hasRequestedScrobbleStartForCurrentItem,
            progressPercent = percent,
            hasStartAboveCompletionBar = hasSentStartAboveCompletionBarForCurrentItem,
        )
    }
    if (!allowed) {
        return
    }
    /*
     * A pause or a stop below the bar for a playback no session owns: the trackers that take such
     * reports hear where the user left it, and the ones that would read it as a finished watch never
     * see it. Above the bar the stop stays as it is for everyone, because there it is the finish of a
     * viewing and the trackers that record it have to hear about it.
     */
    val sessionless = if (action == TrackingScrobbleAction.STOP) {
        isSessionlessStop(
            hasOpenedSession = hasOpenedScrobbleSessionForCurrentItem,
            hasActiveScrobble = hasRequestedScrobbleStartForCurrentItem,
            hasStartAboveCompletionBar = hasSentStartAboveCompletionBarForCurrentItem,
            progressPercent = percent,
        )
    } else {
        !hasRequestedScrobbleStartForCurrentItem && hasSentStartAboveCompletionBarForCurrentItem
    }
    val mediaSnapshot = currentTrackingMedia
    val inputsSnapshot = snapshotTrackingScrobbleItemInputs()
    // IntroDB knows where the credits start, and a playback that reached them is over for the tracker
    // even when it stopped below the percentage the user set. Snapshot here, before the write leaves,
    // because the marker and the duration belong to this playback, not to the request.
    val contentEndPercent = currentContentEndPercent()
    val hasPlaybackSession = hasOpenedScrobbleSessionForCurrentItem
    val startProgressPercent = scrobbleStartProgressPercent
    val playbackId = scrobblePlaybackId
    scope.launch(NonCancellable) {
        val media = mediaSnapshot ?: inputsSnapshot.buildMedia()
        if (!media.hasResolvableIdentity) return@launch
        TrackingScrobbleCoordinator.scrobble(
            profileId = profileId,
            action = action,
            event = TrackingScrobbleEvent(
                media = media,
                progressPercent = percent.toDouble(),
                contentEndPercent = contentEndPercent,
                sessionless = sessionless,
                hasPlaybackSession = hasPlaybackSession,
                startProgressPercent = startProgressPercent,
                playbackId = playbackId,
            ),
        )
    }
    currentTrackingMedia = null
    hasRequestedScrobbleStartForCurrentItem = false
    // The pause that ends this stretch clears the mark, so the resume after the pause reports the
    // watching state again; the stop ends the item for good.
    hasSentStartAboveCompletionBarForCurrentItem = false
    pendingSeekScrobbleRestart = false
    scrobbleStartRequestGeneration += 1L
}

internal fun PlayerScreenRuntime.emitStopScrobbleForCurrentProgress() {
    if (isShortPlaceholderDuration(playbackSnapshot.durationMs)) return
    val progressPercent = currentPlaybackProgressPercent()
    if (
        !shouldSendStopScrobble(
            hasActiveScrobble = hasRequestedScrobbleStartForCurrentItem,
            hasStartAboveCompletionBar = hasSentStartAboveCompletionBarForCurrentItem,
            progressPercent = progressPercent,
        )
    ) {
        return
    }
    if (progressPercent < TRACKING_COMPLETION_BAR_PERCENT.toFloat()) {
        emitTrackingScrobbleStop(progressPercent)
        return
    }

    if (!hasSentCompletionScrobbleForCurrentItem) {
        hasSentCompletionScrobbleForCurrentItem = true
        emitTrackingScrobbleStop(progressPercent)
    }
}

internal fun PlayerScreenRuntime.emitBackgroundStopScrobble() {
    if (currentPlaybackProgressPercent() < TRACKING_COMPLETION_BAR_PERCENT.toFloat()) return
    emitStopScrobbleForCurrentProgress()
}

/**
 * The stop of a playback that reached its natural end.
 *
 * The end is 100% by definition: a position the engine reports just short of the duration would be a
 * pause to the tracker at a 100% threshold, and a viewing that reached the end has to complete. The
 * latch keeps the repeated snapshots of the ended state from sending it twice.
 */
internal fun PlayerScreenRuntime.emitCompletionScrobbleStop(progressPercent: Float) {
    // A short clip is a placeholder, not a viewing: the terminal call below would drop the event,
    // and the latch must not be set for one that never leaves.
    if (isShortPlaceholderDuration(playbackSnapshot.durationMs)) return
    if (progressPercent < TRACKING_COMPLETION_BAR_PERCENT.toFloat() ||
        hasSentCompletionScrobbleForCurrentItem
    ) {
        return
    }
    hasSentCompletionScrobbleForCurrentItem = true
    emitTrackingScrobbleStop(progressPercent)
}

/**
 * Whether a pause is worth reporting.
 *
 * An active session owns its playback below and above the bar, and a playback that only ever got its
 * start above the bar is reported by the tracker that took that start, so its pause goes out too and
 * the tracker learns where the user stopped.
 */
internal fun shouldSendPauseScrobble(
    hasActiveScrobble: Boolean,
    progressPercent: Float,
    hasStartAboveCompletionBar: Boolean = false,
): Boolean = progressPercent in 0f..100f && (hasActiveScrobble || hasStartAboveCompletionBar)

/**
 * Whether a stop is worth reporting.
 *
 * Same as the pause, plus the rule the completion bar already had: a stop above the bar stands on its
 * own, because that is where a viewing ends and the trackers have to hear about the finish.
 */
internal fun shouldSendStopScrobble(
    hasActiveScrobble: Boolean,
    progressPercent: Float,
    hasStartAboveCompletionBar: Boolean = false,
): Boolean = hasActiveScrobble || hasStartAboveCompletionBar ||
    progressPercent >= TRACKING_COMPLETION_BAR_PERCENT.toFloat()

/**
 * Whether a stop goes only to the trackers that take sessionless reports.
 *
 * A playback that never opened a session below the bar began past it, so the viewing it finishes was
 * counted already, where the earlier playback stopped at or above the bar. Trakt and MDBList record a
 * watch on every stop from the bar up, so hearing this stop they would count the same viewing twice.
 * A seek back below the bar opens a session, and the stop of that playback is a viewing of its own.
 *
 * Below the bar, the stop of a playback whose start went out above it is only where the user left it.
 */
internal fun isSessionlessStop(
    hasOpenedSession: Boolean,
    hasActiveScrobble: Boolean,
    hasStartAboveCompletionBar: Boolean,
    progressPercent: Float,
): Boolean = !hasOpenedSession ||
    (!hasActiveScrobble && hasStartAboveCompletionBar && progressPercent < TRACKING_COMPLETION_BAR_PERCENT.toFloat())

/**
 * Whether a playback that began above the completion bar still needs its start sent.
 *
 * Below the bar the start is the session the rest of the playback is reported through, and that path
 * owns it. Above the bar the start is only a "watching now" report, sent once per playback stretch:
 * a pause clears the mark, so the resume after the pause sends one again and the tracker sees the
 * playback continue.
 */
internal fun shouldSendStartAboveCompletionBar(
    hasSentAboveCompletionBar: Boolean,
    progressPercent: Float,
): Boolean =
    progressPercent.toDouble() >= TRACKING_COMPLETION_BAR_PERCENT && !hasSentAboveCompletionBar

internal fun shouldUpdateTrackingScrobbleAfterSeek(
    hasActiveScrobble: Boolean,
    progressPercent: Float,
): Boolean = hasActiveScrobble && progressPercent >= 1f &&
    progressPercent < TRACKING_COMPLETION_BAR_PERCENT.toFloat()

internal fun PlayerScreenRuntime.emitTrackingSeekScrobbleStart() {
    if (isShortPlaceholderDuration(playbackSnapshot.durationMs)) return
    val mediaSnapshot = currentTrackingMedia
    val inputsSnapshot = snapshotTrackingScrobbleItemInputs()
    scope.launch {
        if (isShortPlaceholderDuration(playbackSnapshot.durationMs)) return@launch
        val media = mediaSnapshot ?: inputsSnapshot.buildMedia()
        if (!media.hasResolvableIdentity) return@launch
        TrackingScrobbleCoordinator.scrobbleSeek(
            profileId = profileId,
            action = TrackingScrobbleAction.START,
            event = TrackingScrobbleEvent(
                media = media,
                progressPercent = currentPlaybackProgressPercent().toDouble(),
                hasPlaybackSession = true,
                playbackId = scrobblePlaybackId,
            ),
        )
    }
}

internal fun PlayerScreenRuntime.tryShowParentalGuide() {
    if (!playerSettingsUiState.showParentalGuide) return
    if (!parentalGuideHasShown && parentalWarnings.isNotEmpty() && !playbackStartedForParentalGuide) {
        playbackStartedForParentalGuide = true
        showParentalGuide = true
        parentalGuideHasShown = true
    }
}

internal suspend fun PlayerScreenRuntime.resolveParentalGuideImdbId(): String? {
    val candidates = listOf(parentMetaId, activeVideoId)
    candidates.firstNotNullOfOrNull(::extractParentalGuideImdbId)?.let { return it }
    // Fallback: use imdb_id from addon meta response
    val metaImdbId = (metaUiState.meta ?: playerMeta)
        ?.takeIf { it.id == parentMetaId }
        ?.imdbId
        ?.takeIf { it.startsWith("tt") }
    if (metaImdbId != null) return metaImdbId
    val tmdbId = candidates.firstNotNullOfOrNull(::extractParentalGuideTmdbId) ?: return null
    return TmdbService.tmdbToImdb(
        tmdbId = tmdbId,
        mediaType = contentType ?: parentMetaType,
    )
}

internal fun PlayerScreenRuntime.emitAddonPlayerEvent(action: AddonPlayerAction) {
    val durationMs = playbackSnapshot.durationMs
    if (isShortPlaceholderDuration(durationMs)) return
    val positionMs = playbackSnapshot.positionMs
    val active = activeAddonPlayerEventTarget
    if (action == AddonPlayerAction.STOP) {
        if (active == null) return
        activeAddonPlayerEventTarget = null
        lastAddonPlayerAction = null
        AddonEventDispatcher.player(active, AddonPlayerAction.STOP, positionMs, durationMs)
        return
    }
    val session = playbackSession
    val target = AddonPlayerEventTarget(type = session.contentType, videoId = session.videoId)
    if (active != null && active != target) {
        AddonEventDispatcher.player(active, AddonPlayerAction.STOP, positionMs, durationMs)
        activeAddonPlayerEventTarget = null
        lastAddonPlayerAction = null
    }
    if (action == AddonPlayerAction.PAUSE && activeAddonPlayerEventTarget == null) return
    activeAddonPlayerEventTarget = target
    lastAddonPlayerAction = action
    AddonEventDispatcher.player(target, action, positionMs, durationMs)
}

internal fun PlayerScreenRuntime.resendAddonPlayerStateAfterSeek() {
    val action = lastAddonPlayerAction ?: return
    emitAddonPlayerEvent(action)
}

internal fun PlayerScreenRuntime.flushWatchProgress(
    scrobbleAction: TrackingScrobbleAction = TrackingScrobbleAction.STOP,
    completionPercent: Float? = null,
) {
    when (scrobbleAction) {
        TrackingScrobbleAction.PAUSE -> emitTrackingScrobblePause()
        TrackingScrobbleAction.STOP -> if (completionPercent != null) {
            emitCompletionScrobbleStop(completionPercent)
        } else {
            emitStopScrobbleForCurrentProgress()
        }
        TrackingScrobbleAction.START -> Unit
    }
    when (scrobbleAction) {
        TrackingScrobbleAction.PAUSE -> emitAddonPlayerEvent(AddonPlayerAction.PAUSE)
        TrackingScrobbleAction.STOP -> emitAddonPlayerEvent(AddonPlayerAction.STOP)
        TrackingScrobbleAction.START -> Unit
    }
    val session = playbackSession
    val snapshot = reachedSnapshot
    // A save is stamped as new, so leaving from where this player last saved would replace what
    // another device has saved since.
    if (
        scrobbleAction == TrackingScrobbleAction.STOP &&
        completionPercent == null &&
        isAtSavedPosition(session, snapshot)
    ) {
        WatchProgressRepository.retryUnsyncedPush(session)
        return
    }
    WatchProgressRepository.flushPlaybackProgress(
        session = session,
        snapshot = snapshot,
        contentEndPercent = currentContentEndPercent(),
    )
    rememberSavedPosition(session, snapshot)
}

private fun PlayerScreenRuntime.isAtSavedPosition(
    session: WatchProgressPlaybackSession,
    snapshot: PlayerPlaybackSnapshot,
): Boolean {
    val (videoId, positionMs) = savedPosition ?: return false
    return session.profileId == ProfileRepository.activeProfileId &&
        session.videoId == videoId &&
        abs(snapshot.positionMs - positionMs) <= SAVED_POSITION_TOLERANCE_MS
}

private fun PlayerScreenRuntime.rememberSavedPosition(
    session: WatchProgressPlaybackSession,
    snapshot: PlayerPlaybackSnapshot,
) {
    if (snapshot.durationMs > 0L) savedPosition = session.videoId to snapshot.positionMs
}

/**
 * Where the content really ends for the playback on screen, as a percentage, from the credits marker of
 * the release being played, read [ContentEndToleranceSeconds] early. The tracker and the local progress
 * row both decide with this number, so a playback that stopped before the credits is not read as
 * finished by either of them, and neither of them takes the tolerance off a second time.
 */
internal fun PlayerScreenRuntime.currentContentEndPercent(): Double? =
    contentEndMarkerIntervals().contentEndPercent(playbackSnapshot.durationMs)
        .contentEndWithTolerance(playbackSnapshot.durationMs)

internal fun PlayerScreenRuntime.scheduleProgressSyncAfterSeek(targetMs: Long) {
    reachedPosition.onSeek(targetMs)
    val shouldRestartScrobbleAfterSeek = shouldPlay || playbackSnapshot.isPlaying
    seekProgressSyncJob?.cancel()
    seekProgressSyncJob = scope.launch {
        delay(PlayerSeekProgressSyncDebounceMs)
        // The target is progress only once it shows, which a dead stream never does.
        withTimeoutOrNull(PlayerSeekArrivalTimeoutMs) {
            while (playbackSnapshot.isLoading) delay(PlayerSeekArrivalPollMs)
        }
        if (isShortPlaceholderDuration(playbackSnapshot.durationMs)) return@launch
        val session = playbackSession
        val snapshot = reachedSnapshot
        WatchProgressRepository.upsertPlaybackProgress(
            session = session,
            snapshot = snapshot,
            contentEndPercent = currentContentEndPercent(),
        )
        rememberSavedPosition(session, snapshot)
        resendAddonPlayerStateAfterSeek()

        val progressPercent = currentPlaybackProgressPercent()
        if (
            !shouldUpdateTrackingScrobbleAfterSeek(
                hasActiveScrobble = hasRequestedScrobbleStartForCurrentItem,
                progressPercent = progressPercent,
            )
        ) {
            return@launch
        }

        val media = currentTrackingMedia ?: currentTrackingMedia()
        if (!media.hasResolvableIdentity) return@launch
        val stopEvent = TrackingScrobbleEvent(
            media = media,
            progressPercent = progressPercent.toDouble(),
            hasPlaybackSession = true,
            playbackId = scrobblePlaybackId,
        )
        scope.launch {
            if (isShortPlaceholderDuration(playbackSnapshot.durationMs)) return@launch
            TrackingScrobbleCoordinator.scrobbleSeek(
                profileId = profileId,
                action = TrackingScrobbleAction.STOP,
                event = stopEvent,
            )
            if (!shouldRestartScrobbleAfterSeek || !shouldPlay || playbackSnapshot.isEnded ||
                isShortPlaceholderDuration(playbackSnapshot.durationMs)
            ) return@launch
            if (playbackSnapshot.isPlaying) {
                pendingSeekScrobbleRestart = false
                TrackingScrobbleCoordinator.scrobbleSeek(
                    profileId = profileId,
                    action = TrackingScrobbleAction.START,
                    event = stopEvent.copy(
                        progressPercent = currentPlaybackProgressPercent().toDouble(),
                    ),
                )
            } else {
                pendingSeekScrobbleRestart = true
            }
        }
    }
}

internal fun PlayerScreenRuntime.persistPlaybackProgressTick() {
    val now = WatchProgressClock.nowEpochMs()
    if (now - lastProgressPersistEpochMs < PlaybackProgressPersistIntervalMs) return
    lastProgressPersistEpochMs = now
    WatchProgressRepository.upsertPlaybackProgress(
        session = playbackSession,
        snapshot = reachedSnapshot,
        syncRemote = false,
        contentEndPercent = currentContentEndPercent(),
    )
}

internal val AndroidPlaybackEngine.switchTarget: AndroidPlaybackEngine
    get() = if (this == AndroidPlaybackEngine.Libmpv) AndroidPlaybackEngine.ExoPlayer else AndroidPlaybackEngine.Libmpv

// Encrypted HLS stays on ExoPlayer (libmpv's FFmpeg cannot decrypt it), so a switch to libmpv would do nothing.
private val PlayerScreenRuntime.clearKeyHlsNeedsExoPlayer: Boolean
    get() = activeStream?.behaviorHints?.clearKeys != null &&
        (activeStreamType == "hls" || activeSourceUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true))

internal fun PlayerScreenRuntime.switchPlaybackEngine() {
    val target = playerController?.playbackEngine?.switchTarget ?: return
    if (target == AndroidPlaybackEngine.Libmpv && clearKeyHlsNeedsExoPlayer) return
    flushWatchProgress()
    continueFrom(reachedPositionMs())
    // Capture the current track selection so it can be restored on the new engine.
    rememberCurrentTrackPreferenceForEngineSwitch(target)
    playbackEngineOverride = target
    // A manual switch is an explicit user decision: never let the automatic engine
    // failover drag the user back to the engine they just switched away from.
    engineFailoverDisarmed = true
    showGestureFeedback(
        GestureFeedbackState(
            messageRes = Res.string.player_engine_switching_manual_message,
            messageArgs = listOf(target.label),
        ),
    )
}

/**
 * Switches to the opposite playback engine after a playback error, when the
 * "auto-switch engine on playback error" setting is enabled. Applies whichever engine is
 * selected; fires at most once per source, after the engine's own retries, and never after a
 * manual engine switch.
 *
 * @return true when the failover was started and the caller should swallow the error.
 */
internal fun PlayerScreenRuntime.maybeFailoverPlaybackEngine(
    resolvedAutoEngine: AndroidPlaybackEngine?,
): Boolean {
    if (!playerSettingsUiState.autoSwitchPlaybackEngineOnError) return false
    if (engineFailoverDisarmed) return false
    val sourceIdentity = activePlaybackIdentity
    if (engineFailoverSourceIdentity == sourceIdentity) return false

    val current = playerController?.playbackEngine
        ?: playbackEngineOverride
        ?: resolvedAutoEngine
        ?: playerSettingsUiState.androidPlaybackEngine
    val target = if (current == AndroidPlaybackEngine.Libmpv) {
        AndroidPlaybackEngine.ExoPlayer
    } else {
        AndroidPlaybackEngine.Libmpv
    }
    if (target == AndroidPlaybackEngine.Libmpv && clearKeyHlsNeedsExoPlayer) return false

    engineFailoverTriggered = true
    engineFailoverSourceIdentity = sourceIdentity
    flushWatchProgress()
    continueFrom(reachedPositionMs())
    // Capture the current track selection so it can be restored on the new engine.
    rememberCurrentTrackPreferenceForEngineSwitch(target)
    playbackEngineOverride = target
    showGestureFeedback(
        GestureFeedbackState(
            messageRes = Res.string.player_engine_switching_automatic_message,
            messageArgs = listOf(target.label),
        ),
    )
    return true
}

internal fun PlayerScreenRuntime.openStreamInfo() {
    refreshTracks()
    val controller = playerController
    scope.launch {
        streamMediaInfo = controller?.getMediaInfo() ?: PlayerMediaInfo()
        showStreamInfo = true
    }
}
