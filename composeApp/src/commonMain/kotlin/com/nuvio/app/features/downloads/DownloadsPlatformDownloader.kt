package com.nuvio.app.features.downloads

import com.nuvio.app.features.p2p.P2pDownloadStreamStats
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class DownloadPlatformRequest(
    val item: DownloadItem,
) {
    val sourceUrl: String get() = item.sourceUrl
    val sourceHeaders: Map<String, String> get() = item.sourceHeaders
    val destinationFileName: String get() = item.fileName
}

internal interface DownloadsTaskHandle {
    fun cancel()
}

internal object DownloadTorrentStatsStore {
    private val _stats = MutableStateFlow<Map<String, P2pDownloadStreamStats>>(emptyMap())
    val stats: StateFlow<Map<String, P2pDownloadStreamStats>> = _stats.asStateFlow()

    fun update(downloadId: String, stats: P2pDownloadStreamStats) {
        _stats.update { it + (downloadId to stats) }
    }

    fun remove(downloadId: String) {
        _stats.update { it - downloadId }
    }

    private val _queued = MutableStateFlow<Set<String>>(emptySet())
    val queued: StateFlow<Set<String>> = _queued.asStateFlow()

    fun setQueued(downloadId: String, queued: Boolean) {
        _queued.update { if (queued) it + downloadId else it - downloadId }
    }
}

internal expect object DownloadsPlatformDownloader {
    fun start(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
        onPaused: () -> Unit,
    ): DownloadsTaskHandle

    fun restoreItem(item: DownloadItem): DownloadItem

    fun removeFile(localFileUri: String?): Boolean

    fun removePartialFile(destinationFileName: String): Boolean

    fun resolveLocalFileUri(localFileUri: String?, destinationFileName: String): String?

    fun openDownloadsDirectory(): Boolean
}
