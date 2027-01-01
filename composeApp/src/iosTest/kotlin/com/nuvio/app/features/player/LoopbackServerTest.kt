package com.nuvio.app.features.player

import com.nuvio.app.features.addons.httpRequestRaw
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class LoopbackServerTest {
    @Test
    fun answersSeveralRequestsUntilItIsClosed() = runBlocking {
        val server = LoopbackServer(CoroutineScope(Dispatchers.IO)) { head ->
            val body = head.substringBefore('\r')
            "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".encodeToByteArray()
        }
        val url = "http://127.0.0.1:${server.port}"
        val bodies = (1..8).map { async(Dispatchers.IO) { httpRequestRaw("GET", "$url/$it", emptyMap(), "").body } }.awaitAll()
        assertEquals((1..8).map { "GET /$it HTTP/1.1" }, bodies)
        server.close()
        assertFails { httpRequestRaw("GET", "$url/closed", emptyMap(), "") }
        Unit
    }
}
