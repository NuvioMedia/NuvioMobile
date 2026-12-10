package com.nuvio.app.features.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(UnstableApi::class)
class AssColorSafeRenderingTest {
    private fun video(transfer: Int?, mime: String = MimeTypes.VIDEO_H265, codecs: String? = null): Format =
        Format.Builder().setSampleMimeType(mime).setCodecs(codecs).apply {
            if (transfer != null) setColorInfo(ColorInfo.Builder().setColorTransfer(transfer).build())
        }.build()

    @Test fun explicitSdrIsEligibleButHdrAndUnknownAreNot() {
        assertTrue(video(C.COLOR_TRANSFER_SDR).canUseAssVideoEffects())
        assertFalse(video(C.COLOR_TRANSFER_ST2084).canUseAssVideoEffects())
        assertFalse(video(C.COLOR_TRANSFER_HLG).canUseAssVideoEffects())
        assertFalse(video(null).canUseAssVideoEffects())
        assertFalse(video(Format.NO_VALUE).canUseAssVideoEffects())
    }

    @Test fun dolbyVisionNeverUsesFrameEffectsEvenWithSdrMetadata() {
        assertFalse(video(C.COLOR_TRANSFER_SDR, MimeTypes.VIDEO_DOLBY_VISION).canUseAssVideoEffects())
        assertFalse(video(C.COLOR_TRANSFER_SDR, codecs = "dvhe.08.06").canUseAssVideoEffects())
        assertFalse(video(C.COLOR_TRANSFER_SDR, codecs = "dvh1.05.06").canUseAssVideoEffects())
    }
}
