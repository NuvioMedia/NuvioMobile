package com.nuvio.app.features.downloads

import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_error_finalize_file_failed
import nuvio.composeapp.generated.resources.network_request_failed_http
import org.jetbrains.compose.resources.getString
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLErrorBackgroundTaskCancelledReasonKey
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDownloadDelegateProtocol
import platform.Foundation.NSURLSessionDownloadTask
import platform.Foundation.NSURLSessionDownloadTaskResumeData
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskStateRunning
import platform.Foundation.NSURLSessionTaskStateSuspended
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.setValue
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.writeToFile
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

private const val BACKGROUND_SESSION_IDENTIFIER = "nuvio.downloads"
private val INTERRUPTED_TRANSFERS_TIMEOUT = 2.seconds
private const val NOT_RESUMABLE_MAX_BYTES = 8L * 1024L * 1024L
private const val BACKGROUND_PROGRESS_INTERVAL_SECONDS = 0.5

/**
 * Downloads that iOS transfers outside the app process, so they go on while the app is suspended
 * or after the system has closed it. Each task carries its file name in `taskDescription`, which
 * is how a new process finds the transfers started by the previous one. When a `.part` file is
 * there, the task asks only for the missing bytes and also carries the offset it starts from.
 */
internal object IosBackgroundDownloads {
    private class Transfer(
        val request: DownloadPlatformRequest,
        val allowInApp: Boolean,
        val onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ) {
        val completion = CompletableDeferred<Unit>()
        var taskIdentifier: ULong? = null
    }

    // One worker and a fair lock: a pause, a resume and a removal run in the order they were asked.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val lock = Mutex()
    private val transfers = mutableMapOf<String, Transfer>()
    private var interruptedTransfersWait: TimeSource.Monotonic.ValueTimeMark? = null
    private var eventsCompletionHandler: (() -> Unit)? = null

    private val session: NSURLSession by lazy {
        NSURLSession.sessionWithConfiguration(
            configuration = NSURLSessionConfiguration
                .backgroundSessionConfigurationWithIdentifier(BACKGROUND_SESSION_IDENTIFIER)
                .apply {
                    discretionary = false
                    sessionSendsLaunchEvents = true
                    timeoutIntervalForRequest = DOWNLOAD_REQUEST_TIMEOUT_SECONDS
                    timeoutIntervalForResource = DOWNLOAD_RESOURCE_TIMEOUT_SECONDS
                },
            delegate = IosBackgroundDownloadDelegate(),
            delegateQueue = NSOperationQueue().apply { maxConcurrentOperationCount = 1 },
        )
    }

    /**
     * Starts the transfer, or follows the one iOS is already running for this file. With
     * [allowInApp] it can fail with [IosTransferNotResumable] while the app is in the foreground.
     */
    fun start(
        request: DownloadPlatformRequest,
        allowInApp: Boolean,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ): Deferred<Unit> {
        val fileName = request.destinationFileName
        val transfer = Transfer(request, allowInApp, onProgress)
        enqueue {
            try {
                transfers[fileName] = transfer
                val running = findTask(fileName)
                if (running == null && request.item.downloadedBytes > 0L) awaitInterruptedTransfer(fileName)
                if (running == null && fileExists(downloadPath(fileName))) {
                    transfers.remove(fileName)
                    transfer.completion.complete(Unit)
                    return@enqueue
                }
                val task = running ?: createTask(request)
                transfer.taskIdentifier = task.taskIdentifier
                task.resume()
            } catch (error: Throwable) {
                transfers.remove(fileName)
                transfer.completion.completeExceptionally(error)
            }
        }
        return transfer.completion
    }

    fun pause(fileName: String) = enqueue {
        transfers.remove(fileName)
        val task = findTask(fileName) ?: return@enqueue
        if (task.rangeOffset != null) return@enqueue task.cancel()
        val resumeData = suspendCancellableCoroutine<NSData?> { continuation ->
            task.cancelByProducingResumeData { continuation.resume(it) }
        }
        resumeData?.writeToFile(resumeDataPath(fileName), atomically = true)
    }

    fun discard(fileName: String) = enqueue {
        transfers.remove(fileName)
        findTask(fileName)?.cancel()
        // Cancelling a task made from the resume data is what deletes the partial file iOS keeps.
        takeResumeData(fileName)?.let { session.downloadTaskWithResumeData(it).cancel() }
    }

    /** iOS launched or woke the app for this session: creating it delivers the waiting events. */
    fun handleEvents(identifier: String, completionHandler: () -> Unit) {
        if (identifier != BACKGROUND_SESSION_IDENTIFIER) return completionHandler()
        enqueue {
            eventsCompletionHandler = completionHandler
            session
        }
    }

    fun onProgress(task: NSURLSessionTask, downloadedBytes: Long, totalBytes: Long?) = enqueue {
        transferOf(task)?.onProgress?.invoke(downloadedBytes, totalBytes)
    }

    /** iOS would drop everything on a pause here, so the app saves the bytes itself while it can. */
    fun onNotResumable(task: NSURLSessionTask) = enqueue {
        val transfer = transferOf(task)?.takeIf { it.allowInApp && !downloadsAppInBackground } ?: return@enqueue
        transfers.remove(task.downloadFileName)
        task.cancel()
        transfer.completion.completeExceptionally(IosTransferNotResumable())
    }

    fun onCompleted(task: NSURLSessionTask, error: Throwable?) = enqueue {
        val transfer = transferOf(task) ?: return@enqueue
        if (error is IosPartialFileRejected) {
            val restarted = createTask(transfer.request)
            transfer.taskIdentifier = restarted.taskIdentifier
            return@enqueue restarted.resume()
        }
        transfers.remove(task.downloadFileName)
        if (error == null) transfer.completion.complete(Unit) else transfer.completion.completeExceptionally(error)
    }

    fun onEventsFinished() = enqueue {
        val handler = eventsCompletionHandler ?: return@enqueue
        eventsCompletionHandler = null
        dispatch_async(dispatch_get_main_queue()) { handler() }
    }

    private fun enqueue(block: suspend () -> Unit) {
        scope.launch { lock.withLock { block() } }
    }

    private fun transferOf(task: NSURLSessionTask): Transfer? =
        transfers[task.downloadFileName]?.takeIf { it.taskIdentifier == task.taskIdentifier }

    private suspend fun findTask(fileName: String): NSURLSessionDownloadTask? =
        suspendCancellableCoroutine { continuation ->
            session.getAllTasksWithCompletionHandler { tasks ->
                continuation.resume(
                    tasks.orEmpty().filterIsInstance<NSURLSessionDownloadTask>().firstOrNull {
                        it.downloadFileName == fileName &&
                            (it.state == NSURLSessionTaskStateRunning || it.state == NSURLSessionTaskStateSuspended)
                    },
                )
            }
        }

    /**
     * After the user has force quit the app, iOS reports the interrupted transfers just after the
     * session is created again. Starting before that would lose their resume data.
     */
    private suspend fun awaitInterruptedTransfer(fileName: String) {
        val waitingSince = interruptedTransfersWait ?: TimeSource.Monotonic.markNow().also { interruptedTransfersWait = it }
        withTimeoutOrNull(INTERRUPTED_TRANSFERS_TIMEOUT - waitingSince.elapsedNow()) {
            while (!fileExists(resumeDataPath(fileName)) && !fileExists(downloadPath(fileName))) delay(50L)
        }
    }

    private fun createTask(request: DownloadPlatformRequest): NSURLSessionDownloadTask {
        val fileName = request.destinationFileName
        takeResumeData(fileName)?.let {
            return session.downloadTaskWithResumeData(it).apply { taskDescription = fileName }
        }
        val nativeRequest = request.toNativeRequest(DOWNLOAD_REQUEST_TIMEOUT_SECONDS)
        val offset = fileSizeOrNull(partialPath(fileName)) ?: 0L
        if (offset == 0L) {
            return session.downloadTaskWithRequest(nativeRequest).apply { taskDescription = fileName }
        }
        nativeRequest.setValue("bytes=$offset-", forHTTPHeaderField = "Range")
        return session.downloadTaskWithRequest(nativeRequest).apply { taskDescription = "$fileName\n$offset" }
    }

    private fun takeResumeData(fileName: String): NSData? {
        val path = resumeDataPath(fileName)
        return NSData.dataWithContentsOfFile(path).also { removePathIfExists(path) }
    }
}

internal fun downloadPath(fileName: String) = "${downloadsDirectoryPath()}/$fileName"

internal fun partialPath(fileName: String) = "${downloadPath(fileName)}.part"

/** The server gives iOS nothing to resume with, but it does accept a range. */
internal class IosTransferNotResumable : Exception()

internal class IosPartialFileRejected : Exception()

private val NSURLSessionTask.downloadFileName: String? get() = taskDescription?.substringBefore('\n')

private val NSURLSessionTask.rangeOffset: Long? get() = taskDescription?.substringAfter('\n', "")?.toLongOrNull()

internal fun resumeDataPath(fileName: String) = "${downloadPath(fileName)}.resume"

@OptIn(ExperimentalForeignApi::class)
internal class IosBackgroundDownloadDelegate : NSObject(), NSURLSessionDownloadDelegateProtocol {
    private val fileErrors = mutableMapOf<ULong, Throwable>()
    private val lastProgressAt = mutableMapOf<ULong, Double>()

    override fun URLSession(
        session: NSURLSession,
        downloadTask: NSURLSessionDownloadTask,
        didWriteData: Long,
        totalBytesWritten: Long,
        totalBytesExpectedToWrite: Long,
    ) {
        val now = NSDate().timeIntervalSince1970
        val response = downloadTask.response as? NSHTTPURLResponse
        if (downloadTask.taskIdentifier !in lastProgressAt && totalBytesWritten < NOT_RESUMABLE_MAX_BYTES &&
            response?.acceptsOnlyManualResume() == true
        ) {
            IosBackgroundDownloads.onNotResumable(downloadTask)
        }
        val last = lastProgressAt[downloadTask.taskIdentifier] ?: 0.0
        if (now - last < BACKGROUND_PROGRESS_INTERVAL_SECONDS) return
        lastProgressAt[downloadTask.taskIdentifier] = now
        val offset = downloadTask.rangeOffset?.takeIf { response?.statusCode == 206L } ?: 0L
        IosBackgroundDownloads.onProgress(
            downloadTask,
            offset + totalBytesWritten,
            totalBytesExpectedToWrite.takeIf { it > 0L }?.let { offset + it },
        )
    }

    // iOS deletes the file when this returns, and the app may be running only for this event.
    override fun URLSession(
        session: NSURLSession,
        downloadTask: NSURLSessionDownloadTask,
        didFinishDownloadingToURL: NSURL,
    ) {
        val fileName = downloadTask.downloadFileName ?: return
        val response = downloadTask.response as? NSHTTPURLResponse
        val statusCode = response?.statusCode?.toInt() ?: 200
        val offset = downloadTask.rangeOffset
        if (offset != null && (statusCode == 206 || statusCode == 416)) {
            finishPartialFile(fileName, offset, statusCode, response, didFinishDownloadingToURL.path.orEmpty())
                ?.let { fileErrors[downloadTask.taskIdentifier] = it }
            return
        }
        if (statusCode !in 200..299) {
            fileErrors[downloadTask.taskIdentifier] = IllegalStateException(
                runBlocking { getString(Res.string.network_request_failed_http, statusCode) },
            )
            return
        }
        val destination = downloadPath(fileName)
        removePathIfExists(destination)
        val moved = NSFileManager.defaultManager.moveItemAtURL(
            srcURL = didFinishDownloadingToURL,
            toURL = NSURL.fileURLWithPath(destination),
            error = null,
        )
        if (moved) {
            removePathIfExists(partialPath(fileName))
            removePathIfExists(resumeDataPath(fileName))
        } else {
            fileErrors[downloadTask.taskIdentifier] = IllegalStateException(
                runBlocking { getString(Res.string.downloads_error_finalize_file_failed) },
            )
        }
    }

    /** Puts the received bytes after the ones in the `.part` file, or says why it could not. */
    internal fun finishPartialFile(
        fileName: String,
        offset: Long,
        statusCode: Int,
        response: NSHTTPURLResponse?,
        receivedPath: String,
    ): Throwable? {
        val partial = partialPath(fileName)
        val contentRange = response?.valueForHTTPHeaderField("Content-Range")
        val total = parseContentRangeTotal(contentRange)
        if (statusCode == 416 && total != offset) {
            removePathIfExists(partial)
            return IosPartialFileRejected()
        }
        val complete = statusCode == 416 ||
            contentRange?.substringAfter("bytes ")?.substringBefore('-')?.trim()?.toLongOrNull() == offset &&
            fileSizeOrNull(partial) == offset && appendFile(receivedPath, partial)
        val finished = complete && total != null && fileSizeOrNull(partial) == total &&
            NSFileManager.defaultManager.moveItemAtPath(partial, toPath = downloadPath(fileName), error = null)
        if (finished) return null
        return IllegalStateException(runBlocking { getString(Res.string.downloads_error_finalize_file_failed) })
    }

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        didCompleteWithError: NSError?,
    ) {
        lastProgressAt.remove(task.taskIdentifier)
        val fileError = fileErrors.remove(task.taskIdentifier)
        if (didCompleteWithError != null) {
            // A cancel without a system reason is our own pause or removal, which handles its data.
            val cancelledByApp = didCompleteWithError.code == NSURLErrorCancelled &&
                didCompleteWithError.userInfo[NSURLErrorBackgroundTaskCancelledReasonKey] == null
            val resumeData = didCompleteWithError.userInfo[NSURLSessionDownloadTaskResumeData] as? NSData
            val fileName = task.downloadFileName
            if (!cancelledByApp && resumeData != null && fileName != null) {
                // iOS resumes whole files only: a ranged task starts again from its `.part` file.
                if (task.rangeOffset != null) {
                    session.downloadTaskWithResumeData(resumeData).cancel()
                } else {
                    resumeData.writeToFile(resumeDataPath(fileName), atomically = true)
                }
            }
        }
        IosBackgroundDownloads.onCompleted(
            task,
            didCompleteWithError?.let { IllegalStateException(it.localizedDescription) } ?: fileError,
        )
    }

    override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) {
        IosBackgroundDownloads.onEventsFinished()
    }
}

private fun NSHTTPURLResponse.acceptsOnlyManualResume(): Boolean =
    valueForHTTPHeaderField("ETag") == null &&
        valueForHTTPHeaderField("Last-Modified") == null &&
        (statusCode == 206L || valueForHTTPHeaderField("Accept-Ranges")?.trim().equals("bytes", ignoreCase = true))
