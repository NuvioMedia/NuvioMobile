package com.nuvio.app.features.downloads

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSData
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.create
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)
class IosDownloadDelegateTest {
    @Test
    fun responseBodyDoesNotHideUnsatisfiedRangeStatus() = runBlocking {
        val url = NSURL(string = "https://example.com/video.mp4")
        val session = NSURLSession.sharedSession
        val task = session.dataTaskWithURL(url)
        val delegate = IosDownloadDelegate(
            attemptedRangeRequest = true,
            resumeFromBytes = 10,
            tempPath = "/dev/null",
            onProgress = { _, _ -> },
        )
        val response = NSHTTPURLResponse(
            uRL = url,
            statusCode = 416,
            HTTPVersion = "HTTP/1.1",
            headerFields = mapOf("Content-Range" to "bytes */5"),
        )
        val bodyBytes = "Range not satisfiable".encodeToByteArray()
        val body = bodyBytes.usePinned { pinned ->
            NSData.create(bytes = pinned.addressOf(0), length = bodyBytes.size.toULong())
        }

        try {
            delegate.URLSession(session, task, response) {}
            delegate.URLSession(session, task, body)
            delegate.URLSession(session, task, didCompleteWithError = null)

            assertEquals(416, delegate.awaitCompletion().statusCode)
        } finally {
            task.cancel()
        }
    }
}
