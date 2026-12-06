package com.nuvio.app.features.player

import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.watchprogress.WatchProgressEntry

/**
 * Providers whose playback rows keep only a percentage of the title. The position such a row carries is
 * that percentage of the runtime the provider lists, not of the stream being played, so starting there
 * puts a shorter file past the point the user left, or past its end.
 */
private val percentOnlyResumeProviders = setOf(
    TrackingProviderId.MDBLIST.storageId,
    TrackingProviderId.SIMKL.storageId,
)

/** True for a row whose position only stands for its percentage of the provider's runtime. */
internal fun WatchProgressEntry.isPercentOnlyResume(): Boolean =
    trackingProviderId in percentOnlyResumeProviders && (normalizedProgressPercent ?: 0f) > 0f

/** The position the player may start this row from: none when the row only holds a percentage. */
internal val WatchProgressEntry.playerResumePositionMs: Long
    get() = if (isPercentOnlyResume()) 0L else lastPositionMs.coerceAtLeast(0L)

/**
 * The percentage to start the player from when the launch handed it [positionMs], this row's position
 * made from the provider's runtime. The first seek places it on the stream's own duration, the way a row
 * without a duration already resumes.
 */
internal fun WatchProgressEntry?.percentOnlyResumeFraction(positionMs: Long): Float? {
    val entry = this?.takeIf { it.isPercentOnlyResume() } ?: return null
    if (positionMs <= 0L || positionMs != entry.lastPositionMs) return null
    return entry.normalizedProgressPercent?.let { (it / 100f).coerceIn(0f, 1f) }
}
