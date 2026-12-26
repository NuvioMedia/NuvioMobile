package com.nuvio.app.features.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo.CodecProfileLevel
import android.os.Build
import android.util.Log
import android.view.Display
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/** Dolby Vision and HDR10+ capabilities of the current output for clear HEVC video. */
internal object DolbyVisionBaseLayerPolicy {
    fun choose(
        displayDv: Boolean,
        supportsNativeProfile: Boolean,
        supportsProfile8: Boolean,
        bridgeReady: Boolean,
    ): DolbyVisionMode = when {
        !displayDv -> DolbyVisionMode.HDR10_BASE_LAYER
        supportsNativeProfile -> DolbyVisionMode.OFF
        bridgeReady && supportsProfile8 -> DolbyVisionMode.DV81_LIBDOVI
        else -> DolbyVisionMode.HDR10_BASE_LAYER
    }

    @Suppress("DEPRECATION")
    private fun supportsDisplay(context: Context, hdrType: Int): Boolean = runCatching {
        val display = when {
            Build.VERSION.SDK_INT >= 31 && context.isUiContext -> context.display
            Build.VERSION.SDK_INT >= 30 -> runCatching { context.display }.getOrNull()
            else -> null
        } ?: context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        if (display == null || !display.isValid) return false
        val types = if (Build.VERSION.SDK_INT >= 34) {
            display.mode.supportedHdrTypes
        } else {
            display.hdrCapabilities?.supportedHdrTypes ?: return false
        }
        hdrType in types
    }.getOrDefault(false)

    fun supportsProfile8(
        context: Context,
        format: Format,
        tunneling: Boolean,
        codecSelector: MediaCodecSelector,
    ): Boolean {
        if (!supportsDisplay(context, Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION)) return false
        return runCatching {
            codecSelector.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, tunneling).any { decoder ->
                decoder.profileLevels.any { it.profile == CodecProfileLevel.DolbyVisionProfileDvheSt } &&
                    decoder.isFormatSupported(format)
            }
        }.getOrDefault(false)
    }

    fun supportsHdr10Plus(
        context: Context,
        source: Format,
        tunneling: Boolean,
        codecSelector: MediaCodecSelector,
    ): Boolean {
        if (Build.VERSION.SDK_INT < 29 ||
            !supportsDisplay(context, Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS)
        ) return false
        val base = DvPlan(strip = true).decoderFormat(source)
        // Tunneling is a preference. If no tunneled decoder can play this track,
        // Media3 uses a regular decoder even when the setting is enabled.
        fun decoder(tunneled: Boolean) = runCatching {
            codecSelector.getDecoderInfos(MimeTypes.VIDEO_H265, false, tunneled)
                .firstOrNull { it.isFormatSupported(base) }
        }.getOrNull()
        val selected = (if (tunneling) decoder(true) else null) ?: decoder(false) ?: return false
        return selected.profileLevels.any { it.profile == CodecProfileLevel.HEVCProfileMain10HDR10Plus }
    }

    fun resolve(
        context: Context,
        source: Format,
        sourceProfile: Int,
        bridgeReady: Boolean,
        tunneling: Boolean,
        codecSelector: MediaCodecSelector,
    ): DolbyVisionMode {
        val displayDv = supportsDisplay(context, Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION)
        // Use the same non-secure decoder list as the renderer. A Profile 5 decoder,
        // HDR10+ screen or brand name alone cannot establish Profile 8 support.
        val decoders = if (displayDv) runCatching {
            codecSelector.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, tunneling)
        }.getOrDefault(emptyList()) else emptyList()
        fun supports(profile: Int, format: Format) = decoders.any { decoder ->
            runCatching {
                decoder.profileLevels.any { it.profile == profile } && decoder.isFormatSupported(format)
            }.getOrDefault(false)
        }
        val nativeProfile = if (sourceProfile == 7) CodecProfileLevel.DolbyVisionProfileDvheDtb
            else CodecProfileLevel.DolbyVisionProfileDvheSt
        val native = supports(nativeProfile, source)
        val profile8 = sourceProfile == 7 && bridgeReady && !native && decoders.isNotEmpty() && supports(
            CodecProfileLevel.DolbyVisionProfileDvheSt,
            DvPlan(profile = 7, mode = 2).decoderFormat(source),
        )
        val decision = choose(displayDv, native, profile8, bridgeReady)
        Log.i("DolbyVisionPlayback", "DV$sourceProfile dvPath=$decision displayDv=$displayDv native=$native convertTo81=$profile8")
        return decision
    }
}
