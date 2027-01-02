package com.nuvio.app.features.downloads

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class DownloadsNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val downloadId = intent.getStringExtra(extraDownloadId)?.trim().orEmpty()
        if (downloadId.isBlank()) return

        val appContext = context.applicationContext
        val scheduler = DownloadsPlatformDownloader.scheduler(appContext)
        DownloadsLiveStatusPlatform.initialize(appContext)
        val fileName = intent.getStringExtra(AndroidDownloadScheduler.FILE_NAME)
        val transfer = fileName?.let(scheduler.store::get)?.takeIf { it.item.id == downloadId }

        if (action == actionCancel) {
            val pending = goAsync()
            receiverScope.launch {
                try {
                    if (transfer != null) {
                        scheduler.remove(transfer.item.fileName)
                    }
                    DownloadsStorage.initialize(appContext)
                    DownloadsPlatformDownloader.initialize(appContext)
                    DownloadsLiveStatusPlatform.initialize(appContext)
                    DownloadsRepository.ensureLoaded()
                    DownloadsRepository.cancelDownload(downloadId)
                    DownloadsLiveStatusPlatform.removeNotification(downloadId)
                } finally {
                    pending.finish()
                }
            }
            return
        }

        if (transfer != null) {
            when (action) {
                actionPause -> scheduler.pause(transfer.item.fileName)
                actionResume -> if (transfer.item.status == DownloadStatus.Paused || transfer.item.status == DownloadStatus.Failed) {
                    // A season episode resumed while another queue episode downloads waits for its
                    // turn instead of running next to it (only when the queue runs in this process).
                    if (transfer.item.status == DownloadStatus.Paused && SeasonDownloadQueue.holdResume(downloadId)) return
                    SeasonDownloadQueue.releaseFromPauseAll(downloadId)
                    scheduler.enqueue(transfer.item)
                    DownloadsRepository.reattachBackgroundDownload(downloadId)
                }
            }
            return
        }

        DownloadsStorage.initialize(appContext)
        DownloadsPlatformDownloader.initialize(appContext)
        DownloadsLiveStatusPlatform.initialize(appContext)
        DownloadsRepository.ensureLoaded()

        when (action) {
            actionPause -> DownloadsRepository.pauseDownload(downloadId)
            actionResume -> DownloadsRepository.resumeDownload(downloadId)
        }
    }

    companion object {
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        const val actionPause = "com.nuvio.app.downloads.action.PAUSE"
        const val actionResume = "com.nuvio.app.downloads.action.RESUME"
        const val actionCancel = "com.nuvio.app.downloads.action.CANCEL"
        const val extraDownloadId = "download_id"
    }
}
