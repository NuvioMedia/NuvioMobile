package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LibassExternalSubtitleTest {
    @Test
    fun dolbyVisionUsesOverlayEvenWhenVideoEffectsAreConfigured() {
        val mode = effectiveLibassRenderMode("VIDEO_EFFECT", dolbyVisionSelected = true, tunnelingEnabled = false)
        assertEquals("OVERLAY", mode)
        assertTrue(canRenderLibassExternalTrack(mode, tunnelingEnabled = false, hasActiveAssVideoEffect = false))
        assertEquals("VIDEO_EFFECT", effectiveLibassRenderMode("VIDEO_EFFECT", false, false))
        assertEquals("OVERLAY", effectiveLibassRenderMode("VIDEO_EFFECT", false, true))
        assertEquals("OVERLAY", effectiveLibassRenderMode("OVERLAY", false, false))
    }

    @Test
    fun overlayModeCanRenderAnExternalTrack() {
        assertTrue(
            canRenderLibassExternalTrack(
                libassRenderMode = "OVERLAY",
                tunnelingEnabled = false,
                hasActiveAssVideoEffect = false,
            ),
        )
    }

    @Test
    fun tunneledPlaybackDrawsThroughTheOverlayInVideoEffectMode() {
        assertTrue(
            canRenderLibassExternalTrack(
                libassRenderMode = "VIDEO_EFFECT",
                tunnelingEnabled = true,
                hasActiveAssVideoEffect = false,
            ),
        )
    }

    @Test
    fun videoEffectModeNeedsAnAttachedVideoEffect() {
        assertFalse(
            canRenderLibassExternalTrack(
                libassRenderMode = "VIDEO_EFFECT",
                tunnelingEnabled = false,
                hasActiveAssVideoEffect = false,
            ),
        )
        assertTrue(
            canRenderLibassExternalTrack(
                libassRenderMode = "VIDEO_EFFECT",
                tunnelingEnabled = false,
                hasActiveAssVideoEffect = true,
            ),
        )
    }
}
