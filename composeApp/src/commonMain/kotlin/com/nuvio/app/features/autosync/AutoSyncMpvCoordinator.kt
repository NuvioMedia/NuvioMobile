package com.nuvio.app.features.autosync

import com.nuvio.app.features.audiosync.AudioSyncSettings
import com.nuvio.app.features.player.PlayerEngineController
import com.nuvio.app.features.player.SubtitleEpisode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** File name prefix of the retimed subtitle copies that mpv players load. */
internal const val LIBMPV_AUTOSYNC_FILE_PREFIX = "autosync_"
private const val SHARED_PROVIDER_GRACE_BUDGET_MS = 10_000L

/** What an mpv player needs from its platform to apply AutoSync results. */
internal interface AutoSyncMpvPlatform {
    /**
     * Writes [content] to the subtitle cache as [fileName], deletes the other files whose names
     * start with [stalePrefix], and returns the written file's path, or null when it cannot be written.
     */
    suspend fun writeSubtitleFile(fileName: String, stalePrefix: String, content: String): String?
}

/** Optional audio-based fallback when embedded AutoSync keeps the subtitle's original timing. */
internal interface AutoSyncMpvAudioFallback {
    fun setContent(
        contentType: String?,
        videoId: String?,
        filename: String? = null,
        episode: SubtitleEpisode? = null,
    ) {}
    fun setCandidates(candidates: List<AutoSyncSubtitleCandidate>) {}
    fun setAppliedListener(listener: ((subtitleUrl: String, delayMs: Int) -> Unit)?) {}
    fun arm()
    fun disarm()

    /** [shownSource] is what mpv shows for [url]: the URL, or the extracted copy of a ZIP. */
    fun takeOver(url: String, shownSource: String = url): Boolean
    /** [restoreOriginalOnMpv]: the subtitle stays on, so mpv shows the original again in place of the retimed copy. */
    fun stop(restoreOriginalOnMpv: Boolean = false)
    fun release()
}

/**
 * AutoSync for one mpv source (Android libmpv, iOS MPVKit). mpv exposes no embedded subtitle
 * timing while it plays, so only the container's own subtitle index serves as the reference.
 * The original subtitle shows right away; a confident result replaces it with a copy whose
 * timestamps are rewritten.
 */
internal class AutoSyncMpvCoordinator(
    private val scope: CoroutineScope,
    private val sourceUrl: String,
    private val sourceHeaders: Map<String, String>,
    private val getSubtitleHeaders: (String) -> Map<String, String>,
    private val getPreferredLanguage: () -> String?,
    private val platform: AutoSyncMpvPlatform,
    private val getPlaybackPositionMs: () -> Long = { -1L },
    private val isPlaybackPaused: () -> Boolean = { false },
    private val audioFallbackFactory: (() -> AutoSyncMpvAudioFallback?)? = null,
    private val canUseAudioFallback: () -> Boolean = { true },
) {
    private var job: Job? = null
    private var operationToken = 0L
    private var candidates: List<AutoSyncSubtitleCandidate> = emptyList()
    private var contentType: String? = null
    private var videoId: String? = null
    private var filename: String? = null
    private var episode: SubtitleEpisode? = null
    private var appliedListener: ((subtitleUrl: String, delayMs: Int) -> Unit)? = null
    private var audioFallback: AutoSyncMpvAudioFallback? = null
    private var overrides: Map<String, AutoSyncOverride> = emptyMap()

    /**
     * [replaceExternalSubtitle] loads a local file in place of the external track that was loaded
     * from a URL, keeping that track's label.
     */
    fun wrap(
        controller: PlayerEngineController,
        replaceExternalSubtitle: (replacedUrl: String, path: String) -> Unit,
    ): PlayerEngineController =
        AutoSyncMpvEngineController(controller, this, replaceExternalSubtitle)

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
        audioFallback?.setContent(contentType, videoId, filename, episode)
    }

    fun setCandidates(value: List<AutoSyncSubtitleCandidate>) {
        candidates = value.distinctBy { it.url }
        audioFallback?.setCandidates(candidates)
    }

    fun setAppliedListener(listener: ((subtitleUrl: String, delayMs: Int) -> Unit)?) {
        appliedListener = listener
        audioFallback?.setAppliedListener(listener)
    }

    fun setOverrides(value: Map<String, AutoSyncOverride>) {
        overrides = value.toMap()
    }

    fun canSyncToAudio(): Boolean =
        audioFallbackFactory != null && AudioSyncSettings.fallbackEnabled.value && canUseAudioFallback()

    fun cancel(restoreAudioSyncOriginal: Boolean = false) {
        operationToken++
        job?.cancel()
        job = null
        audioFallback?.stop(restoreOriginalOnMpv = restoreAudioSyncOriginal)
    }

    fun dispose() {
        cancel()
        audioFallback?.release()
        audioFallback = null
        appliedListener = null
        AutoSyncSyncedSubtitle.clear()
    }

    private fun ensureAudioFallback(): AutoSyncMpvAudioFallback? {
        audioFallback?.let { return it }
        return audioFallbackFactory?.invoke()?.also { fallback ->
            fallback.setContent(contentType, videoId, filename, episode)
            fallback.setCandidates(candidates)
            fallback.setAppliedListener(appliedListener)
            audioFallback = fallback
        }
    }

    fun start(
        url: String,
        candidateScope: AutoSyncCandidateScope,
        base: PlayerEngineController,
        replaceExternalSubtitle: (replacedUrl: String, path: String) -> Unit,
    ) {
        cancel()
        val token = operationToken
        AutoSyncSyncedSubtitle.clear()
        base.setSubtitleUri(url)
        AutoSyncPreferencesRepository.ensureLoaded()
        if (decideAutoSyncStart(AutoSyncPreferencesRepository.preferredSubtitleAutoSyncOnStart.value) ==
            AutoSyncStartAction.ATTACH_ORIGINAL ||
            !sourceUrl.isHttpUrl()
        ) {
            showExtractedArchive(token, url, replaceExternalSubtitle)
            return
        }
        val override = overrides[url]
        if (override == AutoSyncOverride.DISABLED) {
            AutoSyncSyncedSubtitle.mark(url, AutoSyncState.DISABLED)
            showExtractedArchive(token, url, replaceExternalSubtitle)
            return
        }
        val forceAudio = override == AutoSyncOverride.AUDIO

        val subtitleHeaders = getSubtitleHeaders(url)
        val subtitleLanguage = subtitleLanguageFor(url)
        val playingEpisode = episode
        EmbeddedSubtitleTimelineLoader.prefetch(scope, sourceUrl, sourceHeaders)

        val fallback = ensureAudioFallback()
        fallback?.arm()
        val statusRun = AutoSyncSyncedSubtitle.start(url)
        var activeInProgressRun: AutoSyncSyncedSubtitle.Status? = statusRun
        val originalKey = AutoSyncSubtitleKey.of(url, subtitleHeaders)
        val toleranceMs = AutoSyncPreferencesRepository.syncToleranceMs.value
        val sharedCandidateDeadlineMs = autoSyncElapsedRealtimeMs() + SHARED_PROVIDER_GRACE_BUDGET_MS

        job = scope.launch {
            var delayResetDone = false
            var activeExternalSubtitleSource = url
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

            val session = AutoSyncProgressiveSession<String>(
                runId = token,
                originalKey = originalKey,
                syncToleranceMs = toleranceMs,
                clockMs = { autoSyncElapsedRealtimeMs() },
                delayFn = { ms -> delay(ms) },
                isOwnerValid = ::isOwnerValid,
                currentPlaybackPositionMs = getPlaybackPositionMs,
                isPlaybackPaused = isPlaybackPaused,
                prepare = { proposal ->
                    writeRetimedSubtitle(
                        proposal.subtitleUrl,
                        proposal.toResolvedTimeline(),
                        subtitleLanguage,
                        playingEpisode,
                    )
                },
                commit = { _, path, _ ->
                    if (!isOwnerValid()) return@AutoSyncProgressiveSession false
                    replaceExternalSubtitle(activeExternalSubtitleSource, path)
                    activeExternalSubtitleSource = path
                    true
                },
                onApplied = { proposal, keptOriginal ->
                    val preserveReusedDelay = proposal.reused && proposal.subtitleUrl == url
                    if (!delayResetDone && !proposal.reused) {
                        delayResetDone = true
                        base.setSubtitleDelayMs(0)
                    }
                    fallback?.disarm()
                    AutomaticSubtitleSync.recordAppliedTimeline(sourceUrl, proposal)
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

            var audioTookOver = false
            try {
                // One download serves AutoSync and, for a ZIP, the extracted copy mpv shows in its place.
                val selectedBody = async {
                    loadOriginal(url, subtitleHeaders, subtitleLanguage, playingEpisode) { path ->
                        // Another subtitle's synced copy may already have replaced the original.
                        if (isOwnerValid() && activeExternalSubtitleSource == url) {
                            replaceExternalSubtitle(url, path)
                            activeExternalSubtitleSource = path
                        }
                    }
                }
                var outcome: AutoSyncAnalysisOutcome? = null
                suspend fun search(searchScope: AutoSyncCandidateScope) =
                    AutomaticSubtitleSync.findTimelineRetime(
                        sourceKey = sourceUrl,
                        sourceHeaders = sourceHeaders,
                        selectedSubtitleUrl = url,
                        selectedSubtitleHeaders = subtitleHeaders,
                        selectedSubtitleBodyDeferred = selectedBody,
                        preferredLanguage = subtitleLanguage,
                        alternativeSubtitles = searchScope.alternativeCandidates(candidates),
                        alternativeSubtitlesProvider = if (searchScope.usesAlternativeProvider) {
                            { candidates }
                        } else null,
                        onAnalysisOutcome = { outcome = it },
                        allowLiveReference = false,
                        episode = playingEpisode,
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
                    // Audio sync replaces what mpv shows, so an extracted ZIP copy must be in place first.
                    selectedBody.await()
                    if (!isOwnerValid()) return@launch
                    audioTookOver = outcome != AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE &&
                        fallback?.takeOver(url, activeExternalSubtitleSource) == true
                    if (!audioTookOver) {
                        markStatusIfChanged(url, summary.finalStatus.toAutoSyncState())
                    }
                    return@launch
                }

                fallback?.disarm()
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
            } finally {
                if (!audioTookOver && currentCoroutineContext().isActive) {
                    fallback?.disarm()
                }
            }
        }.also { activeJob ->
            activeJob.invokeOnCompletion { AutoSyncSyncedSubtitle.end(activeInProgressRun) }
        }
    }

    /**
     * Writes the subtitle at [subtitleUrl] with the AutoSync timeline applied, and returns its path,
     * or null when its format cannot be retimed. The name follows the content, so mpv's `cached`
     * sub-add reuses the track when the same result is applied again.
     */
    private suspend fun writeRetimedSubtitle(
        subtitleUrl: String,
        resolved: AutoSyncResolvedTimeline,
        languageHint: String?,
        episode: SubtitleEpisode?,
    ): String? {
        val body = resolved.subtitleBody ?: AutomaticSubtitleSync.downloadSubtitleBody(
            url = subtitleUrl,
            headers = resolved.subtitleHeaders.ifEmpty { getSubtitleHeaders(subtitleUrl) },
            languageHint = languageHint,
            episode = episode,
        )
        val retimed = withContext(autoSyncCpuDispatcher) {
            AutoSyncSubtitleTextRetimer.retime(body, resolved.timeline)
        } ?: return null
        return writeSubtitleCopy("$LIBMPV_AUTOSYNC_FILE_PREFIX${subtitleUrl.hashCode().toHexString()}_", retimed)
    }

    /**
     * Downloads the subtitle at [url] and returns its text, or null when the download fails. mpv opens
     * that URL itself and cannot read a ZIP, so when the subtitle comes as one, [showExtracted] gets the
     * path of the extracted copy to load in place of the track mpv could not.
     */
    private suspend fun loadOriginal(
        url: String,
        headers: Map<String, String>,
        languageHint: String?,
        episode: SubtitleEpisode?,
        showExtracted: (path: String) -> Unit,
    ): String? {
        val downloaded = try {
            AutomaticSubtitleSync.downloadSubtitle(url, headers, languageHint, episode)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return null
        }
        if (!downloaded.fromArchive) return downloaded.text
        val path = try {
            writeSubtitleCopy("${LIBMPV_AUTOSYNC_FILE_PREFIX}zip_${url.hashCode().toHexString()}_", downloaded.text)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
        currentCoroutineContext().ensureActive()
        path?.let(showExtracted)
        return downloaded.text
    }

    /**
     * Without an AutoSync run to share its download, a subtitle URL is fetched once here, only to
     * show the extracted subtitle in its place when it turns out to be a ZIP.
     */
    private fun showExtractedArchive(
        token: Long,
        url: String,
        replaceExternalSubtitle: (replacedUrl: String, path: String) -> Unit,
    ) {
        if (!url.isHttpUrl()) return
        val headers = getSubtitleHeaders(url)
        val language = subtitleLanguageFor(url)
        val playingEpisode = episode
        job = scope.launch {
            loadOriginal(url, headers, language, playingEpisode) { path ->
                if (token == operationToken) replaceExternalSubtitle(url, path)
            }
        }
    }

    /** Shows [url] on mpv without AutoSync, as an extracted copy when it comes as a ZIP. */
    fun attachWithoutAutoSync(
        url: String,
        base: PlayerEngineController,
        replaceExternalSubtitle: (replacedUrl: String, path: String) -> Unit,
    ) {
        cancel()
        AutoSyncSyncedSubtitle.clear()
        base.setSubtitleUri(url)
        showExtractedArchive(operationToken, url, replaceExternalSubtitle)
    }

    /**
     * Writes [text] to the subtitle cache under a name that starts with [prefix] and follows the
     * content, so mpv's `cached` sub-add reuses the track when the same text is applied again.
     */
    private suspend fun writeSubtitleCopy(prefix: String, text: String): String? {
        val extension = when {
            text.trimStart().startsWith("WEBVTT") -> "vtt"
            text.contains("[Events]", ignoreCase = true) -> "ass"
            else -> "srt"
        }
        return platform.writeSubtitleFile(
            fileName = "$prefix${text.hashCode().toHexString()}.$extension",
            stalePrefix = prefix,
            content = text,
        )
    }

    private fun subtitleLanguageFor(url: String): String? =
        candidates.firstOrNull { it.url == url }?.language?.takeIf { it.isNotBlank() } ?: getPreferredLanguage()

    private fun String.isHttpUrl(): Boolean =
        startsWith("https://", ignoreCase = true) || startsWith("http://", ignoreCase = true)

    /** Same digits as java.lang.Integer.toHexString. */
    private fun Int.toHexString(): String = toUInt().toString(16)
}

/**
 * A player's mpv controller with AutoSync layered on top. Every call is forwarded to [base]
 * unchanged; subtitle changes first stop any AutoSync run that still targets the old subtitle.
 * Open so a platform can keep extra interfaces of its controller (iOS system controls).
 */
internal open class AutoSyncMpvEngineController(
    private val base: PlayerEngineController,
    private val coordinator: AutoSyncMpvCoordinator,
    private val replaceExternalSubtitle: (replacedUrl: String, path: String) -> Unit,
) : PlayerEngineController by base, AutoSyncPlayerController {

    override fun setAutoSyncContent(
        contentType: String?,
        videoId: String?,
        filename: String?,
        episode: SubtitleEpisode?,
    ) = coordinator.setContent(contentType, videoId, filename, episode)

    override fun setAutoSyncSubtitleCandidates(candidates: List<AutoSyncSubtitleCandidate>) =
        coordinator.setCandidates(candidates)

    override fun setAutoSyncAppliedListener(
        listener: ((subtitleUrl: String, delayMs: Int) -> Unit)?,
    ) = coordinator.setAppliedListener(listener)

    override fun setAutoSyncOverrides(overrides: Map<String, AutoSyncOverride>) =
        coordinator.setOverrides(overrides)

    override fun canSyncToAudio(url: String): Boolean = coordinator.canSyncToAudio()

    override fun setSubtitleUri(url: String) =
        coordinator.attachWithoutAutoSync(url, base, replaceExternalSubtitle)

    override fun setSubtitleUriWithAutoSync(url: String) =
        coordinator.start(url, AutoSyncCandidateScope.STARTUP_SEARCH, base, replaceExternalSubtitle)

    override fun setSubtitleUriWithSelectedAutoSync(url: String) =
        coordinator.start(url, AutoSyncCandidateScope.SELECTED_ONLY, base, replaceExternalSubtitle)

    override fun setSubtitleUriWithRestoredAutoSync(url: String) =
        coordinator.start(url, AutoSyncCandidateScope.SELECTED_THEN_SEARCH, base, replaceExternalSubtitle)

    override fun selectSubtitleTrack(index: Int) {
        coordinator.cancel()
        AutoSyncSyncedSubtitle.clear()
        base.selectSubtitleTrack(index)
    }

    override fun clearExternalSubtitle() {
        coordinator.cancel()
        AutoSyncSyncedSubtitle.clear()
        base.clearExternalSubtitle()
    }

    override fun clearExternalSubtitleAndSelect(trackIndex: Int) {
        coordinator.cancel()
        AutoSyncSyncedSubtitle.clear()
        base.clearExternalSubtitleAndSelect(trackIndex)
    }

    override fun cancelForManualSubtitleDelay() {
        // The same subtitle stays on with the user's delay, so the audio-synced copy gives way to the original.
        coordinator.cancel(restoreAudioSyncOriginal = true)
        AutoSyncSyncedSubtitle.clear()
    }
}
