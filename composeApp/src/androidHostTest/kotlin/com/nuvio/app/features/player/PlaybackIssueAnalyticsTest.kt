package com.nuvio.app.features.player

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackIssueAnalyticsTest {
    private val event = AnalyticsListener.EventTime(
        SystemClock.elapsedRealtime(), Timeline.EMPTY, 0, null, 200L,
        Timeline.EMPTY, 0, null, 200L, 800L,
    )

    @Test
    fun excludesStartupFromRebufferAndCapturesOpenAndCompletedIntervals() {
        val session = ExoPlaybackIssueAnalytics("cdn.example", 20_000L)
        session.onPlaybackStateChanged(event, Player.STATE_BUFFERING)
        advance(500)
        session.onPlaybackStateChanged(event, Player.STATE_READY)
        assertFalse(session.firstFrameRendered)
        session.onRenderedFirstFrame(event, Any(), SystemClock.elapsedRealtime())
        assertTrue(session.firstFrameRendered)
        session.onPlaybackStateChanged(event, Player.STATE_BUFFERING)
        advance(700)
        assertEquals(700L, session.snapshot().currentRebufferMs)
        session.onPlaybackStateChanged(event, Player.STATE_READY)
        session.onRenderedFirstFrame(event, Any(), SystemClock.elapsedRealtime())
        val result = session.snapshot()
        assertEquals(500L, result.firstFrameElapsedMs)
        assertEquals(2, result.renderedFirstFrameCount)
        assertEquals(20_000L, result.startPositionMs)
        assertEquals(1, result.rebufferCount)
        assertEquals(700L, result.rebufferTotalMs)
        assertEquals(0L, result.currentRebufferMs)
        assertEquals(listOf("rebuffer_start", "rebuffer_end"), result.stutterSignals.map { it.name })
    }

    @Test
    fun audioOnlyPlaybackDoesNotWaitForVideoFrameCallbacks() {
        val audio = TrackGroup(Format.Builder().setSampleMimeType("audio/mpeg").build())
        val tracks = Tracks(listOf(Tracks.Group(audio, false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))))
        val player = mockk<ExoPlayer>()
        every { player.isLoading } returns false
        every { player.isTunnelingEnabled } returns false
        every { player.playWhenReady } returns true
        every { player.playbackState } returns Player.STATE_READY
        every { player.playbackParameters } returns PlaybackParameters.DEFAULT
        every { player.duration } returns C.TIME_UNSET
        every { player.currentTracks } returns tracks
        val session = ExoPlaybackIssueAnalytics(null, null)
        session.recordProgress(player, PlayerPlaybackSnapshot(isPlaying = true, isLoading = false))
        assertTrue(session.firstFrameRendered)
        val result = session.snapshot()
        assertEquals("audio_only", result.events.single().details["source"])
        assertEquals(0, result.renderedFirstFrameCount)
        assertNull(result.bufferedPercentage)
    }

    @Test
    fun positionStallsRequireRealPlaybackAndResetOnBackwardSeek() {
        val player = mockk<ExoPlayer>()
        every { player.isLoading } returns false
        every { player.isTunnelingEnabled } returns true
        every { player.playWhenReady } returns true
        every { player.playbackState } returns Player.STATE_READY
        every { player.playbackParameters } returns PlaybackParameters.DEFAULT
        every { player.duration } returns 40_000L
        val session = ExoPlaybackIssueAnalytics(null, null)
        session.onRenderedFirstFrame(event, Any(), SystemClock.elapsedRealtime())
        val playing = PlayerPlaybackSnapshot(isPlaying = true, isLoading = false, positionMs = 5_000L, bufferedPositionMs = 10_000L)
        session.recordProgress(player, playing)
        advance(5_001)
        session.recordProgress(player, playing)
        advance(1_000)
        session.recordProgress(player, playing)
        session.recordProgress(player, playing.copy(positionMs = 0))
        advance(500)
        session.recordProgress(player, playing.copy(positionMs = 500))
        advance(6_000)
        session.recordProgress(player, playing.copy(isPlaying = false))
        val result = session.snapshot()
        assertEquals(1, result.positionStallCount)
        assertEquals(6_001L, result.longestPositionStallMs)
        assertEquals(listOf("position_stall", "position_stall_recovered"), result.stutterSignals.map { it.name })
        assertEquals(25, result.bufferedPercentage)
        assertEquals(3, result.healthSnapshots.size)
        assertEquals(true, session.tunnelingEnabled)
    }

    @Test
    fun loadAndErrorDetailsDoNotDiscloseTheRequestOrCredentialsInAnyTrace() {
        val session = ExoPlaybackIssueAnalytics("cdn.example", null)
        val url = Uri.parse("https://user:secret@cdn.example/private/file.mkv?token=secret")
        val request = DataSpec.Builder().setUri(url).setHttpRequestHeaders(mapOf("Cookie" to "secret")).build()
        val response = mapOf("Set-Cookie" to listOf("secret"), "Accept-Ranges" to listOf("bytes"))
        val load = LoadEventInfo(1L, request, url, response, 0L, 250L, 4_096L)
        val media = MediaLoadData(C.DATA_TYPE_MEDIA)
        session.onLoadStarted(event, load, media, 0)
        session.onLoadCompleted(event, load, media)
        val http = HttpDataSource.InvalidResponseCodeException(403, "Forbidden", null, response, request, ByteArray(0))
        val error = IOException("Cannot load $url\nAuthorization: Bearer secret", http)
        session.onLoadError(event, load, media, error, false)
        session.onPlayerError(event, ExoPlaybackException.createForSource(error, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        session.onVideoInputFormatChanged(event, Format.Builder().setLabel("token=secret").build(), null)
        val result = session.snapshot()
        assertEquals(403, session.lastPlayerError?.httpStatus)
        assertEquals(403, result.lastLoadError?.httpStatus)
        assertEquals("cdn.example", result.lastLoad?.host)
        assertEquals(listOf("accept-ranges", "set-cookie"), result.lastLoad?.responseHeaderNames)
        assertEquals(1, result.loadStartedCount)
        assertEquals(1, result.loadCompletedCount)
        assertEquals(1, result.loadErrorCount)
        assertEquals(4_096L, result.totalBytesLoaded)
        val trace = result.toString() + session.lastPlayerError
        assertFalse(trace.contains("secret"))
        assertFalse(trace.contains("/private/"))
        session.onPrepare(2, null)
        assertNull(session.lastPlayerError)
    }

    @Test
    fun decodersAndFrameSignalsUseBoundedTvEventHistories() {
        val session = ExoPlaybackIssueAnalytics(null, null)
        session.onAudioDecoderInitialized(event, "audio", 0L, 15L)
        session.onVideoDecoderInitialized(event, "video", 0L, 20L)
        session.onAudioUnderrun(event, 256, 8, 400)
        session.onBandwidthEstimate(event, 35, 250L, 42_000L)
        session.onVideoFrameProcessingOffset(event, -1800L, 3)
        repeat(300) { session.onDroppedVideoFrames(event, 2, 100L) }
        val result = session.snapshot()
        assertEquals("video", result.videoDecoderName)
        assertEquals(15L, result.audioDecoderInitMs)
        assertEquals(1, result.audioUnderrunCount)
        assertEquals(-600L, result.videoFrameProcessingOffsetAverageUs)
        assertEquals(600, result.droppedFrames)
        assertEquals(42_000L, result.bandwidthEstimateBps)
        assertEquals(305, result.eventCount)
        assertEquals(140, result.events.size)
        assertEquals(120, result.stutterSignals.size)
        assertEquals(220, result.rawEvents.size)
        assertEquals(result.events, result.exoEvents)
        assertEquals(result.events, result.deepExoEvents)
        assertEquals(result.rawEvents, result.rawEventLines)
    }

    @Test
    fun mpvCachesOnlySafeCountersAndRecordsFailuresAcrossRetries() {
        val session = MpvPlaybackIssueAnalytics()
        session.started()
        session.retry(403)
        session.started()
        session.sampleStats { if (it == "frame-drop-count") "23" else null }
        session.sampleStats { "45" }
        assertEquals(23, session.reportMpvStats?.droppedFrames)
        advance(5_100)
        session.sampleStats { "45" }
        assertEquals(45, session.reportMpvStats?.droppedFrames)
        session.failed("MPV_END_FILE", 401, "Unable to open https://host/secret")
        assertEquals(401, session.playbackIssueError()?.httpStatus)
        assertFalse(session.playbackIssueError().toString().contains("secret"))
        assertEquals(1, session.reportRetryCount)
        assertEquals("player_error", session.reportMpvEvents.last().name)
        session.retry()
        assertNull(session.playbackIssueError())
    }

    @Test
    fun networkSnapshotIncludesPendingTimingsAndResolvedHostWithoutSensitiveData() {
        val session = ExoPlaybackIssueAnalytics(null, null)
        val request = Request.Builder().url("https://origin.example/secret?token=secret")
            .header("Authorization", "Bearer secret").build()
        val call = OkHttpClient().newCall(request)
        val listener = session.connectionEvents.create(call)
        listener.callStart(call)
        listener.dnsStart(call, "origin.example")
        advance(40)
        val pending = session.snapshot().rawEvents.single()
        assertTrue("outcome=pending" in pending && "dns=40ms" in pending && "phase=dns" in pending)
        listener.dnsEnd(call, "origin.example", emptyList())
        listener.secureConnectStart(call)
        advance(30)
        listener.secureConnectEnd(call, null)
        val response = Response.Builder()
            .request(request.newBuilder().url("https://cdn.example/secret").build())
            .code(206).message("secret").protocol(Protocol.HTTP_1_1).header("Set-Cookie", "secret").build()
        listener.responseHeadersEnd(call, response)
        listener.responseBodyStart(call)
        advance(200)
        listener.responseBodyEnd(call, 800)
        listener.callEnd(call)
        val lines = session.snapshot().rawEventLines
        assertEquals("resolved_serving_host host=cdn.example", lines.first())
        val line = lines.last()
        assertTrue("outcome=ok" in line && "code=206" in line && "tls=30ms" in line)
        assertTrue("read=200ms bytes=800" in line && "total=270ms" in line)
        assertFalse(lines.toString().contains("secret"))
        assertTrue(ExoPlaybackIssueAnalytics(null, null).snapshot().rawEvents.isEmpty())
    }

    @Test
    fun networkHistoryIsBoundedAndDoesNotIncludeIpLiteralsOrExceptionMessages() {
        val history = PlaybackConnectionEvents()
        val request = Request.Builder().url("http://192.0.2.12/secret").build()
        val call = OkHttpClient().newCall(request)
        history.create(call).callStart(call)
        repeat(60) {
            val listener = history.create(call)
            listener.callStart(call)
            listener.callFailed(call, IOException("192.0.2.12/secret"))
        }
        val lines = history.rawLines()
        assertEquals(50, lines.size)
        assertTrue("outcome=pending" in lines.first())
        assertTrue("outcome=failed" in lines.last())
        assertFalse("secret" in lines.toString())
        assertFalse("192.0.2.12" in lines.toString())
    }

    @Test
    fun bufferedPercentageHandlesUnsetAndVeryLargeLiveTimestamps() {
        assertEquals(99, safeBufferedPercentage(9_999L, 10_000L))
        assertEquals(100, safeBufferedPercentage(0, 0))
        assertEquals(100, safeBufferedPercentage(1_535_769_691_039L, 10L))
        assertNull(safeBufferedPercentage(1L, C.TIME_UNSET))
        assertNull(safeBufferedPercentage(-1L, 10L))
    }

    private fun advance(millis: Long) = ShadowSystemClock.advanceBy(Duration.ofMillis(millis))
}
