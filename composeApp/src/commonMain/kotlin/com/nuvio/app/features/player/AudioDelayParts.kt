package com.nuvio.app.features.player

/**
 * Audio delay split into its sources, so the stream hint and the user's tweak on that stream
 * never end up in the per-device delay. The player always gets [totalMs].
 */
internal data class AudioDelayParts(
    /** Per-device delay, saved per output when that setting is on. */
    val deviceMs: Int = 0,
    /** `behaviorHints.audioDelayMs` of the current stream. */
    val streamMs: Int = 0,
    /** User adjustment made while a stream delay is active; never saved, dropped on stream change. */
    val sessionAdjustMs: Int = 0,
    /** `behaviorHints.audioDelayLanguage`: when set, the stream delay only applies to tracks in this language. */
    val streamLanguage: String? = null,
    /** False while the selected audio track is not in [streamLanguage], e.g. the video's original audio. */
    val streamAudioActive: Boolean = true,
) {
    val totalMs: Int
        get() = (deviceMs + if (streamAudioActive) streamMs + sessionAdjustMs else 0).coerceToAudioDelay()

    /** Offset of the stream's audio source (hint and user's tweak), without the device delay. */
    val streamSourceOffsetMs: Int
        get() = (streamMs + sessionAdjustMs).coerceToAudioDelay()

    /** Value to save for the current output, or null while a stream delay is active. */
    val persistableDeviceMs: Int?
        get() = deviceMs.takeIf { streamMs == 0 || !streamAudioActive }

    /** The user picked [totalMs] in the audio panel. */
    fun withManualTotal(totalMs: Int): AudioDelayParts {
        val total = totalMs.coerceToAudioDelay()
        return if (streamMs == 0 || !streamAudioActive) {
            copy(deviceMs = total)
        } else {
            copy(sessionAdjustMs = total - deviceMs - streamMs)
        }
    }

    fun withStream(streamMs: Int?, streamLanguage: String?): AudioDelayParts =
        AudioDelayParts(deviceMs = deviceMs, streamMs = streamMs ?: 0, streamLanguage = streamLanguage)

    /** Without a language every track gets the stream delay; an unknown selection keeps it until tracks load. */
    fun withSelectedAudio(track: AudioTrack?): AudioDelayParts =
        copy(streamAudioActive = streamLanguage == null || track == null || track.isIn(streamLanguage))

    /** Embedded subtitles in the stream language share its audio's timeline; add-on ones follow the video. */
    fun subtitleOffsetMs(embeddedTrack: SubtitleTrack?): Int =
        if (streamLanguage != null && embeddedTrack != null &&
            SubtitleLanguageMatching.matchesLanguageCode(embeddedTrack.language, streamLanguage)
        ) {
            streamSourceOffsetMs
        } else {
            0
        }

    private fun AudioTrack.isIn(target: String): Boolean =
        SubtitleLanguageMatching.matchesLanguageCode(language, target)

    private fun Int.coerceToAudioDelay(): Int = coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS)
}
