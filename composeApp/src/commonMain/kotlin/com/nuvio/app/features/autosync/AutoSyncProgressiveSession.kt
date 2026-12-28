package com.nuvio.app.features.autosync

import kotlin.concurrent.Volatile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

internal data class AutoSyncProgressiveMetrics(
    val startedAtMs: Long,
    val firstProposalAtMs: Long? = null,
    val firstAppliedAtMs: Long? = null,
    val finalAppliedAtMs: Long? = null,
    val proposalsOffered: Int = 0,
    val applyAttempts: Int = 0,
    val successfulApplies: Int = 0,
    val switchCount: Int = 0,
    val failedUpgrades: Int = 0,
    val skippedUpgrades: Int = 0,
) {
    val timeToFirstAppliedMs: Long?
        get() = firstAppliedAtMs?.let { (it - startedAtMs).coerceAtLeast(0L) }

    val timeToFinalAppliedMs: Long?
        get() = finalAppliedAtMs?.let { (it - startedAtMs).coerceAtLeast(0L) }
}

internal data class AutoSyncSessionSummary(
    val applied: AutoSyncProgressiveProposal?,
    val keptOriginalWithinTolerance: Boolean,
    val finalStatus: AutoSyncFinalStatus,
    val ownerStillValid: Boolean,
    val metrics: AutoSyncProgressiveMetrics,
)

/**
 * Single-consumer progressive subtitle sync state machine.
 *
 * Separates the best evaluated candidate, the bounded (size-1) pending replacement,
 * fallback candidates, and the last successfully applied result. All commits run
 * serially; failed preparations or commits never advance applied state or discard a
 * working subtitle.
 */
internal class AutoSyncProgressiveSession<Prepared>(
    private val runId: Long,
    private val originalKey: AutoSyncSubtitleKey,
    private val syncToleranceMs: Int,
    private val clockMs: () -> Long,
    private val delayFn: suspend (Long) -> Unit,
    private val isOwnerValid: () -> Boolean,
    private val currentPlaybackPositionMs: () -> Long,
    private val isPlaybackPaused: () -> Boolean,
    private val originalCuesProvider: () -> List<AutoSyncRetimedCue>? = { null },
    private val prepare: suspend (AutoSyncProgressiveProposal) -> Prepared?,
    private val commit: suspend (
        proposal: AutoSyncProgressiveProposal,
        prepared: Prepared,
        expectedCurrentKey: AutoSyncSubtitleKey,
    ) -> Boolean,
    private val onApplied: suspend (
        proposal: AutoSyncProgressiveProposal,
        keptOriginalWithinTolerance: Boolean,
    ) -> Unit = { _, _ -> },
    private val allowSafeBoundaryWait: Boolean = true,
) {
    private val stateLock = SynchronizedObject()

    private var bestEvaluated: AutoSyncProgressiveProposal? = null
    private var pendingReplacement: AutoSyncProgressiveProposal? = null
    private val fallbackProposals = ArrayDeque<AutoSyncProgressiveProposal>(MAX_FALLBACK_PROPOSALS)
    private var lastApplied: AutoSyncProgressiveProposal? = null
    private var lastAppliedKeptOriginal: Boolean = false
    private var lastSwitchElapsedMs: Long = -1L
    private var currentExpectedKey: AutoSyncSubtitleKey = originalKey

    /**
     * On-screen timing of the original selection, learned from the first proposal for it. Used
     * to find a dialogue gap before the first switch when the player cannot supply the cues.
     */
    @Volatile private var learnedOriginalCues: List<AutoSyncRetimedCue>? = null

    private val appliedSignatures = linkedSetOf<AutoSyncProposalSignature>()
    private val failedSignatures = linkedSetOf<AutoSyncProposalSignature>()

    private var firstProposalAtMs: Long? = null
    private var firstAppliedAtMs: Long? = null
    private var finalAppliedAtMs: Long? = null
    private var proposalsOffered: Int = 0
    private var applyAttempts: Int = 0
    private var successfulApplies: Int = 0
    private var switchCount: Int = 0
    private var failedUpgrades: Int = 0
    private var skippedUpgrades: Int = 0
    private val startedAtMs: Long = clockMs()

    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private var consumerJob: Job? = null
    @Volatile private var finished = false

    val currentApplied: AutoSyncProgressiveProposal?
        get() = synchronized(stateLock) { lastApplied }

    val expectedActiveKey: AutoSyncSubtitleKey
        get() = synchronized(stateLock) { currentExpectedKey }

    fun start(scope: CoroutineScope) {
        synchronized(stateLock) {
            if (consumerJob != null) return
            consumerJob = scope.launch { consumeLoop() }
        }
    }

    /**
     * Non-blocking offer from the scheduler. Replaces any older pending proposal so pending
     * work is bounded to the single best outstanding candidate, while keeping up to
     * [MAX_FALLBACK_PROPOSALS] earlier usable proposals if rendering the newer one fails.
     */
    fun offer(proposal: AutoSyncProgressiveProposal) {
        if (proposal.runId != runId || !proposal.timeline.confident) return
        if (proposal.candidateKey == originalKey && learnedOriginalCues == null) {
            learnedOriginalCues = proposal.timeline.cues
                .map { AutoSyncRetimedCue(it.originalStartTimeMs, it.originalEndTimeMs, it.originalStartTimeMs, it.originalEndTimeMs) }
                .sortedBy { it.startTimeMs }
        }
        val shouldWake = synchronized(stateLock) {
            if (finished) return
            val now = clockMs()
            if (firstProposalAtMs == null) firstProposalAtMs = now
            proposalsOffered++

            val sig = proposal.signature
            if (sig in failedSignatures) return

            val previousPending = pendingReplacement
            if (previousPending != null &&
                previousPending.signature != sig &&
                previousPending.signature !in failedSignatures &&
                lastApplied == null
            ) {
                rememberFallbackLocked(previousPending)
            }
            if (lastApplied == null) {
                rememberFallbackLocked(proposal)
            }

            if (bestEvaluated == null || proposal.revision >= bestEvaluated!!.revision) {
                bestEvaluated = proposal
            }
            pendingReplacement = proposal
            true
        }
        if (shouldWake) {
            wakeups.trySend(Unit)
        }
    }

    /**
     * Signals that the search has completed, offers any final proposal not yet seen,
     * drains the single consumer serially, and returns the final session summary.
     */
    suspend fun finishAndDrain(
        finalProposal: AutoSyncProgressiveProposal?,
        terminalOutcome: AutoSyncAnalysisOutcome?,
    ): AutoSyncSessionSummary {
        if (finalProposal != null && isOwnerValid()) {
            offer(finalProposal)
        }
        synchronized(stateLock) {
            finished = true
        }
        wakeups.close()
        consumerJob?.join()

        val ownerValid = isOwnerValid()
        return synchronized(stateLock) {
            AutoSyncSessionSummary(
                applied = lastApplied,
                keptOriginalWithinTolerance = lastAppliedKeptOriginal,
                finalStatus = AutoSyncProgressivePolicy.finalStatus(
                    applied = lastApplied,
                    keptOriginalWithinTolerance = lastAppliedKeptOriginal,
                    terminalOutcome = terminalOutcome,
                ),
                ownerStillValid = ownerValid,
                metrics = snapshotMetricsLocked(),
            )
        }
    }

    fun cancel() {
        synchronized(stateLock) {
            finished = true
            pendingReplacement = null
            fallbackProposals.clear()
        }
        wakeups.close()
        consumerJob?.cancel()
    }

    private fun rememberFallbackLocked(proposal: AutoSyncProgressiveProposal) {
        val sig = proposal.signature
        if (fallbackProposals.any { it.signature == sig }) return
        while (fallbackProposals.size >= MAX_FALLBACK_PROPOSALS) {
            fallbackProposals.removeFirst()
        }
        fallbackProposals.addLast(proposal)
    }

    private fun nextCandidateLocked(): AutoSyncProgressiveProposal? {
        pendingReplacement?.let { pending ->
            pendingReplacement = null
            if (pending.signature !in failedSignatures) return pending
        }
        // Only fall back to an earlier usable proposal when nothing (or only a partial) has applied yet.
        val applied = lastApplied
        while (fallbackProposals.isNotEmpty()) {
            val candidate = fallbackProposals.removeFirst()
            if (candidate.signature in failedSignatures) continue
            if (applied == null || (applied.partial && !candidate.partial)) {
                return candidate
            }
        }
        return null
    }

    private suspend fun consumeLoop() {
        while (true) {
            coroutineContext.ensureActive()
            if (!isOwnerValid()) return

            val candidate = synchronized(stateLock) { nextCandidateLocked() }
            if (candidate == null) {
                val received = wakeups.receiveCatching()
                if (received.isClosed) {
                    // Drain any final proposal queued right before close.
                    val tail = synchronized(stateLock) { nextCandidateLocked() }
                    if (tail == null) return
                    processCandidate(tail)
                    continue
                }
                continue
            }

            processCandidate(candidate)
        }
    }

    private suspend fun processCandidate(candidate: AutoSyncProgressiveProposal) {
        if (!isOwnerValid()) return

        val decision = synchronized(stateLock) {
            AutoSyncProgressivePolicy.decideUpgrade(
                candidate = candidate,
                applied = lastApplied,
                originalKey = originalKey,
                syncToleranceMs = syncToleranceMs,
                currentPositionMs = currentPlaybackPositionMs(),
                nowElapsedMs = clockMs(),
                lastSwitchElapsedMs = lastSwitchElapsedMs,
                appliedSignatures = appliedSignatures,
                failedSignatures = failedSignatures,
            )
        }

        when (decision) {
            is AutoSyncUpgradeDecision.Skip -> {
                synchronized(stateLock) { skippedUpgrades++ }
                return
            }

            is AutoSyncUpgradeDecision.DeferCooldown -> {
                val waitMs = decision.remainingMs.coerceAtLeast(1L)
                delayFn(waitMs)
                if (!isOwnerValid()) return
                val stillLatest = synchronized(stateLock) { pendingReplacement == null }
                if (!stillLatest) {
                    // A newer proposal arrived during cooldown; let the loop pick it up.
                    return
                }
                val rechecked = synchronized(stateLock) {
                    AutoSyncProgressivePolicy.decideUpgrade(
                        candidate = candidate,
                        applied = lastApplied,
                        originalKey = originalKey,
                        syncToleranceMs = syncToleranceMs,
                        currentPositionMs = currentPlaybackPositionMs(),
                        nowElapsedMs = clockMs(),
                        lastSwitchElapsedMs = lastSwitchElapsedMs,
                        appliedSignatures = appliedSignatures,
                        failedSignatures = failedSignatures,
                    )
                }
                if (rechecked !is AutoSyncUpgradeDecision.UpgradeCosmetic &&
                    rechecked !is AutoSyncUpgradeDecision.UpgradeDecisive
                ) {
                    synchronized(stateLock) { skippedUpgrades++ }
                    return
                }
                executeApply(candidate, rechecked)
            }

            AutoSyncUpgradeDecision.KeepOriginalWithinTolerance -> {
                if (!isOwnerValid()) return
                val expectedKey = synchronized(stateLock) { currentExpectedKey }
                if (expectedKey != originalKey) return
                val appliedNow = synchronized(stateLock) {
                    if (!isOwnerValid()) return@synchronized false
                    val now = clockMs()
                    lastApplied = candidate
                    lastAppliedKeptOriginal = true
                    lastSwitchElapsedMs = now
                    appliedSignatures += candidate.signature
                    successfulApplies++
                    if (firstAppliedAtMs == null) firstAppliedAtMs = now
                    finalAppliedAtMs = now
                    if (!candidate.partial) fallbackProposals.clear()
                    true
                }
                if (appliedNow) {
                    onApplied(candidate, true)
                }
            }

            AutoSyncUpgradeDecision.ApplyInitial,
            AutoSyncUpgradeDecision.UpgradeDecisive,
            AutoSyncUpgradeDecision.UpgradeCosmetic,
            -> executeApply(candidate, decision)
        }
    }

    private suspend fun executeApply(
        candidate: AutoSyncProgressiveProposal,
        decision: AutoSyncUpgradeDecision,
    ) {
        if (!isOwnerValid()) return
        synchronized(stateLock) { applyAttempts++ }

        val prepared = try {
            prepare(candidate)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Throwable) {
            null
        }

        if (!isOwnerValid()) return
        if (prepared == null) {
            recordFailure(candidate)
            return
        }

        // If an already-applied result exists and a newer pending replacement arrived while
        // preparing this cosmetic candidate, let the loop handle the newer candidate instead.
        val supersededWhilePreparing = synchronized(stateLock) {
            lastApplied != null &&
                decision == AutoSyncUpgradeDecision.UpgradeCosmetic &&
                pendingReplacement != null
        }
        if (supersededWhilePreparing) return

        // Prefer a gap between cues to avoid flickering or duplicated dialogue.
        if (allowSafeBoundaryWait && !isPlaybackPaused()) {
            val currentCues = synchronized(stateLock) { lastApplied?.timeline?.cues }
                ?: originalCuesProvider()
                ?: learnedOriginalCues
            if (currentCues != null) {
                val safeReady = awaitSafeSwitchBoundary(
                    currentCues = currentCues,
                    nextCues = candidate.timeline.cues,
                    isCosmetic = decision == AutoSyncUpgradeDecision.UpgradeCosmetic,
                )
                if (!isOwnerValid()) return
                if (!safeReady && decision == AutoSyncUpgradeDecision.UpgradeCosmetic) {
                    synchronized(stateLock) { skippedUpgrades++ }
                    return
                }
            }
        }

        if (!isOwnerValid()) return
        // The viewer may have seeked while this was prepared or while waiting for a gap. A
        // partial file is only provisional where it has lines; re-check against the position
        // right before committing. This is not a render failure, so it is not remembered as one.
        if (candidate.partial &&
            !AutoSyncProgressivePolicy.coversPosition(candidate.timeline, currentPlaybackPositionMs())
        ) {
            synchronized(stateLock) { skippedUpgrades++ }
            return
        }
        val expectedKey = synchronized(stateLock) { currentExpectedKey }
        val committed = try {
            commit(candidate, prepared, expectedKey)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Throwable) {
            false
        }

        if (!committed) {
            if (isOwnerValid()) {
                recordFailure(candidate)
            }
            return
        }

        val wasUpgrade = synchronized(stateLock) {
            val hadPrevious = lastApplied != null
            val now = clockMs()
            lastApplied = candidate
            lastAppliedKeptOriginal = false
            currentExpectedKey = candidate.candidateKey
            lastSwitchElapsedMs = now
            appliedSignatures += candidate.signature
            successfulApplies++
            if (hadPrevious) switchCount++
            if (firstAppliedAtMs == null) firstAppliedAtMs = now
            finalAppliedAtMs = now
            if (!candidate.partial) fallbackProposals.clear()
            hadPrevious
        }
        // The commit verified ownership right before it changed the renderer, so the switch is
        // already on screen. Report it without re-checking ownership: the player's visible
        // selection still names the previous subtitle until onApplied updates it, so an owner
        // check here would fail on every switch to a different subtitle.
        onApplied(candidate, false)
    }

    private fun recordFailure(candidate: AutoSyncProgressiveProposal) {
        synchronized(stateLock) {
            failedSignatures += candidate.signature
            failedUpgrades++
        }
    }

    /**
     * Waits up to [AutoSyncProgressivePolicy.SAFE_BOUNDARY_WAIT_MS] for a moment when neither
     * the current nor the next timeline has an active cue. Re-evaluates position on every tick
     * (covering seeks) and returns immediately when paused or invalidated.
     */
    private suspend fun awaitSafeSwitchBoundary(
        currentCues: List<AutoSyncRetimedCue>,
        nextCues: List<AutoSyncRetimedCue>,
        isCosmetic: Boolean,
    ): Boolean {
        val deadline = clockMs() + AutoSyncProgressivePolicy.SAFE_BOUNDARY_WAIT_MS
        while (true) {
            coroutineContext.ensureActive()
            if (!isOwnerValid()) return false
            if (isPlaybackPaused()) return true

            val pos = currentPlaybackPositionMs()
            if (AutoSyncProgressivePolicy.isSafeSwitchInstant(currentCues, nextCues, pos)) {
                return true
            }

            if (isCosmetic && synchronized(stateLock) { pendingReplacement != null }) {
                return false
            }

            val remaining = deadline - clockMs()
            if (remaining <= 0L) return false
            delayFn(minOf(AutoSyncProgressivePolicy.SAFE_BOUNDARY_POLL_MS, remaining))
        }
    }

    private fun snapshotMetricsLocked(): AutoSyncProgressiveMetrics =
        AutoSyncProgressiveMetrics(
            startedAtMs = startedAtMs,
            firstProposalAtMs = firstProposalAtMs,
            firstAppliedAtMs = firstAppliedAtMs,
            finalAppliedAtMs = finalAppliedAtMs,
            proposalsOffered = proposalsOffered,
            applyAttempts = applyAttempts,
            successfulApplies = successfulApplies,
            switchCount = switchCount,
            failedUpgrades = failedUpgrades,
            skippedUpgrades = skippedUpgrades,
        )

    private companion object {
        const val MAX_FALLBACK_PROPOSALS = 2
    }
}
