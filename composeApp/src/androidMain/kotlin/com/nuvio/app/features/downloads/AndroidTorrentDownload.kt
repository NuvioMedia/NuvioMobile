package com.nuvio.app.features.downloads

import android.content.Context
import com.nuvio.app.features.p2p.P2pSettingsStorage
import com.nuvio.app.features.p2p.P2pStreamingEngine
import java.io.File
import java.util.concurrent.TimeUnit

private val torrentDownloadHttpClient = downloadHttpClient.newBuilder()
    .readTimeout(5, TimeUnit.MINUTES)
    .build()

internal suspend fun transferTorrentDownload(
    context: Context,
    item: DownloadItem,
    source: DownloadTorrentSource,
    directory: File,
    onHeaders: (totalBytes: Long?, validator: String?) -> Unit,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): File {
    P2pSettingsStorage.initialize(context)
    P2pStreamingEngine.initialize(context)
    val partial = File(directory, "${item.fileName}.part")
    return transferFromTorrentStream(item, source, partialBytes = partial::length) { streamUrl ->
        transferAndroidDownload(
            item = item.copy(sourceUrl = streamUrl, sourceHeaders = emptyMap()),
            directory = directory,
            validator = null,
            client = torrentDownloadHttpClient,
            onHeaders = onHeaders,
            onProgress = onProgress,
        )
    }
}
