/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.nuvio.app.features.player

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

internal object Anime4kThermalMonitor {
    private const val TAG = "Anime4kThermalMonitor"
    private const val FORECAST_SECONDS = 10
    private const val SAMPLE_INTERVAL_MS = 2_000L
    private const val STALE_CACHE_TIMEOUT_MS = 15_000L

    @Volatile
    private var lastSampleAtMs = 0L

    @Volatile
    private var lastHeadroom = 1f

    fun headroom(context: Context): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 1f
        val now = SystemClock.elapsedRealtime()
        val sampledAt = lastSampleAtMs
        if (sampledAt > 0L && now - sampledAt < SAMPLE_INTERVAL_MS) return lastHeadroom

        return try {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            val usedThermalEnvelope = powerManager.getThermalHeadroom(FORECAST_SECONDS)
            if (usedThermalEnvelope.isNaN()) {
                if (sampledAt > 0L && now - sampledAt <= STALE_CACHE_TIMEOUT_MS) lastHeadroom else 1f
            } else {
                (1f - usedThermalEnvelope).coerceIn(0f, 1f).also {
                    lastHeadroom = it
                    lastSampleAtMs = now
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "Thermal headroom unavailable", error)
            1f
        }
    }

    fun shouldThrottle(headroom: Float): Boolean = !headroom.isNaN() && headroom < 0.2f
}
