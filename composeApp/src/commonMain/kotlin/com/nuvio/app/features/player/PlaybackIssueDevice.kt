package com.nuvio.app.features.player

internal data class PlaybackIssuePlatformInfo(
    val app: PlaybackIssueAppDto,
    val device: PlaybackIssueDeviceDto,
    val hdrCapsKnown: Boolean = false,
    val displayDv: Boolean = false,
    val displayHdr10: Boolean = false,
    val displayHdr10Plus: Boolean = false,
    val codecDv7Supported: Boolean = false,
)

internal expect fun playbackIssueDevice(): PlaybackIssuePlatformInfo

/** Read on the player thread, before any suspending work or source change. */
internal interface PlaybackIssueAnalyticsSource {
    object None : PlaybackIssueAnalyticsSource

    fun playbackIssueAnalytics(): PlaybackIssuePlaybackAnalyticsDto? = null
    fun playbackIssueError(): PlaybackIssueErrorDto? = null
    val reportMpvStats: PlaybackIssueMpvStats? get() = null
    val reportFirstFrameRendered: Boolean? get() = null
    val reportDecoderPriority: Int? get() = null
    val reportTunneling: Boolean? get() = null
    val reportRetryCount: Int get() = 0
    val reportMpvEvents: List<PlaybackIssuePlaybackEventDto> get() = emptyList()
}
