package com.nuvio.app.features.player

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlaybackException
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

    external fun process(buffer: ByteBuffer, length: Int, mode: Int, flags: Int): Long
}

internal enum class DvRetry { INITIAL, MEL, BASE_LAYER }

internal data class DvPlan(
    val profile: Int? = null,
    val mode: Int = -1,
    val strip: Boolean = false,
    val flags: Int = 0,
) {
    val converting get() = mode >= 0

    fun decoderFormat(source: Format): Format = when {
        strip -> source.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs(null).build()
        converting -> source.buildUpon()
            .setCodecs(source.codecs?.replaceFirst(HEVC_PROFILE, "$1.08."))
            .build()
        else -> source
    }

    companion object {
        private val HEVC_PROFILE = Regex("""^(dvhe|dvh1)\.(\d+)\.""", RegexOption.IGNORE_CASE)
        private val NO_CHANGE = DvPlan()

        fun resolve(
            mime: String?,
            codecs: String?,
            settings: DolbyVisionSettings,
            retry: DvRetry,
            available: () -> Boolean,
            autoMode: () -> DolbyVisionMode,
        ): DvPlan {
            val profile = if (mime == MimeTypes.VIDEO_DOLBY_VISION) {
                codecs?.let { HEVC_PROFILE.find(it)?.groupValues?.get(2)?.toIntOrNull() }
            } else null
            if (mime == MimeTypes.VIDEO_AV1 || (mime == MimeTypes.VIDEO_DOLBY_VISION &&
                    codecs?.startsWith("dav1.", ignoreCase = true) == true)
            ) {
                return if (settings.stripHdr10Plus && available()) {
                    DvPlan(flags = DoviBridge.AV1 or DoviBridge.STRIP_HDR10_PLUS)
                } else NO_CHANGE
            }
            if (profile == null && (mime != MimeTypes.VIDEO_H265 || !settings.stripHdr10Plus)) {
                return NO_CHANGE
            }
            val ready = available()
            val manual = settings.mode == DolbyVisionMode.DV81_LIBDOVI
            val selected = when {
                profile == 7 && retry == DvRetry.BASE_LAYER -> DolbyVisionMode.HDR10_BASE_LAYER
                profile == 7 && settings.mode == DolbyVisionMode.AUTO -> autoMode()
                else -> settings.mode
            }
            // Profile 5 has no backwards-compatible HEVC base layer. Never strip it.
            val strip = (profile == 7 && (selected == DolbyVisionMode.HDR10_BASE_LAYER ||
                (selected == DolbyVisionMode.DV81_LIBDOVI && !ready))) ||
                (selected == DolbyVisionMode.STRIP_DV && (profile == 7 || profile == 8))
            val convert = ready && selected == DolbyVisionMode.DV81_LIBDOVI &&
                (profile == 7 || (profile == 5 && manual && settings.convertProfile5))
            val mode = when {
                !convert -> -1
                profile == 7 && retry == DvRetry.MEL -> 1
                profile == 5 -> 2 // DV7 mode overrides do not apply to profile 5.
                manual && settings.conversionMode in 0..4 -> settings.conversionMode
                !manual -> 2 // A phone advertising Profile 8 needs a real 8.1 RPU, not a Profile 7 MEL RPU.
                settings.preserveMapping -> 4
                else -> 2
            }
            var flags = 0
            if (ready) {
                if (strip) flags = flags or DoviBridge.STRIP_DV
                if (settings.stripHdr10Plus) flags = flags or DoviBridge.STRIP_HDR10_PLUS
                if (profile != null && !strip && settings.zeroLevel5) flags = flags or DoviBridge.ZERO_L5
                if (manual && profile == 7 && mode == 2 && settings.conversionMode == -1) {
                    flags = flags or DoviBridge.ALLOW_MEL_RETRY
                }
            }
            return DvPlan(profile, mode, strip, flags)
        }
    }
}

/** A single player attempt. No URL, mode or sample buffers are shared across players. */
internal class DolbyVisionPlayback(
    private val context: Context,
    private val settings: DolbyVisionSettings,
    private val retry: DvRetry,
) : VideoSampleProcessor.Factory {
    @Volatile private var activePlan: DvPlan? = null
    @Volatile private var metadata: DolbyVisionRpuMetadata? = null
    var decoderName: String? = null

    private fun plan(source: Format): DvPlan =
        DvPlan.resolve(source.sampleMimeType, source.codecs, settings, retry, { DoviBridge.available }) {
            DolbyVisionBaseLayerPolicy.resolve(context, source, DoviBridge.available)
        }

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
                inspectRemaining = if (current.profile != null && DoviBridge.available) 5 else 0
                if (current.profile != null) Log.i(TAG, "DV input=${source.codecs} plan=$current")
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
            if (flags and DoviBridge.INSPECT != 0) {
                DolbyVisionRpuMetadata.fromPackedNativeResult((result ushr 32).toInt())?.let {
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
        if (current.profile != 7 || current.strip) return null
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
            playingBaseLayerFallback = current.strip,
            conversionMode = current.mode,
            activeVideoDecoderName = decoderName,
        )
    }

    private companion object {
        const val TAG = "DolbyVisionPlayback"
    }
}

internal fun nextDvRetry(plan: DvPlan, retry: DvRetry): DvRetry? = when {
    plan.profile != 7 || plan.strip || retry == DvRetry.BASE_LAYER -> null
    retry == DvRetry.INITIAL && plan.flags and DoviBridge.ALLOW_MEL_RETRY != 0 -> DvRetry.MEL
    else -> DvRetry.BASE_LAYER
}
