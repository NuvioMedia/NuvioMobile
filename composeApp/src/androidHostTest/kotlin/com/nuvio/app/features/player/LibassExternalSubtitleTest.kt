package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LibassExternalSubtitleTest {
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
