package com.nuvio.app.features.downloads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.delay

private const val SPEED_STALL_TIMEOUT_MS = 4_000L
private const val SPEED_TICK_MS = 2_000L

@Composable
internal fun rememberDownloadSpeeds(items: List<DownloadItem>): Map<String, Long> {
    val tracker = remember { DownloadSpeedTracker() }
    val hasDownloading = items.any { it.status == DownloadStatus.Downloading }
    LaunchedEffect(items) {
        tracker.update(items, DownloadsClock.nowEpochMs())
    }
    LaunchedEffect(hasDownloading) {
        if (!hasDownloading) return@LaunchedEffect
        while (true) {
            delay(SPEED_TICK_MS)
            tracker.expireStale(DownloadsClock.nowEpochMs())
        }
    }
    return tracker.speeds
}

internal class DownloadSpeedTracker {
    private val samples = mutableMapOf<String, Sample>()
    val speeds = mutableStateMapOf<String, Long>()

    fun update(items: List<DownloadItem>, nowEpochMs: Long = DownloadsClock.nowEpochMs()) {
        val downloading = items.filter { it.status == DownloadStatus.Downloading }
        downloading.forEach { item ->
            val previous = samples[item.id]
            if (previous == null) {
                samples[item.id] = Sample(item.downloadedBytes, item.updatedAtEpochMs, nowEpochMs)
                return@forEach
            }
            val elapsedMs = item.updatedAtEpochMs - previous.atEpochMs
            val receivedBytes = item.downloadedBytes - previous.bytes
            if (receivedBytes > 0L && elapsedMs > 0L) {
                val bytesPerSecond = receivedBytes * 1_000L / elapsedMs
                val current = speeds[item.id]
                speeds[item.id] = if (current == null) bytesPerSecond else (current * 7L + bytesPerSecond * 3L) / 10L
                samples[item.id] = Sample(item.downloadedBytes, item.updatedAtEpochMs, nowEpochMs)
            } else if (receivedBytes < 0L) {
                speeds.remove(item.id)
                samples[item.id] = Sample(item.downloadedBytes, item.updatedAtEpochMs, nowEpochMs)
            }
        }
        val downloadingIds = downloading.mapTo(mutableSetOf()) { it.id }
        samples.keys.retainAll(downloadingIds)
        speeds.keys.filterNot { it in downloadingIds }.forEach(speeds::remove)
        expireStale(nowEpochMs)
    }

    fun expireStale(nowEpochMs: Long) {
        samples.forEach { (id, sample) ->
            if (nowEpochMs - sample.lastProgressAtEpochMs >= SPEED_STALL_TIMEOUT_MS) {
                speeds.remove(id)
            }
        }
    }

    private data class Sample(val bytes: Long, val atEpochMs: Long, val lastProgressAtEpochMs: Long)
}
