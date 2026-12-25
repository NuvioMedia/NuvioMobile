package com.nuvio.app.features.player

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class DolbyVisionRpuMetadataTest {

    @Test
    fun fromPackedNativeResult_decodesProfileElTypeAndCmVersion() {
        val p7FelCmv40 = (7) or (2 shl 8) or (2 shl 12)
        assertEquals(
            DolbyVisionRpuMetadata(
                profile = 7,
                enhancementLayer = DolbyVisionEnhancementLayer.FEL,
                cmVersion = DolbyVisionCmVersion.CMV4_0
            ),
            DolbyVisionRpuMetadata.fromPackedNativeResult(p7FelCmv40)
        )

        val p7MelCmv29 = (7) or (1 shl 8) or (1 shl 12)
        assertEquals(
            DolbyVisionRpuMetadata(
                profile = 7,
                enhancementLayer = DolbyVisionEnhancementLayer.MEL,
                cmVersion = DolbyVisionCmVersion.CMV2_9
            ),
            DolbyVisionRpuMetadata.fromPackedNativeResult(p7MelCmv29)
        )

        val p8Cmv29 = (8) or (0 shl 8) or (1 shl 12)
        assertEquals(
            DolbyVisionRpuMetadata(
                profile = 8,
                enhancementLayer = null,
                cmVersion = DolbyVisionCmVersion.CMV2_9
            ),
            DolbyVisionRpuMetadata.fromPackedNativeResult(p8Cmv29)
        )

        assertNull(DolbyVisionRpuMetadata.fromPackedNativeResult(-1))
        assertNull(DolbyVisionRpuMetadata.fromPackedNativeResult(0))
    }

    @Test
    fun parseBlSignalCompatibilityId_readsHighNibbleOfByte4() {
        assertEquals(1, DolbyVisionRpuMetadata.parseBlSignalCompatibilityId(byteArrayOf(1, 0, 0x10, 0x10, 0x10)))
        assertEquals(2, DolbyVisionRpuMetadata.parseBlSignalCompatibilityId(byteArrayOf(1, 0, 0x10, 0x10, 0x20)))
        assertEquals(4, DolbyVisionRpuMetadata.parseBlSignalCompatibilityId(byteArrayOf(1, 0, 0x10, 0x10, 0x40)))
        assertNull(DolbyVisionRpuMetadata.parseBlSignalCompatibilityId(byteArrayOf(1, 0, 0x10, 0x10)))
        assertNull(DolbyVisionRpuMetadata.parseBlSignalCompatibilityId(null))
    }

    @Test
    fun formatStreamInfoLabel_formatsProfileElConversionFallbackAndCmVersion() {
        val p7FelCmv40 = DolbyVisionRpuMetadata(
            profile = 7,
            enhancementLayer = DolbyVisionEnhancementLayer.FEL,
            cmVersion = DolbyVisionCmVersion.CMV4_0
        )
        val p7MelCmv29 = DolbyVisionRpuMetadata(
            profile = 7,
            enhancementLayer = DolbyVisionEnhancementLayer.MEL,
            cmVersion = DolbyVisionCmVersion.CMV2_9
        )
        val p8Cmv40 = DolbyVisionRpuMetadata(
            profile = 8,
            enhancementLayer = null,
            cmVersion = DolbyVisionCmVersion.CMV4_0
        )
        val p5Cmv29 = DolbyVisionRpuMetadata(
            profile = 5,
            enhancementLayer = null,
            cmVersion = DolbyVisionCmVersion.CMV2_9
        )

        assertEquals(
            "Profile 7 FEL · CMv4.0",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p7FelCmv40,
                sourceProfile = 7,
                blSignalCompatibilityId = 6,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dvhe.07.06",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = false,
                playingBaseLayerFallback = false
            )
        )

        assertEquals(
            "Profile 7 MEL → 8.1 · CMv2.9",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p7MelCmv29,
                sourceProfile = 7,
                blSignalCompatibilityId = 6,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dvhe.08.06",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = true,
                playingBaseLayerFallback = false,
                conversionMode = 2
            )
        )

        // Mode 0 (copy) leaves the profile unmodified and must not append a conversion suffix.
        assertEquals(
            "Profile 7 FEL · CMv4.0",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p7FelCmv40,
                sourceProfile = 7,
                blSignalCompatibilityId = 6,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dvhe.07.06",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = true,
                playingBaseLayerFallback = false,
                conversionMode = 0
            )
        )

        // Mode 3 in libdovi 3.3.2 targets static Profile 8.4.
        assertEquals(
            "Profile 7 FEL → 8.4 · CMv4.0",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p7FelCmv40,
                sourceProfile = 7,
                blSignalCompatibilityId = 6,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dvhe.08.06",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = true,
                playingBaseLayerFallback = false,
                conversionMode = 3
            )
        )

        assertEquals(
            "Profile 7 FEL → HDR10 · CMv4.0",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p7FelCmv40,
                sourceProfile = 7,
                blSignalCompatibilityId = 6,
                activeVideoMimeType = MimeTypes.VIDEO_H265,
                activeVideoCodecs = "hvc1.2.4.L153.B0",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = false,
                playingBaseLayerFallback = true
            )
        )

        assertEquals(
            "Profile 8.1 · CMv4.0",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p8Cmv40,
                sourceProfile = null,
                blSignalCompatibilityId = 1,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dvhe.08.06",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = false,
                // P7-only codec fallback must not mark Profile 8.1 DV playback as HDR10 fallback.
                playingBaseLayerFallback = true,
                activeVideoDecoderName = "c2.mtk.dolby.vision.decoder"
            )
        )

        // When Profile 8 falls back to a non-DV HEVC decoder, surface the HDR10 fallback suffix.
        assertEquals(
            "Profile 8.1 → HDR10 · CMv4.0",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p8Cmv40,
                sourceProfile = null,
                blSignalCompatibilityId = 1,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dvhe.08.06",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = false,
                playingBaseLayerFallback = false,
                activeVideoDecoderName = "c2.android.hevc.decoder"
            )
        )

        // Profile 8.4 falling back to HEVC without colorTransfer infers HLG from blSignalCompatibilityId=4.
        assertEquals(
            "Profile 8.4 → HLG · CMv4.0",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p8Cmv40,
                sourceProfile = null,
                blSignalCompatibilityId = 4,
                activeVideoMimeType = MimeTypes.VIDEO_H265,
                activeVideoCodecs = "hvc1.2.4.L153.B0",
                colorTransfer = null,
                convertedToDv81 = false,
                playingBaseLayerFallback = false
            )
        )

        // Converted Blu-ray tracks carrying blSignalCompatibilityId=6 fall back to ST2084 -> 8.1.
        assertEquals(
            "Profile 8.1 · CMv4.0",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p8Cmv40,
                sourceProfile = null,
                blSignalCompatibilityId = 6,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dvhe.08.06",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = false,
                playingBaseLayerFallback = false
            )
        )

        assertEquals(
            "Profile 5 · DV8 (RPU 5) · CMv2.9",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p5Cmv29,
                sourceProfile = 5,
                blSignalCompatibilityId = 0,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dvhe.08.06",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = false,
                playingBaseLayerFallback = false,
                profile5Via8 = true
            )
        )

        assertEquals(
            "Profile 10",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = null,
                sourceProfile = null,
                blSignalCompatibilityId = null,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dav1.10.09",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = false,
                playingBaseLayerFallback = false
            )
        )

        assertNull(
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = null,
                sourceProfile = null,
                blSignalCompatibilityId = null,
                activeVideoMimeType = MimeTypes.VIDEO_H265,
                activeVideoCodecs = "hvc1.2.4.L153.B0",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = false,
                playingBaseLayerFallback = false
            )
        )
    }

    @Test
    fun isNonDolbyVisionHevcDecoder_prefersAuthoritativeCapabilityOverNameHeuristic() {
        assertFalse(
            DolbyVisionMetadataFormatter.isNonDolbyVisionHevcDecoder(
                decoderName = "c2.vendor.hevc.unified.decoder",
                decoderSupportsDolbyVision = true
            )
        )
        assertTrue(
            DolbyVisionMetadataFormatter.isNonDolbyVisionHevcDecoder(
                decoderName = "c2.vendor.generic.video.decoder",
                decoderSupportsDolbyVision = false
            )
        )
    }

}
