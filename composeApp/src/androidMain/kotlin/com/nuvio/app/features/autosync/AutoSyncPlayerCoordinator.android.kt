@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.autosync

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.ExoPlayer
import com.nuvio.app.features.audiosync.AudioSyncFallback
import com.nuvio.app.features.audiosync.AudioSyncSettings
import com.nuvio.app.features.player.PlayerEngineController
import com.nuvio.app.features.player.PlayerSubtitleUtils
import com.nuvio.app.features.player.SidecarSubtitleController
import com.nuvio.app.features.player.SubtitleEpisode
import com.nuvio.app.features.player.addonSubtitleTrackId
import com.nuvio.app.features.player.getAssHandlerCompat
import com.nuvio.tv.libass.media.AssHandler
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SHARED_PROVIDER_GRACE_BUDGET_MS = 10_000L

private sealed class PreparedMobileLibassCommit {
    data class Ass(val url: String, val retimedText: String) : PreparedMobileLibassCommit()
    data class SidecarFallback(val sidecar: PreparedAutoSyncSidecar) : PreparedMobileLibassCommit()
}

/** AutoSync for one mobile ExoPlayer session; subtitle changes invalidate every pending result. */
internal class AutoSyncPlayerCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val player: ExoPlayer,
    private val sidecar: SidecarSubtitleController,
    private val sourceUrl: String,
    private val sourceHeaders: Map<String, String>,
    private val getSubtitleHeaders: (String) -> Map<String, String>,
    private val getUseLibass: () -> Boolean,
    private val getPreferredLanguage: () -> String?,
    private val onMimeTypeSelected: (String) -> Unit,
    private val onSubtitleDelayChanged: (Int) -> Unit,
) {
    private var job: Job? = null
    private var selectedBodyJob: Job? = null
    // Read by libass commit checks on AutoSync's background dispatcher.
    @Volatile
    private var operationToken = 0L
    private var candidates: List<AutoSyncSubtitleCandidate> = emptyList()
    private var contentType: String? = null
    private var videoId: String? = null
    private var filename: String? = null
    private var episode: SubtitleEpisode? = null
    private var appliedListener: ((subtitleUrl: String, delayMs: Int) -> Unit)? = null
    private var audioFallback: AudioSyncFallback? = null
    private var overrides: Map<String, AutoSyncOverride> = emptyMap()

    fun wrap(controller: PlayerEngineController): PlayerEngineController =
        AutoSyncPlayerEngineController(controller, this)

    fun setContent(
        contentType: String?,
        videoId: String?,
        filename: String? = null,
        episode: SubtitleEpisode? = null,
    ) {
        this.contentType = contentType
        this.videoId = videoId
        this.filename = filename
        this.episode = episode
        sidecar.subtitleEpisode = episode
        audioFallback?.setContent(contentType, videoId, filename, episode)
    }

    fun setCandidates(value: List<AutoSyncSubtitleCandidate>) {
        candidates = value.distinctBy { it.url }
        audioFallback?.setCandidates(candidates)
    }

    fun setAppliedListener(listener: ((subtitleUrl: String, delayMs: Int) -> Unit)?) {
        appliedListener = listener
    }

    fun setOverrides(value: Map<String, AutoSyncOverride>) {
        overrides = value.toMap()
    }

    fun canSyncToAudio(url: String): Boolean {
        if (!AudioSyncSettings.fallbackEnabled.value) return false
        val useLibass = getUseLibass()
        if (useLibass && player.getAssHandlerCompat() != null &&
            PlayerSubtitleUtils.mimeTypeFromUrl(url) == MimeTypes.TEXT_SSA
        ) {
            return false
        }
        return sidecar.canAttachAddonSubtitleViaSidecar(url, useLibass)
    }

    fun cancel() {
        operationToken++
        job?.cancel()
        job = null
        selectedBodyJob?.cancel()
        selectedBodyJob = null
        audioFallback?.stop()
    }

    fun dispose() {
        cancel()
        audioFallback?.release()
        audioFallback = null
        forgetLibassCopies()
        appliedListener = null
    }

    private fun ensureAudioFallback(): AudioSyncFallback? {
        audioFallback?.let { return it }
        return AudioSyncFallback.forExoPlayer(
            context = context,
            scope = scope,
            player = player,
            sidecar = sidecar,
            sourceUrl = sourceUrl,
            sourceHeaders = sourceHeaders,
            getSubtitleHeaders = getSubtitleHeaders,
            onMimeTypeSelected = onMimeTypeSelected,
            onSubtitleDelayChanged = onSubtitleDelayChanged,
            getAppliedListener = { appliedListener },
        )?.also { fallback ->
            fallback.setContent(contentType, videoId, filename, episode)
            fallback.setCandidates(candidates)
            audioFallback = fallback
        }
    }

    /** The subtitle is replaced or cleared: libass must load the original again next time. */
    fun forgetLibassCopies() {
        AutoSyncLibassSubtitles.clear(player.getAssHandlerCompat())
    }

    fun attachWithoutAutoSync(url: String, attach: (String) -> Unit) {
        cancel()
        forgetLibassCopies()
        val generationBefore = sidecar.currentGenerationFor(url)
        attach(url)
        val generationAfter = sidecar.currentGenerationFor(url)
        if (generationAfter != null && generationAfter != generationBefore) {
            onMimeTypeSelected(PlayerSubtitleUtils.mimeTypeFromUrl(url))
        } else if (!sidecar.isLibassExternalActive(url)) {
            // Stopping the sidecar also stops libass's external track, which would drop an
            // ASS/SSA subtitle that was just attached there.
            sidecar.stopSidecarAddonSubtitle(clearView = true)
        }
    }

    fun start(url: String, candidateScope: AutoSyncCandidateScope, fallbackAttach: (String) -> Unit) {
        cancel()
        forgetLibassCopies()
        val token = operationToken
        AutoSyncPreferencesRepository.ensureLoaded()
        if (decideAutoSyncStart(AutoSyncPreferencesRepository.preferredSubtitleAutoSyncOnStart.value) ==
            AutoSyncStartAction.ATTACH_ORIGINAL ||
            !(sourceUrl.startsWith("https://", true) || sourceUrl.startsWith("http://", true))
        ) {
            fallbackAttach(url)
            return
        }
        val override = overrides[url]
        if (override == AutoSyncOverride.DISABLED) {
            fallbackAttach(url)
            AutoSyncSyncedSubtitle.mark(url, AutoSyncState.DISABLED)
            return
        }
        val forceAudio = override == AutoSyncOverride.AUDIO

        val useLibass = getUseLibass()
        val subtitleHeaders = getSubtitleHeaders(url)
        val subtitleLanguage = candidates.firstOrNull { it.url == url }?.language
            ?.takeIf { it.isNotBlank() } ?: getPreferredLanguage()
        // ASS/SSA stays on libass's own path so its styling is kept; the result is applied there.
        val assHandler = player.getAssHandlerCompat()
        if (useLibass && assHandler != null && PlayerSubtitleUtils.mimeTypeFromUrl(url) == MimeTypes.TEXT_SSA) {
            startLibass(token, url, candidateScope, subtitleHeaders, subtitleLanguage, assHandler, fallbackAttach)
            return
        }
        if (!sidecar.canAttachAddonSubtitleViaSidecar(url, useLibass)) {
            fallbackAttach(url)
            return
        }

        // Start index requests only once an add-on subtitle actually needs AutoSync.
        EmbeddedSubtitleTimelineLoader.prefetch(scope, sourceUrl, sourceHeaders)
        val bodyDeferred = CompletableDeferred<String?>()
        val autoSyncCancelled = AtomicBoolean(false)
        if (!sidecar.startSidecarAddonSubtitle(
                url = url,
                headers = subtitleHeaders,
                useLibass = useLibass,
                rawBodyLoader = {
                    val shared = bodyDeferred.await()
                    when {
                        shared != null -> shared
                        autoSyncCancelled.get() -> AutomaticSubtitleSync.downloadSubtitleBody(
                            url = url,
                            headers = subtitleHeaders,
                            languageHint = subtitleLanguage,
                            episode = episode,
                        )
                        else -> error("Subtitle body unavailable")
                    }
                },
            )
        ) {
            fallbackAttach(url)
            return
        }
        onMimeTypeSelected(PlayerSubtitleUtils.mimeTypeFromUrl(url))
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()

        val fallback = ensureAudioFallback()
        fallback?.arm()
        val statusRun = AutoSyncSyncedSubtitle.start(url)
        var activeInProgressRun: AutoSyncSyncedSubtitle.Status? = statusRun
        val originalKey = AutoSyncSubtitleKey.of(url, subtitleHeaders)
        val toleranceMs = AutoSyncPreferencesRepository.syncToleranceMs.value
        val sharedCandidateDeadlineMs = autoSyncElapsedRealtimeMs() + SHARED_PROVIDER_GRACE_BUDGET_MS
        var originalVisibleCues: List<AutoSyncRetimedCue>? = null

        selectedBodyJob = scope.launch {
            val body = try {
                AutomaticSubtitleSync.downloadSubtitleBody(url, subtitleHeaders, subtitleLanguage, episode)
            } catch (cancel: CancellationException) {
                autoSyncCancelled.set(true)
                throw cancel
            } catch (_: Exception) {
                null
            }
            bodyDeferred.complete(body)
            if (body != null) {
                originalVisibleCues = withContext(autoSyncCpuDispatcher) {
                    runCatching {
                        AutoSyncSubtitleCueParser.parse(body, url)
                            .map { AutoSyncRetimedCue(it.startTimeMs, it.endTimeMs, it.startTimeMs, it.endTimeMs) }
                            .sortedBy { it.startTimeMs }
                    }.getOrNull()
                }
            }
        }.also { download ->
            download.invokeOnCompletion { cause ->
                if (cause is CancellationException) autoSyncCancelled.set(true)
                bodyDeferred.complete(null)
            }
        }

        fun restoreOriginalIfRelevant() {
            if (token == operationToken && sidecar.activeSidecarSubtitleKey == null) fallbackAttach(url)
        }

        job = scope.launch {
            var delayResetDone = false
            var lastMarkedState: Pair<String, AutoSyncState>? = url to AutoSyncState.IN_PROGRESS
            fun markStatusIfChanged(targetUrl: String, state: AutoSyncState) {
                val next = targetUrl to state
                if (lastMarkedState != next) {
                    lastMarkedState = next
                    val marked = AutoSyncSyncedSubtitle.mark(targetUrl, state)
                    activeInProgressRun = if (state == AutoSyncState.IN_PROGRESS) marked else null
                }
            }

            fun isOwnerValid(): Boolean = token == operationToken

            val session = AutoSyncProgressiveSession<PreparedAutoSyncSidecar>(
                runId = token,
                originalKey = originalKey,
                syncToleranceMs = toleranceMs,
                clockMs = { autoSyncElapsedRealtimeMs() },
                delayFn = { ms -> delay(ms) },
                isOwnerValid = ::isOwnerValid,
                currentPlaybackPositionMs = { player.currentPosition.coerceAtLeast(0L) },
                isPlaybackPaused = { !player.isPlaying },
                originalCuesProvider = { originalVisibleCues },
                prepare = { proposal ->
                    prepareAutoSyncSidecar(
                        sidecar = sidecar,
                        url = proposal.subtitleUrl,
                        headers = proposal.subtitleHeaders.ifEmpty { getSubtitleHeaders(proposal.subtitleUrl) },
                        rawBody = proposal.subtitleBody,
                        useLibass = useLibass,
                        timeline = proposal.timeline,
                    )
                },
                commit = { _, prepared, expectedKey ->
                    if (!isOwnerValid()) return@AutoSyncProgressiveSession false
                    val expectedGen = sidecar.currentGenerationFor(expectedKey.url)
                    if (sidecar.activeSidecarSubtitleKey == null) {
                        sidecar.startPreparedSidecarSubtitle(prepared.url, prepared.retimedCues)
                    } else {
                        commitAutoSyncSidecar(
                            sidecar = sidecar,
                            expectedCurrentUrl = expectedKey.url,
                            expectedGeneration = expectedGen,
                            prepared = prepared,
                        )
                    }
                },
                onApplied = { proposal, keptOriginal ->
                    val preserveReusedDelay = proposal.reused && proposal.subtitleUrl == url
                    if (!delayResetDone && !proposal.reused) {
                        delayResetDone = true
                        onSubtitleDelayChanged(0)
                    }
                    fallback?.disarm()
                    AutomaticSubtitleSync.recordAppliedTimeline(sourceUrl, proposal)
                    onMimeTypeSelected(PlayerSubtitleUtils.mimeTypeFromUrl(proposal.subtitleUrl))
                    if (!preserveReusedDelay) {
                        appliedListener?.invoke(proposal.subtitleUrl, 0)
                    }
                    AutoSyncSyncedSubtitle.publish(
                        proposal.timeline.toAutoSyncDetails(proposal.subtitleUrl, applied = !keptOriginal),
                    )
                    when {
                        keptOriginal -> markStatusIfChanged(proposal.subtitleUrl, AutoSyncState.NOT_NEEDED)
                        !proposal.partial -> markStatusIfChanged(proposal.subtitleUrl, AutoSyncState.SYNCED)
                        else -> markStatusIfChanged(proposal.subtitleUrl, AutoSyncState.IN_PROGRESS)
                    }
                },
            )
            session.start(this)

            var audioTakesOver = false
            try {
                var outcome: AutoSyncAnalysisOutcome? = null
                suspend fun search(searchScope: AutoSyncCandidateScope) =
                    AutomaticSubtitleSync.findTimelineRetime(
                        sourceKey = sourceUrl,
                        sourceHeaders = sourceHeaders,
                        selectedSubtitleUrl = url,
                        selectedSubtitleHeaders = subtitleHeaders,
                        selectedSubtitleBodyDeferred = bodyDeferred,
                        preferredLanguage = subtitleLanguage,
                        alternativeSubtitles = searchScope.alternativeCandidates(candidates),
                        alternativeSubtitlesProvider = if (searchScope.usesAlternativeProvider) {
                            { candidates }
                        } else null,
                        onAnalysisOutcome = { outcome = it },
                        episode = episode,
                        runId = token,
                        onProposal = session::offer,
                        cacheOnReturn = false,
                        sharedCandidateDeadlineMs = sharedCandidateDeadlineMs,
                    )
                val initialResolved = if (forceAudio) null else search(candidateScope)
                // The restored subtitle does not fit: look for another one that does.
                if (
                    initialResolved == null &&
                    !forceAudio &&
                    session.currentApplied == null &&
                    isOwnerValid() &&
                    candidateScope.searchAfterSelectedFailed(outcome)
                ) {
                    search(AutoSyncCandidateScope.STARTUP_SEARCH)
                }

                val summary = session.finishAndDrain(
                    finalProposal = null,
                    terminalOutcome = outcome,
                )
                if (!summary.ownerStillValid) return@launch

                val finalApplied = summary.applied
                if (finalApplied == null) {
                    restoreOriginalIfRelevant()
                    audioTakesOver = outcome != AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE &&
                        fallback?.takeOver(url) == true
                    if (!audioTakesOver) {
                        fallback?.disarm()
                        markStatusIfChanged(url, summary.finalStatus.toAutoSyncState())
                    }
                    return@launch
                }

                fallback?.disarm()
                markStatusIfChanged(finalApplied.subtitleUrl, summary.finalStatus.toAutoSyncState())
            } catch (cancel: CancellationException) {
                autoSyncCancelled.set(true)
                session.cancel()
                throw cancel
            } catch (_: Exception) {
                session.cancel()
                fallback?.disarm()
                val applied = session.currentApplied
                if (isOwnerValid()) {
                    if (applied == null) {
                        restoreOriginalIfRelevant()
                        markStatusIfChanged(url, AutoSyncState.FAILED)
                    } else if (applied.partial) {
                        markStatusIfChanged(applied.subtitleUrl, AutoSyncState.PARTIAL)
                    }
                }
            } finally {
                if (!audioTakesOver && currentCoroutineContext().isActive) {
                    fallback?.disarm()
                }
            }
        }.also { activeJob ->
            activeJob.invokeOnCompletion { cause ->
                if (cause is CancellationException) autoSyncCancelled.set(true)
                AutoSyncSyncedSubtitle.end(activeInProgressRun)
            }
        }
    }

    /**
     * ASS/SSA add-on subtitles drawn by libass. Nuvio loads the original as usual and libass keeps
     * showing it while the analysis runs. A confident result is applied by loading a copy whose
     * timestamps are rewritten into libass's track for it ([AutoSyncLibassSubtitles]), so styling is
     * kept and the media source is not reloaded.
     *
     * The startup search tries ASS/SSA candidates first, so the styling is kept whenever one fits.
     * Only when none does are the other formats tried; a fitting SRT/VTT is then attached through
     * Nuvio's sidecar and retimed there, and the ASS subtitle is put back if that fails. A synced
     * subtitle without styling beats a styled one that is out of sync.
     */
    private fun startLibass(
        token: Long,
        url: String,
        candidateScope: AutoSyncCandidateScope,
        subtitleHeaders: Map<String, String>,
        subtitleLanguage: String?,
        assHandler: AssHandler,
        attach: (String) -> Unit,
    ) {
        attach(url)
        EmbeddedSubtitleTimelineLoader.prefetch(scope, sourceUrl, sourceHeaders)
        fun isAss(candidateUrl: String) =
            PlayerSubtitleUtils.mimeTypeFromUrl(candidateUrl) == MimeTypes.TEXT_SSA

        val statusRun = AutoSyncSyncedSubtitle.start(url)
        var activeInProgressRun: AutoSyncSyncedSubtitle.Status? = statusRun
        val originalKey = AutoSyncSubtitleKey.of(url, subtitleHeaders)
        val toleranceMs = AutoSyncPreferencesRepository.syncToleranceMs.value
        val sharedCandidateDeadlineMs = autoSyncElapsedRealtimeMs() + SHARED_PROVIDER_GRACE_BUDGET_MS

        job = scope.launch {
            var activeLibassUrl = url
            var switchedToSidecar = false
            var delayResetDone = false
            var lastMarkedState: Pair<String, AutoSyncState>? = url to AutoSyncState.IN_PROGRESS
            fun markStatusIfChanged(targetUrl: String, state: AutoSyncState) {
                val next = targetUrl to state
                if (lastMarkedState != next) {
                    lastMarkedState = next
                    val marked = AutoSyncSyncedSubtitle.mark(targetUrl, state)
                    activeInProgressRun = if (state == AutoSyncState.IN_PROGRESS) marked else null
                }
            }

            fun isOwnerValid(): Boolean = token == operationToken

            val session = AutoSyncProgressiveSession<PreparedMobileLibassCommit>(
                runId = token,
                originalKey = originalKey,
                syncToleranceMs = toleranceMs,
                clockMs = { autoSyncElapsedRealtimeMs() },
                delayFn = { ms -> delay(ms) },
                isOwnerValid = ::isOwnerValid,
                currentPlaybackPositionMs = { player.currentPosition.coerceAtLeast(0L) },
                isPlaybackPaused = { !player.isPlaying },
                prepare = { proposal ->
                    val chosenUrl = proposal.subtitleUrl
                    if (isAss(chosenUrl)) {
                        val body = proposal.subtitleBody ?: AutomaticSubtitleSync.downloadSubtitleBody(
                            url = chosenUrl,
                            headers = proposal.subtitleHeaders.ifEmpty { getSubtitleHeaders(chosenUrl) },
                            languageHint = subtitleLanguage,
                            episode = episode,
                        )
                        val retimed = withContext(autoSyncCpuDispatcher) {
                            AutoSyncSubtitleTextRetimer.retime(body, proposal.timeline)
                        } ?: return@AutoSyncProgressiveSession null
                        PreparedMobileLibassCommit.Ass(chosenUrl, retimed)
                    } else {
                        val preparedSidecar = prepareAutoSyncSidecar(
                            sidecar = sidecar,
                            url = chosenUrl,
                            headers = proposal.subtitleHeaders.ifEmpty { getSubtitleHeaders(chosenUrl) },
                            rawBody = proposal.subtitleBody,
                            useLibass = false,
                            timeline = proposal.timeline,
                        ) ?: return@AutoSyncProgressiveSession null
                        PreparedMobileLibassCommit.SidecarFallback(preparedSidecar)
                    }
                },
                commit = { _, prepared, expectedKey ->
                    if (!isOwnerValid()) return@AutoSyncProgressiveSession false
                    when (prepared) {
                        is PreparedMobileLibassCommit.Ass -> {
                            val trackId = addonSubtitleTrackId(prepared.url)
                            if (!switchedToSidecar && prepared.url == activeLibassUrl) {
                                val external = sidecar.isLibassExternalActive(prepared.url)
                                val committed = AutoSyncLibassSubtitles.apply(
                                    assHandler = assHandler,
                                    trackId = trackId,
                                    retimedText = prepared.retimedText,
                                    preferExternalTrack = external,
                                    shouldCommit = {
                                        isOwnerValid() && (!external || sidecar.isLibassExternalActive(prepared.url))
                                    },
                                    onCommitted = { if (external) sidecar.cancelLibassAddonSubtitleLoad() },
                                )
                                if (!committed || !isOwnerValid()) return@AutoSyncProgressiveSession false
                                true
                            } else {
                                val previousUrl = activeLibassUrl
                                val wasSidecar = switchedToSidecar
                                if (wasSidecar) {
                                    sidecar.stopSidecarAddonSubtitle(clearView = true)
                                }
                                AutoSyncLibassSubtitles.remember(assHandler, trackId, prepared.retimedText)
                                attach(prepared.url)
                                lastMarkedState = null
                                val external = sidecar.isLibassExternalActive(prepared.url)
                                if (external) {
                                    val committed = AutoSyncLibassSubtitles.apply(
                                        assHandler = assHandler,
                                        trackId = trackId,
                                        retimedText = prepared.retimedText,
                                        preferExternalTrack = true,
                                        shouldCommit = {
                                            isOwnerValid() && sidecar.isLibassExternalActive(prepared.url)
                                        },
                                        onCommitted = { sidecar.cancelLibassAddonSubtitleLoad() },
                                    )
                                    if (!committed) return@AutoSyncProgressiveSession false
                                    if (!isOwnerValid()) {
                                        if (
                                            prepared.url != url &&
                                            sidecar.isLibassExternalActive(prepared.url) &&
                                            !sidecar.isLibassLoadPending()
                                        ) {
                                            attach(if (wasSidecar) url else previousUrl)
                                        }
                                        return@AutoSyncProgressiveSession false
                                    }
                                } else if (!isOwnerValid()) {
                                    return@AutoSyncProgressiveSession false
                                }
                                activeLibassUrl = prepared.url
                                switchedToSidecar = false
                                true
                            }
                        }
                        is PreparedMobileLibassCommit.SidecarFallback -> {
                            if (switchedToSidecar) {
                                val expectedGen = sidecar.currentGenerationFor(expectedKey.url)
                                commitAutoSyncSidecar(
                                    sidecar = sidecar,
                                    expectedCurrentUrl = expectedKey.url,
                                    expectedGeneration = expectedGen,
                                    prepared = prepared.sidecar,
                                )
                            } else {
                                val startedSidecar = sidecar.startPreparedSidecarSubtitle(
                                    newUrl = prepared.sidecar.url,
                                    cues = prepared.sidecar.retimedCues,
                                )
                                if (!startedSidecar) return@AutoSyncProgressiveSession false
                                player.trackSelectionParameters = player.trackSelectionParameters
                                    .buildUpon()
                                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                    .build()
                                switchedToSidecar = true
                                true
                            }
                        }
                    }
                },
                onApplied = { proposal, keptOriginal ->
                    val preserveReusedDelay = proposal.reused && proposal.subtitleUrl == url
                    if (!delayResetDone && !proposal.reused) {
                        delayResetDone = true
                        onSubtitleDelayChanged(0)
                    }
                    AutomaticSubtitleSync.recordAppliedTimeline(sourceUrl, proposal)
                    onMimeTypeSelected(PlayerSubtitleUtils.mimeTypeFromUrl(proposal.subtitleUrl))
                    if (!preserveReusedDelay) {
                        appliedListener?.invoke(proposal.subtitleUrl, 0)
                    }
                    AutoSyncSyncedSubtitle.publish(
                        proposal.timeline.toAutoSyncDetails(proposal.subtitleUrl, applied = !keptOriginal),
                    )
                    when {
                        keptOriginal -> markStatusIfChanged(proposal.subtitleUrl, AutoSyncState.NOT_NEEDED)
                        !proposal.partial -> markStatusIfChanged(proposal.subtitleUrl, AutoSyncState.SYNCED)
                        else -> markStatusIfChanged(proposal.subtitleUrl, AutoSyncState.IN_PROGRESS)
                    }
                },
            )
            session.start(this)

            try {
                var outcome: AutoSyncAnalysisOutcome? = null
                var searchScope = candidateScope
                suspend fun search(ass: Boolean): AutoSyncResolvedTimeline? {
                    val pool = { candidates.filter { isAss(it.url) == ass } }
                    return AutomaticSubtitleSync.findTimelineRetime(
                        sourceKey = sourceUrl,
                        sourceHeaders = sourceHeaders,
                        selectedSubtitleUrl = url,
                        selectedSubtitleHeaders = subtitleHeaders,
                        preferredLanguage = subtitleLanguage,
                        alternativeSubtitles = searchScope.alternativeCandidates(pool()),
                        alternativeSubtitlesProvider = if (searchScope.usesAlternativeProvider) pool else null,
                        onAnalysisOutcome = { outcome = it },
                        episode = episode,
                        runId = token,
                        onProposal = session::offer,
                        cacheOnReturn = false,
                        sharedCandidateDeadlineMs = sharedCandidateDeadlineMs,
                    )
                }
                var resolved = search(ass = true)
                // The restored subtitle does not fit: look for another one that does.
                if (
                    resolved == null &&
                    session.currentApplied == null &&
                    isOwnerValid() &&
                    candidateScope.searchAfterSelectedFailed(outcome)
                ) {
                    searchScope = AutoSyncCandidateScope.STARTUP_SEARCH
                    resolved = search(ass = true)
                }
                // No verified full-length ASS/SSA fits: try the other formats.
                if (
                    (resolved == null || resolved.partial) &&
                    searchScope.usesAlternativeProvider &&
                    isOwnerValid() &&
                    outcome != AutoSyncAnalysisOutcome.NO_SUBTITLE_TRACKS &&
                    outcome != AutoSyncAnalysisOutcome.NO_USABLE_REFERENCE &&
                    candidates.any { !isAss(it.url) }
                ) {
                    search(ass = false)
                }

                val summary = session.finishAndDrain(
                    finalProposal = null,
                    terminalOutcome = outcome,
                )
                if (!summary.ownerStillValid) return@launch

                val finalApplied = summary.applied
                if (finalApplied == null) {
                    markStatusIfChanged(url, summary.finalStatus.toAutoSyncState())
                    return@launch
                }
                markStatusIfChanged(finalApplied.subtitleUrl, summary.finalStatus.toAutoSyncState())
            } catch (cancel: CancellationException) {
                session.cancel()
                throw cancel
            } catch (_: Exception) {
                session.cancel()
                val applied = session.currentApplied
                if (isOwnerValid()) {
                    if (applied == null) {
                        markStatusIfChanged(url, AutoSyncState.FAILED)
                    } else if (applied.partial) {
                        markStatusIfChanged(applied.subtitleUrl, AutoSyncState.PARTIAL)
                    }
                }
            }
        }.also { activeJob ->
            activeJob.invokeOnCompletion { AutoSyncSyncedSubtitle.end(activeInProgressRun) }
        }
    }
}
