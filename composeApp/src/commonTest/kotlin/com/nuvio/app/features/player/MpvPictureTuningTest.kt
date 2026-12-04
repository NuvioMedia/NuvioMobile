package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MpvPictureTuningTest {
    @Test fun defaultsAreNeutralAndValuesAreBounded() {
        assertEquals(MpvPictureTuning(0, 0, 0), MpvPictureTuning().bounded())
        assertEquals(MpvPictureTuning(50, -50, 25), MpvPictureTuning(100, -100, 25).bounded())
    }

    @Test fun gpuFallbackIsOneShotAndLimitedToMatchingRendererInitFailure() {
        fun eligible(renderer: String = "gpu-next", error: String? = "video output initialization failed",
                     started: Boolean = false, attempted: Boolean = false, active: Int? = 7, failed: Int? = 7) =
            shouldFallbackMpvVideoOutput(renderer, error, started, attempted, active, failed)
        assertTrue(eligible())
        assertFalse(eligible(renderer = "gpu"))
        assertFalse(eligible(error = "loading failed"))
        assertFalse(eligible(error = "HTTP error 403"))
        assertFalse(eligible(error = "audio output initialization failed"))
        assertFalse(eligible(started = true))
        assertFalse(eligible(attempted = true))
        assertFalse(eligible(active = 8))
        assertFalse(eligible(active = null, failed = null))
    }

    @Test fun bothDecoderAndEffectiveTransfersMustBeSdr() {
        assertTrue(supportsMpvManualSdrTuning("bt.1886", "srgb"))
        assertFalse(supportsMpvManualSdrTuning("pq", "bt.1886"))
        assertFalse(supportsMpvManualSdrTuning("hlg", "srgb"))
        assertFalse(supportsMpvManualSdrTuning("bt.1886", "pq"))
        assertFalse(supportsMpvManualSdrTuning(null, "srgb"))
        assertFalse(supportsMpvManualSdrTuning("srgb", null))
    }

    @Test fun failedRollbackBlocksFurtherTuningUntilBaselineRestored() {
        val original = MpvPictureTuning(4, 5, 6)
        var state = original
        var fail = false
        var writes = 0
        val session = MpvPictureTuningSession({ state }) { value ->
            writes++
            state = if (fail) state.copy(brightness = value.brightness) else value
            !fail
        }
        val changed = MpvPictureTuning(10, 20, 30)
        assertEquals(changed, session.apply(changed))
        fail = true
        assertEquals(null, session.apply(MpvPictureTuning(40, 40, 40)))
        assertEquals(null, session.current())
        val before = writes
        assertEquals(null, session.apply(changed))
        assertEquals(before, writes)
        assertFalse(session.restore())
        fail = false
        assertTrue(session.restore())
        assertEquals(original, session.current())
        assertEquals(changed, session.apply(changed))
        assertTrue(session.restore())
        assertEquals(original, state)
    }

    @Test fun successfulRollbackRetainsOriginalBaselineAcrossMultipleChanges() {
        val original = MpvPictureTuning(1, 2, 3)
        var state = original
        var rejectNext = false
        val session = MpvPictureTuningSession({ state }) { value ->
            if (rejectNext) {
                rejectNext = false
                state = state.copy(gamma = value.gamma)
                false
            } else {
                state = value
                true
            }
        }
        val first = MpvPictureTuning(10, 10, 10)
        assertEquals(first, session.apply(first))
        rejectNext = true
        assertEquals(null, session.apply(MpvPictureTuning(20, 20, 20)))
        assertEquals(first, session.current())
        assertTrue(session.restore())
        assertEquals(original, state)
    }

    @Test fun onlyRecognizedSdrTransfersAreEligible() {
        listOf("bt.1886", "srgb", "gamma2.2", "gamma2.8", "bt.709").forEach {
            assertTrue(supportsMpvManualSdrTuning(it), it)
        }
        listOf(null, "", "auto", "pq", "hlg", "st2084", "unknown", "linear").forEach {
            assertFalse(supportsMpvManualSdrTuning(it), it)
        }
    }
}
