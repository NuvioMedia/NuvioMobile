package com.nuvio.app.features.downloads

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class DownloadsNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val downloadId = intent.getStringExtra(extraDownloadId)?.trim().orEmpty()
        if (downloadId.isBlank()) return

        val scheduler = DownloadsPlatformDownloader.scheduler(context)
        DownloadsLiveStatusPlatform.initialize(context.applicationContext)
        val fileName = intent.getStringExtra(AndroidDownloadScheduler.FILE_NAME)
        val transfer = fileName?.let(scheduler.store::get)?.takeIf { it.item.id == downloadId }
        if (transfer != null && action != actionCancel) {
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

        if (action == actionCancel && transfer != null) {
            scheduler.pause(transfer.item.fileName)
        }

        DownloadsStorage.initialize(context.applicationContext)
        DownloadsPlatformDownloader.initialize(context.applicationContext)
        DownloadsLiveStatusPlatform.initialize(context.applicationContext)
        DownloadsRepository.ensureLoaded()

        when (action) {
            actionPause -> DownloadsRepository.pauseDownload(downloadId)
            actionResume -> DownloadsRepository.resumeDownload(downloadId)
            actionCancel -> {
                DownloadsRepository.cancelDownload(downloadId)
                DownloadsLiveStatusPlatform.removeNotification(downloadId)
            }
        }
    }

    companion object {
        const val actionPause = "com.nuvio.app.downloads.action.PAUSE"
        const val actionResume = "com.nuvio.app.downloads.action.RESUME"
        const val actionCancel = "com.nuvio.app.downloads.action.CANCEL"
        const val extraDownloadId = "download_id"
    }
}
