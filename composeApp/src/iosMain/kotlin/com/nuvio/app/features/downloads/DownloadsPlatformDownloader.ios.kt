package com.nuvio.app.features.downloads

import kotlin.concurrent.Volatile
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.download_failed
import nuvio.composeapp.generated.resources.downloads_error_finalize_file_failed
import nuvio.composeapp.generated.resources.downloads_error_open_partial_file_failed
import nuvio.composeapp.generated.resources.downloads_error_partial_file_not_open
import nuvio.composeapp.generated.resources.downloads_error_write_partial_file_failed
import nuvio.composeapp.generated.resources.network_request_failed_http
import org.jetbrains.compose.resources.getString
import platform.Foundation.NSError
import platform.Foundation.NSDate
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionTask
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.UIKit.UIBackgroundTaskIdentifier
import platform.UIKit.UIBackgroundTaskInvalid
import platform.Foundation.timeIntervalSince1970
import platform.darwin.NSObject
import platform.posix.FILE
import platform.posix.fclose
import platform.posix.ferror
import platform.posix.fflush
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fwrite

internal const val DOWNLOAD_REQUEST_TIMEOUT_SECONDS = 60.0
private const val TORRENT_DOWNLOAD_REQUEST_TIMEOUT_SECONDS = 5.0 * 60.0
internal const val DOWNLOAD_RESOURCE_TIMEOUT_SECONDS = 24.0 * 60.0 * 60.0
private const val PROGRESS_MIN_INTERVAL_SECONDS = 0.5
private const val PROGRESS_MIN_BYTE_DELTA = 512L * 1024L

fun handleDownloadsBackgroundEvents(
    identifier: String,
    completionHandler: () -> Unit,
) {
    downloadsAppInBackground =
        UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateBackground
    IosBackgroundDownloads.handleEvents(identifier, completionHandler)
}

@Volatile
internal var downloadsAppInBackground = false
    private set

private var inProcessBackgroundTask: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid
private val backgroundPausedIds = mutableSetOf<String>()

/** Transfers that the app is saving itself, handed over to iOS when it goes to the background. */
private val inAppTransfers = MutableStateFlow<Set<IosDownloadsTaskHandle>>(emptySet())

/** Torrents come from the engine inside the app, so iOS cannot carry them on once it suspends us. */
private fun activeTorrentDownloads(): List<DownloadItem> =
    DownloadsRepository.uiState.value.items.filter { it.status == DownloadStatus.Downloading && it.torrentSource != null }

fun pauseDownloadsForAppBackground() {
    downloadsAppInBackground = true
    val handedOver = inAppTransfers.value
    if ((handedOver.isEmpty() && activeTorrentDownloads().isEmpty()) || inProcessBackgroundTask != UIBackgroundTaskInvalid) return
    inProcessBackgroundTask = UIApplication.sharedApplication.beginBackgroundTaskWithName(
        taskName = "nuvio-in-process-downloads",
        expirationHandler = ::pauseInProcessDownloads,
    )
    handedOver.forEach(IosDownloadsTaskHandle::cancelNativeTask)
}

fun resumeDownloadsForAppForeground() {
    downloadsAppInBackground = false
    endInProcessBackgroundTask()
    val pausedIds = backgroundPausedIds.toList()
    backgroundPausedIds.clear()
    pausedIds.forEach(DownloadsRepository::resumeDownload)
}

private fun pauseInProcessDownloads() {
    activeTorrentDownloads().forEach { item ->
        backgroundPausedIds += item.id
        DownloadsRepository.pauseDownload(item.id)
    }
    endInProcessBackgroundTask()
}

private fun endInProcessBackgroundTask() {
    val task = inProcessBackgroundTask
    if (task == UIBackgroundTaskInvalid) return
    inProcessBackgroundTask = UIBackgroundTaskInvalid
    UIApplication.sharedApplication.endBackgroundTask(task)
}

@OptIn(ExperimentalForeignApi::class)
internal actual object DownloadsPlatformDownloader {
    actual fun start(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
        onPaused: () -> Unit,
    ): DownloadsTaskHandle {
        // The repository is not thread safe: downloads that end together must not update it at once.
        val main = CoroutineScope(Dispatchers.Main)
        return startTransfer(
            request = request,
            onProgress = { downloaded, total -> main.launch { onProgress(downloaded, total) } },
            onSuccess = { uri, total -> main.launch { onSuccess(uri, total) } },
            onFailure = { message -> main.launch { onFailure(message) } },
        )
    }

    private fun startTransfer(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
    ): DownloadsTaskHandle {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Default)
        val torrentSource = request.item.torrentSource
            ?: return startInBackground(request, job, scope, onProgress, onSuccess, onFailure)
        val handle = IosDownloadsTaskHandle(job)

        scope.launch {
            val downloadsDirectory = downloadsDirectoryPath()
            val destinationPath = "$downloadsDirectory/${request.destinationFileName}"
            val tempPath = "$downloadsDirectory/${request.destinationFileName}.part"

            try {
                DownloadSubtitles.prepare(request.item, NSURL.fileURLWithPath(destinationPath).absoluteString!!)
                val totalBytes = transferFromTorrentStream(
                    item = request.item,
                    source = torrentSource,
                    partialBytes = { fileSizeOrNull(tempPath) ?: 0L },
                ) { streamUrl ->
                    downloadToDestination(
                        request = DownloadPlatformRequest(
                            request.item.copy(sourceUrl = streamUrl, sourceHeaders = emptyMap()),
                        ),
                        tempPath = tempPath,
                        destinationPath = destinationPath,
                        handle = handle,
                        onProgress = onProgress,
                    )
                }

                val localFileUri = NSURL.fileURLWithPath(destinationPath).absoluteString ?: "file://$destinationPath"
                val finalSize = fileSizeOrNull(destinationPath)
                onSuccess(localFileUri, totalBytes ?: finalSize)
            } catch (_: CancellationException) {
                handle.cancelNativeTask()
            } catch (error: Throwable) {
                onFailure(error.message ?: runBlocking { getString(Res.string.download_failed) })
            }
        }

        return handle
    }

    private fun startInBackground(
        request: DownloadPlatformRequest,
        job: Job,
        scope: CoroutineScope,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
    ): DownloadsTaskHandle {
        val fileName = request.destinationFileName
        val destinationPath = "${downloadsDirectoryPath()}/$fileName"
        val localFileUri = NSURL.fileURLWithPath(destinationPath).absoluteString ?: "file://$destinationPath"
        // The video first: the app can be suspended at any moment, the subtitles need it running.
        val transfer = IosBackgroundDownloads.start(request, allowInApp = true, onProgress)
        val inAppHandle = IosDownloadsTaskHandle(job)
        scope.launch {
            try {
                withBackgroundTime("nuvio-download-subtitles") {
                    DownloadSubtitles.prepare(request.item, localFileUri)
                }
                try {
                    transfer.await()
                } catch (_: IosTransferNotResumable) {
                    if (!downloadInApp(request, destinationPath, inAppHandle, onProgress)) {
                        IosBackgroundDownloads.start(request, allowInApp = false, onProgress).await()
                    }
                }
                onSuccess(localFileUri, fileSizeOrNull(destinationPath))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                onFailure(error.message ?: runBlocking { getString(Res.string.download_failed) })
            }
        }
        return object : DownloadsTaskHandle {
            override fun cancel() {
                inAppHandle.cancel()
                IosBackgroundDownloads.pause(fileName)
            }
        }
    }

    /** False when it stopped before the end: the saved bytes are in the `.part` file, iOS does the rest. */
    private suspend fun downloadInApp(
        request: DownloadPlatformRequest,
        destinationPath: String,
        handle: IosDownloadsTaskHandle,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ): Boolean {
        inAppTransfers.update { it + handle }
        return try {
            if (downloadsAppInBackground) return false
            downloadToDestination(request, "$destinationPath.part", destinationPath, handle, onProgress)
            true
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            false
        } finally {
            inAppTransfers.update { it - handle }
        }
    }

    actual fun restoreItem(item: DownloadItem): DownloadItem =
        if (item.status == DownloadStatus.Downloading && item.torrentSource != null) {
            item.copy(status = DownloadStatus.Paused, errorMessage = null)
        } else {
            item
        }

    actual fun removeFile(localFileUri: String?): Boolean {
        if (localFileUri.isNullOrBlank()) return false
        val path = localFileUri.toLocalPath() ?: return false
        if (NSFileManager.defaultManager.fileExistsAtPath(path)) {
            return removePathIfExists(path)
        }

        val fileName = path.substringAfterLast('/').takeIf { it.isNotBlank() } ?: return false
        return removePathIfExists("${downloadsDirectoryPath()}/$fileName")
    }

    actual fun removePartialFile(destinationFileName: String): Boolean {
        IosBackgroundDownloads.discard(destinationFileName)
        val destinationPath = "${downloadsDirectoryPath()}/$destinationFileName"
        DownloadSubtitleStorage(NSURL.fileURLWithPath(destinationPath).absoluteString!!).remove()
        return removePathIfExists("$destinationPath.part")
    }

    actual fun resolveLocalFileUri(localFileUri: String?, destinationFileName: String): String? {
        localFileUri?.toLocalPath()
            ?.takeIf { NSFileManager.defaultManager.fileExistsAtPath(it) }
            ?.let { path ->
                return NSURL.fileURLWithPath(path).absoluteString ?: "file://$path"
            }

        val fileName = destinationFileName.trim().takeIf { it.isNotBlank() }
            ?: localFileUri?.toLocalPath()?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: return null
        val currentPath = "${downloadsDirectoryPath()}/$fileName"
        return if (NSFileManager.defaultManager.fileExistsAtPath(currentPath)) {
            NSURL.fileURLWithPath(currentPath).absoluteString ?: "file://$currentPath"
        } else {
            null
        }
    }

    actual fun openDownloadsDirectory(): Boolean {
        val url = NSURL.fileURLWithPath(downloadsDirectoryPath())
        UIApplication.sharedApplication.openURL(
            url = url,
            options = emptyMap<Any?, Any>(),
            completionHandler = null,
        )
        return true
    }
}

private class IosDownloadsTaskHandle(
    private val job: Job,
) : DownloadsTaskHandle {
    private var task: NSURLSessionTask? = null
    private var session: NSURLSession? = null

    fun attach(task: NSURLSessionTask, session: NSURLSession) {
        this.task = task
        this.session = session
    }

    override fun cancel() {
        cancelNativeTask()
        job.cancel()
    }

    fun cancelNativeTask() {
        task?.cancel()
        session?.invalidateAndCancel()
        task = null
        session = null
    }
}

internal data class IosDownloadResult(
    val statusCode: Int,
    val contentRange: String?,
    val contentLength: Long?,
)

@OptIn(ExperimentalForeignApi::class)
internal class IosDownloadDelegate(
    private val attemptedRangeRequest: Boolean,
    private val resumeFromBytes: Long,
    private val tempPath: String,
    private val onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
) : NSObject(), NSURLSessionDataDelegateProtocol {
    private val completion = CompletableDeferred<IosDownloadResult>()
    private var result: IosDownloadResult? = null
    private var fileError: Throwable? = null
    private var outputFile: CPointer<FILE>? = null
    private var startingBytesForResponse = 0L
    private var bytesWrittenForResponse = 0L
    private var totalBytesForResponse: Long? = null
    private var lastProgressBytes = -1L
    private var lastProgressTimestampSeconds = 0.0

    suspend fun awaitCompletion(): IosDownloadResult = completion.await()

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveResponse: NSURLResponse,
        completionHandler: (Long) -> Unit,
    ) {
        val httpResponse = didReceiveResponse as? NSHTTPURLResponse
        val statusCode = httpResponse?.statusCode?.toInt() ?: 200
        val nextResult = IosDownloadResult(
            statusCode = statusCode,
            contentRange = httpResponse?.valueForHTTPHeaderField("Content-Range"),
            contentLength = httpResponse
                ?.valueForHTTPHeaderField("Content-Length")
                ?.toLongOrNull()
                ?.takeIf { it > 0L },
        )
        result = nextResult

        if (statusCode in 200..299) {
            val isPartialResume = attemptedRangeRequest && statusCode == 206 && resumeFromBytes > 0L
            startingBytesForResponse = if (isPartialResume) resumeFromBytes else 0L
            bytesWrittenForResponse = 0L
            totalBytesForResponse = resolveTotalBytes(
                startingBytes = startingBytesForResponse,
                isPartialResume = isPartialResume,
                contentRangeHeader = nextResult.contentRange,
                contentLength = nextResult.contentLength,
            )

            outputFile = fopen(tempPath, if (isPartialResume) "ab" else "wb") ?: run {
                fileError = IllegalStateException(runBlocking { getString(Res.string.downloads_error_open_partial_file_failed) })
                null
            }

            reportProgress(startingBytesForResponse, totalBytesForResponse)
        }

        completionHandler(1L)
    }

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveData: NSData,
    ) {
        val statusCode = result?.statusCode ?: return
        if (statusCode !in 200..299 || fileError != null) return

        val file = outputFile ?: run {
            fileError = IllegalStateException(runBlocking { getString(Res.string.downloads_error_partial_file_not_open) })
            return
        }

        val bytesToWrite = didReceiveData.length.toLong()
        val wrote = fwrite(
            didReceiveData.bytes,
            1.convert(),
            bytesToWrite.convert(),
            file,
        ).toLong()
        if (wrote != bytesToWrite) {
            fileError = IllegalStateException(runBlocking { getString(Res.string.downloads_error_write_partial_file_failed) })
            return
        }
        fflush(file)

        bytesWrittenForResponse += bytesToWrite
        reportProgress(
            downloadedBytes = startingBytesForResponse + bytesWrittenForResponse,
            totalBytes = totalBytesForResponse,
        )
    }

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        didCompleteWithError: NSError?,
    ) {
        closeOutputFile()

        if (didCompleteWithError != null) {
            completion.completeExceptionally(
                IllegalStateException(didCompleteWithError.localizedDescription),
            )
            return
        }

        val error = fileError
        if (error != null) {
            completion.completeExceptionally(error)
            return
        }

        val response = result ?: task.response.toDownloadResult()
        if (attemptedRangeRequest && response.statusCode == 206) {
            val expectedSize = parseContentRangeTotal(response.contentRange)
            if (expectedSize == null || fileSizeOrNull(tempPath) != expectedSize) {
                completion.completeExceptionally(
                    IllegalStateException(runBlocking { getString(Res.string.downloads_error_finalize_file_failed) }),
                )
                return
            }
        }

        completion.complete(response)
    }

    private fun closeOutputFile() {
        outputFile?.let { file ->
            fflush(file)
            fclose(file)
        }
        outputFile = null
    }

    private fun reportProgress(
        downloadedBytes: Long,
        totalBytes: Long?,
    ) {
        val normalizedDownloadedBytes = downloadedBytes.coerceAtLeast(0L)
        val now = NSDate().timeIntervalSince1970
        val byteDelta = normalizedDownloadedBytes - lastProgressBytes
        val timeDelta = now - lastProgressTimestampSeconds
        val reachedEnd = totalBytes != null && normalizedDownloadedBytes >= totalBytes

        if (
            lastProgressBytes >= 0L &&
            !reachedEnd &&
            byteDelta < PROGRESS_MIN_BYTE_DELTA &&
            timeDelta < PROGRESS_MIN_INTERVAL_SECONDS
        ) {
            return
        }

        lastProgressBytes = normalizedDownloadedBytes
        lastProgressTimestampSeconds = now
        onProgress(normalizedDownloadedBytes, totalBytes)
    }
}

private fun NSURLResponse?.toDownloadResult(): IosDownloadResult {
    val httpResponse = this as? NSHTTPURLResponse
    return IosDownloadResult(
        statusCode = httpResponse?.statusCode?.toInt() ?: 200,
        contentRange = httpResponse?.valueForHTTPHeaderField("Content-Range"),
        contentLength = httpResponse
            ?.valueForHTTPHeaderField("Content-Length")
            ?.toLongOrNull()
            ?.takeIf { it > 0L },
    )
}

@OptIn(ExperimentalForeignApi::class)
internal fun downloadsDirectoryPath(): String {
    val root = NSHomeDirectory().trimEnd('/')
    val path = "$root/Documents/nuvio_downloads"
    NSFileManager.defaultManager.createDirectoryAtPath(
        path = path,
        withIntermediateDirectories = true,
        attributes = null,
        error = null,
    )
    excludeFromBackupOnce(path)
    return path
}

private var downloadsExcludedFromBackup = false

/**
 * Downloads can be many GB and can be downloaded again, so they must not be part of iCloud or
 * computer backups. The flag is set on the folder and covers everything inside it, files that
 * were downloaded before this change included.
 */
@OptIn(ExperimentalForeignApi::class)
private fun excludeFromBackupOnce(path: String) {
    if (downloadsExcludedFromBackup) return
    val excluded = NSURL.fileURLWithPath(path)
        .setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
    if (excluded) downloadsExcludedFromBackup = true
}

@OptIn(ExperimentalForeignApi::class)
internal fun removePathIfExists(path: String): Boolean {
    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return true
    return NSFileManager.defaultManager.removeItemAtPath(path, null)
}

@OptIn(ExperimentalForeignApi::class)
private suspend fun downloadToDestination(
    request: DownloadPlatformRequest,
    tempPath: String,
    destinationPath: String,
    handle: IosDownloadsTaskHandle,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): Long? {
    var resumeFromBytes = fileSizeOrNull(tempPath)?.coerceAtLeast(0L) ?: 0L

    var attemptedRangeRequest = resumeFromBytes > 0L
    var result = performDownloadRequest(
        request = request,
        rangeStart = if (attemptedRangeRequest) resumeFromBytes else null,
        resumeFromBytes = resumeFromBytes,
        tempPath = tempPath,
        handle = handle,
        onProgress = onProgress,
    )

    if (attemptedRangeRequest && result.statusCode == 416) {
        removePathIfExists(tempPath)
        resumeFromBytes = 0L
        attemptedRangeRequest = false
        result = performDownloadRequest(
            request = request,
            rangeStart = null,
            resumeFromBytes = 0L,
            tempPath = tempPath,
            handle = handle,
            onProgress = onProgress,
        )
    }

    if (result.statusCode !in 200..299) {
        error(runBlocking { getString(Res.string.network_request_failed_http, result.statusCode) })
    }

    val isPartialResume = attemptedRangeRequest && result.statusCode == 206 && resumeFromBytes > 0L
    val startingBytes = if (isPartialResume) resumeFromBytes else 0L
    val totalBytes = resolveTotalBytes(
        startingBytes = startingBytes,
        isPartialResume = isPartialResume,
        contentRangeHeader = result.contentRange,
        contentLength = result.contentLength,
    )

    removePathIfExists(destinationPath)
    val moved = NSFileManager.defaultManager.moveItemAtPath(
        srcPath = tempPath,
        toPath = destinationPath,
        error = null,
    )
    if (!moved) {
        error(runBlocking { getString(Res.string.downloads_error_finalize_file_failed) })
    }
    return totalBytes
}

@OptIn(ExperimentalForeignApi::class)
private suspend fun performDownloadRequest(
    request: DownloadPlatformRequest,
    rangeStart: Long?,
    resumeFromBytes: Long,
    tempPath: String,
    handle: IosDownloadsTaskHandle,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): IosDownloadResult {
    val requestTimeoutSeconds = if (request.item.torrentSource != null) {
        TORRENT_DOWNLOAD_REQUEST_TIMEOUT_SECONDS
    } else {
        DOWNLOAD_REQUEST_TIMEOUT_SECONDS
    }
    val nativeRequest = request.toNativeRequest(requestTimeoutSeconds)
    if (rangeStart != null && rangeStart > 0L) {
        nativeRequest.setValue("bytes=$rangeStart-", forHTTPHeaderField = "Range")
    }

    val delegate = IosDownloadDelegate(
        attemptedRangeRequest = rangeStart != null && rangeStart > 0L,
        resumeFromBytes = resumeFromBytes,
        tempPath = tempPath,
        onProgress = onProgress,
    )
    val configuration = NSURLSessionConfiguration.defaultSessionConfiguration().apply {
        timeoutIntervalForRequest = requestTimeoutSeconds
        timeoutIntervalForResource = DOWNLOAD_RESOURCE_TIMEOUT_SECONDS
        waitsForConnectivity = true
        allowsCellularAccess = true
        allowsExpensiveNetworkAccess = true
        allowsConstrainedNetworkAccess = true
    }
    val session = NSURLSession.sessionWithConfiguration(
        configuration = configuration,
        delegate = delegate,
        delegateQueue = NSOperationQueue().apply {
            maxConcurrentOperationCount = 1
        },
    )
    val task = session.dataTaskWithRequest(nativeRequest)

    handle.attach(task, session)
    onProgress(resumeFromBytes.coerceAtLeast(0L), null)
    task.resume()

    return try {
        delegate.awaitCompletion()
    } finally {
        session.finishTasksAndInvalidate()
    }
}

internal fun DownloadPlatformRequest.toNativeRequest(timeoutSeconds: Double): NSMutableURLRequest =
    NSMutableURLRequest(
        uRL = NSURL(string = sourceUrl),
        cachePolicy = NSURLRequestReloadIgnoringLocalCacheData,
        timeoutInterval = timeoutSeconds,
    ).apply {
        setHTTPMethod("GET")
        setAllowsCellularAccess(true)
        setAllowsExpensiveNetworkAccess(true)
        setAllowsConstrainedNetworkAccess(true)
        sourceHeaders.forEach { (key, value) -> setValue(value, forHTTPHeaderField = key) }
    }

/** Asks iOS for the time to finish [block] if the app goes to the background meanwhile. */
private suspend fun <T> withBackgroundTime(name: String, block: suspend () -> T): T {
    val application = UIApplication.sharedApplication
    var task = UIBackgroundTaskInvalid
    val end = {
        val current = task
        task = UIBackgroundTaskInvalid
        if (current != UIBackgroundTaskInvalid) application.endBackgroundTask(current)
    }
    task = application.beginBackgroundTaskWithName(name, expirationHandler = end)
    return try {
        block()
    } finally {
        end()
    }
}

@OptIn(ExperimentalForeignApi::class)
internal fun appendFile(sourcePath: String, targetPath: String): Boolean {
    val source = fopen(sourcePath, "rb") ?: return false
    val target = fopen(targetPath, "ab") ?: return false.also { fclose(source) }
    val buffer = ByteArray(1024 * 1024)
    val copied = buffer.usePinned { pinned ->
        while (true) {
            val read = fread(pinned.addressOf(0), 1.convert(), buffer.size.convert(), source)
            if (read.toLong() == 0L) break
            if (fwrite(pinned.addressOf(0), 1.convert(), read, target) != read) return@usePinned false
        }
        ferror(source) == 0
    }
    fclose(source)
    return fclose(target) == 0 && copied
}

internal fun fileExists(path: String): Boolean = NSFileManager.defaultManager.fileExistsAtPath(path)

@OptIn(ExperimentalForeignApi::class)
internal fun fileSizeOrNull(path: String): Long? {
    val attrs = NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)
    val value = attrs?.get("NSFileSize")
    return when (value) {
        is Long -> value
        is Number -> value.toLong()
        else -> null
    }
}

private fun String.toLocalPath(): String? {
    val value = trim()
    if (value.startsWith("file:")) {
        return NSURL(string = value).path ?: value.removePrefix("file://")
    }
    return value.takeIf { it.isNotBlank() }
}

private fun resolveTotalBytes(
    startingBytes: Long,
    isPartialResume: Boolean,
    contentRangeHeader: String?,
    contentLength: Long?,
): Long? {
    parseContentRangeTotal(contentRangeHeader)?.let { return it }
    val normalizedLength = contentLength?.takeIf { it > 0L } ?: return null
    return if (isPartialResume && startingBytes > 0L) {
        startingBytes + normalizedLength
    } else {
        normalizedLength
    }
}

internal fun parseContentRangeTotal(headerValue: String?): Long? {
    val value = headerValue?.trim().orEmpty()
    if (value.isBlank()) return null
    val slashIndex = value.lastIndexOf('/')
    if (slashIndex == -1 || slashIndex == value.lastIndex) return null
    val totalPart = value.substring(slashIndex + 1).trim()
    if (totalPart == "*") return null
    return totalPart.toLongOrNull()?.takeIf { it > 0L }
}
