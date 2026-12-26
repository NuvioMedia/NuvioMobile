package com.nuvio.app.features.player

import com.nuvio.app.features.streams.ExpiringLink
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ExpiringLinkRelayTest {
    @Test
    fun `mpv gets a playlist and redirects from the loopback interface`() = runBlocking {
        withOrigin("#EXTM3U\n#EXTINF:6,\nseg.ts\n#EXT-X-ENDLIST\n") { origin, headers ->
            val link = expiringLink("$origin/film/index.m3u8")
            val relay = assertNotNull(ExpiringLinkRelay.open(link, mapOf("Referer" to "https://site.test/")) {})
            relay.use {
                assertEquals("https://site.test/", headers.last())
                assertEquals("#EXTM3U\n#EXTINF:6,\n../../s/0/0/seg.ts\n#EXT-X-ENDLIST\n\n", URI(relay.url).toURL().readText())
                val segment = URI(relay.url).resolve("../../s/0/0/seg.ts").toURL().openConnection() as HttpURLConnection
                segment.instanceFollowRedirects = false
                assertEquals(302, segment.responseCode)
                assertEquals("$origin/film/seg.ts", segment.getHeaderField("Location"))
            }
            assertFailsWith<ConnectException> { URI(relay.url).toURL().readText() }
        }
    }

    @Test
    fun `a link that is not a playlist is left alone`() = runBlocking {
        withOrigin("video") { origin, _ -> assertNull(ExpiringLinkRelay.open(expiringLink("$origin/film.mp4"), emptyMap()) {}) }
    }

    private fun expiringLink(url: String): ExpiringLink {
        val now = System.currentTimeMillis()
        return ExpiringLink(url, now, now + 600_000L) { null }
    }

    private suspend fun withOrigin(body: String, block: suspend (origin: String, referers: List<String?>) -> Unit) {
        val referers = mutableListOf<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.use {
                referers += exchange.requestHeaders.getFirst("Referer")
                exchange.sendResponseHeaders(200, body.length.toLong())
                exchange.responseBody.write(body.encodeToByteArray())
            }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}", referers)
        } finally {
            server.stop(0)
        }
    }
}
