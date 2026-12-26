package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue
import kotlin.math.abs

/**
 * Distinguishes external subtitle candidates by both URL and effective request headers.
 * [toString] is intentionally redacted so tokens, headers, and raw URLs never reach logs.
 */
internal data class AutoSyncSubtitleKey(
    val url: String,
    val headers: List<Pair<String, String>>,
) {
    override fun toString(): String =
        "SubtitleKey(urlHash=${url.hashCode().toUInt().toString(16)}, headers=${headers.size})"

    companion object {
        fun of(url: String, headers: Map<String, String> = emptyMap()): AutoSyncSubtitleKey =
            AutoSyncSubtitleKey(
                url = url,
                headers = headers.entries
                    .sortedBy { it.key.lowercase() }
                    .map { (key, value) -> key.lowercase() to value },
            )
    }
}

/** Deterministic 64-bit content digest (FNV-1a) for validating fresh subtitle payloads. */
internal object AutoSyncContentDigest {
    private const val FNV_OFFSET_BASIS = -3750763034362895579L // 0xcbf29ce484222325
    private const val FNV_PRIME = 1099511628211L

    fun ofBody(body: String): Long {
        var hash = FNV_OFFSET_BASIS
        hash = (hash xor body.length.toLong()) * FNV_PRIME
        for (index in body.indices) {
            hash = (hash xor body[index].code.toLong()) * FNV_PRIME
        }
        return hash
    }

    fun ofCues(cues: List<SubtitleSyncCue>): Long {
        var hash = FNV_OFFSET_BASIS
        hash = (hash xor cues.size.toLong()) * FNV_PRIME
        for (cue in cues) {
            hash = (hash xor cue.startTimeMs) * FNV_PRIME
            hash = (hash xor cue.endTimeMs) * FNV_PRIME
        }
        return hash
    }

    fun of(body: String?, cues: List<SubtitleSyncCue>): Long =
        if (body != null) ofBody(body) else ofCues(cues)
}

/**
 * Immutable synchronization proposal published by the scheduler when a completed pair
 * improves the best confident match. [toString] is redacted for safe diagnostics.
 */
internal data class AutoSyncProgressiveProposal(
    val runId: Long,
    val revision: Long,
    val candidateKey: AutoSyncSubtitleKey,
    val subtitleUrl: String,
    val subtitleHeaders: Map<String, String>,
    val subtitleLanguage: String,
    val subtitleName: String?,
    val subtitleBody: String?,
    val bodyDigest: Long,
    val timeline: AutoSyncTimelineRetimeResult,
    val sampledReference: Boolean,
    val partial: Boolean,
    val spanRatio: Double,
    val qualityScore: Double,
    val medianResidualMs: Double,
    val targetCoverage: Double,
    val referenceCoverage: Double,
    val reused: Boolean = false,
) {
    /** True only when a full reference verified whole-film coverage. */
    val isVerifiedFullLength: Boolean
        get() = !sampledReference && !partial

    val signature: AutoSyncProposalSignature
        get() = AutoSyncProposalSignature(
            candidateKey = candidateKey,
            bodyDigest = bodyDigest,
            alignmentSource = timeline.alignmentSource,
            scaleBits = timeline.alignmentScale.toBits(),
            interceptRoundedMs = kotlin.math.round(timeline.alignmentInterceptMs).toLong(),
            editCount = timeline.edits.size,
        )

    fun toResolvedTimeline(): AutoSyncResolvedTimeline =
        AutoSyncResolvedTimeline(
            subtitleUrl = subtitleUrl,
            subtitleHeaders = subtitleHeaders,
            subtitleBody = subtitleBody,
            timeline = timeline,
            reused = reused,
            bodyDigest = bodyDigest,
            partial = partial,
            sampledReference = sampledReference,
            spanRatio = spanRatio,
            qualityScore = qualityScore,
        )

    override fun toString(): String =
        "Proposal(run=$runId, rev=$revision, key=$candidateKey, partial=$partial, " +
            "sampled=$sampledReference, quality=${formatFixed(qualityScore, 3)}, " +
            "residualMs=${kotlin.math.round(medianResidualMs).toLong()}, span=${formatFixed(spanRatio, 2)})"
}

private fun formatFixed(value: Double, decimals: Int): String {
    if (!value.isFinite()) return value.toString()
    var scale = 1L
    repeat(decimals) { scale *= 10L }
    val scaled = kotlin.math.round(value * scale).toLong()
    val sign = if (scaled < 0L) "-" else ""
    val absScaled = abs(scaled)
    val whole = absScaled / scale
    val frac = (absScaled % scale).toString().padStart(decimals, '0')
    return "$sign$whole.$frac"
}

internal data class AutoSyncProposalSignature(
    val candidateKey: AutoSyncSubtitleKey,
    val bodyDigest: Long,
    val alignmentSource: String,
    val scaleBits: Long,
    val interceptRoundedMs: Long,
    val editCount: Int,
)

internal sealed class AutoSyncUpgradeDecision {
    /** First confident match to render onto the player. */
    data object ApplyInitial : AutoSyncUpgradeDecision()

    /** Original selection already fits within the viewer's tolerance; keep without rewriting. */
    data object KeepOriginalWithinTolerance : AutoSyncUpgradeDecision()

    /** Decisive upgrade (e.g. full-length replacing partial); bypasses cooldown. */
    data object UpgradeDecisive : AutoSyncUpgradeDecision()

    /** Meaningful full-length improvement over the currently applied track. */
    data object UpgradeCosmetic : AutoSyncUpgradeDecision()

    /** Eligible cosmetic upgrade waiting for the switch cooldown to elapse. */
    data class DeferCooldown(val remainingMs: Long) : AutoSyncUpgradeDecision()

    /** Do not switch. */
    data class Skip(val reason: String) : AutoSyncUpgradeDecision()
}

internal enum class AutoSyncFinalStatus {
    SYNCED,
    PARTIAL,
    NOT_NEEDED,
    NO_FIT,
    NO_REFERENCE,
    FAILED,
}

/**
 * Pure, deterministic progressive switching and stop policy.
 * Player-independent so every edge case can be unit-tested with a fake clock.
 */
internal object AutoSyncProgressivePolicy {
    /** Minimum quality gain required to replace an already-working full-length subtitle. */
    const val MIN_FULL_UPGRADE_QUALITY_GAIN = 0.03

    /** Maximum tolerated span/reference coverage drop during a cosmetic upgrade. */
    const val MAX_UPGRADE_COVERAGE_LOSS = 0.03

    /** Residual improvement (ms) that also qualifies as a meaningful full-length upgrade. */
    const val RESIDUAL_UPGRADE_REDUCTION_MS = 150.0
    const val RESIDUAL_UPGRADE_MIN_QUALITY_GAIN = 0.015

    /** Cooldown between cosmetic switches so viewers do not see rapid churn. */
    const val COSMETIC_SWITCH_COOLDOWN_MS = 2_500L

    /** Maximum time to wait for a silent cue boundary before switching (or skipping cosmetic). */
    const val SAFE_BOUNDARY_WAIT_MS = 2_500L
    const val SAFE_BOUNDARY_POLL_MS = 100L

    /** Margin around a partial subtitle's span when checking current playback coverage. */
    const val PARTIAL_POSITION_MARGIN_MS = 5_000L

    /** Intro/logo lead window allowed before a partial subtitle's first cue near playback start. */
    const val PARTIAL_START_LEAD_WINDOW_MS = 180_000L

    fun isOriginalWithinTolerance(
        proposal: AutoSyncProgressiveProposal,
        originalKey: AutoSyncSubtitleKey,
        syncToleranceMs: Int,
    ): Boolean =
        syncToleranceMs > 0 &&
            proposal.candidateKey == originalKey &&
            !proposal.partial &&
            proposal.timeline.confident &&
            proposal.timeline.maxAlignmentShiftMs() <= syncToleranceMs

    /** Whether a subtitle timeline covers [positionMs] (for provisional partial display). */
    fun coversPosition(
        timeline: AutoSyncTimelineRetimeResult,
        positionMs: Long,
    ): Boolean {
        val cues = timeline.cues
        if (cues.isEmpty()) return false
        if (positionMs < 0L) return true
        val firstStart = cues.first().startTimeMs
        val lastEnd = cues.last().endTimeMs
        val startMarginMs = if (positionMs <= PARTIAL_START_LEAD_WINDOW_MS) {
            PARTIAL_START_LEAD_WINDOW_MS
        } else {
            PARTIAL_POSITION_MARGIN_MS
        }
        return positionMs >= firstStart - startMarginMs &&
            positionMs <= lastEnd + PARTIAL_POSITION_MARGIN_MS
    }

    /** Binary search whether any cue in [cues] (sorted by start) is active at [positionMs]. */
    fun hasActiveCueAt(
        cues: List<AutoSyncRetimedCue>,
        positionMs: Long,
    ): Boolean {
        if (cues.isEmpty() || positionMs < 0L) return false
        var low = 0
        var high = cues.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (cues[mid].startTimeMs <= positionMs) low = mid + 1 else high = mid
        }
        // Check a small neighborhood behind the insertion point to handle overlapping cues.
        val startCheck = (low - 8).coerceAtLeast(0)
        for (i in startCheck until low) {
            val cue = cues[i]
            if (cue.startTimeMs <= positionMs && positionMs < cue.endTimeMs) return true
        }
        return false
    }

    /** True when neither the active nor replacement timeline displays a cue at [positionMs]. */
    fun isSafeSwitchInstant(
        currentCues: List<AutoSyncRetimedCue>?,
        nextCues: List<AutoSyncRetimedCue>,
        positionMs: Long,
    ): Boolean {
        val currentActive = currentCues != null && hasActiveCueAt(currentCues, positionMs)
        val nextActive = hasActiveCueAt(nextCues, positionMs)
        return !currentActive && !nextActive
    }

    fun decideUpgrade(
        candidate: AutoSyncProgressiveProposal,
        applied: AutoSyncProgressiveProposal?,
        originalKey: AutoSyncSubtitleKey,
        syncToleranceMs: Int,
        currentPositionMs: Long,
        nowElapsedMs: Long,
        lastSwitchElapsedMs: Long,
        appliedSignatures: Set<AutoSyncProposalSignature>,
        failedSignatures: Set<AutoSyncProposalSignature>,
    ): AutoSyncUpgradeDecision {
        if (!candidate.timeline.confident) {
            return AutoSyncUpgradeDecision.Skip("not-confident")
        }
        val sig = candidate.signature
        if (sig in failedSignatures) {
            return AutoSyncUpgradeDecision.Skip("previously-failed")
        }

        if (applied == null) {
            if (candidate.partial && !coversPosition(candidate.timeline, currentPositionMs)) {
                return AutoSyncUpgradeDecision.Skip("partial-does-not-cover-position")
            }
            return if (isOriginalWithinTolerance(candidate, originalKey, syncToleranceMs)) {
                AutoSyncUpgradeDecision.KeepOriginalWithinTolerance
            } else {
                AutoSyncUpgradeDecision.ApplyInitial
            }
        }

        if (candidate.revision <= applied.revision && candidate.signature == applied.signature) {
            return AutoSyncUpgradeDecision.Skip("stale-or-duplicate")
        }
        if (sig == applied.signature) {
            return AutoSyncUpgradeDecision.Skip("equivalent-already-applied")
        }
        // Prevent A -> B -> A oscillation back to an earlier applied signature or key.
        if (sig in appliedSignatures) {
            return AutoSyncUpgradeDecision.Skip("oscillation-prevented")
        }

        // Never downgrade a working full-length selection to a partial file.
        if (!applied.partial && candidate.partial) {
            return AutoSyncUpgradeDecision.Skip("no-downgrade-to-partial")
        }

        // Decisive upgrade: a verified full-length candidate replaces a provisional partial file.
        if (applied.partial && !candidate.partial) {
            return AutoSyncUpgradeDecision.UpgradeDecisive
        }

        // Two partial candidates: only switch if candidate covers current position and clearly wins.
        if (applied.partial && candidate.partial) {
            if (!coversPosition(candidate.timeline, currentPositionMs)) {
                return AutoSyncUpgradeDecision.Skip("partial-does-not-cover-position")
            }
            if (candidate.spanRatio >= applied.spanRatio + 0.15 &&
                candidate.qualityScore >= applied.qualityScore - 0.02
            ) {
                return AutoSyncUpgradeDecision.UpgradeDecisive
            }
            return AutoSyncUpgradeDecision.Skip("partial-no-clear-gain")
        }

        // Comparable full-length (or sampled) candidates: avoid churn for equivalent timing,
        // tiny quality gains, or a different provider alone.
        val spanLoss = if (!applied.sampledReference && !candidate.sampledReference) {
            applied.spanRatio - candidate.spanRatio
        } else {
            0.0
        }
        val refCovLoss = applied.referenceCoverage - candidate.referenceCoverage
        if (spanLoss > MAX_UPGRADE_COVERAGE_LOSS || refCovLoss > MAX_UPGRADE_COVERAGE_LOSS) {
            return AutoSyncUpgradeDecision.Skip("material-coverage-loss")
        }

        // Equivalent timing on a different provider alone is not a reason to flicker.
        val sameShiftAndScale =
            abs(candidate.timeline.alignmentScale - applied.timeline.alignmentScale) < 1e-5 &&
                abs(candidate.timeline.alignmentInterceptMs - applied.timeline.alignmentInterceptMs) <= 150.0 &&
                candidate.timeline.edits.size == applied.timeline.edits.size
        val qualityGain = candidate.qualityScore - applied.qualityScore
        val residualDrop = applied.medianResidualMs - candidate.medianResidualMs

        val meaningfulGain = qualityGain >= MIN_FULL_UPGRADE_QUALITY_GAIN ||
            (residualDrop >= RESIDUAL_UPGRADE_REDUCTION_MS && qualityGain >= RESIDUAL_UPGRADE_MIN_QUALITY_GAIN)

        if (!meaningfulGain || (sameShiftAndScale && qualityGain < MIN_FULL_UPGRADE_QUALITY_GAIN)) {
            return AutoSyncUpgradeDecision.Skip("insufficient-gain")
        }

        // If the original subtitle was kept within tolerance, only replace it for a major gain
        // (e.g., much lower residual or markedly better quality) so we don't needlessly swap.
        if (applied.candidateKey == originalKey &&
            isOriginalWithinTolerance(applied, originalKey, syncToleranceMs) &&
            qualityGain < MIN_FULL_UPGRADE_QUALITY_GAIN * 1.5
        ) {
            return AutoSyncUpgradeDecision.Skip("original-already-within-tolerance")
        }

        val elapsedSinceSwitch = (nowElapsedMs - lastSwitchElapsedMs).coerceAtLeast(0L)
        if (lastSwitchElapsedMs >= 0L && elapsedSinceSwitch < COSMETIC_SWITCH_COOLDOWN_MS) {
            return AutoSyncUpgradeDecision.DeferCooldown(COSMETIC_SWITCH_COOLDOWN_MS - elapsedSinceSwitch)
        }

        return AutoSyncUpgradeDecision.UpgradeCosmetic
    }

    fun finalStatus(
        applied: AutoSyncProgressiveProposal?,
        keptOriginalWithinTolerance: Boolean,
        terminalOutcome: AutoSyncAnalysisOutcome?,
    ): AutoSyncFinalStatus =
        when {
            applied != null && keptOriginalWithinTolerance -> AutoSyncFinalStatus.NOT_NEEDED
            applied != null && applied.partial -> AutoSyncFinalStatus.PARTIAL
            applied != null -> AutoSyncFinalStatus.SYNCED
            terminalOutcome == AutoSyncAnalysisOutcome.NO_FIT -> AutoSyncFinalStatus.NO_FIT
            terminalOutcome == AutoSyncAnalysisOutcome.NO_SUBTITLE_TRACKS ||
                terminalOutcome == AutoSyncAnalysisOutcome.NO_USABLE_REFERENCE ->
                AutoSyncFinalStatus.NO_REFERENCE
            else -> AutoSyncFinalStatus.FAILED
        }
}
