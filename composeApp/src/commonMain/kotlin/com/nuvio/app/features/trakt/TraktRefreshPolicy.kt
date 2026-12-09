package com.nuvio.app.features.trakt

import com.nuvio.app.features.tracking.TrackingRefreshIntent

internal const val TRAKT_AUTOMATIC_REFRESH_INTERVAL_MS = 5 * 60_000L
internal const val TRAKT_ERROR_RETRY_INTERVAL_MS = 60_000L

internal fun shouldRunTraktRefresh(
    intent: TrackingRefreshIntent,
    lastCheckedAtEpochMs: Long?,
    nowEpochMs: Long,
    failedAtEpochMs: Long?,
    automaticIntervalMs: Long = TRAKT_AUTOMATIC_REFRESH_INTERVAL_MS,
    errorRetryIntervalMs: Long = TRAKT_ERROR_RETRY_INTERVAL_MS,
): Boolean {
    if (intent != TrackingRefreshIntent.AUTOMATIC) return true
    if (failedAtEpochMs != null) {
        val sinceFailureMs = nowEpochMs - failedAtEpochMs
        return sinceFailureMs < 0L || sinceFailureMs >= errorRetryIntervalMs
    }
    if (lastCheckedAtEpochMs == null) return true
    val elapsedMs = nowEpochMs - lastCheckedAtEpochMs
    return elapsedMs < 0L || elapsedMs >= automaticIntervalMs
}
