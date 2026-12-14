package com.nuvio.app.features.autosync

import com.nuvio.app.features.autosync.AutoSyncProgressiveTestFixtures.proposal
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.junit.Assert.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.Test

class AutoSyncProgressivePolicyTest {
    private val original = AutoSyncSubtitleKey.of("a")

    private fun decide(
        candidate: AutoSyncProgressiveProposal,
        applied: AutoSyncProgressiveProposal? = null,
        toleranceMs: Int = 0,
        positionMs: Long = 3_000L,
        nowMs: Long = 100_000L,
        lastSwitchMs: Long = -1L,
        appliedSignatures: Set<AutoSyncProposalSignature> = setOfNotNull(applied?.signature),
        failedSignatures: Set<AutoSyncProposalSignature> = emptySet(),
    ) = AutoSyncProgressivePolicy.decideUpgrade(
        candidate = candidate,
        applied = applied,
        originalKey = original,
        syncToleranceMs = toleranceMs,
        currentPositionMs = positionMs,
        nowElapsedMs = nowMs,
        lastSwitchElapsedMs = lastSwitchMs,
        appliedSignatures = appliedSignatures,
        failedSignatures = failedSignatures,
    )

    @Test
    fun `first confident match applies and an unconfident one never does`() {
        assertEquals(AutoSyncUpgradeDecision.ApplyInitial, decide(proposal("b", 1)))
        assertTrue(decide(proposal("b", 1, confident = false)) is AutoSyncUpgradeDecision.Skip)
    }

    @Test
    fun `original within tolerance is kept without rewriting`() {
        val fits = proposal("a", 1, interceptMs = 120.0)
        assertEquals(
            AutoSyncUpgradeDecision.KeepOriginalWithinTolerance,
            decide(fits, toleranceMs = 200),
        )
        // A different subtitle or a shift beyond tolerance must actually be applied.
        assertEquals(AutoSyncUpgradeDecision.ApplyInitial, decide(proposal("b", 1, interceptMs = 120.0), toleranceMs = 200))
        assertEquals(AutoSyncUpgradeDecision.ApplyInitial, decide(proposal("a", 1, interceptMs = 900.0), toleranceMs = 200))
    }

    @Test
    fun `tiny gain or equivalent timing from another provider does not switch`() {
        val applied = proposal("b", 1, quality = 0.80)
        assertTrue(decide(proposal("c", 2, quality = 0.81), applied) is AutoSyncUpgradeDecision.Skip)
        // Same shift, scale and edits: a lower residual from another provider alone is not a
        // reason to flicker unless quality clearly improves too.
        val sameTiming = proposal("c", 2, quality = 0.82, residualMs = 0.0)
        assertTrue(decide(sameTiming, applied) is AutoSyncUpgradeDecision.Skip)
        val shiftedTiming = proposal("c", 2, quality = 0.82, residualMs = 0.0, interceptMs = 1_900.0)
        assertEquals(AutoSyncUpgradeDecision.UpgradeCosmetic, decide(shiftedTiming, applied))
    }

    @Test
    fun `clear full-length gain switches but waits for the cooldown`() {
        val applied = proposal("b", 1, quality = 0.78)
        val better = proposal("c", 2, quality = 0.86, interceptMs = 1_900.0)
        assertEquals(AutoSyncUpgradeDecision.UpgradeCosmetic, decide(better, applied))
        val deferred = decide(better, applied, nowMs = 1_000L, lastSwitchMs = 0L)
        assertTrue(deferred is AutoSyncUpgradeDecision.DeferCooldown)
        assertEquals(1_500L, (deferred as AutoSyncUpgradeDecision.DeferCooldown).remainingMs)
    }

    @Test
    fun `lower residual with a modest quality gain also counts`() {
        val applied = proposal("b", 1, quality = 0.80, residualMs = 420.0)
        val tighter = proposal("c", 2, quality = 0.82, residualMs = 180.0, interceptMs = 1_800.0)
        assertEquals(AutoSyncUpgradeDecision.UpgradeCosmetic, decide(tighter, applied))
    }

    @Test
    fun `never downgrade full to partial and a full file decisively replaces a partial one`() {
        val full = proposal("b", 1)
        val partial = proposal("c", 2, partial = true, quality = 0.99)
        assertTrue(decide(partial, full) is AutoSyncUpgradeDecision.Skip)

        val replacement = proposal("d", 3, quality = 0.70)
        // Decisive upgrades bypass the cosmetic cooldown.
        assertEquals(
            AutoSyncUpgradeDecision.UpgradeDecisive,
            decide(replacement, partial, nowMs = 10L, lastSwitchMs = 0L),
        )
    }

    @Test
    fun `partial is provisional only where it covers the playback position`() {
        val partial = proposal("c", 1, partial = true)
        val partialEndMs = partial.timeline.cues.last().endTimeMs
        assertEquals(AutoSyncUpgradeDecision.ApplyInitial, decide(partial, positionMs = 60_000L))
        assertTrue(
            decide(partial, positionMs = partialEndMs + 60_000L) is AutoSyncUpgradeDecision.Skip,
        )
    }

    @Test
    fun `material coverage loss blocks a cosmetic switch`() {
        val applied = proposal("b", 1, quality = 0.78, referenceCoverage = 0.95)
        val narrower = proposal("c", 2, quality = 0.90, referenceCoverage = 0.85, interceptMs = 2_000.0)
        assertTrue(decide(narrower, applied) is AutoSyncUpgradeDecision.Skip)
    }

    @Test
    fun `earlier applied or failed results are not retried`() {
        val first = proposal("b", 1, quality = 0.70)
        val second = proposal("c", 2, quality = 0.80, interceptMs = 2_000.0)
        val backToFirst = first.copy(revision = 3, qualityScore = 0.90)
        assertTrue(
            decide(backToFirst, second, appliedSignatures = setOf(first.signature, second.signature))
                is AutoSyncUpgradeDecision.Skip,
        )
        assertTrue(
            decide(second, failedSignatures = setOf(second.signature)) is AutoSyncUpgradeDecision.Skip,
        )
    }

    @Test
    fun `identity covers headers and fresh content`() {
        val plain = proposal("b", 1)
        val withHeader = proposal("b", 1, headers = mapOf("Referer" to "x"))
        val freshBody = proposal("b", 1, body = "changed")
        assertNotEquals(plain.candidateKey, withHeader.candidateKey)
        assertNotEquals(plain.signature, withHeader.signature)
        assertNotEquals(plain.signature, freshBody.signature)
        // Header names are case-insensitive; logs never reveal URL or header values.
        assertEquals(
            AutoSyncSubtitleKey.of("b", mapOf("Referer" to "x")),
            AutoSyncSubtitleKey.of("b", mapOf("referer" to "x")),
        )
        assertFalse(withHeader.candidateKey.toString().contains("Referer"))
        assertFalse(withHeader.toString().contains("body-"))
    }

    @Test
    fun `safe switch needs a gap on both timelines`() {
        val current = AutoSyncProgressiveTestFixtures.spacedCues()
        val next = AutoSyncProgressiveTestFixtures.spacedCues(offsetMs = 500L)
        assertTrue(AutoSyncProgressivePolicy.isSafeSwitchInstant(current, next, 3_000L))
        assertFalse(AutoSyncProgressivePolicy.isSafeSwitchInstant(current, next, 1_000L))
        assertFalse(AutoSyncProgressivePolicy.isSafeSwitchInstant(current, next, 2_200L))
    }

    @Test
    fun `final status is honest about partial and kept results`() {
        val full = proposal("b", 1)
        val partial = proposal("c", 1, partial = true)
        assertEquals(AutoSyncFinalStatus.SYNCED, AutoSyncProgressivePolicy.finalStatus(full, false, null))
        assertEquals(AutoSyncFinalStatus.PARTIAL, AutoSyncProgressivePolicy.finalStatus(partial, false, null))
        assertEquals(AutoSyncFinalStatus.NOT_NEEDED, AutoSyncProgressivePolicy.finalStatus(full, true, null))
        assertEquals(
            AutoSyncFinalStatus.NO_FIT,
            AutoSyncProgressivePolicy.finalStatus(null, false, AutoSyncAnalysisOutcome.NO_FIT),
        )
        assertEquals(
            AutoSyncFinalStatus.NO_REFERENCE,
            AutoSyncProgressivePolicy.finalStatus(null, false, AutoSyncAnalysisOutcome.NO_USABLE_REFERENCE),
        )
        assertEquals(AutoSyncFinalStatus.FAILED, AutoSyncProgressivePolicy.finalStatus(null, false, null))
    }
}
