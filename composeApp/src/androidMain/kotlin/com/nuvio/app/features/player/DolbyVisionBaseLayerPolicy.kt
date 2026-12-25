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

/** Auto policy for clear Profile 7 on the phone or tablet's current output. */
internal object DolbyVisionBaseLayerPolicy {
    fun choose(
        displayDv: Boolean,
        supportsProfile7: Boolean,
        supportsProfile8: Boolean,
        bridgeReady: Boolean,
    ): DolbyVisionMode = when {
        !displayDv -> DolbyVisionMode.HDR10_BASE_LAYER
        supportsProfile7 -> DolbyVisionMode.OFF
        bridgeReady && supportsProfile8 -> DolbyVisionMode.DV81_LIBDOVI
        else -> DolbyVisionMode.HDR10_BASE_LAYER
    }

    @Suppress("DEPRECATION")
    private fun supportsDolbyVisionDisplay(context: Context): Boolean = runCatching {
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
        Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION in types
    }.getOrDefault(false)

    fun resolve(context: Context, source: Format, bridgeReady: Boolean): DolbyVisionMode {
        val displayDv = supportsDolbyVisionDisplay(context)
        // Use the same non-secure decoder list as the renderer. A Profile 5 decoder,
        // HDR10+ screen or brand name alone cannot establish Profile 8 support.
        val decoders = if (displayDv) runCatching {
            MediaCodecSelector.DEFAULT.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false)
        }.getOrDefault(emptyList()) else emptyList()
        fun supports(profile: Int, format: Format) = decoders.any { decoder ->
            runCatching {
                decoder.profileLevels.any { it.profile == profile } && decoder.isFormatSupported(format)
            }.getOrDefault(false)
        }
        val native = supports(CodecProfileLevel.DolbyVisionProfileDvheDtb, source)
        val profile8 = bridgeReady && !native && decoders.isNotEmpty() && supports(
            CodecProfileLevel.DolbyVisionProfileDvheSt,
            DvPlan(profile = 7, mode = 2).decoderFormat(source),
        )
        val decision = choose(displayDv, native, profile8, bridgeReady)
        Log.i("DolbyVisionPlayback", "DV7 auto=$decision displayDv=$displayDv native=$native profile8=$profile8")
        return decision
    }
}
