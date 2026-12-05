package com.nuvio.app.features.player

import androidx.media3.common.PlaybackException
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AudioDrmFailureTest {

    @Test
    fun `audio renderer DRM failure triggers the video-only fallback`() {
        assertTrue(
            isAudioDrmFailure(
                PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
                "audio/mp4",
                "",
            )
        )
        assertTrue(
            isAudioDrmFailure(
                PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
                null,
                "MediaCodecAudioRenderer error [ERROR_CODE_DRM_SYSTEM_ERROR]",
            )
        )
    }

    @Test
    fun `video renderer DRM failure keeps the normal error path`() {
        assertFalse(
            isAudioDrmFailure(
                PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
                "video/avc",
                "",
            )
        )
        assertFalse(
            isAudioDrmFailure(
                PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
                null,
                "MediaCodecVideoRenderer error [ERROR_CODE_DRM_SYSTEM_ERROR]",
            )
        )
    }

    @Test
    fun `a non-DRM error is not an audio DRM failure`() {
        assertFalse(
            isAudioDrmFailure(
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                "audio/mp4",
                "",
            )
        )
    }
}
