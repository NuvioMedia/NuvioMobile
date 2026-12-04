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

    @Test fun onlyRecognizedSdrTransfersAreEligible() {
        listOf("bt.1886", "srgb", "gamma2.2", "gamma2.8", "bt.709").forEach {
            assertTrue(supportsMpvManualSdrTuning(it), it)
        }
        listOf(null, "", "auto", "pq", "hlg", "st2084", "unknown", "linear").forEach {
            assertFalse(supportsMpvManualSdrTuning(it), it)
        }
    }
}
