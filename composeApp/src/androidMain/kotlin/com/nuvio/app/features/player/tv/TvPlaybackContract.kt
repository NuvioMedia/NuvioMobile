package com.nuvio.app.features.player

import java.util.Locale

internal enum class TvEngineType(val code: Int) {
    EXO(0),
    MPV(1);

    companion object {
        fun fromCode(code: Int) = entries.firstOrNull { it.code == code } ?: EXO
    }
}

internal enum class TvEnginePreference(val mode: Int) {
    AUTO(0),
    EXO(1),
    MPV(2);

    companion object {
        fun fromMode(mode: Int) = entries.firstOrNull { it.mode == mode } ?: AUTO
    }
}

internal enum class TvMpvPreset(val code: Int) {
    AUTO(0),
    CINEMA(1),
    REMUX(2),
    COMPAT(3);

    companion object {
        fun fromCode(code: Int) = entries.firstOrNull { it.code == code } ?: AUTO
    }
}

internal enum class TvHardwareDecoding(val mpvValue: String) {
    AUTO("auto"),
    AUTO_SAFE("auto-safe"),
    NONE("no"),
}

internal data class TvMpvSettings(
    val preset: TvMpvPreset = TvMpvPreset.AUTO,
    val hardwareDecoding: TvHardwareDecoding = TvHardwareDecoding.AUTO,
    val interpolation: Boolean = false,
    val debanding: Boolean = false,
) {
    companion object {
        fun forPreset(preset: TvMpvPreset): TvMpvSettings = when (preset) {
            TvMpvPreset.AUTO -> TvMpvSettings(preset = preset, hardwareDecoding = TvHardwareDecoding.AUTO)
            TvMpvPreset.CINEMA -> TvMpvSettings(preset = preset, hardwareDecoding = TvHardwareDecoding.AUTO)
            TvMpvPreset.REMUX -> TvMpvSettings(preset = preset, hardwareDecoding = TvHardwareDecoding.AUTO)
            TvMpvPreset.COMPAT -> TvMpvSettings(preset = preset, hardwareDecoding = TvHardwareDecoding.NONE)
        }
    }
}

internal fun tvExoBufferTargetBytes(maxHeapBytes: Long): Int =
    (maxHeapBytes / 3).coerceIn(32L * 1024 * 1024, 192L * 1024 * 1024).toInt()

internal fun calculateTvBufferBytes(
    bitrateBps: Long,
    preset: TvMpvPreset,
    availableMemBytes: Long,
): Long {
    val targetSeconds = when (preset) {
        TvMpvPreset.REMUX -> 24
        TvMpvPreset.CINEMA -> 18
        TvMpvPreset.COMPAT -> 12
        TvMpvPreset.AUTO -> 15
    }
    val floorBytes = 32L * 1024L * 1024L
    val ceilingBytes = when (preset) {
        TvMpvPreset.REMUX -> 256L * 1024L * 1024L
        else -> 192L * 1024L * 1024L
    }
    val memBudget = if (availableMemBytes > 0L) (availableMemBytes / 6L).coerceAtLeast(floorBytes) else ceilingBytes
    val maxAllowed = minOf(ceilingBytes, memBudget)
    val estimated = if (bitrateBps > 0L) (bitrateBps / 8L) * targetSeconds else 64L * 1024L * 1024L
    return estimated.coerceIn(floorBytes.coerceAtMost(maxAllowed), maxAllowed)
}

internal fun buildTvMpvOptions(
    settings: TvMpvSettings,
    bufferBytes: Long,
    caFilePath: String,
): Map<String, String> = buildMap {
    val safeBuffer = bufferBytes.coerceIn(16L * 1024L * 1024L, 256L * 1024L * 1024L)
    put("hwdec", settings.hardwareDecoding.mpvValue)
    put("cache", "yes")
    put("demuxer-max-bytes", safeBuffer.toString())
    put("demuxer-max-back-bytes", (safeBuffer / 2L).coerceAtLeast(16L * 1024L * 1024L).toString())
    put("interpolation", if (settings.interpolation) "yes" else "no")
    put("deband", if (settings.debanding) "yes" else "no")
    put("osc", "no")
    put("osd-level", "0")
    put("ytdl", "no")
    put("tls-verify", "yes")
    if (caFilePath.isNotBlank()) put("tls-ca-file", caFilePath)
    put("keep-open", "yes")
    put("audio-fallback-to-null", "yes")
    put("sub-ass-override", "no")
}

internal data class TvMediaProfile(
    val hasDolbyVision: Boolean = false,
    val isHdr: Boolean = false,
    val hasComplexAss: Boolean = false,
    val failedOnExo: Boolean = false,
    val failedOnMpv: Boolean = false,
    val dolbyVisionProfile: Int? = null,
)

internal data class TvDeviceCapabilities(
    val supportsDolbyVision: Boolean = false,
    val supportsHdr10: Boolean = false,
    val supportsExoVideo: Boolean = true,
    val supportsMpvVideo: Boolean = true,
)

internal object TvEngineSelector {
    fun selectEngine(
        media: TvMediaProfile,
        device: TvDeviceCapabilities,
        preference: TvEnginePreference,
    ): TvEngineType? {
        if (preference == TvEnginePreference.EXO) return TvEngineType.EXO
        // Prefer the Android decoder path for a known Profile 7 source. MPV remains
        // available if Exo could not play the file or for other profiles.
        if (media.dolbyVisionProfile == 7 && !media.failedOnExo && device.supportsExoVideo) return TvEngineType.EXO
        if (preference == TvEnginePreference.MPV) return TvEngineType.MPV
        if (media.failedOnExo && !media.failedOnMpv && device.supportsMpvVideo) return TvEngineType.MPV
        if (media.failedOnMpv && !media.failedOnExo && device.supportsExoVideo) return TvEngineType.EXO
        return when {
            media.hasDolbyVision && device.supportsDolbyVision && !media.failedOnExo -> TvEngineType.EXO
            media.isHdr && device.supportsExoVideo && !media.failedOnExo -> TvEngineType.EXO
            media.hasComplexAss && device.supportsMpvVideo && !media.isHdr && !media.failedOnMpv -> TvEngineType.MPV
            device.supportsExoVideo && !media.failedOnExo -> TvEngineType.EXO
            device.supportsMpvVideo && !media.failedOnMpv -> TvEngineType.MPV
            else -> null
        }
    }
}

internal data class TvPlaybackSnapshot(
    val episodeIndex: Int,
    val positionMs: Long,
    val isPlaying: Boolean,
    val audioLanguage: String? = null,
    val audioLabel: String? = null,
    val subtitleTrack: Int = -1,
    val subtitleDelayMs: Int = 0,
    val playbackSpeed: Float = 1f,
)

internal data class TvAudioOption(
    val index: Int,
    val name: String,
    val sound: TvSound,
    val selected: Boolean,
)

internal data class TvEmbeddedTextOption(
    val index: Int,
    val name: String,
    val language: String,
    val codec: String,
)

internal fun tvTrackNeedsAss(codec: String) =
    codec.lowercase() in setOf("ass", "ssa", "text/x-ssa", "application/x-ass", "text/x-ass")

internal fun TvVideoTelemetry.mediaProfile(track: TvEmbeddedTextOption?, exoFailed: Boolean, mpvFailed: Boolean) =
    TvMediaProfile(
        hasDolbyVision = dolbyVision,
        isHdr = hdr || dolbyVision,
        hasComplexAss = verifiedSdr && track != null && tvTrackNeedsAss(track.codec),
        failedOnExo = exoFailed,
        failedOnMpv = mpvFailed,
        dolbyVisionProfile = tvDolbyVisionCodecProfile(codecs),
    )

internal data class TvVideoTelemetry(
    val dolbyVision: Boolean = false,
    val hdr: Boolean = false,
    val verifiedSdr: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Float = 0f,
    val bitrateBps: Long = 0L,
    val codecs: String = "",
    val colorSource: String = "",
    val bitDepth: Int = 0,
    val outputPath: String = "",
    val decoderName: String = "",
    val displayDolbyVision: Boolean = false,
    val audioLanguage: String = "",
    val audioCodec: String = "",
    val audioChannels: Int = -1,
    val bufferedMs: Long = 0L,
    val engineType: TvEngineType = TvEngineType.EXO,
    val rebufferCount: Int = 0,
    val droppedVideoFrames: Int = 0,
) {
    fun mediaBadges(): String = buildList {
        when {
            height >= 2000 -> add("4K")
            height >= 1000 -> add("1080p")
            height > 0 -> add("${height}p")
        }
        val dv = tvDolbyVisionProfile(codecs)
        when {
            dv != null -> add(dv.substringBefore(" ("))
            colorSource.contains("HDR10", true) -> add("HDR10")
            colorSource.contains("HLG", true) -> add("HLG")
        }
        if (bitDepth >= 10) add("10-bit")
        add(if (engineType == TvEngineType.MPV) "MPV" else "Exo")
    }.joinToString(" · ").take(120)

    fun formatFps(): String = if (fps > 0f) {
        String.format(Locale.US, "%.3f", fps).trimEnd('0').trimEnd('.') + " fps"
    } else ""

    fun formatMbps(): String = if (bitrateBps > 0L) {
        String.format(Locale.US, "%.1f Mbps", bitrateBps / 1_000_000.0)
    } else ""
}

internal interface TvPlaybackCallbacks {
    fun onStateChanged()
    fun onTracksChanged()
    fun onVideoSizeChanged(width: Int, height: Int, pixelRatio: Float)
    fun onCueTextChanged(text: String)
    fun onFirstFrameRendered()
    fun onEnded()
    fun onError(codeName: String, recoverable: Boolean)
}

internal interface TvPlaybackEngine {
    val type: TvEngineType
    val isPlaying: Boolean
    val isBuffering: Boolean
    val playWhenReady: Boolean
    val currentPositionMs: Long
    val durationMs: Long
    val bufferedDurationMs: Long
    val isSeekable: Boolean
    val errorCodeName: String?

    fun prepare(
        url: String,
        startPositionMs: Long,
        preferredAudio: TvAudioPreference,
        playWhenReady: Boolean = true,
    )

    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun setPlaybackSpeed(speed: Float)
    fun audioTracks(): List<TvAudioOption>
    fun selectAudio(index: Int)
    fun embeddedTextTracks(): List<TvEmbeddedTextOption>
    fun selectEmbeddedText(track: TvEmbeddedTextOption?)
    fun setSubtitleDelayMs(delayMs: Int)
    fun currentCueText(): String
    fun telemetry(): TvVideoTelemetry
    fun release()
}
