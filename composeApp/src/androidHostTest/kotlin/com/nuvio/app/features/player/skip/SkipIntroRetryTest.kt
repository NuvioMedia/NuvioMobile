package com.nuvio.app.features.player.skip

import com.nuvio.app.features.addons.AddonHttpClientProvider
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SkipIntroRetryTest {
    private val clientField = AddonHttpClientProvider::class.java.getDeclaredField("client").apply { isAccessible = true }
    private val originalClient = clientField.get(AddonHttpClientProvider)
    private val aniSkipRequests = AtomicInteger()

    /** Status and body of the next AniSkip answers; a null status drops the connection. */
    @Volatile
    private var aniSkipAnswer: Pair<Int?, String> = 200 to TIMES

    @BeforeTest
    fun fakeProviders() {
        SkipIntroRepository.clearCache()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val (status, body) = when (chain.request().url.host) {
                "api.aniskip.com" -> aniSkipAnswer.also { aniSkipRequests.incrementAndGet() }
                "api.simkl.com" -> 200 to "[]"
                else -> 200 to "{}"
            }
            if (status == null) throw IOException("Connection lost")
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("Test")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        clientField.set(AddonHttpClientProvider, client)
    }

    @AfterTest
    fun restore() {
        clientField.set(AddonHttpClientProvider, originalClient)
        SkipIntroRepository.clearCache()
    }

    @Test
    fun `a lost connection is tried again`() {
        aniSkipAnswer = null to ""
        assertTrue(lookUp().isEmpty())

        aniSkipAnswer = 200 to TIMES
        assertEquals(listOf("op"), lookUp().map { it.type })
    }

    @Test
    fun `a server error is tried again`() {
        aniSkipAnswer = 503 to "busy"
        assertTrue(lookUp().isEmpty())

        aniSkipAnswer = 200 to TIMES
        assertEquals(listOf("op"), lookUp().map { it.type })
    }

    @Test
    fun `an episode without skip times is asked for once`() {
        aniSkipAnswer = 404 to """{"found":false,"results":[],"statusCode":404}"""

        assertTrue(lookUp().isEmpty())
        assertTrue(lookUp().isEmpty())

        assertEquals(1, aniSkipRequests.get())
    }

    @Test
    fun `found skip times are asked for once`() {
        assertEquals(listOf("op"), lookUp().map { it.type })
        assertEquals(listOf("op"), lookUp().map { it.type })

        assertEquals(1, aniSkipRequests.get())
    }

    private fun lookUp(): List<SkipInterval> = runBlocking {
        SkipIntroRepository.getSkipIntervalsForMal("1", episode = 1, requireSkipIntroEnabled = false)
    }

    private companion object {
        const val TIMES =
            """{"found":true,"results":[{"interval":{"startTime":10.0,"endTime":100.0},"skipType":"op","skipId":"1"}]}"""
    }
}
