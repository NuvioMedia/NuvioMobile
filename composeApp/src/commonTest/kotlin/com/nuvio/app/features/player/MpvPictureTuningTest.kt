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

    @Test fun onlyRecognizedSdrTransfersAreEligible() {
        listOf("bt.1886", "srgb", "gamma2.2", "gamma2.8", "bt.709").forEach {
            assertTrue(supportsMpvManualSdrTuning(it), it)
        }
        listOf(null, "", "auto", "pq", "hlg", "st2084", "unknown", "linear").forEach {
            assertFalse(supportsMpvManualSdrTuning(it), it)
        }
    }
}
