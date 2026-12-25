package com.nuvio.app.features.player

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoSampleProcessor
import java.nio.ByteBuffer

internal object DoviBridge {
    val available by lazy {
        runCatching { System.loadLibrary("dovi_bridge") }
            .onFailure { Log.w("DoviBridge", "libdovi unavailable", it) }
            .isSuccess
    }

    // Matches native/dovi/dovi_bridge.cpp. Result packs source metadata above the output size.
    const val STRIP_DV = 1
    const val ZERO_L5 = 2
    const val STRIP_HDR10_PLUS = 4
    const val INSPECT = 8
    const val ALLOW_MEL_RETRY = 16
    const val AV1 = 32
    const val GENERATE_HDR10_PLUS = 64
    const val GENERATED_HDR10_PLUS = 1 shl 16
    const val ORIGINAL_HDR10_PLUS = 1 shl 17

    external fun process(buffer: ByteBuffer, length: Int, mode: Int, flags: Int): Long
}

internal enum class DvRetry { INITIAL, MEL, BASE_LAYER, NATIVE_PROFILE_5 }

internal data class DvPlan(
    val profile: Int? = null,
    val mode: Int = -1,
    val strip: Boolean = false,
    val flags: Int = 0,
    val profile5Via8: Boolean = false,
) {
    val converting get() = mode >= 0

    val generatingHdr10Plus get() = flags and DoviBridge.GENERATE_HDR10_PLUS != 0

    fun decoderFormat(source: Format): Format = when {
        profile5Via8 -> profile5DecoderFormat(source)
        strip -> source.buildUpon()
            .setSampleMimeType(if (flags and DoviBridge.AV1 != 0) MimeTypes.VIDEO_AV1 else MimeTypes.VIDEO_H265)
            .setCodecs(null)
            .build()
        converting -> source.buildUpon()
            .setCodecs(source.codecs?.replaceFirst(HEVC_PROFILE, "$1.08."))
            .build()
        else -> source
    }

    companion object {
        private val HEVC_PROFILE = Regex("""^(dvhe|dvh1)\.(\d+)\.""", RegexOption.IGNORE_CASE)
        private val NO_CHANGE = DvPlan()

        // Profile 5 pixels are full-range IPT-PQ. Request the Profile 8 decoder without
        // replacing their RPU reshaping curves and matrices with HDR10 coefficients.
        // This is a decoder compatibility path, not an HDR10-compatible base layer.
        fun profile5DecoderFormat(source: Format): Format = source.buildUpon()
            .setCodecs(source.codecs?.replaceFirst(HEVC_PROFILE, "$1.08."))
            .setColorInfo(
                ColorInfo.Builder()
                    .setColorSpace(C.COLOR_SPACE_BT2020)
                    .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                    .setColorRange(C.COLOR_RANGE_FULL)
                    .setLumaBitdepth(10)
                    .setChromaBitdepth(10)
                    .build(),
            )
            .build()

        fun resolve(
            mime: String?,
            codecs: String?,
            settings: DolbyVisionSettings,
            retry: DvRetry,
            available: () -> Boolean,
            autoMode: (profile: Int) -> DolbyVisionMode,
            color: ColorInfo? = null,
            supportsHdr10Plus: () -> Boolean = { false },
            supportsProfile8: () -> Boolean = { false },
        ): DvPlan {
            val profile = if (mime == MimeTypes.VIDEO_DOLBY_VISION) {
                codecs?.let { HEVC_PROFILE.find(it)?.groupValues?.get(2)?.toIntOrNull() }
            } else null
            val pq = color?.colorTransfer == C.COLOR_TRANSFER_ST2084 &&
                color.colorRange != C.COLOR_RANGE_FULL &&
                (color.colorSpace == Format.NO_VALUE || color.colorSpace == C.COLOR_SPACE_BT2020) &&
                (color.lumaBitdepth == Format.NO_VALUE || color.lumaBitdepth >= 10)
            val stripPlus = settings.stripHdr10Plus && settings.mode != DolbyVisionMode.HDR10_PLUS
            val dav1 = mime == MimeTypes.VIDEO_DOLBY_VISION &&
                codecs?.startsWith("dav1.10.", ignoreCase = true) == true
            if (mime == MimeTypes.VIDEO_AV1 || dav1) {
                val stripAv1 = settings.mode == DolbyVisionMode.STRIP_DV ||
                    (dav1 && pq && settings.mode == DolbyVisionMode.HDR10_BASE_LAYER)
                if ((!stripPlus && !stripAv1) || !available()) return NO_CHANGE
                var flags = DoviBridge.AV1
                if (stripAv1) flags = flags or DoviBridge.STRIP_DV
                if (stripPlus) flags = flags or DoviBridge.STRIP_HDR10_PLUS
                return DvPlan(profile = if (dav1) 10 else null, strip = dav1 && stripAv1, flags = flags)
            }
            if (profile == null && (mime != MimeTypes.VIDEO_H265 || !stripPlus)) return NO_CHANGE
            // Full-range PQ (IPTPQc2) has no usable HDR10 base layer.
            if (profile == 7 && color?.colorRange == C.COLOR_RANGE_FULL &&
                (color.colorTransfer == C.COLOR_TRANSFER_ST2084 || color.colorTransfer == Format.NO_VALUE)
            ) return NO_CHANGE
            val ready = available()
            val manual = settings.mode == DolbyVisionMode.DV81_LIBDOVI
            // Only limited-range PQ Profile 8 has an HDR10-compatible base (8.1).
            val baseProfile = profile?.takeIf { it == 7 || (it == 8 && pq) }
            val auto = settings.mode == DolbyVisionMode.AUTO
            val selected = when {
                retry == DvRetry.BASE_LAYER && baseProfile != null -> DolbyVisionMode.HDR10_BASE_LAYER
                auto && baseProfile != null -> autoMode(baseProfile)
                else -> settings.mode
            }
            // Auto checks HDR10+ only after ruling out native DV and DV8.1.
            val useBase = when (selected) {
                DolbyVisionMode.HDR10_BASE_LAYER -> profile == 7 ||
                    (baseProfile != null && (auto || retry == DvRetry.BASE_LAYER))
                DolbyVisionMode.HDR10_PLUS -> baseProfile != null
                else -> false
            }
            val allowPlus = useBase && (auto || settings.mode == DolbyVisionMode.HDR10_PLUS) && !stripPlus
            val hdr10Plus = allowPlus && ready && pq && retry == DvRetry.INITIAL && supportsHdr10Plus()
            val strip = useBase || (profile == 7 && selected == DolbyVisionMode.DV81_LIBDOVI && !ready) ||
                (selected == DolbyVisionMode.STRIP_DV && (profile == 7 || profile == 8))
            val profile5Via8 = profile == 5 && manual && settings.convertProfile5 &&
                retry == DvRetry.INITIAL && supportsProfile8()
            val convert = ready && selected == DolbyVisionMode.DV81_LIBDOVI && profile == 7
            val mode = when {
                !convert -> -1
                retry == DvRetry.MEL -> 1
                manual && settings.conversionMode in 0..4 -> settings.conversionMode
                !manual -> 2 // A phone advertising Profile 8 needs a real 8.1 RPU, not a Profile 7 MEL RPU.
                settings.preserveMapping -> 4
                else -> 2
            }
            var flags = 0
            if (ready) {
                if (strip) flags = flags or DoviBridge.STRIP_DV
                // A failed HDR10+ stream can also contain authored SEI. Retry plain HDR10 once.
                if (stripPlus || (allowPlus && retry == DvRetry.BASE_LAYER)) {
                    flags = flags or DoviBridge.STRIP_HDR10_PLUS
                }
                if (hdr10Plus) flags = flags or DoviBridge.GENERATE_HDR10_PLUS
                if (profile != null && !strip && settings.zeroLevel5) flags = flags or DoviBridge.ZERO_L5
                if (manual && profile == 7 && mode == 2 && settings.conversionMode == -1) {
                    flags = flags or DoviBridge.ALLOW_MEL_RETRY
                }
            }
            return DvPlan(profile, mode, strip, flags, profile5Via8)
        }
    }
}

/** A single player attempt. No URL, mode or sample buffers are shared across players. */
internal class DolbyVisionPlayback(
    private val context: Context,
    private val settings: DolbyVisionSettings,
    private val retry: DvRetry,
    private val tunneling: Boolean,
    private val codecSelector: MediaCodecSelector = MediaCodecSelector.DEFAULT,
) : VideoSampleProcessor.Factory {
    @Volatile private var activePlan: DvPlan? = null
    @Volatile private var metadata: DolbyVisionRpuMetadata? = null
    @Volatile private var hdr10PlusStatus = 0
    val hasHdr10Plus get() = hdr10PlusStatus != 0
    val profile5Via8 get() = activePlan?.profile5Via8 == true
    var decoderName: String? = null

    private fun plan(source: Format): DvPlan =
        DvPlan.resolve(
            source.sampleMimeType, source.codecs, settings, retry,
            available = { DoviBridge.available },
            autoMode = { profile ->
                DolbyVisionBaseLayerPolicy.resolve(context, source, profile, DoviBridge.available, tunneling, codecSelector)
            },
            color = source.colorInfo,
            supportsHdr10Plus = {
                DolbyVisionBaseLayerPolicy.supportsHdr10Plus(context, source, tunneling, codecSelector)
            },
            supportsProfile8 = {
                DolbyVisionBaseLayerPolicy.supportsProfile8(
                    context, DvPlan.profile5DecoderFormat(source), tunneling, codecSelector,
                )
            },
        )

    override fun create(): VideoSampleProcessor = object : VideoSampleProcessor {
        private var lastSource: Format? = null
        private var current = DvPlan()
        private var inspectRemaining = 0

        override fun getDecoderFormat(source: Format): Format = plan(source).decoderFormat(source)

        override fun process(source: Format, data: ByteBuffer): Int {
            if (lastSource !== source) {
                lastSource = source
                current = plan(source)
                activePlan = current
                metadata = null
                hdr10PlusStatus = 0
                inspectRemaining = if (current.profile != null && current.profile != 10 && DoviBridge.available) 5 else 0
                if (current.profile != null) {
                    Log.i(TAG, "DV input=${source.codecs} plan=$current hdr10Plus=${current.generatingHdr10Plus}")
                }
            }
            var flags = current.flags
            if (inspectRemaining > 0) {
                inspectRemaining--
                flags = flags or DoviBridge.INSPECT
            }
            if (!current.converting && flags == 0) return data.limit()
            if (!data.isDirect || data.isReadOnly) return if (current.converting) -1 else data.limit()
            val result = DoviBridge.process(data, data.limit(), current.mode, flags)
            if (result < 0) return -1
            val info = (result ushr 32).toInt()
            if (current.generatingHdr10Plus) {
                hdr10PlusStatus = info and (DoviBridge.GENERATED_HDR10_PLUS or DoviBridge.ORIGINAL_HDR10_PLUS)
            }
            if (flags and DoviBridge.INSPECT != 0) {
                DolbyVisionRpuMetadata.fromPackedNativeResult(info)?.let {
                    metadata = it
                    if (it.enhancementLayer != DolbyVisionEnhancementLayer.MEL) inspectRemaining = 0
                }
            }
            return result.toInt()
        }
    }

    fun nextRetry(error: PlaybackException, selected: Format?): DvRetry? {
        val renderer = (error as? ExoPlaybackException)?.rendererFormat
        if (renderer != null && !MimeTypes.isVideo(renderer.sampleMimeType)) return null
        val source = selected ?: renderer ?: return null
        if (source.cryptoType != C.CRYPTO_TYPE_NONE || source.drmInitData != null) return null
        val current = plan(source)
        if (!current.profile5Via8 && !current.generatingHdr10Plus &&
            (current.profile != 7 || current.strip)
        ) return null
        val decodingFailure = error.errorCode in setOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        )
        val conversionFailure = error.errorCode == PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK &&
            current.converting && activePlan?.profile == 7
        if (!decodingFailure && !conversionFailure) return null
        return nextDvRetry(current, retry)
    }

    fun description(video: Format?): String? {
        val current = activePlan ?: return null
        val profile = current.profile ?: return null
        return DolbyVisionMetadataFormatter.formatStreamInfoLabel(
            rpuMetadata = metadata,
            sourceProfile = profile,
            blSignalCompatibilityId = null,
            activeVideoMimeType = video?.sampleMimeType,
            activeVideoCodecs = video?.codecs,
            colorTransfer = video?.colorInfo?.colorTransfer,
            convertedToDv81 = current.converting,
            profile5Via8 = current.profile5Via8,
            playingBaseLayerFallback = current.strip,
            hdr10PlusStatus = hdr10PlusStatus,
            conversionMode = current.mode,
            activeVideoDecoderName = decoderName,
        )
    }

    private companion object {
        const val TAG = "DolbyVisionPlayback"
    }
}

internal fun nextDvRetry(plan: DvPlan, retry: DvRetry): DvRetry? = when {
    retry == DvRetry.BASE_LAYER || retry == DvRetry.NATIVE_PROFILE_5 -> null
    plan.profile5Via8 -> DvRetry.NATIVE_PROFILE_5
    plan.generatingHdr10Plus -> DvRetry.BASE_LAYER
    plan.profile != 7 || plan.strip -> null
    retry == DvRetry.INITIAL && plan.flags and DoviBridge.ALLOW_MEL_RETRY != 0 -> DvRetry.MEL
    else -> DvRetry.BASE_LAYER
}
