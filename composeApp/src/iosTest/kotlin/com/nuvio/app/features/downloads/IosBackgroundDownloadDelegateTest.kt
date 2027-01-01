package com.nuvio.app.features.downloads

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLErrorBackgroundTaskCancelledReasonKey
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorNetworkConnectionLost
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionDownloadTaskResumeData
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)
class IosBackgroundDownloadDelegateTest {
    private val fileName = "${NSUUID().UUIDString}.mp4"
    private val session = NSURLSession.sharedSession
    private val task = session.downloadTaskWithURL(NSURL(string = "https://example.com/video.mp4"))
        .apply { taskDescription = fileName }
    private val delegate = IosBackgroundDownloadDelegate()

    @AfterTest
    fun cleanUp() {
        task.cancel()
        removePathIfExists(downloadPath(fileName))
        removePathIfExists(resumeDataPath(fileName))
        removePathIfExists(partialPath(fileName))
    }

    @Test
    fun finishedFileIsInPlaceWhenTheCallbackReturns() {
        val received = "${NSTemporaryDirectory().trimEnd('/')}/$fileName.tmp"
        NSFileManager.defaultManager.createFileAtPath(received, contents = data("video"), attributes = null)

        delegate.URLSession(session, task, didFinishDownloadingToURL = NSURL.fileURLWithPath(received))

        assertTrue(fileExists(downloadPath(fileName)))
        assertFalse(fileExists(received))
    }

    @Test
    fun interruptedTransferKeepsItsResumeData() {
        fail(NSURLErrorNetworkConnectionLost)
        assertTrue(fileExists(resumeDataPath(fileName)))
    }

    @Test
    fun transferCancelledByTheSystemKeepsItsResumeData() {
        fail(NSURLErrorCancelled, mapOf(NSURLErrorBackgroundTaskCancelledReasonKey to 0))
        assertTrue(fileExists(resumeDataPath(fileName)))
    }

    @Test
    fun transferCancelledByTheAppDoesNotLeaveResumeData() {
        fail(NSURLErrorCancelled)
        assertFalse(fileExists(resumeDataPath(fileName)))
    }

    @Test
    fun missingBytesCompleteThePartialFile() {
        assertNull(finishPartial(offset = 5, statusCode = 206, range = "bytes 5-9/10"))
        assertEquals("1234567890", NSString.create(NSFileManager.defaultManager.contentsAtPath(downloadPath(fileName))!!, NSUTF8StringEncoding).toString())
        assertFalse(fileExists(partialPath(fileName)))
    }

    @Test
    fun wrongRangeNeverTouchesThePartialFile() {
        assertNotNull(finishPartial(offset = 5, statusCode = 206, range = "bytes 4-9/10"))
        assertEquals(5L, fileSizeOrNull(partialPath(fileName)))
        assertFalse(fileExists(downloadPath(fileName)))
    }

    @Test
    fun partialFileThatWasAlreadyWholeIsKept() {
        assertNull(finishPartial(offset = 5, statusCode = 416, range = "bytes */5"))
        assertTrue(fileExists(downloadPath(fileName)))
    }

    @Test
    fun partialFileTheServerRefusesIsDropped() {
        assertTrue(finishPartial(offset = 5, statusCode = 416, range = "bytes */3") is IosPartialFileRejected)
        assertFalse(fileExists(partialPath(fileName)))
    }

    private fun finishPartial(offset: Long, statusCode: Int, range: String): Throwable? {
        val received = "${NSTemporaryDirectory().trimEnd('/')}/$fileName.tmp"
        val files = NSFileManager.defaultManager
        files.createFileAtPath(partialPath(fileName), contents = data("12345"), attributes = null)
        files.createFileAtPath(received, contents = data("67890"), attributes = null)
        val response = NSHTTPURLResponse(
            uRL = NSURL(string = "https://example.com/video.mp4"),
            statusCode = statusCode.toLong(),
            HTTPVersion = "HTTP/1.1",
            headerFields = mapOf("Content-Range" to range),
        )
        return delegate.finishPartialFile(fileName, offset, statusCode, response, received)
            .also { removePathIfExists(received) }
    }

    private fun fail(code: Long, extra: Map<Any?, Any> = emptyMap()) {
        val userInfo = extra + (NSURLSessionDownloadTaskResumeData to data("resume"))
        delegate.URLSession(session, task, didCompleteWithError = NSError.errorWithDomain(NSURLErrorDomain, code, userInfo))
    }

    private fun data(text: String) = NSString.create(string = text).dataUsingEncoding(NSUTF8StringEncoding)!!
}
