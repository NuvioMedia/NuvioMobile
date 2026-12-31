package com.nuvio.app.features.player

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UserAgentFallbackTest {

    @BeforeTest
    fun setUp() {
        PlayerPlaybackNetworking.clearFallbackUserAgentHostsForTest()
    }

    @AfterTest
    fun tearDown() {
        PlayerPlaybackNetworking.clearFallbackUserAgentHostsForTest()
    }

    @Test
    fun retriesWithFallbackUserAgentOn428AndRemembersHost() {
        val seenUserAgents = mutableListOf<String?>()
        val client = OkHttpClient.Builder()
            .addInterceptor(PlayerPlaybackNetworking.UserAgentFallbackInterceptor())
            .addInterceptor { chain ->
                val req = chain.request()
                val ua = req.header("User-Agent")
                seenUserAgents += ua
                if (ua?.startsWith("Mozilla/") == true) {
                    fakeResponse(req, 428, "Precondition Required")
                } else {
                    fakeResponse(req, 206, "Partial Content")
                }
            }
            .build()

        val firstRequest = Request.Builder()
            .url("https://cdn.example.com/play/123")
            .header("User-Agent", PlayerPlaybackNetworking.DEFAULT_USER_AGENT)
            .build()

        client.newCall(firstRequest).execute().use { response ->
            assertEquals(206, response.code)
        }
        assertEquals(
            listOf<String?>(PlayerPlaybackNetworking.DEFAULT_USER_AGENT, PlayerPlaybackNetworking.FALLBACK_USER_AGENT),
            seenUserAgents,
        )
        assertTrue(PlayerPlaybackNetworking.isFallbackUserAgentHost("https://cdn.example.com/segment.m4s"))

        val secondRequest = Request.Builder()
            .url("https://cdn.example.com/segment.m4s")
            .header("User-Agent", PlayerPlaybackNetworking.DEFAULT_USER_AGENT)
            .build()
        client.newCall(secondRequest).execute().use { response ->
            assertEquals(206, response.code)
        }
        assertEquals(3, seenUserAgents.size)
        assertEquals(PlayerPlaybackNetworking.FALLBACK_USER_AGENT, seenUserAgents[2])
    }

    @Test
    fun retriesWithFallbackUserAgentOn403() {
        val seenUserAgents = mutableListOf<String?>()
        val client = OkHttpClient.Builder()
            .addInterceptor(PlayerPlaybackNetworking.UserAgentFallbackInterceptor())
            .addInterceptor { chain ->
                val req = chain.request()
                val ua = req.header("User-Agent")
                seenUserAgents += ua
                if (ua?.startsWith("Mozilla/") == true) {
                    fakeResponse(req, 403, "Forbidden")
                } else {
                    fakeResponse(req, 200, "OK")
                }
            }
            .build()

        val request = Request.Builder()
            .url("https://video.example.org/stream.mp4")
            .header("User-Agent", PlayerPlaybackNetworking.DEFAULT_USER_AGENT)
            .build()

        client.newCall(request).execute().use { response ->
            assertEquals(200, response.code)
        }
        assertEquals(
            listOf<String?>(PlayerPlaybackNetworking.DEFAULT_USER_AGENT, PlayerPlaybackNetworking.FALLBACK_USER_AGENT),
            seenUserAgents,
        )
    }

    @Test
    fun doesNotRetryNonBrowserUaOrOtherStatusCodes() {
        val seenUserAgents = mutableListOf<String?>()
        val client = OkHttpClient.Builder()
            .addInterceptor(PlayerPlaybackNetworking.UserAgentFallbackInterceptor())
            .addInterceptor { chain ->
                val req = chain.request()
                seenUserAgents += req.header("User-Agent")
                val code = if (req.url.encodedPath == "/not-found") 404 else 428
                fakeResponse(req, code, "Error")
            }
            .build()

        val nonBrowser = Request.Builder()
            .url("https://cdn.example.com/stream")
            .header("User-Agent", "Lavf/60.3.100")
            .build()
        client.newCall(nonBrowser).execute().use { assertEquals(428, it.code) }

        val notFound = Request.Builder()
            .url("https://cdn.example.com/not-found")
            .header("User-Agent", PlayerPlaybackNetworking.DEFAULT_USER_AGENT)
            .build()
        client.newCall(notFound).execute().use { assertEquals(404, it.code) }

        assertEquals(listOf<String?>("Lavf/60.3.100", PlayerPlaybackNetworking.DEFAULT_USER_AGENT), seenUserAgents)
        assertFalse(PlayerPlaybackNetworking.isFallbackUserAgentHost("https://cdn.example.com/stream"))
    }

    @Test
    fun doesNotRememberHostWhenFallbackRetryFails() {
        val client = OkHttpClient.Builder()
            .addInterceptor(PlayerPlaybackNetworking.UserAgentFallbackInterceptor())
            .addInterceptor { chain ->
                val req = chain.request()
                fakeResponse(req, 403, "Forbidden")
            }
            .build()

        val request = Request.Builder()
            .url("https://strict.example.com/stream.mp4")
            .header("User-Agent", PlayerPlaybackNetworking.DEFAULT_USER_AGENT)
            .build()

        client.newCall(request).execute().use { assertEquals(403, it.code) }
        assertFalse(PlayerPlaybackNetworking.isFallbackUserAgentHost("https://strict.example.com/stream.mp4"))
    }

    @Test
    fun evictsCachedHostAndFallsBackToBrowserUaIfFallbackUaIsRejected() {
        PlayerPlaybackNetworking.rememberFallbackUserAgentHost("https://cf.example.com/resolve/abc")
        val seenUserAgents = mutableListOf<String?>()
        val client = OkHttpClient.Builder()
            .addInterceptor(PlayerPlaybackNetworking.UserAgentFallbackInterceptor())
            .addInterceptor { chain ->
                val req = chain.request()
                val ua = req.header("User-Agent")
                seenUserAgents += ua
                if (ua == PlayerPlaybackNetworking.FALLBACK_USER_AGENT) {
                    fakeResponse(req, 403, "Forbidden")
                } else {
                    fakeResponse(req, 200, "OK")
                }
            }
            .build()

        val request = Request.Builder()
            .url("https://cf.example.com/resolve/abc")
            .header("User-Agent", PlayerPlaybackNetworking.DEFAULT_USER_AGENT)
            .build()

        client.newCall(request).execute().use { assertEquals(200, it.code) }
        assertEquals(
            listOf<String?>(PlayerPlaybackNetworking.FALLBACK_USER_AGENT, PlayerPlaybackNetworking.DEFAULT_USER_AGENT),
            seenUserAgents,
        )
        assertFalse(PlayerPlaybackNetworking.isFallbackUserAgentHost("https://cf.example.com/resolve/abc"))
    }

    @Test
    fun remembersOnlyHostThatReturned403AcrossCrossHostRedirect() {
        val client = OkHttpClient.Builder()
            .addInterceptor(PlayerPlaybackNetworking.UserAgentFallbackInterceptor())
            .addInterceptor { chain ->
                val req = chain.request()
                if (req.header("User-Agent")?.startsWith("Mozilla/") == true) {
                    val redirectedReq = req.newBuilder()
                        .url("https://cdn.example.com/file.mkv")
                        .build()
                    fakeResponse(redirectedReq, 403, "Forbidden")
                } else {
                    fakeResponse(req, 206, "Partial Content")
                }
            }
            .build()

        val request = Request.Builder()
            .url("https://redirector.example.com/resolve/item")
            .header("User-Agent", PlayerPlaybackNetworking.DEFAULT_USER_AGENT)
            .build()

        client.newCall(request).execute().use { assertEquals(206, it.code) }
        assertFalse(PlayerPlaybackNetworking.isFallbackUserAgentHost("https://redirector.example.com/resolve/item"))
        assertTrue(PlayerPlaybackNetworking.isFallbackUserAgentHost("https://cdn.example.com/file.mkv"))
    }

    @Test
    fun openConnectionRetriesOn428WithCaseInsensitiveUserAgentHeader() {
        LocalUaCheckServer(rejectStatus = 428).use { server ->
            val url = "http://127.0.0.1:${server.port}/play/video.mp4"
            val connection = PlayerPlaybackNetworking.openConnection(
                url = url,
                headers = mapOf(
                    "user-agent" to PlayerPlaybackNetworking.DEFAULT_USER_AGENT,
                    "Referer" to "https://addon.example/",
                ),
                method = "GET",
                connectTimeoutMs = 5_000,
                readTimeoutMs = 5_000,
            )
            try {
                assertEquals(200, connection.responseCode)
            } finally {
                connection.disconnect()
            }
            assertEquals(
                listOf<String?>(PlayerPlaybackNetworking.DEFAULT_USER_AGENT, PlayerPlaybackNetworking.FALLBACK_USER_AGENT),
                server.seenUserAgents,
            )
            assertEquals(listOf<String?>("https://addon.example/", "https://addon.example/"), server.seenReferers)
            assertFalse(PlayerPlaybackNetworking.isFallbackUserAgentHost(url))
        }
    }

    @Test
    fun extractMpvUserAgentAndHeadersSeparatesUserAgentAndDefaultsToBrowserUa() {
        val (defaultUa, emptyHeaders) = extractMpvUserAgentAndHeaders(emptyMap())
        assertEquals(PlayerPlaybackNetworking.DEFAULT_USER_AGENT, defaultUa)
        assertTrue(emptyHeaders.isEmpty())

        val (customUa, otherHeaders) = extractMpvUserAgentAndHeaders(
            mapOf(
                "user-agent" to "  ${PlayerPlaybackNetworking.FALLBACK_USER_AGENT}  ",
                "Referer" to "https://addon.example/",
                "   " to "ignored",
                "X-Empty" to "   ",
            ),
        )
        assertEquals(PlayerPlaybackNetworking.FALLBACK_USER_AGENT, customUa)
        assertEquals(mapOf("Referer" to "https://addon.example/"), otherHeaders)
        assertNull(otherHeaders["user-agent"])
        assertNull(otherHeaders["User-Agent"])
    }

    @Test
    fun mpvRetryPolicyAndHostCacheMatchOkHttpRules() {
        assertTrue(
            PlayerPlaybackNetworking.shouldRetryWithFallbackUserAgent(
                httpStatus = 428,
                headers = emptyMap(),
                alreadyRetried = false,
            ),
        )
        assertTrue(
            PlayerPlaybackNetworking.shouldRetryWithFallbackUserAgent(
                httpStatus = 403,
                headers = mapOf("user-agent" to PlayerPlaybackNetworking.DEFAULT_USER_AGENT),
                alreadyRetried = false,
            ),
        )
        assertFalse(
            PlayerPlaybackNetworking.shouldRetryWithFallbackUserAgent(
                httpStatus = 428,
                headers = emptyMap(),
                alreadyRetried = true,
            ),
        )
        assertFalse(
            PlayerPlaybackNetworking.shouldRetryWithFallbackUserAgent(
                httpStatus = 428,
                headers = mapOf("User-Agent" to "Lavf/60.3.100"),
                alreadyRetried = false,
            ),
        )

        val url = "https://cdn.example.net/stream.mp4"
        assertEquals(emptyMap(), PlayerPlaybackNetworking.resolvePlaybackHeadersForUrl(url, emptyMap()))

        PlayerPlaybackNetworking.rememberFallbackUserAgentHost(url)
        val resolved = PlayerPlaybackNetworking.resolvePlaybackHeadersForUrl(
            url,
            mapOf("Referer" to "https://addon.example/", "user-agent" to PlayerPlaybackNetworking.DEFAULT_USER_AGENT),
        )
        assertEquals(PlayerPlaybackNetworking.FALLBACK_USER_AGENT, resolved["User-Agent"])
        assertEquals("https://addon.example/", resolved["Referer"])
        assertNull(resolved["user-agent"])

        PlayerPlaybackNetworking.forgetFallbackUserAgentHost(url)
        assertFalse(PlayerPlaybackNetworking.isFallbackUserAgentHost(url))
    }

    private fun fakeResponse(
        request: Request,
        code: Int,
        message: String,
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(message)
        .body("ok".toResponseBody("text/plain".toMediaType()))
        .build()

    private class LocalUaCheckServer(private val rejectStatus: Int) : AutoCloseable {
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int = socket.localPort
        val seenUserAgents: MutableList<String?> = Collections.synchronizedList(mutableListOf())
        val seenReferers: MutableList<String?> = Collections.synchronizedList(mutableListOf())

        @Volatile
        private var closed = false

        private val acceptThread = thread(isDaemon = true, name = "mobile-ua-fallback-test-server") {
            while (!closed) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                client.use { conn ->
                    val reader = BufferedReader(InputStreamReader(conn.getInputStream()))
                    val requestLine = reader.readLine() ?: return@use
                    if (requestLine.isBlank()) return@use
                    val headers = mutableMapOf<String, String>()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            headers[line.substring(0, colon).trim().lowercase()] =
                                line.substring(colon + 1).trim()
                        }
                    }
                    val ua = headers["user-agent"]
                    seenUserAgents += ua
                    seenReferers += headers["referer"]
                    val statusLine = if (ua?.startsWith("Mozilla/", ignoreCase = true) == true) {
                        "HTTP/1.1 $rejectStatus Rejected"
                    } else {
                        "HTTP/1.1 200 OK"
                    }
                    val payload = "ok".toByteArray()
                    val response = "$statusLine\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
                    conn.getOutputStream().apply {
                        write(response.toByteArray())
                        write(payload)
                        flush()
                    }
                }
            }
        }

        override fun close() {
            closed = true
            runCatching { socket.close() }
            runCatching { acceptThread.join(1000) }
        }
    }
}
