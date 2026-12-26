package com.nuvio.app.features.player

import android.app.Application
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.media3.common.C
import androidx.media3.common.text.Cue
import androidx.media3.ui.SubtitleView
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DecoderFallbackSubtitleTest : ExoPlayerSurfaceTestBase() {
    @Test
    fun embeddedSubtitleStaysSelected() {
        openPlayer(audio("1", "Audio"), subtitle("2", "en"), subtitle("3", "fr"))
        compose.runOnIdle {
            controller.selectSubtitleTrack(1)
            players.single().reportTracks()
            players.single().failDecoder()
        }

        assertEquals("3", subtitleAfterFallback())
    }

    @Test
    fun subtitlesStayOff() {
        PlayerSettingsRepository.setPreferredSubtitleLanguage("en")
        PlayerSettingsRepository.setSubtitleStyle(SubtitleStyleState.DEFAULT.copy(useForcedSubtitles = false))
        openPlayer(audio("1", "Audio"), subtitle("2", "en"))
        compose.runOnIdle {
            assertEquals("2", players.single().selected(C.TRACK_TYPE_TEXT)?.id)
            controller.selectSubtitleTrack(-1)
            players.single().reportTracks()
            players.single().failDecoder()
        }

        assertNull(subtitleAfterFallback())
    }

    @Test
    fun subtitlePickedWhileTheNewPlayerLoadsReplacesTheOldOne() {
        openPlayer(audio("1", "Audio"), subtitle("2", "en"), subtitle("3", "fr"))
        compose.runOnIdle {
            controller.selectSubtitleTrack(1)
            players.single().reportTracks()
            players.single().failDecoder()
        }
        compose.runOnIdle { controller.selectSubtitleTrack(0) }

        assertEquals("2", subtitleAfterFallback())
    }

    @Test
    fun addonSubtitlePickedWhileTheNewPlayerLoadsReplacesTheEmbeddedOne() = withSubtitleServer { server ->
        openPlayer(audio("1", "Audio"), subtitle("2", "en"))
        compose.runOnIdle {
            controller.selectSubtitleTrack(0)
            players.single().reportTracks()
            players.single().failDecoder()
        }
        compose.runOnIdle { controller.setSubtitleUri(server.url("/subtitle.srt").toString()) }

        assertNull(subtitleAfterFallback())
        awaitShownSubtitle("Line")
    }

    @Test
    fun embeddedSubtitlePickedWhileTheNewPlayerLoadsReplacesTheAddonOne() = withSubtitleServer { server ->
        openPlayer(audio("1", "Audio"), subtitle("2", "en"), subtitle("3", "fr"))
        compose.runOnIdle { controller.setSubtitleUri(server.url("/subtitle.srt").toString()) }
        awaitShownSubtitle("Line")
        compose.runOnIdle { players.single().failDecoder() }
        compose.runOnIdle { controller.clearExternalSubtitleAndSelect(1) }

        assertEquals("3", subtitleAfterFallback())
        awaitShownSubtitle(null)
    }

    @Test
    fun loadedAddonSubtitleMovesToTheNewPlayer() = withSubtitleServer { server ->
        openPlayer(audio("1", "Audio"), subtitle("2", "en"))
        compose.runOnIdle { controller.setSubtitleUri(server.url("/subtitle.srt").toString()) }
        awaitShownSubtitle("Line")

        compose.runOnIdle { players.single().failDecoder() }

        assertNull(subtitleAfterFallback())
        awaitShownSubtitle("Line")
        // Loading it again would undo the timing AutoSync gave it.
        assertEquals(1, server.requestCount)
    }

    @Test
    fun addonSubtitleStillLoadingIsLoadedForTheNewPlayer() = withSubtitleServer(answerFirst = false) { server ->
        openPlayer(audio("1", "Audio"), subtitle("2", "en"))
        compose.runOnIdle { controller.setSubtitleUri(server.url("/subtitle.srt").toString()) }
        assertNotNull(server.takeRequest(10, TimeUnit.SECONDS))

        compose.runOnIdle { players.single().failDecoder() }

        assertNull(subtitleAfterFallback())
        awaitShownSubtitle("Line")
    }

    @Test
    fun addonAssSubtitleInTheMediaStaysSelected() {
        val url = "https://example.test/subtitle.ass"
        openPlayer(audio("1", "Audio"), subtitle("2", "en"))
        compose.runOnIdle { controller.setSubtitleUri(url) }
        compose.runOnIdle {
            players.single().reportTracks()
            assertEquals("1:" + addonSubtitleTrackId(url), players.single().selected(C.TRACK_TYPE_TEXT)?.id)
            players.single().failDecoder()
        }

        assertEquals("1:" + addonSubtitleTrackId(url), subtitleAfterFallback())
    }

    private fun withSubtitleServer(answerFirst: Boolean = true, test: (MockWebServer) -> Unit) {
        MockWebServer().use { server ->
            val body = "1\n00:00:00,000 --> 00:01:00,000\nLine\n"
            if (!answerFirst) server.enqueue(MockResponse.Builder().body(body).headersDelay(1, TimeUnit.MINUTES).build())
            repeat(2) { server.enqueue(MockResponse(body = body)) }
            server.start()
            test(server)
        }
    }

    private fun awaitShownSubtitle(text: String?) = compose.waitUntil(10_000) { shownSubtitle() == text }

    private fun shownSubtitle(): String? {
        val activity = (compose as AndroidComposeTestRule<*, *>).activity
        val view = activity.findViewById<SubtitleView>(androidx.media3.ui.R.id.exo_subtitles)
        val cues = SubtitleView::class.java.getDeclaredField("cues").apply { isAccessible = true }.get(view) as List<*>
        return cues.filterIsInstance<Cue>().singleOrNull()?.text?.toString()
    }

    private fun subtitleAfterFallback(): String? = compose.runOnIdle {
        assertEquals(2, players.size)
        val player = players.last()
        player.embeddedTracks = players.first().embeddedTracks
        player.reportTracks()
        player.reportTracks()
        player.selected(C.TRACK_TYPE_TEXT)?.id
    }
}
