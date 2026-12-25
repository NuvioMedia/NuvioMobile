package com.nuvio.app.features.player

import android.media.MediaCodecList
import androidx.media3.common.C
import androidx.media3.common.MimeTypes

enum class DolbyVisionEnhancementLayer(val label: String) {
    MEL("MEL"),
    FEL("FEL")
}

enum class DolbyVisionCmVersion(val label: String) {
    CMV2_9("CMv2.9"),
    CMV4_0("CMv4.0")
}

data class DolbyVisionRpuMetadata(
    val profile: Int,
    val enhancementLayer: DolbyVisionEnhancementLayer? = null,
    val cmVersion: DolbyVisionCmVersion? = null
) {
    companion object {
        private const val EL_TYPE_MEL = 1
        private const val EL_TYPE_FEL = 2
        private const val CM_VERSION_2_9 = 1
        private const val CM_VERSION_4_0 = 2

        /**
         * Decodes the bit-packed result returned by [DoviBridge] native RPU inspection:
         * - negative -> parse failed or native bridge unavailable
         * - bits 0..7 -> guessed DV profile (e.g. 5, 7, 8)
         * - bits 8..11 -> enhancement layer type (0 = none, 1 = MEL, 2 = FEL)
         * - bits 12..15 -> CM version (0 = unknown, 1 = CMv2.9, 2 = CMv4.0)
         */
        fun fromPackedNativeResult(packed: Int): DolbyVisionRpuMetadata? {
            if (packed < 0) return null
            val profile = packed and 0xFF
            if (profile <= 0) return null
            val enhancementLayer = when ((packed ushr 8) and 0x0F) {
                EL_TYPE_MEL -> DolbyVisionEnhancementLayer.MEL
                EL_TYPE_FEL -> DolbyVisionEnhancementLayer.FEL
                else -> null
            }
            val cmVersion = when ((packed ushr 12) and 0x0F) {
                CM_VERSION_2_9 -> DolbyVisionCmVersion.CMV2_9
                CM_VERSION_4_0 -> DolbyVisionCmVersion.CMV4_0
                else -> null
            }
            return DolbyVisionRpuMetadata(
                profile = profile,
                enhancementLayer = enhancementLayer,
                cmVersion = cmVersion
            )
        }

        /**
         * Extracts the 4-bit `dv_bl_signal_compatibility_id` from a Dolby Vision
         * configuration box (`dvcC` / `dvvC`) when at least 5 bytes are available.
         */
        fun parseBlSignalCompatibilityId(configBytes: ByteArray?): Int? {
            if (configBytes == null || configBytes.size < 5) return null
            return (configBytes[4].toInt() ushr 4) and 0x0F
        }
    }
}

internal object DolbyVisionMetadataFormatter {
    private val DV_CODEC_PROFILE_REGEX = Regex("^(?:dvhe|dvh1|dvav|dva1|dav1)\\.(\\d+)\\.")

    fun parseProfileFromCodecString(codecs: String?): Int? {
        if (codecs.isNullOrBlank()) return null
        val match = DV_CODEC_PROFILE_REGEX.find(codecs.trim().lowercase()) ?: return null
        return match.groupValues[1].toIntOrNull()
    }

    private val decoderSupportsDolbyVisionCache: Map<String, Boolean> by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
                .asSequence()
                .filter { !it.isEncoder }
                .associate { info ->
                    info.name.lowercase() to info.supportedTypes.any { type ->
                        type.equals(MimeTypes.VIDEO_DOLBY_VISION, ignoreCase = true)
                    }
                }
        }.getOrDefault(emptyMap())
    }

    fun isNonDolbyVisionHevcDecoder(
        decoderName: String?,
        decoderSupportsDolbyVision: Boolean? = null
    ): Boolean {
        val lower = decoderName?.trim()?.lowercase() ?: return false
        if (lower.isEmpty()) return false
        val supportsDv = decoderSupportsDolbyVision ?: decoderSupportsDolbyVisionCache[lower]
        if (supportsDv != null) {
            return !supportsDv
        }
        val isDvDecoder = lower.contains("dolby") ||
            lower.contains("dovi") ||
            lower.contains("dvhe") ||
            lower.contains("dvh1") ||
            lower.contains(".dv.")
        if (isDvDecoder) return false
        return lower.contains("hevc") || lower.contains("h265") || lower.contains("h.265")
    }

    /**
     * Formats the Dolby Vision metadata label shown in the player Stream Info overlay.
     *
     * Examples:
     * - `Profile 7 FEL · CMv4.0`
     * - `Profile 7 MEL → 8.1 · CMv2.9`
     * - `Profile 7 FEL → HDR10 · CMv4.0`
     * - `Profile 8.1 · CMv2.9`
     * - `Profile 5 · CMv2.9`
     */
    fun formatStreamInfoLabel(
        rpuMetadata: DolbyVisionRpuMetadata?,
        sourceProfile: Int?,
        blSignalCompatibilityId: Int?,
        activeVideoMimeType: String?,
        activeVideoCodecs: String?,
        colorTransfer: Int?,
        convertedToDv81: Boolean,
        playingBaseLayerFallback: Boolean,
        conversionMode: Int? = null,
        activeVideoDecoderName: String? = null,
        hdr10PlusStatus: Int = 0,
        profile5Via8: Boolean = false,
    ): String? {
        val effectiveProfile = rpuMetadata?.profile
            ?: sourceProfile
            ?: parseProfileFromCodecString(activeVideoCodecs)
            ?: return null

        val profilePart = when (effectiveProfile) {
            7 -> {
                val elLabel = rpuMetadata?.enhancementLayer?.label
                if (elLabel != null) "Profile 7 $elLabel" else "Profile 7"
            }
            8 -> {
                val subProfile = when (blSignalCompatibilityId) {
                    1 -> "8.1"
                    2 -> "8.2"
                    4 -> "8.4"
                    else -> when (colorTransfer) {
                        C.COLOR_TRANSFER_ST2084 -> "8.1"
                        C.COLOR_TRANSFER_HLG -> "8.4"
                        C.COLOR_TRANSFER_SDR -> "8.2"
                        else -> "8"
                    }
                }
                "Profile $subProfile"
            }
            else -> "Profile $effectiveProfile"
        }

        val isPlayingHevcBaseLayer =
            (activeVideoMimeType != null && activeVideoMimeType.equals(MimeTypes.VIDEO_H265, ignoreCase = true)) ||
                (playingBaseLayerFallback && effectiveProfile == 7) ||
                (playingBaseLayerFallback && effectiveProfile == 10 && activeVideoMimeType == MimeTypes.VIDEO_AV1) ||
                isNonDolbyVisionHevcDecoder(activeVideoDecoderName)

        val targetSuffix = when {
            profile5Via8 && effectiveProfile == 5 -> " · DV8 (RPU 5)"
            hdr10PlusStatus == DoviBridge.GENERATED_HDR10_PLUS -> " → HDR10+"
            hdr10PlusStatus == DoviBridge.ORIGINAL_HDR10_PLUS -> " · HDR10+"
            isPlayingHevcBaseLayer -> {
                val fallbackFormat = when (colorTransfer) {
                    C.COLOR_TRANSFER_HLG -> "HLG"
                    C.COLOR_TRANSFER_SDR -> "SDR"
                    C.COLOR_TRANSFER_ST2084 -> "HDR10"
                    else -> when (blSignalCompatibilityId) {
                        4 -> "HLG"
                        2 -> "SDR"
                        else -> "HDR10"
                    }
                }
                " → $fallbackFormat"
            }
            convertedToDv81 && conversionMode != 0 -> {
                val targetProfile = if (conversionMode == 3) "8.4" else "8.1"
                if (effectiveProfile != 8 || targetProfile == "8.4") " → $targetProfile" else ""
            }
            else -> ""
        }

        val cmSuffix = rpuMetadata?.cmVersion?.label?.let { " · $it" }.orEmpty()
        return "$profilePart$targetSuffix$cmSuffix"
    }
}
