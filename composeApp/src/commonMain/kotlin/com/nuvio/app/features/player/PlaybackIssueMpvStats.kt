package com.nuvio.app.features.player

internal data class PlaybackIssueMpvStats(
    val droppedFrames: Int?,
    val decoderDrops: Int?,
    val bandwidthEstimateBps: Long?,
    val videoDecoder: String?,
    val audioDecoder: String?,
    val dvProfile: String?,
    val hwdec: String?,
)

/** Read only these decoder counters on demand. Avoid the mpv log and properties containing URLs or headers. */
internal fun playbackIssueMpvStats(property: (String) -> String?): PlaybackIssueMpvStats {
    fun counter(name: String) = property(name)?.toIntOrNull()?.coerceAtLeast(0)
    return PlaybackIssueMpvStats(
        droppedFrames = counter("frame-drop-count"),
        decoderDrops = counter("decoder-frame-drop-count"),
        bandwidthEstimateBps = property("cache-speed")?.toLongOrNull()
            ?.takeIf { it in 0..Long.MAX_VALUE / 8 }?.times(8),
        videoDecoder = property("video-codec").reportText(160),
        audioDecoder = property("audio-codec").reportText(160),
        dvProfile = property("current-tracks/video/dolby-vision-profile").reportText(80),
        hwdec = property("hwdec-current").reportText(80),
    )
}
