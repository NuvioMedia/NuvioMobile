package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

class AutoSyncLocalAlignmentTest {
    private val target = run {
        val random = Random(31)
        var time = 10_000L
        List(800) {
            time += random.nextLong(2_000, 7_000)
            SubtitleSyncCue(time, time + 1_400, "line $it")
        }
    }

    private fun validate(reference: List<SubtitleSyncCue>): AutoSyncTimelineRetimeResult {
        val initial = checkNotNull(AutoSyncTimelineRetimer.retime(target, target, 1.0, 0.0, true))
        return AutoSyncLocalAlignment.validate(reference, target, initial, emptySet(), null)
    }

    private fun shifted(from: Int, until: Int) = target.mapIndexed { i, cue ->
        if (i in from until until) cue.copy(
            startTimeMs = cue.startTimeMs + 8_000,
            endTimeMs = cue.endTimeMs + 8_000,
        ) else cue
    }.sortedBy { it.startTimeMs }

    @Test
    fun correctsOneSupportedEditAndMapsNonDialogueAfterIt() {
        val reference = shifted(460, target.size)
        val result = validate(reference)
        assertTrue(result.confident)
        assertEquals("verified-edit", result.alignmentSource)
        assertEquals(target[460].startTimeMs, result.edits.single().startMs)
        assertTrue(result.maxAlignmentShiftMs() >= 7_900)
        for (i in target.indices) {
            assertEquals(target[i].startTimeMs, result.cues[i].originalStartTimeMs)
            assertTrue(abs(reference[i].startTimeMs - result.cues[i].startTimeMs) <= 100)
        }
        val time = target.last().endTimeMs + 5_000
        assertTrue(abs(AutoSyncTimelineTimeMapper(result).mapStartMs(time) - time - 8_000) <= 100)
    }

    @Test
    fun closesAnInsertedGapEvenWhenTheLastStartBeforeItVotesForBothSides() {
        val split = 410
        val gap = target[split - 1].startTimeMs - target[split - 4].startTimeMs
        val external = target.mapIndexed { i, cue ->
            if (i < split) cue else cue.copy(
                startTimeMs = cue.startTimeMs + gap, endTimeMs = cue.endTimeMs + gap,
            )
        }
        val initial = checkNotNull(AutoSyncTimelineRetimer.retime(target, target, 1.0, 0.0, true))
        val result = AutoSyncLocalAlignment.validate(target, external, initial.copy(confident = false), emptySet(), null)
        assertTrue(result.confident)
        assertEquals(external[split].startTimeMs, result.edits.single().startMs)
        assertTrue(abs(result.cues[split].startTimeMs - target[split].startTimeMs) <= 100)
    }

    @Test
    fun correctsGradualLocalDriftWhenTheOffsetsAreUnambiguous() {
        val reference = target.mapIndexed { i, cue ->
            val delta = maxOf(0L, 2_000L - 4L * i)
            cue.copy(startTimeMs = cue.startTimeMs + delta, endTimeMs = cue.endTimeMs + delta)
        }
        val result = validate(reference)
        assertTrue(result.confident)
        assertEquals("verified-drift", result.alignmentSource)
        assertTrue(result.maxAlignmentShiftMs() > 1_700)
        for (i in target.indices) {
            assertTrue(abs(reference[i].startTimeMs - result.cues[i].startTimeMs) <= 300)
        }
    }

    @Test
    fun recoversTwoGapsWithFrameRateConversionAndMissingDialogue() {
        val external = target.filterIndexed { i, _ -> i % 11 != 5 }.mapIndexed { i, cue ->
            val delay = 3_000L + (if (i >= 240) 6_200L else 0L) + (if (i >= 460) 11_500L else 0L)
            cue.copy(
                startTimeMs = (cue.startTimeMs * 23.976 / 25).toLong() + delay,
                endTimeMs = (cue.endTimeMs * 23.976 / 25).toLong() + delay,
            )
        }
        val initial = checkNotNull(AutoSyncTimelineRetimer.retime(target, external, 1.0, 0.0, true))
        val result = AutoSyncLocalAlignment.validate(target, external, initial, emptySet(), null)
        assertTrue(result.confident)
        assertEquals(2, result.edits.size)
        val expected = target.filterIndexed { i, _ -> i % 11 != 5 }
        assertTrue(expected.indices.all { abs(expected[it].startTimeMs - result.cues[it].startTimeMs) <= 150 })
        val mapper = AutoSyncTimelineTimeMapper(result)
        val tail = external.last().startTimeMs + 6_000
        assertTrue(abs(mapper.mapStartMs(tail) - expected.last().startTimeMs - 6_256) <= 150)
    }

    @Test
    fun refusesContradictoryMiddleSection() {
        assertFalse(validate(shifted(250, 560)).confident)
    }

    @Test
    fun preservesCleanUniformAlignment() {
        val result = validate(target)
        assertTrue(result.confident)
        assertTrue(result.edits.isEmpty())
    }

    // Differently segmented dialogue shares only two in five exact starts.
    private fun diffuseReference(offset: (Int) -> Long): List<SubtitleSyncCue> {
        val random = Random(87)
        return target.mapIndexed { i, cue ->
            val jitter = if (i % 5 < 2) 0L else random.nextLong(600, 1_900) * if (i % 2 == 0) 1 else -1
            val start = cue.startTimeMs + offset(i) + jitter
            SubtitleSyncCue(start, start + 1_400, "reference $i")
        }.sortedBy { it.startTimeMs }
    }

    private fun looseFit() = checkNotNull(AutoSyncTimelineRetimer.retime(target, target, 1.0, 0.0, true))
        .copy(alignmentSource = "activity-correlation", medianGroupResidualMs = 550.0)

    @Test
    fun diffuseStartsCanVetoACutButCannotMoveCues() {
        val initial = looseFit()
        for (reference in listOf(
            diffuseReference { if (it < 370) -6_000L else 0L },
            diffuseReference { if (it < 370) 0L else 6_000L },
        )) {
            val result = AutoSyncLocalAlignment.validate(reference, target, initial, emptySet(), null)
            assertFalse(result.confident)
            assertEquals(AutoSyncLocalAlignment.WEAK_CUT_REJECTION, result.rejectReason)
            assertTrue(result.edits.isEmpty())
            assertTrue(result.cues === initial.cues)
        }
    }

    @Test
    fun diffuseStartsLeaveAUniformFitIsolatedOffsetsAndGradualDriftAlone() {
        val initial = looseFit()
        for (reference in listOf(
            diffuseReference { 0L },
            diffuseReference { if (it in 250..350) 6_000L else 0L },
            diffuseReference { maxOf(0L, 6_000L - 12L * it) },
        )) {
            assertTrue(initial === AutoSyncLocalAlignment.validate(reference, target, initial, emptySet(), null))
        }
    }

    @Test
    fun diffuseStartsRespectCorrectionsAlreadyAppliedToOutput() {
        val reference = diffuseReference { if (it < 370) -6_000L else 0L }
        val fit = looseFit()
        val anchored = fit.copy(cues = fit.cues.mapIndexed { i, cue ->
            if (i >= 370) cue else cue.copy(startTimeMs = cue.startTimeMs - 6_000, endTimeMs = cue.endTimeMs - 6_000)
        })
        assertTrue(anchored === AutoSyncLocalAlignment.validate(reference, target, anchored, emptySet(), null))
    }

    @Test
    fun preservesGenuineFrameRateConversionsInBothDirections() {
        for (scale in listOf(25.0 / 23.976, 23.976 / 25.0, 24.0 / 23.976)) {
            val external = target.map { cue ->
                cue.copy(startTimeMs = (cue.startTimeMs / scale).toLong(), endTimeMs = (cue.endTimeMs / scale).toLong())
            }
            val fit = checkNotNull(AutoSyncTimelineRetimer.retime(target, external, 1.0, 0.0, true))
            assertTrue(fit.confident)
            assertEquals(scale, fit.alignmentScale, 0.0001)
            assertTrue(fit === AutoSyncLocalAlignment.validate(target, external, fit, emptySet(), null))
        }
    }
}
