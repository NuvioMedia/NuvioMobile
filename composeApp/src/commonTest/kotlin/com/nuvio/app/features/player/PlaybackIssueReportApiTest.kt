package com.nuvio.app.features.player

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackIssueReportApiTest {
    private val report = samplePlaybackIssueReport()

    @Test
    fun postsTvSchemaWithoutCredentialsAndPrefersReportId() = runTest {
        val engine = MockEngine {
            respond("""{"reportId":"  R-27 ","id":"other","extra":true}""", HttpStatusCode.Created)
        }
        HttpClient(engine).use { client ->
            val api = PlaybackIssueReportApi(" https://reports.example/v1/ ", client)
            assertEquals("R-27", api.submit(report).getOrThrow())
        }
        val request = engine.requestHistory.single()
        assertEquals(HttpMethod.Post, request.method)
        assertEquals("https://reports.example/v1/api/playback-reports", request.url.toString())
        assertNull(request.headers[HttpHeaders.Authorization])
        assertNull(request.headers[HttpHeaders.Cookie])
        val body = request.body as TextContent
        assertTrue(body.contentType.match(ContentType.Application.Json))
        val payload = Json.parseToJsonElement(body.text).jsonObject
        assertEquals("1", payload["schemaVersion"].toString())
        assertEquals("0", payload.getValue("playbackAnalytics").jsonObject["droppedFrames"].toString())
        assertEquals("[]", payload.getValue("loading").jsonObject["events"].toString())
        assertFalse("causeMessage" in payload.getValue("error").jsonObject)
        assertFalse("playbackSettings" in payload)
    }

    @Test
    fun acceptsLegacyIdAndRejectsMissingMalformedOrOversizeResponses() = runTest {
        val responses = listOf(
            """{"reportId":" ","id":" legacy "}""",
            """{"reportId":"  ","id":null}""",
            """{"reportId":"sensitive""",
            """{"reportId":"too-big","data":"${"x".repeat(16_384)}"}""",
        ).iterator()
        HttpClient(MockEngine { respond(responses.next()) }).use { client ->
            val api = PlaybackIssueReportApi("https://reports.example", client)
            assertEquals("legacy", api.submit(report).getOrThrow())
            repeat(3) {
                val error = api.submit(report).exceptionOrNull()
                assertTrue(error != null && !error.message.orEmpty().contains("sensitive"))
            }
        }
    }

    @Test
    fun redirectAndHttpErrorNeverReturnBodyOrReportId() = runTest {
        val statuses = listOf(HttpStatusCode.TemporaryRedirect, HttpStatusCode.ServiceUnavailable)
        val responses = statuses.iterator()
        val engine = MockEngine {
            respond(
                """{"reportId":"sensitive"}""",
                responses.next(),
                headersOf(HttpHeaders.Location, "https://other.example/"),
            )
        }
        HttpClient(engine) { followRedirects = false }.use { client ->
            val api = PlaybackIssueReportApi("https://reports.example", client)
            statuses.forEach { status ->
                assertEquals("Playback report upload failed: HTTP ${status.value}", api.submit(report).exceptionOrNull()?.message)
            }
        }
        assertEquals(2, engine.requestHistory.size)
    }

    @Test
    fun missingOrUnsafeConfigurationMakesNoRequests() = runTest {
        val engine = MockEngine { respond("""{"reportId":"unexpected"}""") }
        HttpClient(engine).use { client ->
            listOf(
                "", "invalid", "http://reports.example", "https://user:password@reports.example",
                "https://reports.example/?key=private", "https://reports.example/#fragment",
            ).forEach { base ->
                assertTrue(PlaybackIssueReportApi(base, client).submit(report).isFailure)
            }
        }
        assertTrue(engine.requestHistory.isEmpty())
    }

    @Test
    fun connectionFailureHidesExceptionTextAndWaitsForManualRetry() = runTest {
        var attempts = 0
        HttpClient(MockEngine {
            if (++attempts == 1) error("Sensitive connection details")
            respond("""{"reportId":"R-28"}""")
        }).use { client ->
            val api = PlaybackIssueReportApi("https://reports.example", client)
            assertEquals("Playback report upload failed", api.submit(report).exceptionOrNull()?.message)
            assertEquals(1, attempts)
            assertEquals("R-28", api.submit(report).getOrThrow())
        }
    }

    @Test
    fun cancellationPropagates() = runTest {
        HttpClient(MockEngine { throw CancellationException("Player closed") }).use { client ->
            val api = PlaybackIssueReportApi("https://reports.example", client)
            assertFailsWith<CancellationException> { api.submit(report) }
        }
    }
}

private fun samplePlaybackIssueReport() = PlaybackIssueReportRequestDto(
    schemaVersion = 1,
    createdAtMs = 123,
    app = PlaybackIssueAppDto("com.example", "1.0", 1, false),
    device = PlaybackIssueDeviceDto("OEM", "Brand", "Model", "Product", "16", 36),
    content = PlaybackIssueContentDto(title = "Episode"),
    stream = PlaybackIssueStreamDto(host = "video.example", requestHeaderNames = listOf("authorization")),
    player = PlaybackIssuePlayerDto("EXO", isTorrentStream = false),
    loading = PlaybackIssueLoadingDto(
        phase = "READY", elapsedMs = 1_500, phaseElapsedMs = 500, reportReason = "playback",
        loadingOverlayVisible = false, loadingStatusVisible = false, hasRenderedFirstFrame = true,
        exoPlayerCreated = true, mpvAttached = false, startupRetryCount = 0, errorRetryCount = 0,
        timeoutRecoveryAttempts = 0, isLoadingAddonSubtitles = false, addonSubtitlesCount = 0,
        isLoadingSourceStreams = false, isLoadingEpisodeStreams = false,
        torrentDownloadSpeed = 0, torrentPeers = 0, torrentSeeds = 0,
    ),
    error = PlaybackIssueErrorDto(),
    diagnostics = PlaybackIssueDiagnosticsDto(
        timestampMs = 123, host = "video.example", hdrCapsKnown = false, displayDv = false,
        displayHdr10 = false, displayHdr10Plus = false, codecDv7Supported = false,
        bridgeReady = false, dv7ModeRequested = "OFF", dv7ModeEffective = "OFF",
        bufferEngineEnabled = false, parallelNetworkEnabled = false, firstFrameMs = 1_000,
        dv7DoviCalls = 0, dv7DoviSuccess = 0, dv7DoviSignalRewrites = 0,
        rebufferCount = 0, rebufferTotalMs = 0, result = "READY",
    ),
    playbackAnalytics = PlaybackIssuePlaybackAnalyticsDto(),
)
