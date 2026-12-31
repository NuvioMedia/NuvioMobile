package com.nuvio.app.features.player

internal class FractionResumeHold(var fraction: Float?) {
    var seekIssued: Boolean = false
    val isHolding: Boolean get() = fraction != null
}

internal fun Float?.resumeStartFraction(startPositionMs: Long): Float? =
    this?.takeIf { startPositionMs <= 0L && it > 0f && it < 1f }

internal fun PlayerPlaybackSnapshot.withFractionResumeHold(hold: FractionResumeHold): PlayerPlaybackSnapshot =
    if (hold.isHolding) copy(isLoading = true) else this
