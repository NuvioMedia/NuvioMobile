package com.nuvio.app.features.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PlaybackIssueReportTest {
    @Test
    fun streamIncludesOnlyHashesNamesAndSafeMetadata() {
        val plain = playbackIssueStream("https://media.example:8443/folder/test.mkv")
        val stream = playbackIssueStream(
            source = "https://user:private@media.example:8443/folder/test.mkv?token=private#private",
            streamName = "Example https://example.org/private?token=private",
            addonName = "Test\nAuthorization: Bearer private",
            requestHeaderNames = listOf("Cookie", "cookie", "X-App", "Not a header: private"),
            responseHeaderNames = listOf("Server", "Content-Type"),
        )
        assertEquals("media.example", stream.host)
        assertEquals(8443, stream.port)
        assertEquals("mkv", stream.fileExtension)
        assertEquals(listOf("cookie", "x-app"), stream.requestHeaderNames)
        assertEquals(listOf("content-type", "server"), stream.responseHeaderNames)
        assertEquals(64, stream.urlHash?.length)
        assertNotEquals(plain.urlHash, stream.urlHash)
        assertEquals(plain.urlHash, stream.urlWithoutQueryHash)
        val json = Json.encodeToString(stream)
        assertFalse("private" in json || "folder" in json || "user:" in json)
        assertNull(playbackIssueStream("file:///data/private/movie.mp4").host)
        assertNull(playbackIssueStream("magnet:?xt=urn:btih:private").urlWithoutQueryHash)
        assertNull(playbackIssueStream("").urlHash)
    }

    @Test
    fun diagnosticsAreBoundedAndNeverIncludeCredentials() {
        var now = 0L
        val diagnostics = PlaybackIssueDiagnostics(1000L) { now }
        repeat(300) { index ->
            now += 5000L
            val message = "Load https://cdn.invalid/private\r\nCookie: private\nX-Plex-Token=private"
            diagnostics.stage("preparing", message, index / 200f, "Authorization=private")
            diagnostics.stage("preparing", message, index / 200f, "Authorization=private")
            diagnostics.observe(PlayerPlaybackSnapshot(isLoading = false, isPlaying = index % 2 == 0), null, true)
        }
        val analytics = diagnostics.snapshot(PlayerPlaybackSnapshot(), true, 0L, null, null)
        assertEquals(120, diagnostics.startupLines.size)
        assertEquals(80, analytics.startupStages.size)
        assertEquals(140, analytics.events.size)
        assertEquals(80, analytics.healthSnapshots.size)
        assertTrue(analytics.eventCount > analytics.events.size)
        assertEquals(1f, analytics.startupStages.last().progress)
        assertFalse("private" in diagnostics.startupLines.joinToString())
        assertFalse("private" in Json.encodeToString(analytics))
        assertEquals("loading_stall", playbackIssueReason(true, false, null))
        assertEquals("playback_error", playbackIssueReason(false, true, null))
        assertEquals("playback_error", playbackIssueReason(true, false, "error"))
    }

    @Test
    fun separatesStartupFromRebufferingStallsAndPause() {
        var now = 0L
        val d = PlaybackIssueDiagnostics(10L, launchDelayMs = 300L) { now }
        val playing = PlayerPlaybackSnapshot(isPlaying = true, isLoading = false, durationMs = 100_000)
        fun snapshot() = d.snapshot(playing, true, 2_000L, null, null)
        d.observe(PlayerPlaybackSnapshot(), null, true)
        now = 12_000L
        d.observe(playing, null, true)
        assertEquals(12_000L, snapshot().firstFrameElapsedMs)
        assertEquals(12_300L, snapshot().clickToFirstFrameMs)
        assertEquals(0, snapshot().rebufferCount)
        now += 5000
        d.observe(playing, null, true)
        now += 1000
        d.observe(playing, null, true)
        assertEquals(1, snapshot().positionStallCount)
        assertEquals(6000L, snapshot().longestPositionStallMs)
        d.observe(playing.copy(isPlaying = false), null, false)
        now += 10_000
        d.observe(playing.copy(isPlaying = false), null, false)
        assertEquals(1, snapshot().positionStallCount)
        d.observe(playing.copy(isLoading = true, isPlaying = false), null, true)
        now += 1500
        assertEquals(1500L, snapshot().currentRebufferMs)
        d.observe(playing, null, true)
        assertEquals(1, snapshot().rebufferCount)
        assertEquals(1500L, snapshot().rebufferTotalMs)
        assertEquals(0L, snapshot().currentRebufferMs)
    }

    @Test
    fun loadingReportOnlyAfter45SecondsWithoutAFrame() = runTest {
        val waiting = PlaybackIssueReportSession(this, PlaybackIssueDiagnostics(0L) { testScheduler.currentTime })
        val ready = PlaybackIssueReportSession(this, PlaybackIssueDiagnostics(0L) { testScheduler.currentTime })
        launch { waiting.awaitLongLoading() }
        launch { ready.awaitLongLoading() }
        advanceTimeBy(44_999L)
        assertNull(waiting.loadingSeconds)
        ready.diagnostics.observe(PlayerPlaybackSnapshot(isLoading = false), null, true)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(45, waiting.loadingSeconds)
        assertNull(ready.loadingSeconds)
    }

    @Test
    fun blocksDuplicateClicksAllowsRetryAndIgnoresOldResponses() = runTest {
        val first = PlaybackIssueReportSession(this)
        val pending = CompletableDeferred<Result<String>>()
        var calls = 0
        first.submit { calls++; pending.await() }
        first.submit { calls++; Result.success("duplicate") }
        runCurrent()
        assertEquals(1, calls)
        assertEquals(PlaybackIssueReportStatus.Sending, first.status)
        pending.complete(Result.failure(IllegalStateException("HTTP 503")))
        runCurrent()
        assertEquals(PlaybackIssueReportStatus.Failed, first.status)
        first.submit { calls++; Result.success("MOBILE-123") }
        runCurrent()
        first.submit { calls++; Result.success("duplicate") }
        runCurrent()
        assertEquals(2, calls)
        assertEquals(PlaybackIssueReportStatus.Sent, first.status)
        assertEquals("MOBILE-123", first.reportId)
        assertNull(first.reportError)
        assertTrue(first.showPlaybackCode)
        advanceTimeBy(4_999L)
        assertTrue(first.showPlaybackCode)
        advanceTimeBy(1L)
        runCurrent()
        assertFalse(first.showPlaybackCode)
        assertEquals(PlaybackIssueReportStatus.Sent, first.status)
        assertEquals("MOBILE-123", first.reportId)

        val oldScope = CoroutineScope(coroutineContext + Job())
        val old = PlaybackIssueReportSession(oldScope)
        val late = CompletableDeferred<Result<String>>()
        old.submit { late.await() }
        runCurrent()
        oldScope.cancel()
        val replacement = PlaybackIssueReportSession(this)
        late.complete(Result.success("late"))
        runCurrent()
        assertNull(old.reportId)
        assertNull(replacement.reportId)
        assertEquals(PlaybackIssueReportStatus.Idle, replacement.status)
    }
}
