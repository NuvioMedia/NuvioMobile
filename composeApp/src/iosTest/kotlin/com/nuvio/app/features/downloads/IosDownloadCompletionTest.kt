package com.nuvio.app.features.downloads

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.NSUUID
import platform.Foundation.create
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)
class IosDownloadCompletionTest {
    @Test
    fun shortPartialResponseFailsAndKeepsBytesForRetry() = runBlocking {
        withPartialFile { path ->
            assertFailsWith<IllegalStateException> {
                receiveRange(path, offset = 5, range = "bytes 5-7/10", body = "678")
            }
            assertEquals(8L, partialFileSize(path))

            assertEquals(206, receiveRange(path, offset = 8, range = "bytes 8-9/10", body = "90").statusCode)
            assertEquals(10L, partialFileSize(path))
        }
    }

    @Test
    fun partialResponseWithUnknownTotalDoesNotComplete() = runBlocking {
        withPartialFile { path ->
            assertFailsWith<IllegalStateException> {
                receiveRange(path, offset = 5, range = "bytes 5-7/*", body = "678")
            }
        }
    }

    private suspend fun withPartialFile(block: suspend (String) -> Unit) {
        val path = "${NSTemporaryDirectory().trimEnd('/')}/${NSUUID().UUIDString}.part"
        try {
            assertTrue(NSFileManager.defaultManager.createFileAtPath(path, contents = "12345".asData(), attributes = null))
            block(path)
        } finally {
            NSFileManager.defaultManager.removeItemAtPath(path, null)
        }
    }

    private suspend fun receiveRange(path: String, offset: Long, range: String, body: String): IosDownloadResult {
        val url = NSURL(string = "https://example.com/video.mp4")
        val session = NSURLSession.sharedSession
        val task = session.dataTaskWithURL(url)
        val delegate = IosDownloadDelegate(
            attemptedRangeRequest = true,
            resumeFromBytes = offset,
            tempPath = path,
            onProgress = { _, _ -> },
        )
        val data = body.asData()
        val response = NSHTTPURLResponse(
            uRL = url,
            statusCode = 206,
            HTTPVersion = "HTTP/1.1",
            headerFields = mapOf("Content-Range" to range, "Content-Length" to data.length.toString()),
        )

        try {
            delegate.URLSession(session, task, response) {}
            delegate.URLSession(session, task, data)
            delegate.URLSession(session, task, didCompleteWithError = null)
            return delegate.awaitCompletion()
        } finally {
            task.cancel()
        }
    }

    private fun partialFileSize(path: String): Long? =
        (NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)?.get("NSFileSize") as? Number)?.toLong()

    private fun String.asData(): NSData {
        val bytes = encodeToByteArray()
        return bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
    }
}
