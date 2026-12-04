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

    @Test fun shadowBoostIsOptInAndNeverOverridesOtherShaders() {
        assertEquals(MpvShadowBoost.Off, MpvPictureTuning().shadowBoost)
        assertTrue(supportsMpvShadowBoost("bt.1886", "gpu", "", null))
        assertTrue(supportsMpvShadowBoost("srgb", "gpu-next", "/owned", "/owned"))
        assertFalse(supportsMpvShadowBoost("pq", "gpu", "", null))
        assertFalse(supportsMpvShadowBoost("hlg", "gpu", "", null))
        assertFalse(supportsMpvShadowBoost(null, "gpu", "", null))
        assertFalse(supportsMpvShadowBoost("srgb", "mediacodec_embed", "", null))
        assertFalse(supportsMpvShadowBoost("srgb", "gpu", "/other", "/owned"))
        assertFalse(supportsMpvShadowBoost("srgb", "gpu", null, null))
    }

    @Test fun shaderUsesOutputHookAndBoundedLevels() {
        listOf(MpvShadowBoost.Low to "0.12", MpvShadowBoost.Medium to "0.22", MpvShadowBoost.High to "0.35").forEach { (level, amount) ->
            val source = level.shaderSource()
            assertTrue(source.startsWith("//!HOOK OUTPUT"))
            assertTrue(source.contains("//!BIND HOOKED"))
            assertTrue(source.contains("1.0 + $amount * mask"))
            assertTrue(source.contains("smoothstep(0.0, 0.015, luma)"))
            assertTrue(source.contains("smoothstep(0.02, 0.35, luma)"))
        }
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
