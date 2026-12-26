package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleDownloadBody
import com.nuvio.app.features.player.SubtitleEpisode
import com.nuvio.app.features.player.SubtitleLanguageMatching
import com.nuvio.app.features.player.SubtitleSyncCue
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToLong

/**
 * Android-only AutoSync V2.
 *
 * V2 first performs a cheap fixed-scale delay-only check. If one constant offset
 * is strong and stable across the movie, it validates that hypothesis structurally
 * and applies one uniform shift. Otherwise it discovers the whole-film affine
 * transform and runs cue/group DP retiming.
 */
internal val autoSyncCpuDispatcher = Dispatchers.Default.limitedParallelism(2)

internal object AutomaticSubtitleSync {

    private const val MIN_SELECTED_CUES = 1
    private const val MAX_PARALLEL_ALTERNATIVE_DOWNLOADS = 6
    private const val MAX_PARALLEL_ALTERNATIVE_PARSES = 2
    private const val MAX_PARALLEL_ALTERNATIVE_MATCHES = 2
    private const val EXCEPTIONAL_MATCH_QUALITY = 0.95
    private const val EXCEPTIONAL_MATCH_TARGET_COVERAGE = 0.99
    private const val EXCEPTIONAL_MATCH_REFERENCE_COVERAGE = 0.97
    private const val EXCEPTIONAL_MATCH_SIMPLE_RATIO = 0.98
    private const val REFERENCE_SEARCH_CHECKPOINT = 2
    private const val STRONG_CHECKPOINT_QUALITY = 0.92
    private const val STRONG_CHECKPOINT_TARGET_COVERAGE = 0.98
    private const val STRONG_CHECKPOINT_REFERENCE_COVERAGE = 0.90
    private const val ASYMMETRIC_CHECKPOINT_QUALITY = 0.94
    private const val ASYMMETRIC_CHECKPOINT_TARGET_COVERAGE = 0.995
    private const val ASYMMETRIC_CHECKPOINT_REFERENCE_COVERAGE = 0.84
    private const val ASYMMETRIC_CHECKPOINT_SIMPLE_RATIO = 0.97
    private const val ASYMMETRIC_CHECKPOINT_MAX_GROUP_COST = 0.20
    private const val ASYMMETRIC_CHECKPOINT_MIN_REFERENCE_RATIO = 1.15
    private const val ASYMMETRIC_CHECKPOINT_MAX_TARGET_SKIP_RUN = 2

    // Scheduling-only reference pre-ranker. It never accepts/rejects a match.
    private const val CHEAP_REFERENCE_SAMPLE_CUES = 24
    private const val CHEAP_TARGET_SAMPLE_CUES = 32
    private const val CHEAP_REFERENCE_OFFSET_CANDIDATES = 4
    private const val CHEAP_REFERENCE_MATCH_TOLERANCE_MS = 1_800L

    private const val FALLBACK_CANDIDATE_POLL_MS = 250L
    private const val FALLBACK_CANDIDATE_WAIT_MS = 10_000L

    private const val MIN_FULL_DIALOGUE_CUES = 8
    private const val MIN_FULL_DIALOGUE_CLASSIFICATION_SPAN_MS = 30_000L
    private const val MIN_FULL_DIALOGUE_DENSITY_PER_MINUTE = 2.0
    private const val MIN_LOW_DENSITY_DIALOGUE_CUES = 20
    private const val MIN_LOW_DENSITY_DENSITY_PER_MINUTE = 0.4
    private const val MIN_FULL_DIALOGUE_TEXT_RATIO = 0.45
    private const val MIN_INDEXED_REFERENCE_SPAN_MS = 45_000L

    private const val LIVE_REFERENCE_WAIT_MS = 12_000L
    private const val SPARSE_LIVE_REFERENCE_WAIT_MS = 60_000L
    private const val MIN_SPARSE_LIVE_REFERENCE_CUES = 8
    private const val MIN_SPARSE_LIVE_REFERENCE_SPAN_MS = 30_000L
    private const val LIVE_REFERENCE_POLL_MS = 500L
    private const val MIN_LIVE_REFERENCE_CUES = 20
    private const val MIN_LIVE_REFERENCE_SPAN_RATIO = 0.80

    private const val HTTP_429_RETRY_DELAY_MS = 900L
    private const val SUBTITLE_DOWNLOAD_TIMEOUT_MS = 15_000L
    private const val MAX_SUBTITLE_RESPONSE_BYTES = 4 * 1024 * 1024
    private const val MAX_RESOLVED_CACHE_ENTRIES = 4
    private const val MAX_PARSED_SUBTITLE_CACHE_ENTRIES = 8

    private val parsedSubtitleCacheLock = SynchronizedObject()
    private val referenceActivityLock = SynchronizedObject()
    private val parsedSubtitleCache = AutoSyncLruCache<ParsedSubtitleCacheKey, CachedParsedSubtitle>(MAX_PARSED_SUBTITLE_CACHE_ENTRIES)

    /**
     * The last results AutoSync applied, by stream and subtitle. Checking only the selected
     * subtitle again on the same stream (the player rebuilt after the app was in the background,
     * or the viewer switched back to it) reuses the result instead of analysing again.
     */
    private val resolvedCacheLock = SynchronizedObject()
    private val resolvedCache = AutoSyncLruCache<ResolvedCacheKey, AutoSyncResolvedTimeline>(MAX_RESOLVED_CACHE_ENTRIES)

    private val preparedIndexedRefLock = SynchronizedObject()
    private val preparedIndexedRefCache = ArrayList<PreparedIndexedRefEntry>(2)
    private val preparedIndexedRefInFlight =
        ArrayList<Pair<IndexedEmbeddedTimeline, kotlinx.coroutines.CompletableDeferred<PreparedIndexedReferences>>>(2)

    private class PreparedIndexedRefEntry(
        val timeline: IndexedEmbeddedTimeline,
        val prepared: PreparedIndexedReferences,
    )

    private data class PreparedIndexedReferences(
        val referenceTracks: List<ReferenceTrack>,
        val forcedFallbackTracks: List<ReferenceTrack>,
        val activityCache: MutableMap<String, AutoSyncTimelineRetimer.PreparedActivity?>,
    )

    internal suspend fun warmIndexedReferences(indexedTimeline: IndexedEmbeddedTimeline) {
        if (indexedTimeline.tracks.isEmpty()) return
        prepareIndexedReferences(indexedTimeline)
    }

    private suspend fun prepareIndexedReferences(
        indexedTimeline: IndexedEmbeddedTimeline,
    ): PreparedIndexedReferences {
        val owned = kotlinx.coroutines.CompletableDeferred<PreparedIndexedReferences>()
        val existing: kotlinx.coroutines.CompletableDeferred<PreparedIndexedReferences>? =
            synchronized(preparedIndexedRefLock) {
                for (i in preparedIndexedRefCache.indices) {
                    val entry = preparedIndexedRefCache[i]
                    if (entry.timeline === indexedTimeline) {
                        if (i != preparedIndexedRefCache.lastIndex) {
                            preparedIndexedRefCache.removeAt(i)
                            preparedIndexedRefCache.add(entry)
                        }
                        return entry.prepared
                    }
                }
                for (i in preparedIndexedRefInFlight.indices) {
                    val pair = preparedIndexedRefInFlight[i]
                    if (pair.first === indexedTimeline) {
                        return@synchronized pair.second
                    }
                }
                preparedIndexedRefInFlight.add(indexedTimeline to owned)
                null
            }

        if (existing != null) {
            return try {
                existing.await()
            } catch (cancel: CancellationException) {
                currentCoroutineContext().ensureActive()
                prepareIndexedReferences(indexedTimeline)
            }
        }

        try {
            val profiles = indexedTimeline.tracks.map(::buildReferenceProfile)
            fun toTracks(list: List<ReferenceProfile>): List<ReferenceTrack> =
                orderReferenceProfiles(list).map { it.track.copy(cues = it.track.cues.toList()) }

            val preferred = profiles.filter {
                it.fullDialogue && it.cueCount >= MIN_FULL_DIALOGUE_CUES && it.spanMs >= MIN_INDEXED_REFERENCE_SPAN_MS
            }
            val lowDensity = profiles.filter {
                it.lowDensityDialogueCandidate && it.spanMs >= MIN_INDEXED_REFERENCE_SPAN_MS
            }
            val sparse = profiles.filter {
                (it.forcedCandidate || it.unflaggedSparseCandidate) && it.spanMs >= MIN_INDEXED_REFERENCE_SPAN_MS
            }.distinctBy { it.track.key }

            val (rawRefs, rawForced) = when {
                preferred.isNotEmpty() -> toTracks(preferred) to toTracks(sparse)
                lowDensity.isNotEmpty() -> {
                    val keys = lowDensity.mapTo(hashSetOf()) { it.track.key }
                    toTracks(lowDensity) to toTracks(sparse.filterNot { it.track.key in keys })
                }
                else -> toTracks(sparse) to emptyList()
            }

            val activityCache = mutableMapOf<String, AutoSyncTimelineRetimer.PreparedActivity?>()
            val (referenceTracks, forcedFallbackTracks) = filterOutliersAndDeduplicate(
                referenceTracks = rawRefs,
                forcedFallbackTracks = rawForced,
                activityCache = activityCache,
            )

            val prepared = PreparedIndexedReferences(
                referenceTracks = referenceTracks,
                forcedFallbackTracks = forcedFallbackTracks,
                activityCache = activityCache,
            )
            synchronized(preparedIndexedRefLock) {
                preparedIndexedRefCache.removeAll { it.timeline === indexedTimeline }
                if (preparedIndexedRefCache.size >= 2) preparedIndexedRefCache.removeAt(0)
                preparedIndexedRefCache.add(PreparedIndexedRefEntry(indexedTimeline, prepared))
            }
            owned.complete(prepared)
            return prepared
        } finally {
            synchronized(preparedIndexedRefLock) {
                preparedIndexedRefInFlight.removeAll { it.second === owned }
            }
            owned.cancel()
        }
    }

    private suspend fun filterOutliersAndDeduplicate(
        referenceTracks: List<ReferenceTrack>,
        forcedFallbackTracks: List<ReferenceTrack>,
        activityCache: MutableMap<String, AutoSyncTimelineRetimer.PreparedActivity?>,
    ): Pair<List<ReferenceTrack>, List<ReferenceTrack>> {
        var refs = referenceTracks
        var forced = forcedFallbackTracks
        if (refs.size > 1 || forced.size > 1) {
            val unique = withContext(autoSyncCpuDispatcher) {
                distinctReferenceTracks(refs) to distinctReferenceTracks(forced)
            }
            refs = unique.first
            forced = unique.second
        }
        if (refs.size >= 3) {
            val consistencyContext = currentCoroutineContext()
            val outliers = withContext(autoSyncCpuDispatcher) {
                AutoSyncReferenceConsistency.findOutliers(
                    references = refs.mapNotNull { track ->
                        preparedReferenceActivity(track, activityCache)?.let {
                            AutoSyncReferenceConsistency.Reference(
                                key = track.key,
                                activity = it,
                                cueCount = track.cues.size,
                            )
                        }
                    },
                    cancellationCheck = { consistencyContext.ensureActive() },
                )
            }
            if (outliers.isNotEmpty()) {
                refs = refs.filterNot { it.key in outliers }
            }
        }
        return refs to forced
    }

    /** Records a verified applied timeline in the content-validated reuse cache. */
    internal fun recordAppliedTimeline(
        sourceKey: String,
        proposal: AutoSyncProgressiveProposal,
    ) {
        if (sourceKey.isBlank() || !proposal.isVerifiedFullLength) return
        val cacheKey = ResolvedCacheKey(
            sourceKey = sourceKey,
            subtitleKey = proposal.candidateKey,
            bodyDigest = proposal.bodyDigest,
        )
        val resolved = proposal.toResolvedTimeline().copy(reused = false)
        synchronized(resolvedCacheLock) {
            resolvedCache[cacheKey] = resolved
        }
    }

    internal fun clearCachesForTests() {
        synchronized(resolvedCacheLock) { resolvedCache.clear() }
        synchronized(parsedSubtitleCacheLock) { parsedSubtitleCache.clear() }
        synchronized(preparedIndexedRefLock) {
            preparedIndexedRefCache.clear()
            preparedIndexedRefInFlight.clear()
        }
    }

    suspend fun findTimelineRetime(
        sourceKey: String,
        selectedSubtitleUrl: String,
        selectedSubtitleHeaders: Map<String, String>,
        selectedSubtitleBodyDeferred: Deferred<String?>? = null,
        preferredLanguage: String?,
        alternativeSubtitles: List<AutoSyncSubtitleCandidate> = emptyList(),
        alternativeSubtitlesProvider: (() -> List<AutoSyncSubtitleCandidate>)? = null,
        onReferenceReady: () -> Unit = {},
        onNoSubtitleTracks: () -> Unit = {},
        onAnalysisOutcome: ((AutoSyncAnalysisOutcome) -> Unit)? = null,
        sourceHeaders: Map<String, String> = emptyMap(),
        /** False when the player does not feed [EmbeddedSubtitleCueStore] (mpv): indexed references only. */
        allowLiveReference: Boolean = true,
        /** Picks the playing episode's subtitle from a season pack. */
        episode: SubtitleEpisode? = null,
        alternativesLoading: () -> Boolean = { false },
        runId: Long = 0L,
        onProposal: ((AutoSyncProgressiveProposal) -> Unit)? = null,
        cacheOnReturn: Boolean = onProposal == null,
        clockMs: () -> Long = { autoSyncElapsedRealtimeMs() },
        sharedCandidateDeadlineMs: Long? = null,
        onDiagnostics: ((AutoSyncSearchDiagnostics) -> Unit)? = null,
    ): AutoSyncResolvedTimeline? {
        val selectedKey = AutoSyncSubtitleKey.of(selectedSubtitleUrl, selectedSubtitleHeaders)
        val singleSelectedMode = alternativeSubtitles.isEmpty() && alternativeSubtitlesProvider == null
        var nextProposalRevision = 0L

        val result = supervisorScope {
            val selectedSubtitleDeferred = async {
                val sharedBody = if (selectedSubtitleBodyDeferred != null) {
                    try {
                        selectedSubtitleBodyDeferred.await()
                    } catch (cancel: CancellationException) {
                        // If only the shared acquisition was cancelled, treat it as unavailable.
                        // If this matcher coroutine itself is cancelled, keep cancellation prompt.
                        currentCoroutineContext().ensureActive()
                        null
                    }
                } else {
                    null
                }

                if (selectedSubtitleBodyDeferred != null) {
                    sharedBody?.let { body ->
                        loadSelectedSubtitle(
                            episode = episode,
                            url = selectedSubtitleUrl,
                            headers = selectedSubtitleHeaders,
                            rawBodyOverride = body,
                        )
                    }
                } else {
                    loadSelectedSubtitle(
                        episode = episode,
                        url = selectedSubtitleUrl,
                        headers = selectedSubtitleHeaders,
                        languageHint = preferredLanguage,
                        bypassParsedCache = singleSelectedMode,
                    )
                }
            }

            // For single-selection checks, establish fresh content identity before consulting
            // the resolved cache so a mutated payload at the same URL never reuses stale timing.
            var preloadedSelected: LoadedSubtitle? = null
            var preloadedSelectedResolved = false
            if (singleSelectedMode) {
                val loadedSelected = selectedSubtitleDeferred.await()
                preloadedSelected = loadedSelected
                preloadedSelectedResolved = true
                if (loadedSelected != null) {
                    val digest = AutoSyncContentDigest.of(loadedSelected.rawBody, loadedSelected.cues)
                    val cacheKey = ResolvedCacheKey(sourceKey, selectedKey, digest)
                    val cached = synchronized(resolvedCacheLock) { resolvedCache[cacheKey] }
                    if (cached != null) {
                        val reusedResolved = cached.copy(
                            subtitleHeaders = selectedSubtitleHeaders,
                            subtitleBody = loadedSelected.rawBody ?: cached.subtitleBody,
                            reused = true,
                        )
                        onProposal?.invoke(
                            AutoSyncProgressiveProposal(
                                runId = runId,
                                revision = ++nextProposalRevision,
                                candidateKey = selectedKey,
                                subtitleUrl = reusedResolved.subtitleUrl,
                                subtitleHeaders = reusedResolved.subtitleHeaders,
                                subtitleLanguage = preferredLanguage.orEmpty(),
                                subtitleName = "Selected",
                                subtitleBody = reusedResolved.subtitleBody,
                                bodyDigest = digest,
                                timeline = reusedResolved.timeline,
                                sampledReference = reusedResolved.sampledReference,
                                partial = reusedResolved.partial,
                                spanRatio = reusedResolved.spanRatio,
                                qualityScore = reusedResolved.qualityScore,
                                medianResidualMs = reusedResolved.timeline.medianGroupResidualMs,
                                targetCoverage = reusedResolved.timeline.targetCoverage,
                                referenceCoverage = reusedResolved.timeline.referenceCoverage,
                                reused = true,
                            ),
                        )
                        return@supervisorScope reusedResolved
                    }
                }
            }

            val indexedTimelineDeferred = async {
                EmbeddedSubtitleTimelineLoader.load(
                    sourceUrl = sourceKey,
                    sourceHeaders = sourceHeaders,
                )
            }

            fun candidateKey(candidate: AutoSyncSubtitleCandidate): AutoSyncSubtitleKey =
                AutoSyncSubtitleKey.of(candidate.url, candidate.headers)

            // Overlap same-language candidate downloads with embedded timeline indexing.
            // Scoring remains entirely V2.
            val alternativeDownloadSemaphore = Semaphore(MAX_PARALLEL_ALTERNATIVE_DOWNLOADS)
            val alternativeParseSemaphore = Semaphore(MAX_PARALLEL_ALTERNATIVE_PARSES)
            val prefetchedAlternativeLoads =
                linkedMapOf<AutoSyncSubtitleKey, Deferred<LoadedSubtitle?>>()

            fun currentPrefetchCandidates(): List<AutoSyncSubtitleCandidate> {
                val snapshot =
                    (alternativeSubtitlesProvider?.invoke() ?: alternativeSubtitles)
                        .distinctBy(::candidateKey)
                val language =
                    snapshot.firstOrNull { candidateKey(it) == selectedKey }
                        ?.language
                        ?.takeIf { it.isNotBlank() }
                        ?: snapshot.firstOrNull { it.url == selectedSubtitleUrl }
                            ?.language
                            ?.takeIf { it.isNotBlank() }
                        ?: preferredLanguage?.takeIf { it.isNotBlank() }

                return snapshot
                    .asSequence()
                    .filter { it.url.isNotBlank() && candidateKey(it) != selectedKey }
                    .filter { candidate ->
                        language.isNullOrBlank() ||
                            SubtitleLanguageMatching.matchesLanguageCode(
                                candidate.language,
                                language,
                            )
                    }
                    .distinctBy(::candidateKey)
                    .toList()
            }

            fun loadAlternative(candidate: AutoSyncSubtitleCandidate) = async {
                loadSelectedSubtitle(
                    episode = episode,
                    url = candidate.url,
                    headers = candidate.headers,
                    languageHint = candidate.language,
                    downloadSemaphore = alternativeDownloadSemaphore,
                    parseSemaphore = alternativeParseSemaphore,
                )
            }

            // Bound speculative memory as well as network concurrency. Completed
            // prefetches keep the entire parsed file alive until indexing finishes.
            while (!indexedTimelineDeferred.isCompleted) {
                for (candidate in currentPrefetchCandidates()) {
                    if (indexedTimelineDeferred.isCompleted ||
                        prefetchedAlternativeLoads.size >= MAX_PARALLEL_ALTERNATIVE_DOWNLOADS
                    ) break
                    val key = candidateKey(candidate)
                    prefetchedAlternativeLoads.getOrPut(key) { loadAlternative(candidate) }
                }
                if (!alternativesLoading() ||
                    prefetchedAlternativeLoads.size >= MAX_PARALLEL_ALTERNATIVE_DOWNLOADS
                ) break
                withTimeoutOrNull(FALLBACK_CANDIDATE_POLL_MS) { indexedTimelineDeferred.await() }
            }
            val indexedTimeline = indexedTimelineDeferred.await()
            var selectedResolved = preloadedSelectedResolved || selectedSubtitleDeferred.isCompleted
            var selected =
                when {
                    preloadedSelectedResolved -> preloadedSelected
                    selectedResolved -> selectedSubtitleDeferred.await()
                    else -> null
                }
            suspend fun consumeSelectedIfCompleted(): Boolean {
                if (selectedResolved) {
                    return true
                }
                if (!selectedSubtitleDeferred.isCompleted) return false

                selected = selectedSubtitleDeferred.await()
                selectedResolved = true
                return true
            }

            fun currentExternalCandidates(): List<AutoSyncSubtitleCandidate> =
                (alternativeSubtitlesProvider?.invoke() ?: alternativeSubtitles)
                    .distinctBy(::candidateKey)

            fun selectedLanguage(
                candidates: List<AutoSyncSubtitleCandidate>,
            ): String? =
                candidates.firstOrNull { candidateKey(it) == selectedKey }
                    ?.language
                    ?.takeIf { it.isNotBlank() }
                    ?: candidates.firstOrNull { it.url == selectedSubtitleUrl }
                        ?.language
                        ?.takeIf { it.isNotBlank() }
                    ?: preferredLanguage?.takeIf { it.isNotBlank() }

            fun sameLanguageAlternatives(
                candidates: List<AutoSyncSubtitleCandidate>,
                language: String?,
            ): List<AutoSyncSubtitleCandidate> =
                candidates
                    .asSequence()
                    .filter { it.url.isNotBlank() && candidateKey(it) != selectedKey }
                    .filter { candidate ->
                        language.isNullOrBlank() ||
                            SubtitleLanguageMatching.matchesLanguageCode(
                                candidate.language,
                                language,
                            )
                    }
                    .distinctBy(::candidateKey)
                    .toList()

            var availableCandidates = currentExternalCandidates()
            var language = selectedLanguage(availableCandidates)
            var alternatives = sameLanguageAlternatives(availableCandidates, language)
            // Providers emit incrementally. Reuse one shared grace budget across retries/formats
            // while a fetch is actually in progress; never add a fixed wait after completion.
            val candidateDeadline = sharedCandidateDeadlineMs ?: (clockMs() + FALLBACK_CANDIDATE_WAIT_MS)
            fun remainingCandidateWait(): Long =
                if (alternativeSubtitlesProvider != null && alternativesLoading()) {
                    (candidateDeadline - clockMs()).coerceAtLeast(0L)
                } else {
                    0L
                }

            suspend fun awaitSameLanguageAlternatives() {
                if (
                    alternativeSubtitlesProvider == null ||
                    alternatives.isNotEmpty() ||
                    selected != null
                ) {
                    return
                }

                while (alternatives.isEmpty() && selected == null) {
                    availableCandidates = currentExternalCandidates()
                    language = selectedLanguage(availableCandidates)
                    alternatives = sameLanguageAlternatives(availableCandidates, language)
                    if (alternatives.isNotEmpty()) break
                    if (consumeSelectedIfCompleted() && selected != null) break

                    val remainingMs = remainingCandidateWait()
                    if (remainingMs <= 0L) break
                    val waitSliceMs = minOf(FALLBACK_CANDIDATE_POLL_MS, remainingMs)

                    if (!selectedResolved) {
                        // Polling the provider must not hide a selected request that becomes
                        // usable in the meantime. Timeout only cancels this waiter, not the
                        // selected deferred itself.
                        withTimeoutOrNull(waitSliceMs) {
                            selectedSubtitleDeferred.await()
                        }
                        consumeSelectedIfCompleted()
                    } else {
                        delay(waitSliceMs)
                    }
                }

            }

            if (selected == null) {
                awaitSameLanguageAlternatives()
            }

            var seedTarget = selected?.cues

            if (seedTarget.isNullOrEmpty()) {
                val pendingSeedLoads = linkedMapOf<AutoSyncSubtitleKey, Deferred<LoadedSubtitle?>>()

                if (!selectedResolved) {
                    pendingSeedLoads[selectedKey] = selectedSubtitleDeferred
                }
                alternatives.forEach { candidate ->
                    val key = candidateKey(candidate)
                    prefetchedAlternativeLoads[key]?.let { job ->
                        pendingSeedLoads.autoSyncPutIfAbsent(key, job)
                    }
                }

                // A fast index can finish before any prefetch. Keep filling failed slots
                // until a usable timeline arrives or every known alternative has failed.
                var remaining = alternatives.filterNot { candidateKey(it) in prefetchedAlternativeLoads }.iterator()
                while (seedTarget.isNullOrEmpty()) {
                    while (pendingSeedLoads.size < MAX_PARALLEL_ALTERNATIVE_DOWNLOADS && remaining.hasNext()) {
                        val candidate = remaining.next()
                        val key = candidateKey(candidate)
                        val job = loadAlternative(candidate)
                        prefetchedAlternativeLoads[key] = job
                        pendingSeedLoads[key] = job
                    }
                    if (pendingSeedLoads.isEmpty()) {
                        val waitMs = remainingCandidateWait()
                        availableCandidates = currentExternalCandidates()
                        alternatives = sameLanguageAlternatives(availableCandidates, language)
                        remaining = alternatives.filterNot { candidateKey(it) in prefetchedAlternativeLoads }.iterator()
                        if (!remaining.hasNext()) {
                            if (waitMs == 0L) break
                            delay(minOf(waitMs, FALLBACK_CANDIDATE_POLL_MS))
                        }
                        continue
                    }
                    val completed = select<Pair<AutoSyncSubtitleKey, LoadedSubtitle?>> {
                        pendingSeedLoads.forEach { (key, job) ->
                            job.onAwait { key to it }
                        }
                    }
                    pendingSeedLoads.remove(completed.first)

                    if (completed.first == selectedKey) {
                        selectedResolved = true
                        selected = completed.second
                    }

                    completed.second?.let { loaded ->
                        seedTarget = loaded.cues
                    }
                }
            }

            // Preserve the original selected-subtitle fallback when every speculative seed
            // failed, but always consume an already-completed result instead of skipping it.
            if (seedTarget.isNullOrEmpty() && !selectedResolved) {
                selected = selectedSubtitleDeferred.await()
                selectedResolved = true
                seedTarget = selected?.cues
            }

            if (seedTarget.isNullOrEmpty()) {
                prefetchedAlternativeLoads.values.forEach { it.cancel() }
                selectedSubtitleDeferred.cancel()
                onAnalysisOutcome?.invoke(AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE)
                return@supervisorScope null
            }

            var referenceTracks: List<ReferenceTrack> = emptyList()
            var forcedFallbackTracks: List<ReferenceTrack> = emptyList()
            var referenceActivityCache =
                mutableMapOf<String, AutoSyncTimelineRetimer.PreparedActivity?>()
            var usedIndexedReferences = false

            if (indexedTimeline != null && indexedTimeline.tracks.isNotEmpty()) {
                val preparedIndexed = prepareIndexedReferences(indexedTimeline)
                if (preparedIndexed.referenceTracks.isNotEmpty()) {
                    referenceTracks = preparedIndexed.referenceTracks
                    forcedFallbackTracks = preparedIndexed.forcedFallbackTracks
                    referenceActivityCache = preparedIndexed.activityCache
                    usedIndexedReferences = true
                }
            }

            if (referenceTracks.isEmpty() && allowLiveReference) {
                val useSparseLiveReference =
                    indexedTimeline?.source == "matroska-cues-no-subtitle-entries"
                val liveSelection = awaitNearCompleteLiveReferences(
                    sourceKey = sourceKey,
                    preferredLanguage = preferredLanguage,
                    target = seedTarget,
                    waitMs = when {
                        useSparseLiveReference -> SPARSE_LIVE_REFERENCE_WAIT_MS
                        indexedTimeline?.skipLiveFallbackWait == true -> 0L
                        else -> LIVE_REFERENCE_WAIT_MS
                    },
                    allowSparseLiveReference = useSparseLiveReference,
                )
                referenceTracks = liveSelection.primary
                forcedFallbackTracks = liveSelection.forcedFallback
            }

            if (referenceTracks.isEmpty()) {
                val noSubtitleTracks = indexedTimeline?.noSubtitleTracks == true
                if (noSubtitleTracks) {
                    onNoSubtitleTracks()
                    onAnalysisOutcome?.invoke(AutoSyncAnalysisOutcome.NO_SUBTITLE_TRACKS)
                } else {
                    onAnalysisOutcome?.invoke(AutoSyncAnalysisOutcome.NO_USABLE_REFERENCE)
                }
                prefetchedAlternativeLoads.values.forEach { it.cancel() }
                selectedSubtitleDeferred.cancel()
                return@supervisorScope null
            }

            onReferenceReady()
            if (!usedIndexedReferences) {
                val filtered = filterOutliersAndDeduplicate(
                    referenceTracks = referenceTracks,
                    forcedFallbackTracks = forcedFallbackTracks,
                    activityCache = referenceActivityCache,
                )
                referenceTracks = filtered.first
                forcedFallbackTracks = filtered.second
            }

            // The Nuvio-selected subtitle is usually automatic, so treat it as one timing
            // candidate rather than giving it expensive V2 priority. Consume any completion
            // that occurred while reference preparation was running before refreshing providers.
            consumeSelectedIfCompleted()
            awaitSameLanguageAlternatives()

            val selectedCandidateMetadata =
                availableCandidates.firstOrNull { candidateKey(it) == selectedKey }
                    ?: AutoSyncSubtitleCandidate(
                        url = selectedSubtitleUrl,
                        language = language ?: preferredLanguage.orEmpty(),
                        name = "Selected",
                        headers = selectedSubtitleHeaders,
                    )

            // Put the selected subtitle into the same pool. It remains eligible, but is no
            // longer privileged merely because Nuvio auto-selected it.
            alternatives = (alternatives + selectedCandidateMetadata)
                .distinctBy(::candidateKey)

            val pipelineContext = currentCoroutineContext()

            val candidateByKey = linkedMapOf<AutoSyncSubtitleKey, AutoSyncSubtitleCandidate>()
            val candidateOrder = linkedMapOf<AutoSyncSubtitleKey, Int>()
            var nextCandidateIndex = 0

            fun registerCandidate(candidate: AutoSyncSubtitleCandidate) {
                if (candidate.url.isBlank()) return
                val key = candidateKey(candidate)
                if (key in candidateByKey) return
                candidateByKey[key] = candidate
                candidateOrder[key] = nextCandidateIndex++
            }

            alternatives.forEach(::registerCandidate)

            fun refreshCandidatePool() {
                if (alternativeSubtitlesProvider == null) return
                availableCandidates = currentExternalCandidates()
                language = selectedLanguage(availableCandidates)
                val refreshed =
                    sameLanguageAlternatives(availableCandidates, language) +
                        selectedCandidateMetadata
                refreshed.distinctBy(::candidateKey).forEach(::registerCandidate)
            }

            val admittedKeys = hashSetOf<AutoSyncSubtitleKey>()
            val scheduledKeys = hashSetOf<AutoSyncSubtitleKey>()
            val activeLoads = linkedMapOf<AutoSyncSubtitleKey, Deferred<LoadedSubtitle?>>()

            // Do not starve an already-parsed selected subtitle behind speculative prefetches.
            // This changes only readiness order; matching and scoring remain identical.
            if (selected != null) {
                activeLoads[selectedKey] = selectedSubtitleDeferred
                scheduledKeys += selectedKey
            }

            prefetchedAlternativeLoads.forEach { (key, job) ->
                if (key in candidateByKey) {
                    activeLoads[key] = job
                    scheduledKeys += key
                } else {
                    job.cancel()
                }
            }
            // Drop map references to prefetched deferreds once transferred so completed
            // bodies are not retained past consumption.
            prefetchedAlternativeLoads.clear()

            fun scheduleMoreLoads() {
                refreshCandidatePool()
                val candidatesToSchedule = candidateByKey.entries.filter { (key, _) ->
                    key !in scheduledKeys && key !in admittedKeys
                }

                for ((key, candidate) in candidatesToSchedule) {
                    if (activeLoads.size >= MAX_PARALLEL_ALTERNATIVE_DOWNLOADS) break

                    scheduledKeys += key
                    activeLoads[key] = if (key == selectedKey) {
                        selectedSubtitleDeferred
                    } else {
                        loadAlternative(candidate)
                    }
                }
            }

            val timingFamilies = mutableListOf<CandidateTimingFamilyState>()
            val queuedPairs = mutableListOf<PairHypothesis>()
            val activePairJobs =
                linkedMapOf<Int, Deferred<CompletedPairEvaluation>>()
            val activePairPriorities = mutableMapOf<Int, Double>()
            val activePairFamilies = mutableMapOf<Int, CandidateTimingFamilyState>()
            var nextPairJobId = 0
            var evaluatedPairs = 0
            var peakPairWorkers = 0
            var peakRetainedBytes = 0L
            var peakRetainedBodies = 0
            var bestFamily: CandidateTimingFamilyState? = null
            var bestMatch: TimelineRetimeMatch? = null

            fun estimateFamilyRetainedBytes(family: CandidateTimingFamilyState): Long {
                var bytes = 0L
                for (member in family.members) {
                    bytes += (member.rawBody?.length?.toLong() ?: 0L) * 2L
                    bytes += member.cues.size.toLong() * 48L
                }
                family.targetActivity?.let { activity ->
                    bytes += (activity.coarse.packed.size + activity.fine.packed.size).toLong() * 8L
                    bytes += (activity.coarse.wordPrefix.size + activity.fine.wordPrefix.size).toLong() * 4L
                    bytes += activity.starts.size.toLong() * 8L
                }
                return bytes
            }

            fun recordMemoryWatermark() {
                if (onDiagnostics == null) return
                var totalBytes = 0L
                var bodyCount = 0
                for (family in timingFamilies) {
                    totalBytes += estimateFamilyRetainedBytes(family)
                    bodyCount += family.members.count { it.rawBody != null }
                }
                if (totalBytes > peakRetainedBytes) peakRetainedBytes = totalBytes
                if (bodyCount > peakRetainedBodies) peakRetainedBodies = bodyCount
            }

            fun hasPendingPairsFor(family: CandidateTimingFamilyState): Boolean =
                activePairFamilies.values.any { it === family } ||
                    queuedPairs.any { it.family === family }

            fun releaseFamilyResourcesIfUnused(family: CandidateTimingFamilyState?) {
                if (family == null || family === bestFamily) return
                if (hasPendingPairsFor(family)) return
                val needForForcedFallback =
                    forcedFallbackTracks.isNotEmpty() && bestMatch?.timeline?.confident != true
                family.preflightEvidenceByReferenceKey = emptyMap()
                if (!needForForcedFallback || family.abandoned) {
                    family.targetActivity = null
                    family.members.forEach { member ->
                        member.rawBody = null
                        member.cues = emptyList()
                    }
                }
            }

            fun resolveWinningProposal(
                family: CandidateTimingFamilyState,
                match: TimelineRetimeMatch,
                revision: Long,
            ): AutoSyncProgressiveProposal? {
                if (!match.timeline.confident) return null
                val preferredMember =
                    family.members.minByOrNull { it.index } ?: family.representative
                val resolvedMember: LoadedAlternative
                val resolvedMatch: TimelineRetimeMatch
                if (preferredMember === family.representative) {
                    resolvedMember = preferredMember
                    resolvedMatch = match
                } else {
                    val converted = reuseShiftEquivalentMatch(
                        match = match,
                        representativeTarget = family.representative.cues,
                        target = preferredMember.cues,
                    )
                    if (converted != null) {
                        resolvedMember = preferredMember
                        resolvedMatch = converted
                    } else {
                        // Never pair a representative timeline with a different member if shift
                        // conversion fails: use the representative's own payload or skip.
                        if (family.representative.cues.isEmpty()) return null
                        resolvedMember = family.representative
                        resolvedMatch = match
                    }
                }

                val effectiveHeaders = if (resolvedMember.key == selectedKey) {
                    selectedSubtitleHeaders
                } else {
                    resolvedMember.candidate.headers
                }
                val quality = directTimelineQualityScore(resolvedMatch)
                return AutoSyncProgressiveProposal(
                    runId = runId,
                    revision = revision,
                    candidateKey = resolvedMember.key,
                    subtitleUrl = resolvedMember.candidate.url,
                    subtitleHeaders = effectiveHeaders,
                    subtitleLanguage = resolvedMember.candidate.language,
                    subtitleName = resolvedMember.candidate.name,
                    subtitleBody = resolvedMember.rawBody,
                    bodyDigest = resolvedMember.bodyDigest,
                    timeline = resolvedMatch.timeline,
                    sampledReference = resolvedMatch.track.sampled,
                    partial = resolvedMatch.partial,
                    spanRatio = resolvedMatch.spanRatio,
                    qualityScore = quality,
                    medianResidualMs = resolvedMatch.timeline.medianGroupResidualMs,
                    targetCoverage = resolvedMatch.timeline.targetCoverage,
                    referenceCoverage = resolvedMatch.timeline.referenceCoverage,
                    reused = false,
                )
            }

            val pairComparator =
                compareBy<PairHypothesis> {
                    // A family with exactly one usable attempt needs one more usable reference
                    // before the existing nonexceptional checkpoint can authorize stopping.
                    // Prioritize only that bounded continuation; never drop or cap other work.
                    if (
                        it.family.completedUsableAttempts in
                            1 until REFERENCE_SEARCH_CHECKPOINT
                    ) {
                        1
                    } else {
                        0
                    }
                }
                    .thenBy { it.schedulingScore }
                    .thenBy { it.rankedReference.cheapAffinity }
                    .thenBy { it.rankedReference.suitability }
                    .thenBy { if (it.preflightChampion) 1 else 0 }
                    .thenBy { -it.family.representative.index }
                    .thenBy { it.rankedReference.track.key }

            suspend fun admitLoadedCandidate(
                key: AutoSyncSubtitleKey,
                candidate: AutoSyncSubtitleCandidate,
                loaded: LoadedSubtitle,
            ) {
                admittedKeys += key
                val index = candidateOrder[key] ?: return
                val alternative = LoadedAlternative(
                    index = index,
                    key = key,
                    candidate = candidate,
                    cues = loaded.cues,
                    cueCount = loaded.cues.size,
                    rawBody = loaded.rawBody,
                    bodyDigest = AutoSyncContentDigest.of(loaded.rawBody, loaded.cues),
                )

                val equivalent = timingFamilies.firstOrNull { family ->
                    family.representative.cues.isNotEmpty() &&
                        constantTimelineShiftMs(
                            family.representative.cues,
                            loaded.cues,
                        ) != null
                }
                if (equivalent != null) {
                    val previousPreferredIndex = equivalent.members.minOfOrNull { it.index } ?: Int.MAX_VALUE
                    equivalent.members += alternative
                    if (
                        equivalent === bestFamily &&
                        bestMatch != null &&
                        onProposal != null &&
                        alternative.index < previousPreferredIndex
                    ) {
                        resolveWinningProposal(
                            family = equivalent,
                            match = bestMatch!!,
                            revision = ++nextProposalRevision,
                        )?.let(onProposal)
                    } else if (equivalent !== bestFamily && !hasPendingPairsFor(equivalent)) {
                        releaseFamilyResourcesIfUnused(equivalent)
                    }
                    recordMemoryWatermark()
                    return
                }

                val targetActivity = withContext(autoSyncCpuDispatcher) {
                    AutoSyncTimelineRetimer.prepareUnitActivity(loaded.cues)
                }

                val preflightResult = if (targetActivity != null) {
                    withContext(autoSyncCpuDispatcher) {
                        AutoSyncDelayPreflight.evaluate(
                            referenceTracks = referenceTracks,
                            target = loaded.cues,
                            referenceActivityCache = referenceActivityCache,
                            preparedTargetActivity = targetActivity,
                            cancellationCheck = { pipelineContext.ensureActive() },
                        )
                    }
                } else {
                    AutoSyncDelayPreflight.Result(
                        best = null,
                        evidenceByReferenceKey = emptyMap(),
                    )
                }
                val preflight = preflightResult.best

                val rankedReferences = withContext(autoSyncCpuDispatcher) {
                    rankReferenceCandidates(
                        target = loaded.cues,
                        referenceTracks = referenceTracks,
                        preferredReferenceKey = preflight?.referenceKey,
                    )
                }

                val family = CandidateTimingFamilyState(
                    representative = alternative,
                    members = mutableListOf(alternative),
                    targetActivity = targetActivity,
                    preflight = preflight,
                    preflightEvidenceByReferenceKey =
                        preflightResult.evidenceByReferenceKey,
                    rankedReferences = rankedReferences,
                )
                timingFamilies += family

                rankedReferences.forEach { ranked ->
                    val isPreflightChampion =
                        preflight?.referenceKey == ranked.track.key
                    val evidence =
                        preflightResult.evidenceByReferenceKey[ranked.track.key]
                    val championHint =
                        preflight?.takeIf { isPreflightChampion }
                    queuedPairs += PairHypothesis(
                        family = family,
                        rankedReference = ranked,
                        preflightHint = evidence?.validatedAlignment?.let { alignment ->
                            AutoSyncDelayPreflight.Match(
                                referenceKey = ranked.track.key,
                                alignment = alignment,
                            )
                        },
                        preflightEvidence = evidence?.search,
                        preflightChampion = isPreflightChampion,
                        schedulingScore = maxOf(
                            ranked.cheapAffinity,
                            championHint?.score ?: Double.NEGATIVE_INFINITY,
                        ),
                    )
                }
                recordMemoryWatermark()
            }

            fun startPairJobs() {
                while (
                    activePairJobs.size < MAX_PARALLEL_ALTERNATIVE_MATCHES &&
                    queuedPairs.isNotEmpty()
                ) {
                    val hypothesis = queuedPairs.maxWithOrNull(pairComparator) ?: break
                    queuedPairs.remove(hypothesis)

                    val referenceKey = hypothesis.rankedReference.track.key
                    if (!hypothesis.family.startedReferenceKeys.add(referenceKey)) continue

                    val jobId = nextPairJobId++
                    activePairPriorities[jobId] = hypothesis.schedulingScore
                    activePairFamilies[jobId] = hypothesis.family
                    val cuesSnapshot = hypothesis.family.representative.cues
                    val activitySnapshot = hypothesis.family.targetActivity
                    activePairJobs[jobId] = async(autoSyncCpuDispatcher) {
                        val representative = hypothesis.family.representative
                        val evaluation = evaluatePair(
                            label =
                                "PAIR[${representative.index}/$referenceKey]",
                            url = representative.candidate.url,
                            target = cuesSnapshot,
                            rankedReference = hypothesis.rankedReference,
                            referenceActivityCache = referenceActivityCache,
                            preflightHint = hypothesis.preflightHint,
                            preflightEvidence = hypothesis.preflightEvidence,
                            allowPrecomputedDelayFastPath = hypothesis.preflightChampion,
                            preparedTargetActivity = activitySnapshot,
                        )
                        CompletedPairEvaluation(
                            hypothesis = hypothesis,
                            evaluation = evaluation,
                        )
                    }
                }
                peakPairWorkers = maxOf(peakPairWorkers, activePairJobs.size)
            }

            fun isBetterMatch(
                candidate: TimelineRetimeMatch,
                current: TimelineRetimeMatch?,
                sameTarget: Boolean,
            ): Boolean {
                if (current == null) return true
                if (candidate.timeline.confident != current.timeline.confident) {
                    return candidate.timeline.confident
                }
                if (!sameTarget && candidate.partial != current.partial) return !candidate.partial
                if (sameTarget) {
                    preferTighterFitOnDisagreement(candidate.timeline, current.timeline)
                        ?.let { preferCandidate ->
                            return preferCandidate
                        }
                }
                val candidateQuality = directTimelineQualityScore(candidate)
                val currentQuality = directTimelineQualityScore(current)
                if (candidateQuality != currentQuality) {
                    return candidateQuality > currentQuality
                }
                return candidate.track.key < current.track.key
            }

            suspend fun evaluateForcedReferenceFallback():
                Pair<CandidateTimingFamilyState, TimelineRetimeMatch>? {
                if (forcedFallbackTracks.isEmpty() || timingFamilies.isEmpty()) return null

                var fallbackBestFamily: CandidateTimingFamilyState? = null
                var fallbackBestMatch: TimelineRetimeMatch? = null
                var fallbackPairs = 0

                for (family in timingFamilies) {
                    pipelineContext.ensureActive()
                    val target = family.representative.cues
                    if (target.isEmpty()) continue
                    val preflightResult =
                        if (family.targetActivity != null) {
                            withContext(autoSyncCpuDispatcher) {
                                AutoSyncDelayPreflight.evaluate(
                                    referenceTracks = forcedFallbackTracks,
                                    target = target,
                                    referenceActivityCache = referenceActivityCache,
                                    preparedTargetActivity = family.targetActivity,
                                    cancellationCheck = { pipelineContext.ensureActive() },
                                )
                            }
                        } else {
                            AutoSyncDelayPreflight.Result(
                                best = null,
                                evidenceByReferenceKey = emptyMap(),
                            )
                        }
                    val preflight = preflightResult.best
                    val rankedReferences = withContext(autoSyncCpuDispatcher) {
                        rankReferenceCandidates(
                            target = target,
                            referenceTracks = forcedFallbackTracks,
                            preferredReferenceKey = preflight?.referenceKey,
                        )
                    }

                    for (ranked in rankedReferences) {
                        pipelineContext.ensureActive()
                        val referenceKey = ranked.track.key
                        val evidence = preflightResult.evidenceByReferenceKey[referenceKey]
                        val isPreflightChampion = preflight?.referenceKey == referenceKey
                        val evaluation = evaluatePair(
                            label =
                                "FORCED PAIR[${family.representative.index}/$referenceKey]",
                            url = family.representative.candidate.url,
                            target = target,
                            rankedReference = ranked,
                            referenceActivityCache = referenceActivityCache,
                            preflightHint = evidence?.validatedAlignment?.let { alignment ->
                                AutoSyncDelayPreflight.Match(
                                    referenceKey = referenceKey,
                                    alignment = alignment,
                                )
                            },
                            preflightEvidence = evidence?.search,
                            allowPrecomputedDelayFastPath = isPreflightChampion,
                            preparedTargetActivity = family.targetActivity,
                        )
                        fallbackPairs++

                        val match = evaluation.match
                        if (
                            match != null &&
                            match.timeline.confident &&
                            isBetterMatch(
                                match,
                                fallbackBestMatch,
                                sameTarget = family === fallbackBestFamily,
                            )
                        ) {
                            fallbackBestMatch = match
                            fallbackBestFamily = family
                        }
                    }
                }

                val family = fallbackBestFamily ?: return null
                val match = fallbackBestMatch ?: return null
                return family to match
            }

            // Separate permission to display from permission to stop searching.
            // Ordinary strong matches display immediately via onProposal while the search
            // continues until an exceptional full-length match, exhaustion, or deadline.
            fun canStopForFamily(
                family: CandidateTimingFamilyState,
                match: TimelineRetimeMatch,
            ): Boolean {
                if (match.partial || match.track.sampled) return false
                if (isExceptionalMatch(match)) return true
                // In progressive mode, or while more downloads/candidates are still pending,
                // never settle early on a merely "good" match.
                if (onProposal != null) return false
                if (activeLoads.isNotEmpty() || scheduledKeys.size < candidateByKey.size) return false
                val requiredAttempts =
                    minOf(REFERENCE_SEARCH_CHECKPOINT, family.rankedReferences.size)
                if (family.completedUsableAttempts < requiredAttempts) {
                    return false
                }
                return isStrongCheckpointMatch(match) ||
                    isAsymmetricReferenceCheckpointMatch(
                        match,
                        targetCueCount = family.representative.cueCount,
                    )
            }

            fun hasEqualOrHigherPriorityOutstanding(
                family: CandidateTimingFamilyState,
            ): Boolean {
                val threshold = family.bestSchedulingScore
                if (!threshold.isFinite()) return true
                return queuedPairs.any { it.schedulingScore >= threshold } ||
                    activePairPriorities.values.any { it >= threshold }
            }

            fun recordCompletedPair(
                completed: CompletedPairEvaluation,
            ) {
                evaluatedPairs++

                val family = completed.hypothesis.family
                val pairMatch = completed.evaluation.match
                family.evaluatedPairs++
                if (
                    AutoSyncNoFitTracker.confirmsNoFit(
                        result = pairMatch?.timeline,
                        sampledReference = completed.hypothesis.rankedReference.track.sampled,
                    )
                ) {
                    family.noFitPairs++
                }
                if (pairMatch != null) {
                    family.completedUsableAttempts++
                    if (isBetterMatch(pairMatch, family.best, sameTarget = true)) {
                        family.best = pairMatch
                        family.bestSchedulingScore = completed.hypothesis.schedulingScore
                    }
                }

                val familyBest = family.best
                if (
                    familyBest != null &&
                    familyBest.timeline.confident &&
                    isBetterMatch(familyBest, bestMatch, sameTarget = family === bestFamily)
                ) {
                    val previousBestFamily = bestFamily
                    bestMatch = familyBest
                    bestFamily = family
                    if (previousBestFamily !== family) {
                        releaseFamilyResourcesIfUnused(previousBestFamily)
                    }
                    // Release non-winning families that were only retained for forced fallback.
                    if (forcedFallbackTracks.isNotEmpty()) {
                        timingFamilies.forEach { other ->
                            if (other !== bestFamily) releaseFamilyResourcesIfUnused(other)
                        }
                    }
                    if (onProposal != null) {
                        resolveWinningProposal(
                            family = family,
                            match = familyBest,
                            revision = ++nextProposalRevision,
                        )?.let { proposal ->
                            onProposal.invoke(proposal)
                        }
                    }
                }

                if (
                    !family.abandoned &&
                    familyBest?.timeline?.confident != true &&
                    AutoSyncNoFitTracker.isNoFit(pairMatch?.timeline)
                ) {
                    val referenceActivity = preparedReferenceActivity(
                        completed.hypothesis.rankedReference.track,
                        referenceActivityCache,
                    )
                    if (referenceActivity != null && family.noFit.recordNoFit(referenceActivity)) {
                        family.abandoned = true
                        queuedPairs.removeAll { it.family === family }
                    }
                }

                releaseFamilyResourcesIfUnused(family)
                recordMemoryWatermark()
            }

            suspend fun drainCompletedPairs() {
                val completedIds = activePairJobs
                    .filterValues { it.isCompleted }
                    .keys
                    .toList()

                for (jobId in completedIds) {
                    val job = activePairJobs.remove(jobId) ?: continue
                    activePairPriorities.remove(jobId)
                    activePairFamilies.remove(jobId)
                    recordCompletedPair(job.await())
                }
            }

            fun findStopFamily(): CandidateTimingFamilyState? {
                val exceptional = timingFamilies.firstOrNull { family ->
                    family.best?.let { !it.partial && !it.track.sampled && isExceptionalMatch(it) } == true
                }
                if (exceptional != null) return exceptional

                return timingFamilies
                    .asSequence()
                    .filter { family ->
                        val match = family.best ?: return@filter false
                        match.timeline.confident &&
                            canStopForFamily(family, match) &&
                            !hasEqualOrHigherPriorityOutstanding(family)
                    }
                    .maxByOrNull { it.bestSchedulingScore }
            }

            scheduleMoreLoads()
            startPairJobs()

            fun authoritativeStopFamily(): CandidateTimingFamilyState? =
                findStopFamily()

            var strongStop = false
            try {
                while (!strongStop) {
                    // Pair workers may finish while candidate preparation is running. Always
                    // consume those results before launching or admitting more speculative work.
                    drainCompletedPairs()
                    if (authoritativeStopFamily() != null) strongStop = true
                    if (strongStop) break

                    startPairJobs()
                    scheduleMoreLoads()

                    // Starting/refilling is cheap, but a worker may already have completed.
                    drainCompletedPairs()
                    if (authoritativeStopFamily() != null) strongStop = true
                    if (strongStop) break
                    // Re-launch queued pairs if draining freed every worker slot so select {}
                    // is never entered with zero active clauses while queuedPairs is non-empty.
                    startPairJobs()

                    if (
                        activeLoads.isEmpty() &&
                        activePairJobs.isEmpty() &&
                        queuedPairs.isEmpty()
                    ) {
                        val hasExceptionalFull = bestMatch?.let {
                            !it.partial && !it.track.sampled && isExceptionalMatch(it)
                        } == true
                        val shouldWaitForLateProviders =
                            !hasExceptionalFull && (onProposal != null || bestMatch?.partial != false)
                        val waitMs = if (shouldWaitForLateProviders) remainingCandidateWait() else 0L
                        // Always take a final provider snapshot when providers finish.
                        scheduleMoreLoads()
                        if (activeLoads.isEmpty()) {
                            if (waitMs == 0L) break
                            delay(minOf(waitMs, FALLBACK_CANDIDATE_POLL_MS))
                            continue
                        }
                    }

                    val event = select<SchedulerEvent> {
                        activeLoads.forEach { (key, job) ->
                            job.onAwait { loaded ->
                                SchedulerEvent.CandidateLoaded(key, loaded)
                            }
                        }
                        activePairJobs.forEach { (jobId, job) ->
                            job.onAwait { completed ->
                                SchedulerEvent.PairEvaluated(jobId, completed)
                            }
                        }
                    }

                    when (event) {
                        is SchedulerEvent.CandidateLoaded -> {
                            activeLoads.remove(event.key)
                            val candidate = candidateByKey[event.key]
                            scheduleMoreLoads()

                            // Do not let synchronous activity/preflight/ranking preparation hide
                            // a matcher result that already completed.
                            drainCompletedPairs()
                            if (authoritativeStopFamily() != null) strongStop = true
                            if (strongStop) continue

                            if (candidate != null && event.loaded != null) {
                                admitLoadedCandidate(event.key, candidate, event.loaded)
                            }

                            drainCompletedPairs()
                        }

                        is SchedulerEvent.PairEvaluated -> {
                            activePairJobs.remove(event.jobId)
                            activePairPriorities.remove(event.jobId)
                            activePairFamilies.remove(event.jobId)
                            recordCompletedPair(event.completed)
                            drainCompletedPairs()
                        }
                    }

                    if (authoritativeStopFamily() != null) strongStop = true
                }
            } finally {
                val pendingLoads =
                    activeLoads.filterValues { !it.isCompleted }
                val pendingPairs =
                    activePairJobs.values.filterNot { it.isCompleted }

                pendingLoads.values.forEach { it.cancel() }
                pendingPairs.forEach { it.cancel() }
                onDiagnostics?.invoke(
                    AutoSyncSearchDiagnostics(
                        evaluatedPairs = evaluatedPairs,
                        peakPairWorkers = peakPairWorkers,
                        peakRetainedBytes = peakRetainedBytes,
                        peakRetainedBodies = peakRetainedBodies,
                        familiesCreated = timingFamilies.size,
                    ),
                )
            }

            var winningFamily = bestFamily
            var winningMatch = bestMatch
            if (
                (winningFamily == null || winningMatch == null || !winningMatch.timeline.confident) &&
                forcedFallbackTracks.isNotEmpty()
            ) {
                evaluateForcedReferenceFallback()?.let { fallback ->
                    winningFamily = fallback.first
                    winningMatch = fallback.second
                }
            }
            if (winningFamily == null || winningMatch == null || !winningMatch.timeline.confident) {
                // Only a selected subtitle that clearly fits none of the references it was tried
                // against is reported as out of sync; anything less certain stays inconclusive.
                val selectedFamily = timingFamilies.firstOrNull { family ->
                    family.members.any { it.key == selectedKey }
                }
                val confirmedNoFit = selectedFamily != null &&
                    AutoSyncNoFitTracker.isConfirmedNoFit(
                        evaluatedPairs = selectedFamily.evaluatedPairs,
                        noFitPairs = selectedFamily.noFitPairs,
                        rankedReferences = selectedFamily.rankedReferences.size,
                        abandoned = selectedFamily.abandoned,
                    )
                onAnalysisOutcome?.invoke(
                    if (confirmedNoFit) {
                        AutoSyncAnalysisOutcome.NO_FIT
                    } else {
                        AutoSyncAnalysisOutcome.INCONCLUSIVE
                    },
                )
                if (!selectedResolved) {
                    selectedSubtitleDeferred.cancel()
                }
                return@supervisorScope null
            }

            val finalProposal = resolveWinningProposal(
                family = winningFamily,
                match = winningMatch,
                revision = ++nextProposalRevision,
            )
            if (!selectedResolved) {
                selectedSubtitleDeferred.cancel()
            }
            if (finalProposal == null) {
                onAnalysisOutcome?.invoke(AutoSyncAnalysisOutcome.INCONCLUSIVE)
                return@supervisorScope null
            }
            if (onProposal != null && winningFamily !== bestFamily) {
                // Emit forced-fallback proposal if it wasn't emitted during the primary loop.
                onProposal.invoke(finalProposal)
            }
            return@supervisorScope finalProposal.toResolvedTimeline()
        }
        if (result != null && cacheOnReturn && !result.reused) {
            val resultKey = AutoSyncSubtitleKey.of(result.subtitleUrl, result.subtitleHeaders)
            val cacheKey = ResolvedCacheKey(sourceKey, resultKey, result.bodyDigest)
            synchronized(resolvedCacheLock) { resolvedCache[cacheKey] = result }
        }
        return result
    }

    private suspend fun evaluatePair(
        label: String,
        url: String,
        target: List<SubtitleSyncCue>,
        rankedReference: RankedReferenceCandidate,
        referenceActivityCache: MutableMap<String, AutoSyncTimelineRetimer.PreparedActivity?>,
        preflightHint: AutoSyncDelayPreflight.Match? = null,
        preflightEvidence: AutoSyncTimelineRetimer.DelayOnlySearchEvidence? = null,
        allowPrecomputedDelayFastPath: Boolean = false,
        preparedTargetActivity: AutoSyncTimelineRetimer.PreparedActivity? = null,
    ): PairEvaluation = withContext(autoSyncCpuDispatcher) {
        val evaluationContext = currentCoroutineContext()
        val targetActivity =
            preparedTargetActivity ?: AutoSyncTimelineRetimer.prepareUnitActivity(target)
        val track = rankedReference.track

        val preparedReference = if (track.sampled) {
            null
        } else {
            preparedReferenceActivity(track, referenceActivityCache)
        }

        val timeline = buildTimelineRetimeResult(
            track = track,
            target = target,
            preparedReferenceActivity = preparedReference,
            preparedTargetActivity = targetActivity,
            delayOnlyHint =
                preflightHint
                    ?.takeIf { it.referenceKey == track.key }
                    ?.alignment,
            delayOnlyEvidence = preflightEvidence,
            allowPrecomputedDelayFastPath = allowPrecomputedDelayFastPath,
            cancellationCheck = { evaluationContext.ensureActive() },
        )
        if (timeline == null) {
            return@withContext PairEvaluation(match = null)
        }

        fun validate(result: AutoSyncTimelineRetimeResult) =
            AutoSyncLocalAlignment.validate(track.cues, target, result, track.estimatedEndStartsMs) {
                evaluationContext.ensureActive()
            }
        var checked = if (track.sampled) timeline else validate(timeline)
        // A preflight delay can hide a small frame-rate difference (e.g. 23.976 vs 24.000)
        // or local cue-start jitter/drift. Retry the full affine + DP path without delay-only
        // shortcut whenever local starts contradict or leave a loose median residual.
        val looseDelay = checked.alignmentSource == "delay-only-validated" &&
            checked.medianGroupResidualMs > 175.0
        // An affine result vetoed by the weak-window check already ran full DP
        // and retried nearby standard scales. Disabling delay-only cannot refine it.
        val rejectedAffine = timeline.alignmentSource == "activity-correlation" &&
            checked.rejectReason == AutoSyncLocalAlignment.WEAK_CUT_REJECTION
        if ((!checked.confident || looseDelay) && timeline.confident && !track.sampled && !rejectedAffine) {
            buildTimelineRetimeResult(
                track, target, preparedReference, targetActivity,
                delayOnlyEvidence = preflightEvidence,
                allowPrecomputedDelayFastPath = false,
                allowDelayOnly = false,
                cancellationCheck = { evaluationContext.ensureActive() },
            )?.let { retry ->
                val refined = validate(retry)
                val postDpResidual = outputMedianGroupResidualMs(track.cues, refined)
                val improvedScale = refined.confident &&
                    abs(refined.alignmentScale - 1.0) > 0.0005 &&
                    refined.medianGroupResidualMs + 60.0 < checked.medianGroupResidualMs
                val improvedOutput = refined.confident &&
                    refined.targetCoverage >= checked.targetCoverage - 0.02 &&
                    postDpResidual + 80.0 < checked.medianGroupResidualMs
                if (!checked.confident || improvedScale || improvedOutput) {
                    checked = refined
                }
            }
        }
        val match = TimelineRetimeMatch(track, checked)

        PairEvaluation(match = match)
    }

    /** Unit-scale activity for [track], prepared once per run and shared across workers. */
    internal fun preparedReferenceActivity(
        track: ReferenceTrack,
        cache: MutableMap<String, AutoSyncTimelineRetimer.PreparedActivity?>,
    ): AutoSyncTimelineRetimer.PreparedActivity? = synchronized(referenceActivityLock) {
        if (cache.containsKey(track.key)) {
            cache[track.key]
        } else {
            AutoSyncTimelineRetimer.prepareUnitActivity(track.cues).also { cache[track.key] = it }
        }
    }

    private fun constantTimelineShiftMs(
        representative: List<SubtitleSyncCue>,
        candidate: List<SubtitleSyncCue>,
    ): Long? {
        if (representative.size < 4 || representative.size != candidate.size) return null

        val shiftMs = candidate.first().startTimeMs - representative.first().startTimeMs
        for (index in representative.indices) {
            val left = representative[index]
            val right = candidate[index]
            if (
                right.startTimeMs - left.startTimeMs != shiftMs ||
                right.endTimeMs - left.endTimeMs != shiftMs
            ) {
                return null
            }
        }
        return shiftMs
    }

    private fun reuseShiftEquivalentMatch(
        match: TimelineRetimeMatch,
        representativeTarget: List<SubtitleSyncCue>,
        target: List<SubtitleSyncCue>,
    ): TimelineRetimeMatch? {
        val shiftMs = constantTimelineShiftMs(representativeTarget, target)
            ?: return null
        val timeline = match.timeline
        if (timeline.cues.size != target.size) return null

        return match.copy(
            timeline = timeline.copy(
                cues = timeline.cues.mapIndexed { index, cue ->
                    val targetCue = target[index]
                    cue.copy(
                        originalStartTimeMs = targetCue.startTimeMs,
                        originalEndTimeMs = targetCue.endTimeMs,
                    )
                },
                edits = timeline.edits.map { it.copy(startMs = it.startMs + shiftMs) },
                alignmentInterceptMs =
                    timeline.alignmentInterceptMs -
                        timeline.alignmentScale * shiftMs.toDouble(),
            ),
        )
    }

    private fun rankReferenceCandidates(
        target: List<SubtitleSyncCue>,
        referenceTracks: List<ReferenceTrack>,
        preferredReferenceKey: String? = null,
    ): List<RankedReferenceCandidate> =
        referenceTracks
            .map { track ->
                RankedReferenceCandidate(
                    track = track,
                    cheapAffinity = cheapReferenceAffinity(track.cues, target),
                    suitability = referenceSuitabilityScore(track, target),
                )
            }
            .sortedWith(
                compareByDescending<RankedReferenceCandidate> {
                    if (it.track.key == preferredReferenceKey) 1 else 0
                }.thenByDescending { it.cheapAffinity }
                    .thenByDescending { it.suitability }
                    .thenBy { isSdhReferenceTrack(it.track) }
                    .thenBy { it.track.key },
            )

    private fun referenceCueRatio(
        track: ReferenceTrack,
        target: List<SubtitleSyncCue>,
    ): Double {
        if (track.cues.isEmpty() || target.isEmpty()) return 0.0
        val smaller = minOf(track.cues.size, target.size).toDouble()
        val larger = maxOf(track.cues.size, target.size).toDouble()
        return if (larger <= 0.0) 0.0 else smaller / larger
    }

    private fun referenceSuitabilityScore(
        track: ReferenceTrack,
        target: List<SubtitleSyncCue>,
    ): Double {
        if (track.cues.isEmpty() || target.isEmpty()) return 0.0
        val cueRatio = referenceCueRatio(track, target)
        val referenceSpan = referenceSpanMs(track.cues).coerceAtLeast(1L)
        val targetSpan = referenceSpanMs(target).coerceAtLeast(1L)
        val spanRatio =
            minOf(referenceSpan, targetSpan).toDouble() /
                maxOf(referenceSpan, targetSpan).toDouble()
        val nonSdhBonus = if (isSdhReferenceTrack(track)) 0.0 else 0.08
        return cueRatio * 0.60 + spanRatio * 0.32 + nonSdhBonus
    }

    private fun cheapReferenceAffinity(
        reference: List<SubtitleSyncCue>,
        target: List<SubtitleSyncCue>,
    ): Double {
        if (reference.size < 4 || target.size < 4) return 0.0

        val referenceSample = evenlySampleCueStarts(reference, CHEAP_REFERENCE_SAMPLE_CUES)
        val targetSample = evenlySampleCueStarts(target, CHEAP_TARGET_SAMPLE_CUES)
        if (referenceSample.isEmpty() || targetSample.isEmpty()) return 0.0

        val scales = DoubleArray(8)
        scales[0] = 1.0
        scales[1] = 25.0 / 23.976
        scales[2] = 23.976 / 25.0
        scales[3] = 25.0 / 24.0
        scales[4] = 24.0 / 25.0
        scales[5] = 24.0 / 23.976
        scales[6] = 23.976 / 24.0
        var scaleCount = 7

        val referenceSpan = reference.last().startTimeMs - reference.first().startTimeMs
        val targetSpan = target.last().startTimeMs - target.first().startTimeMs
        if (referenceSpan > 0L && targetSpan > 0L) {
            val observedScale = referenceSpan.toDouble() / targetSpan.toDouble()
            if (observedScale.isFinite() && observedScale in 0.94..1.06) {
                var distinct = true
                for (i in 0 until scaleCount) {
                    if (abs(scales[i] - observedScale) < 0.00035) {
                        distinct = false
                        break
                    }
                }
                if (distinct) scales[scaleCount++] = observedScale
            }
        }

        val offsets = LongArray(CHEAP_REFERENCE_OFFSET_CANDIDATES)
        val refSampleLast = referenceSample.lastIndex
        val tgtSampleLast = targetSample.lastIndex
        val tgtSampleSizeD = targetSample.size.toDouble()
        val refSize = reference.size
        var bestScore = 0.0

        for (sIdx in 0 until scaleCount) {
            val scale = scales[sIdx]
            var offsetCount = 0

            for (anchor in 0 until CHEAP_REFERENCE_OFFSET_CANDIDATES) {
                val referenceIndex =
                    (anchor.toLong() * refSampleLast / (CHEAP_REFERENCE_OFFSET_CANDIDATES - 1)).toInt()
                val targetIndex =
                    (anchor.toLong() * tgtSampleLast / (CHEAP_REFERENCE_OFFSET_CANDIDATES - 1)).toInt()
                val offset = referenceSample[referenceIndex] -
                    (targetSample[targetIndex].toDouble() * scale).roundToLong()
                var dup = false
                for (k in 0 until offsetCount) {
                    if (offsets[k] == offset) {
                        dup = true
                        break
                    }
                }
                if (!dup) offsets[offsetCount++] = offset
            }

            for (oIdx in 0 until offsetCount) {
                val offsetMs = offsets[oIdx]
                var hits = 0
                var residualTotal = 0L

                for (tIdx in targetSample.indices) {
                    val shiftedStart =
                        (targetSample[tIdx].toDouble() * scale).roundToLong() + offsetMs
                    val insertion = lowerBoundCueStart(reference, shiftedStart)

                    var nearest = Long.MAX_VALUE
                    if (insertion < refSize) {
                        nearest = abs(reference[insertion].startTimeMs - shiftedStart)
                    }
                    if (insertion > 0) {
                        val leftDist = abs(reference[insertion - 1].startTimeMs - shiftedStart)
                        if (leftDist < nearest) nearest = leftDist
                    }

                    if (nearest <= CHEAP_REFERENCE_MATCH_TOLERANCE_MS) {
                        hits++
                        residualTotal += nearest
                    }
                }

                if (hits == 0) continue
                val participation = hits.toDouble() / tgtSampleSizeD
                val meanResidual = residualTotal.toDouble() / hits.toDouble()
                val residualScore = exp(-meanResidual / 900.0)
                val score = participation * 0.80 + residualScore * 0.20
                if (score > bestScore) bestScore = score
            }
        }

        return bestScore.coerceIn(0.0, 1.0)
    }

    private fun evenlySampleCueStarts(
        cues: List<SubtitleSyncCue>,
        maxSamples: Int,
    ): LongArray {
        val count = cues.size
        if (count == 0) return LongArray(0)
        if (count <= maxSamples) {
            val out = LongArray(count)
            for (i in 0 until count) out[i] = cues[i].startTimeMs
            return out
        }
        if (maxSamples <= 1) return longArrayOf(cues[0].startTimeMs)

        val temp = LongArray(maxSamples)
        var outSize = 0
        val lastIndex = count - 1
        val denom = maxSamples - 1
        for (sampleIndex in 0 until maxSamples) {
            val start = cues[(sampleIndex.toLong() * lastIndex / denom).toInt()].startTimeMs
            if (outSize == 0 || temp[outSize - 1] != start) {
                var dup = false
                for (k in 0 until outSize) {
                    if (temp[k] == start) {
                        dup = true
                        break
                    }
                }
                if (!dup) temp[outSize++] = start
            }
        }
        return if (outSize == maxSamples) temp else temp.copyOf(outSize)
    }

    private fun lowerBoundCueStart(
        cues: List<SubtitleSyncCue>,
        timeMs: Long,
    ): Int {
        var low = 0
        var high = cues.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (cues[middle].startTimeMs < timeMs) low = middle + 1 else high = middle
        }
        return low
    }

    private suspend fun loadSelectedSubtitle(
        url: String,
        headers: Map<String, String>,
        rawBodyOverride: String? = null,
        languageHint: String? = null,
        downloadSemaphore: Semaphore? = null,
        parseSemaphore: Semaphore? = null,
        episode: SubtitleEpisode? = null,
        bypassParsedCache: Boolean = false,
    ): LoadedSubtitle? {
        // A season pack can sit behind the same URL for every episode, so the episode is part of the key.
        val cacheKey = ParsedSubtitleCacheKey(url, stableHeaderIdentity(headers), episode)
        if (rawBodyOverride == null && !bypassParsedCache) {
            synchronized(parsedSubtitleCacheLock) {
                parsedSubtitleCache[cacheKey]
            }?.let { cached ->
                return LoadedSubtitle(
                    cues = cached.cues,
                    rawBody = cached.rawBody,
                )
            }
        }

        val text = if (rawBodyOverride != null) {
            rawBodyOverride
        } else {
            try {
                if (downloadSemaphore != null) {
                    downloadSemaphore.withPermit {
                        downloadSubtitleWithSingle429Retry(url, headers, languageHint, episode).text
                    }
                } else {
                    downloadSubtitleWithSingle429Retry(url, headers, languageHint, episode).text
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                return null
            }
        }
        val cues = try {
            val parseAndNormalize: suspend () -> List<SubtitleSyncCue> = {
                withContext(autoSyncCpuDispatcher) {
                    val parseContext = currentCoroutineContext()
                    val parsed = AutoSyncSubtitleCueParser.parse(
                        text = text,
                        sourceUrl = url,
                        cancellationCheck = { parseContext.ensureActive() },
                    )
                    parseContext.ensureActive()
                    val normalized = AutoSyncTimelineRetimer.normalizeExternalTimeline(parsed)
                    AutoSyncSdhCueFilter.dialogueCues(normalized)
                }
            }
            if (parseSemaphore != null) {
                parseSemaphore.withPermit {
                    parseAndNormalize()
                }
            } else {
                parseAndNormalize()
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            return null
        }

        if (cues.size < MIN_SELECTED_CUES) {
            return null
        }

        val immutable = cues.toList()
        // A body supplied by the active sidecar is selection-owned and exact. Do not let a
        // URL/header-only cache substitute bytes from a mutable same-URL resource later.
        if (rawBodyOverride == null) {
            synchronized(parsedSubtitleCacheLock) {
                parsedSubtitleCache[cacheKey] = CachedParsedSubtitle(
                    cues = immutable,
                    rawBody = text,
                )
            }
        }
        return LoadedSubtitle(
            cues = immutable,
            rawBody = text,
        )
    }

    internal suspend fun downloadSubtitleBody(
        url: String,
        headers: Map<String, String>,
        languageHint: String? = null,
        episode: SubtitleEpisode? = null,
        maxBytes: Int = MAX_SUBTITLE_RESPONSE_BYTES,
        timeoutMs: Long = SUBTITLE_DOWNLOAD_TIMEOUT_MS,
    ): String = downloadSubtitle(url, headers, languageHint, episode, maxBytes, timeoutMs).text

    /** Downloads an add-on subtitle as text, extracting it first when it comes as a ZIP. */
    internal suspend fun downloadSubtitle(
        url: String,
        headers: Map<String, String>,
        languageHint: String? = null,
        episode: SubtitleEpisode? = null,
        maxBytes: Int = MAX_SUBTITLE_RESPONSE_BYTES,
        timeoutMs: Long = SUBTITLE_DOWNLOAD_TIMEOUT_MS,
    ): SubtitleDownloadBody.Decoded =
        downloadSubtitleWithSingle429Retry(
            url = url,
            headers = headers,
            languageHint = languageHint,
            episode = episode,
            maxBytes = maxBytes,
            timeoutMs = timeoutMs,
        )

    private suspend fun downloadSubtitleWithSingle429Retry(
        url: String,
        headers: Map<String, String>,
        languageHint: String?,
        episode: SubtitleEpisode?,
        maxBytes: Int = MAX_SUBTITLE_RESPONSE_BYTES,
        timeoutMs: Long = SUBTITLE_DOWNLOAD_TIMEOUT_MS,
    ): SubtitleDownloadBody.Decoded {
        val first = requestSubtitle(url, headers, languageHint, episode, maxBytes, timeoutMs)
        if (first.status == 429) {
            delay(HTTP_429_RETRY_DELAY_MS)
            return validatedSubtitle(requestSubtitle(url, headers, languageHint, episode, maxBytes, timeoutMs))
        }
        return validatedSubtitle(first)
    }

    private suspend fun requestSubtitle(
        url: String,
        headers: Map<String, String>,
        languageHint: String?,
        episode: SubtitleEpisode?,
        maxBytes: Int,
        timeoutMs: Long,
    ): AutoSyncSubtitleResponse =
        withTimeoutOrNull(timeoutMs) {
            AutoSyncSubtitleHttp.get(
                url = url,
                headers = mapOf("Accept" to "*/*") + headers,
                maxResponseBodyBytes = maxBytes,
                languageHint = languageHint,
                episode = episode,
            )
        } ?: error("subtitle request timed out after ${timeoutMs}ms")

    private fun validatedSubtitle(
        response: AutoSyncSubtitleResponse,
    ): SubtitleDownloadBody.Decoded {
        if (response.status !in 200..299) error("subtitle HTTP ${response.status}")
        if (response.body.isBlank()) error("empty subtitle response")
        return SubtitleDownloadBody.Decoded(response.body, response.fromArchive)
    }

    private suspend fun awaitNearCompleteLiveReferences(
        sourceKey: String,
        preferredLanguage: String?,
        target: List<SubtitleSyncCue>,
        waitMs: Long = LIVE_REFERENCE_WAIT_MS,
        allowSparseLiveReference: Boolean = false,
    ): ReferenceSelection {
        val targetSpan = referenceSpanMs(target).coerceAtLeast(1L)
        val started = autoSyncElapsedRealtimeMs()
        var lastSignature = ""
        var lowDensityFallback: List<ReferenceProfile> = emptyList()
        var forcedFallback: List<ReferenceProfile> = emptyList()

        while (true) {
            currentCoroutineContext().ensureActive()
            val prepared = EmbeddedSubtitleCueStore
                .candidateTracks(sourceKey, preferredLanguage)
                .map { track -> track.copy(cues = deduplicateReferenceCues(track.cues)) }

            val profiles = prepared.map(::buildReferenceProfile)
            val ready = orderReferenceProfiles(
                profiles.filter { profile ->
                    profile.fullDialogue &&
                        profile.cueCount >= MIN_LIVE_REFERENCE_CUES &&
                        profile.spanMs.toDouble() / targetSpan.toDouble() >= MIN_LIVE_REFERENCE_SPAN_RATIO
                },
            )
            val sparseReady = if (allowSparseLiveReference) {
                orderReferenceProfiles(
                    prepared.asSequence()
                        .filter { track ->
                            track.cues.size >= MIN_SPARSE_LIVE_REFERENCE_CUES &&
                                referenceSpanMs(track.cues) >= MIN_SPARSE_LIVE_REFERENCE_SPAN_MS
                        }
                        .map { track -> buildReferenceProfile(track.copy(sampled = true)) }
                        .filter { profile -> profile.fullDialogue }
                        .toList(),
                )
            } else {
                emptyList()
            }
            lowDensityFallback = orderReferenceProfiles(
                profiles.filter { profile ->
                    profile.lowDensityDialogueCandidate &&
                        profile.spanMs.toDouble() / targetSpan.toDouble() >= MIN_LIVE_REFERENCE_SPAN_RATIO
                },
            )
            forcedFallback = orderReferenceProfiles(
                profiles.filter { profile ->
                    (profile.forcedCandidate || profile.unflaggedSparseCandidate) &&
                        profile.spanMs.toDouble() / targetSpan.toDouble() >= MIN_LIVE_REFERENCE_SPAN_RATIO
                },
            )

            val signature = prepared.joinToString("|") { track ->
                "${track.key}:g${track.generation}:${track.cues.size}:" +
                    "${track.cues.lastOrNull()?.startTimeMs ?: -1L}"
            }
            if (signature != lastSignature) {
                lastSignature = signature
            }

            if (ready.isNotEmpty()) {
                return ReferenceSelection(
                    primary = ready.map { it.track.copy(cues = it.track.cues.toList()) },
                    forcedFallback = forcedFallback.map {
                        it.track.copy(cues = it.track.cues.toList())
                    },
                )
            }

            if (sparseReady.isNotEmpty()) {
                return ReferenceSelection(
                    primary = sparseReady.map { it.track.copy(cues = it.track.cues.toList()) },
                )
            }

            val elapsedMs = autoSyncElapsedRealtimeMs() - started
            if (elapsedMs >= waitMs) break
            delay(minOf(LIVE_REFERENCE_POLL_MS, waitMs - elapsedMs))
        }

        if (lowDensityFallback.isNotEmpty()) {
            val keys = lowDensityFallback.mapTo(hashSetOf()) { it.track.key }
            return ReferenceSelection(
                primary = lowDensityFallback.map { it.track.copy(cues = it.track.cues.toList()) },
                forcedFallback = forcedFallback
                    .filterNot { it.track.key in keys }
                    .map { it.track.copy(cues = it.track.cues.toList()) },
            )
        }

        if (forcedFallback.isNotEmpty()) {
            return ReferenceSelection(
                primary = forcedFallback.map { it.track.copy(cues = it.track.cues.toList()) },
            )
        }

        return ReferenceSelection()
    }

    private fun distinctReferenceTracks(referenceTracks: List<ReferenceTrack>): List<ReferenceTrack> =
        groupEquivalentReferenceTimelines(referenceTracks)
            .mapNotNull { group ->
                group.members.minWithOrNull(
                    compareBy<ReferenceTrack> { isSdhReferenceTrack(it) }
                        .thenBy { it.estimatedEndStartsMs.size }
                        .thenBy { it.key },
                )
            }

    private fun groupEquivalentReferenceTimelines(
        referenceTracks: List<ReferenceTrack>,
    ): List<ReferenceTimingGroup> {
        val buckets = linkedMapOf<ReferenceTimingFingerprint, MutableList<ReferenceTimingGroup>>()
        referenceTracks.forEach { track ->
            val fingerprint = referenceTimingFingerprint(track.cues)
            val bucket = buckets.getOrPut(fingerprint) { mutableListOf() }
            val exactGroup = bucket.firstOrNull { group ->
                sameReferenceTiming(group.members.first().cues, track.cues)
            }
            if (exactGroup != null) exactGroup.members += track
            else bucket += ReferenceTimingGroup(mutableListOf(track))
        }
        return buckets.values.flatten()
    }

    private fun referenceTimingFingerprint(cues: List<SubtitleSyncCue>): ReferenceTimingFingerprint {
        var timingHash = 1_125_899_906_842_597L
        for (cue in cues) {
            timingHash = timingHash * 31L + cue.startTimeMs
            timingHash = timingHash * 31L + cue.endTimeMs
        }
        return ReferenceTimingFingerprint(
            cueCount = cues.size,
            firstStartMs = cues.firstOrNull()?.startTimeMs ?: -1L,
            lastStartMs = cues.lastOrNull()?.startTimeMs ?: -1L,
            timingHash = timingHash,
        )
    }

    private fun sameReferenceTiming(
        left: List<SubtitleSyncCue>,
        right: List<SubtitleSyncCue>,
    ): Boolean {
        if (left.size != right.size) return false
        return left.indices.all { index ->
            left[index].startTimeMs == right[index].startTimeMs &&
                left[index].endTimeMs == right[index].endTimeMs
        }
    }

    private fun buildReferenceProfile(track: ReferenceTrack): ReferenceProfile {
        val cueCount = track.cues.size
        val spanMs = referenceSpanMs(track.cues)
        val density = if (spanMs <= 0L) 0.0 else cueCount * 60_000.0 / spanMs

        var textCueCount = 0
        var dialogueCueCount = 0
        if (track.generation >= 0L) {
            for (cue in track.cues) {
                if (cue.text.isBlank()) continue
                textCueCount++
                if (isDialogueLikeReferenceCue(cue)) dialogueCueCount++
            }
        }
        val dialogueRatio =
            if (textCueCount == 0) 0.5 else dialogueCueCount.toDouble() / textCueCount

        val baseEligible =
            cueCount >= MIN_FULL_DIALOGUE_CUES &&
                spanMs >= MIN_FULL_DIALOGUE_CLASSIFICATION_SPAN_MS &&
                !isCommentaryReferenceTrack(track) &&
                !isDescriptiveReferenceTrack(track) &&
                (textCueCount < 4 || dialogueRatio >= MIN_FULL_DIALOGUE_TEXT_RATIO)
        val isForced = isForcedReferenceTrack(track)
        val fullDialogueCandidate =
            baseEligible &&
                (track.sampled || density >= MIN_FULL_DIALOGUE_DENSITY_PER_MINUTE)
        val fullDialogue =
            fullDialogueCandidate && !isForced
        val forcedCandidate =
            baseEligible && isForced
        val lowDensityDialogueCandidate =
            baseEligible &&
                !isForced &&
                !fullDialogue &&
                cueCount >= MIN_LOW_DENSITY_DIALOGUE_CUES &&
                density >= MIN_LOW_DENSITY_DENSITY_PER_MINUTE
        val unflaggedSparseCandidate =
            baseEligible &&
                !isForced &&
                !fullDialogue

        val dialogueRoleBonus =
            if ((track.roleFlags and AutoSyncTrackFlags.ROLE_FLAG_TRANSCRIBES_DIALOG) != 0) 8.0 else 0.0
        val subtitleRoleBonus =
            if ((track.roleFlags and AutoSyncTrackFlags.ROLE_FLAG_SUBTITLE) != 0) 4.0 else 0.0
        val sdhPenalty = if (isSdhReferenceTrack(track)) 5.0 else 0.0
        val rankingScore =
            cueCount * 2.0 +
                density.coerceAtMost(20.0) * 1.5 +
                dialogueRatio * 20.0 +
                dialogueRoleBonus +
                subtitleRoleBonus -
                sdhPenalty

        return ReferenceProfile(
            track = track,
            cueCount = cueCount,
            spanMs = spanMs,
            densityPerMinute = density,
            fullDialogueCandidate = fullDialogueCandidate,
            fullDialogue = fullDialogue,
            forcedCandidate = forcedCandidate,
            lowDensityDialogueCandidate = lowDensityDialogueCandidate,
            unflaggedSparseCandidate = unflaggedSparseCandidate,
            rankingScore = rankingScore,
        )
    }

    private fun orderReferenceProfiles(profiles: List<ReferenceProfile>): List<ReferenceProfile> =
        profiles.sortedWith(
            compareByDescending<ReferenceProfile> { it.fullDialogue }
                .thenByDescending { it.rankingScore }
                .thenBy { isSdhReferenceTrack(it.track) }
                .thenBy { it.track.key },
        )

    private fun isForcedReferenceTrack(track: ReferenceTrack): Boolean {
        if ((track.selectionFlags and AutoSyncTrackFlags.SELECTION_FLAG_FORCED) != 0) return true
        val label = track.label.orEmpty().lowercase()
        return label.contains("forced") ||
            label.contains("foreign only") ||
            label.contains("signs only") ||
            label.contains("songs only")
    }

    private fun isCommentaryReferenceTrack(track: ReferenceTrack): Boolean {
        if ((track.roleFlags and AutoSyncTrackFlags.ROLE_FLAG_COMMENTARY) != 0) return true
        return track.label.orEmpty().contains("commentary", ignoreCase = true)
    }

    private fun isDescriptiveReferenceTrack(track: ReferenceTrack): Boolean {
        if ((track.roleFlags and AutoSyncTrackFlags.ROLE_FLAG_DESCRIBES_VIDEO) != 0) return true
        val label = track.label.orEmpty().lowercase()
        return label.contains("audio description") || label.contains("descriptive subtitle")
    }

    internal fun isSdhReferenceTrack(track: ReferenceTrack): Boolean {
        if ((track.roleFlags and AutoSyncTrackFlags.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND) != 0) return true
        val label = track.label.orEmpty().lowercase()
        return label.contains("sdh") ||
            label.contains("shd") ||
            label.contains("hoh") ||
            label.contains("hearing impaired") ||
            label.contains("hearing-impaired") ||
            label.contains("closed caption")
    }

    private fun isDialogueLikeReferenceCue(cue: SubtitleSyncCue): Boolean {
        val text = normalizedCueText(cue.text)
        if (text.isBlank()) return false
        val parentheticalOnly =
            (text.startsWith("(") && text.endsWith(")")) ||
                (text.startsWith("[") && text.endsWith("]"))
        return !parentheticalOnly && text.any { it.isLetterOrDigit() }
    }

    private fun deduplicateReferenceCues(cues: List<SubtitleSyncCue>): List<SubtitleSyncCue> {
        if (cues.size < 2) return cues
        val sorted = cues.sortedBy { it.startTimeMs }
        val out = ArrayList<SubtitleSyncCue>(sorted.size)
        for (cue in sorted) {
            val previous = out.lastOrNull()
            if (
                previous != null &&
                abs(previous.startTimeMs - cue.startTimeMs) <= 125L &&
                (
                    previous.text.isBlank() ||
                        cue.text.isBlank() ||
                        normalizedCueText(previous.text) == normalizedCueText(cue.text)
                    )
            ) {
                if (previous.text.isBlank() && cue.text.isNotBlank()) out[out.lastIndex] = cue
            } else {
                out += cue
            }
        }
        return out
    }

    private fun normalizedCueText(text: String): String =
        text.replace('\r', ' ')
            .replace('\n', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .lowercase()

    private fun referenceSpanMs(cues: List<SubtitleSyncCue>): Long =
        if (cues.size < 2) 0L else cues.last().endTimeMs - cues.first().startTimeMs

    private fun outputMedianGroupResidualMs(
        reference: List<SubtitleSyncCue>,
        result: AutoSyncTimelineRetimeResult,
    ): Double {
        if (result.groups.isEmpty() || result.cues.isEmpty()) return result.medianGroupResidualMs
        val residuals = DoubleArray(result.groups.size) { gi ->
            val g = result.groups[gi]
            val refStart = reference[g.referenceStartIndex].startTimeMs.toDouble()
            val outStart = result.cues[g.targetStartIndex].startTimeMs.toDouble()
            abs(refStart - outStart)
        }
        residuals.sort()
        return residuals[residuals.size / 2]
    }

    private fun directTimelineQualityScore(match: TimelineRetimeMatch): Double {
        val result = match.timeline
        val costScore = 1.0 / (1.0 + result.averageGroupCost.coerceAtLeast(0.0))
        val skipPenalty = result.longestTargetSkipRun.coerceAtMost(8) * 0.002
        val sdhPenalty = if (isSdhReferenceTrack(match.track)) 0.010 else 0.0
        // Smooth residual penalty from 0 ms upward so tighter cue-start fits consistently beat
        // looser fits, and clean uncut tracks beat edited tracks of otherwise similar quality.
        val residualPenalty = result.medianGroupResidualMs.coerceIn(0.0, 600.0) / 4_000.0
        val editPenalty = result.edits.size * 0.020
        return result.targetCoverage * 0.34 +
            result.referenceCoverage * 0.20 +
            costScore * 0.28 +
            result.simpleGroupRatio * 0.18 -
            skipPenalty -
            sdhPenalty -
            residualPenalty -
            editPenalty
    }

    private fun isExceptionalMatch(match: TimelineRetimeMatch): Boolean {
        val result = match.timeline
        return result.confident &&
            !match.partial &&
            !match.track.sampled &&
            result.edits.isEmpty() &&
            result.medianGroupResidualMs <= 120.0 &&
            directTimelineQualityScore(match) >= EXCEPTIONAL_MATCH_QUALITY &&
            result.targetCoverage >= EXCEPTIONAL_MATCH_TARGET_COVERAGE &&
            result.referenceCoverage >= EXCEPTIONAL_MATCH_REFERENCE_COVERAGE &&
            result.simpleGroupRatio >= EXCEPTIONAL_MATCH_SIMPLE_RATIO
    }

    private fun isStrongCheckpointMatch(
        match: TimelineRetimeMatch,
    ): Boolean {
        val result = match.timeline
        return result.confident &&
            directTimelineQualityScore(match) >= STRONG_CHECKPOINT_QUALITY &&
            result.targetCoverage >= STRONG_CHECKPOINT_TARGET_COVERAGE &&
            result.referenceCoverage >= STRONG_CHECKPOINT_REFERENCE_COVERAGE
    }

    private fun isAsymmetricReferenceCheckpointMatch(
        match: TimelineRetimeMatch,
        targetCueCount: Int,
    ): Boolean {
        if (targetCueCount <= 0) return false
        val result = match.timeline
        val referenceRatio = match.track.cues.size.toDouble() / targetCueCount.toDouble()

        return result.confident &&
            referenceRatio >= ASYMMETRIC_CHECKPOINT_MIN_REFERENCE_RATIO &&
            directTimelineQualityScore(match) >= ASYMMETRIC_CHECKPOINT_QUALITY &&
            result.targetCoverage >= ASYMMETRIC_CHECKPOINT_TARGET_COVERAGE &&
            result.referenceCoverage >= ASYMMETRIC_CHECKPOINT_REFERENCE_COVERAGE &&
            result.averageGroupCost <= ASYMMETRIC_CHECKPOINT_MAX_GROUP_COST &&
            result.simpleGroupRatio >= ASYMMETRIC_CHECKPOINT_SIMPLE_RATIO &&
            result.longestTargetSkipRun <= ASYMMETRIC_CHECKPOINT_MAX_TARGET_SKIP_RUN
    }

    private fun buildTimelineRetimeResult(
        track: ReferenceTrack,
        target: List<SubtitleSyncCue>,
        preparedReferenceActivity: AutoSyncTimelineRetimer.PreparedActivity?,
        preparedTargetActivity: AutoSyncTimelineRetimer.PreparedActivity?,
        delayOnlyHint: AutoSyncDelayOnlyAlignment? = null,
        delayOnlyEvidence: AutoSyncTimelineRetimer.DelayOnlySearchEvidence? = null,
        allowPrecomputedDelayFastPath: Boolean = true,
        allowDelayOnly: Boolean = true,
        cancellationCheck: (() -> Unit)? = null,
    ): AutoSyncTimelineRetimeResult? {
        if (track.sampled) {
            val alignment = AutoSyncSampledReferenceAligner.findDelay(
                reference = track.cues,
                target = target,
            ) ?: return null
            return AutoSyncTimelineRetimer.buildDelayOnlyTimeline(target, alignment).copy(
                alignmentSource = "sampled-delay",
                referenceCoverage = alignment.score,
            )
        }

        val relaxDelayMargin = AutoSyncTimelineRetimer.shouldRelaxDelayOnlyMargin(
            sdhReference = isSdhReferenceTrack(track),
            referenceSize = track.cues.size,
            targetSize = target.size,
        )

        return AutoSyncTimelineRetimer.retime(
            reference = track.cues,
            target = target,
            coarseScale = 1.0,
            coarseInterceptMs = 0.0,
            discoverAlignment = true,
            allowAmbiguousDelayOnlyMargin = relaxDelayMargin,
            referenceEstimatedEndStartsMs = track.estimatedEndStartsMs,
            preparedReferenceActivity = preparedReferenceActivity,
            preparedTargetActivity = preparedTargetActivity,
            precomputedDelayOnly = delayOnlyHint,
            precomputedDelayOnlyEvidence = delayOnlyEvidence,
            allowPrecomputedDelayFastPath = allowPrecomputedDelayFastPath,
            allowDelayOnly = allowDelayOnly,
            cancellationCheck = cancellationCheck,
        )
    }

    private fun stableHeaderIdentity(
        headers: Map<String, String>,
    ): List<Pair<String, String>> =
        headers.entries
            .sortedBy { it.key.lowercase() }
            .map { (key, value) -> key.lowercase() to value }

    private data class ResolvedCacheKey(
        val sourceKey: String,
        val subtitleKey: AutoSyncSubtitleKey,
        val bodyDigest: Long,
    )
    private data class ParsedSubtitleCacheKey(
        val url: String,
        val headers: List<Pair<String, String>>,
        val episode: SubtitleEpisode?,
    )
    private data class LoadedSubtitle(
        val cues: List<SubtitleSyncCue>,
        val rawBody: String?,
    )
    private data class ReferenceTimingFingerprint(
        val cueCount: Int,
        val firstStartMs: Long,
        val lastStartMs: Long,
        val timingHash: Long,
    )
    private data class ReferenceTimingGroup(val members: MutableList<ReferenceTrack>)
    private data class ReferenceSelection(
        val primary: List<ReferenceTrack> = emptyList(),
        val forcedFallback: List<ReferenceTrack> = emptyList(),
    )
    private data class ReferenceProfile(
        val track: ReferenceTrack,
        val cueCount: Int,
        val spanMs: Long,
        val densityPerMinute: Double,
        val fullDialogueCandidate: Boolean,
        val fullDialogue: Boolean,
        val forcedCandidate: Boolean,
        val lowDensityDialogueCandidate: Boolean,
        val unflaggedSparseCandidate: Boolean,
        val rankingScore: Double,
    )
    private data class RankedReferenceCandidate(
        val track: ReferenceTrack,
        val cheapAffinity: Double,
        val suitability: Double,
    )
    private data class PairEvaluation(
        val match: TimelineRetimeMatch?,
    )
    private data class CachedParsedSubtitle(
        val cues: List<SubtitleSyncCue>,
        val rawBody: String,
    )
    private class LoadedAlternative(
        val index: Int,
        val key: AutoSyncSubtitleKey,
        val candidate: AutoSyncSubtitleCandidate,
        var cues: List<SubtitleSyncCue>,
        val cueCount: Int,
        var rawBody: String?,
        val bodyDigest: Long,
    )
    private class CandidateTimingFamilyState(
        val representative: LoadedAlternative,
        val members: MutableList<LoadedAlternative>,
        var targetActivity: AutoSyncTimelineRetimer.PreparedActivity?,
        val preflight: AutoSyncDelayPreflight.Match?,
        var preflightEvidenceByReferenceKey: Map<String, AutoSyncDelayPreflight.Evidence>,
        val rankedReferences: List<RankedReferenceCandidate>,
        val startedReferenceKeys: MutableSet<String> = hashSetOf(),
        var completedUsableAttempts: Int = 0,
        var best: TimelineRetimeMatch? = null,
        var bestSchedulingScore: Double = Double.NEGATIVE_INFINITY,
        val noFit: AutoSyncNoFitTracker = AutoSyncNoFitTracker(),
        var abandoned: Boolean = false,
        var evaluatedPairs: Int = 0,
        /** Pairs that confirmed a no-fit ([AutoSyncNoFitTracker.confirmsNoFit]). */
        var noFitPairs: Int = 0,
    )
    private data class PairHypothesis(
        val family: CandidateTimingFamilyState,
        val rankedReference: RankedReferenceCandidate,
        val preflightHint: AutoSyncDelayPreflight.Match?,
        val preflightEvidence: AutoSyncTimelineRetimer.DelayOnlySearchEvidence?,
        val preflightChampion: Boolean,
        val schedulingScore: Double,
    )
    private data class CompletedPairEvaluation(
        val hypothesis: PairHypothesis,
        val evaluation: PairEvaluation,
    )
    private sealed class SchedulerEvent {
        data class CandidateLoaded(
            val key: AutoSyncSubtitleKey,
            val loaded: LoadedSubtitle?,
        ) : SchedulerEvent()

        data class PairEvaluated(
            val jobId: Int,
            val completed: CompletedPairEvaluation,
        ) : SchedulerEvent()
    }

    private data class TimelineRetimeMatch(
        val track: ReferenceTrack,
        val timeline: AutoSyncTimelineRetimeResult,
    ) {
        val spanRatio: Double = run {
            if (track.sampled || timeline.cues.size < 2 || track.cues.size < 2) {
                1.0
            } else {
                val refSpan = (track.cues.last().startTimeMs - track.cues.first().startTimeMs)
                    .coerceAtLeast(1L)
                val outSpan = (timeline.cues.last().startTimeMs - timeline.cues.first().startTimeMs)
                    .coerceAtLeast(0L)
                outSpan.toDouble() / refSpan.toDouble()
            }
        }

        // A CD1/CD2 file may fit perfectly while leaving half the movie unsubtitled.
        // Only apply the 75% span threshold with a full (non-sampled) reference.
        val partial: Boolean = !track.sampled && timeline.cues.isNotEmpty() &&
            spanRatio < AutoSyncTimelineRetimer.PARTIAL_TARGET_SPAN_RATIO
    }
}

internal data class AutoSyncSearchDiagnostics(
    val evaluatedPairs: Int,
    val peakPairWorkers: Int,
    val peakRetainedBytes: Long,
    val peakRetainedBodies: Int,
    val familiesCreated: Int,
)

internal enum class AutoSyncAnalysisOutcome {
    SUBTITLE_UNAVAILABLE,
    NO_SUBTITLE_TRACKS,
    NO_USABLE_REFERENCE,

    /** The selected subtitle clearly fits none of the video's references: it is out of sync with it. */
    NO_FIT,

    /** No confident match, but nothing shows that the selected subtitle does not fit. */
    INCONCLUSIVE,
}

internal data class AutoSyncResolvedTimeline(
    val subtitleUrl: String,
    val subtitleHeaders: Map<String, String>,
    val subtitleBody: String?,
    val timeline: AutoSyncTimelineRetimeResult,
    /** Applied before on this stream: the viewer's own delay since then is kept, not reset. */
    val reused: Boolean = false,
    val bodyDigest: Long = 0L,
    val partial: Boolean = false,
    val sampledReference: Boolean = false,
    val spanRatio: Double = 1.0,
    val qualityScore: Double = 0.0,
)

internal data class ReferenceTrack(
    val key: String,
    val language: String?,
    val cues: List<SubtitleSyncCue>,
    val label: String? = null,
    val selectionFlags: Int = 0,
    val roleFlags: Int = 0,
    val generation: Long = 0L,
    val estimatedEndStartsMs: Set<Long> = emptySet(),
    val sampled: Boolean = false,
)

/** Thread-safe accumulation of the embedded text timing already passing through Media3. */
internal object EmbeddedSubtitleCueStore {
    private const val SEEK_DEDUP_WINDOW_MS = 1_500L
    private const val SEEK_TARGET_TOLERANCE_MS = 1_000L
    private const val MAX_RETAINED_GENERATIONS = 6

    private data class Track(
        var language: String?,
        var label: String?,
        var selectionFlags: Int,
        var roleFlags: Int,
        val cues: LinkedHashMap<String, SubtitleSyncCue> = linkedMapOf(),
    )

    private data class RetainedGeneration(
        val generation: Long,
        val tracks: MutableMap<String, Track>,
    )

    private val lock = SynchronizedObject()
    private val sources = mutableMapOf<String, MutableMap<String, Track>>()
    private val retainedGenerations = mutableMapOf<String, MutableList<RetainedGeneration>>()
    private val generations = mutableMapOf<String, Long>()
    private val lastSeekTargetMs = mutableMapOf<String, Long?>()
    private val lastSeekWallMs = mutableMapOf<String, Long>()

    fun reset(sourceKey: String) {
        if (sourceKey.isBlank()) return

        var generation = 0L
        synchronized(lock) {
            generation = (generations[sourceKey] ?: 0L) + 1L
            sources[sourceKey] = linkedMapOf()
            retainedGenerations.remove(sourceKey)
            generations[sourceKey] = generation
            lastSeekTargetMs.remove(sourceKey)
            lastSeekWallMs.remove(sourceKey)
        }

    }

    fun beginNewGeneration(sourceKey: String, targetTimeMs: Long?) {
        if (sourceKey.isBlank()) return

        val now = autoSyncElapsedRealtimeMs()
        var generation: Long? = null
        synchronized(lock) {
            val previousTarget = lastSeekTargetMs[sourceKey]
            val previousWall = lastSeekWallMs[sourceKey]
            val duplicateSeek =
                previousWall != null &&
                    now - previousWall <= SEEK_DEDUP_WINDOW_MS &&
                    when {
                        previousTarget == null && targetTimeMs == null -> true
                        previousTarget != null && targetTimeMs != null ->
                            abs(previousTarget - targetTimeMs) <= SEEK_TARGET_TOLERANCE_MS
                        else -> false
                    }

            if (!duplicateSeek) {
                val currentGeneration = generations[sourceKey] ?: 0L
                val currentTracks = sources[sourceKey]
                if (currentTracks != null && currentTracks.isNotEmpty()) {
                    val retained = retainedGenerations.getOrPut(sourceKey) { mutableListOf() }
                    retained += RetainedGeneration(currentGeneration, currentTracks)
                    while (retained.size > MAX_RETAINED_GENERATIONS) {
                        retained.removeAt(0)
                    }
                }

                generation = currentGeneration + 1L
                generations[sourceKey] = generation!!
                sources[sourceKey] = linkedMapOf()
            }
            lastSeekTargetMs[sourceKey] = targetTimeMs
            lastSeekWallMs[sourceKey] = now
        }
    }

    fun record(
        sourceKey: String,
        trackKey: String,
        language: String?,
        label: String?,
        selectionFlags: Int,
        roleFlags: Int,
        cue: SubtitleSyncCue,
    ) {
        if (sourceKey.isBlank() || trackKey.isBlank()) return

        synchronized(lock) {
            val track = sources
                .getOrPut(sourceKey) { linkedMapOf() }
                .getOrPut(trackKey) {
                    Track(
                        language = language,
                        label = label,
                        selectionFlags = selectionFlags,
                        roleFlags = roleFlags,
                    )
                }

            track.language = track.language ?: language
            track.label = track.label ?: label
            track.selectionFlags = track.selectionFlags or selectionFlags
            track.roleFlags = track.roleFlags or roleFlags

            val cueKey = "${cue.startTimeMs}:${cue.endTimeMs}:${cue.text}"
            track.cues[cueKey] = cue
        }

    }

    fun candidateTracks(
        sourceKey: String,
        preferredLanguage: String?,
    ): List<ReferenceTrack> = synchronized(lock) {
        val preferred = preferredLanguage?.trim()?.lowercase().orEmpty()
        val currentGeneration = generations[sourceKey] ?: 0L

        val snapshots = buildList {
            retainedGenerations[sourceKey].orEmpty().forEach { retained ->
                add(retained.generation to retained.tracks)
            }
            sources[sourceKey]?.takeIf { it.isNotEmpty() }?.let { currentTracks ->
                add(currentGeneration to currentTracks)
            }
        }

        snapshots
            .flatMap { (generation, tracks) ->
                tracks.map { (key, track) ->
                    ReferenceTrack(
                        key = key,
                        language = track.language,
                        cues = track.cues.values.sortedBy { it.startTimeMs },
                        label = track.label,
                        selectionFlags = track.selectionFlags,
                        roleFlags = track.roleFlags,
                        generation = generation,
                    )
                }
            }
            .filter { it.cues.size >= 3 }
            .sortedWith(
                compareByDescending<ReferenceTrack> {
                    languageRank(it.language, preferred)
                }.thenByDescending {
                    it.cues.size
                }.thenByDescending {
                    it.generation
                },
            )
    }

    private fun languageRank(language: String?, preferred: String): Int {
        val normalized = language?.trim()?.lowercase().orEmpty()
        val preferredBase = preferred.substringBefore('-')
        val normalizedBase = normalized.substringBefore('-')

        return when {
            preferred.isNotBlank() && normalized == preferred -> 4
            preferredBase.isNotBlank() && normalizedBase == preferredBase -> 3
            normalized == "en" || normalized.startsWith("en-") -> 2
            normalized.isNotBlank() -> 1
            else -> 0
        }
    }
}
