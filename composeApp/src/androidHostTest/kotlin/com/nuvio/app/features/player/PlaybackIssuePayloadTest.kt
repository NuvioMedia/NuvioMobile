package com.nuvio.app.features.player

import androidx.compose.ui.Modifier
import com.nuvio.app.features.p2p.P2pStreamingState
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackIssuePayloadTest {
    @Test
    fun explicitOptInAndCurrentSourceAreRequired() = runTest {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        val diagnostics = PlaybackIssueDiagnostics()
        assertFailsWith<IllegalStateException> {
            runtime.buildPlaybackIssueReport(diagnostics, AndroidPlaybackEngine.ExoPlayer)
        }
        runtime.apply {
            playerSettingsUiState = playerSettingsUiState.copy(playbackIssueReportsEnabled = true)
            activeVideoId = "series:1:3"
            activeSeasonNumber = 1
            activeEpisodeNumber = 3
            activeSourceUrl = "https://cdn.example/episode.mkv?token=private"
            activeSourceHeaders = mapOf("Authorization" to "Bearer private")
            activeSourceResponseHeaders = mapOf("Set-Cookie" to "private")
            activeStreamTitle = "Source 2"
            activeProviderName = "Provider 2"
            selectedAudioIndex = 10
            audioTracks = listOf(AudioTrack(10, "1", "Stereo", "tr"))
            errorMessage = "Could not load https://cdn.example/private"
        }
        diagnostics.stage("error", runtime.errorMessage)
        val report = runtime.buildPlaybackIssueReport(diagnostics, AndroidPlaybackEngine.ExoPlayer)
        assertEquals(1, report.schemaVersion)
        assertEquals("series:1:3", report.content.videoId)
        assertEquals(3, report.content.episode)
        assertEquals("cdn.example", report.stream.host)
        assertEquals("Source 2", report.stream.streamName)
        assertEquals("Provider 2", report.stream.addonName)
        assertEquals(listOf("authorization"), report.stream.requestHeaderNames)
        assertEquals(listOf("set-cookie"), report.stream.responseHeaderNames)
        assertEquals("Stereo | tr", report.player.audioTrack)
        assertEquals("playback_error", report.loading.reportReason)
        assertEquals("EXOPLAYER", report.player.engine)
        assertEquals("EXOPLAYER", report.playbackSettings?.resolvedInternalPlayerEngine)
        assertEquals(report.loading.events, report.playbackAnalytics?.startupStages)
        val body = Json { encodeDefaults = true }.encodeToString(report)
        assertFalse("private" in body || "https://" in body)
    }

    @Test
    fun torrentStartupBeforeTheEngineExistsIncludesPeerStats() = runTest {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs()).apply {
            playerSettingsUiState = playerSettingsUiState.copy(playbackIssueReportsEnabled = true)
            activeTorrentInfoHash = "private"
            p2pStreamingState = P2pStreamingState.Connecting(peers = 9, seeds = 3, downloadSpeed = 1024)
        }
        val diagnostics = PlaybackIssueDiagnostics(0) { 45_000L }
        diagnostics.stage("torrent_starting_engine")
        val report = runtime.buildPlaybackIssueReport(diagnostics, AndroidPlaybackEngine.Libmpv)
        assertTrue(report.player.isTorrentStream)
        assertEquals("MVP_PLAYER", report.player.engine)
        assertEquals("loading_stall", report.loading.reportReason)
        assertEquals(9, report.loading.torrentPeers)
        assertEquals(3, report.loading.torrentSeeds)
        assertEquals(1024L, report.loading.torrentDownloadSpeed)
        assertFalse(report.loading.exoPlayerCreated || report.loading.mpvAttached)
        assertFalse("private" in Json.encodeToString(report))
    }

    private fun testPlayerScreenArgs() = PlayerScreenArgs(
        profileId = 1,
        title = "Title",
        sourceUrl = "https://example.com/video.mp4",
        sourceAudioUrl = null,
        sourceHeaders = emptyMap(),
        sourceResponseHeaders = emptyMap(),
        streamType = null,
        providerName = "Provider",
        streamTitle = "Source",
        streamSubtitle = null,
        initialBingeGroup = null,
        pauseDescription = null,
        onBack = {},
        onOpenInExternalPlayer = null,
        onOpenExternalUrl = null,
        modifier = Modifier,
        logo = null,
        poster = null,
        background = null,
        seasonNumber = null,
        episodeNumber = null,
        episodeTitle = null,
        episodeThumbnail = null,
        contentType = "movie",
        videoId = "tt1234567",
        parentMetaId = "tt1234567",
        parentMetaType = "movie",
        providerAddonId = null,
        torrentInfoHash = null,
        torrentFileIdx = null,
        torrentFilename = null,
        torrentTrackers = emptyList(),
        initialPositionMs = 0L,
        initialProgressFraction = null,
    )
}
