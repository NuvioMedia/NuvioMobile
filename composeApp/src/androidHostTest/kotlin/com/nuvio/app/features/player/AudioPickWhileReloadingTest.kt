package com.nuvio.app.features.player

import android.app.Application
import androidx.media3.common.C
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AudioPickWhileReloadingTest : ExoPlayerSurfaceTestBase() {
    @Test
    fun audioTrackPickedWhileTheVideoReloadsIsSelected() {
        PlayerSettingsRepository.setLibassRenderMode("OVERLAY")
        openPlayer(audio("1", "First", "en"), audio("2", "Second", "ja"))
        val player = players.single()
        // Any reload empties the track list; attaching this subtitle is one.
        compose.runOnIdle { controller.setSubtitleUri("https://example.test/subtitle.ass") }

        compose.runOnIdle {
            controller.selectAudioTrack(1)
            player.reportTracks()
            player.reportTracks()
            assertEquals("0:2", player.selected(C.TRACK_TYPE_AUDIO)?.id)
        }
    }

    @Test
    fun audioTrackPickedBeforeTheOrderChangesIsSelected() {
        openPlayer(audio("1", "First", "en"), audio("2", "Second", "ja"))
        compose.runOnIdle { players.single().failDecoder() }

        compose.runOnIdle {
            assertEquals(2, players.size)
            val player = players.last()
            controller.selectAudioTrack(1)
            // The other decoders can handle other tracks, which are listed first then.
            player.embeddedTracks = players.first().embeddedTracks.reversed()
            player.reportTracks()
            player.reportTracks()
            assertEquals("2", player.selected(C.TRACK_TYPE_AUDIO)?.id)
        }
    }

    @Test
    fun audioTrackSharingItsIdIsSelectedByPosition() {
        // SmoothStreaming numbers the tracks of every language from 0.
        openPlayer(audio("0", "English", "en"), audio("0", "Japanese", "ja"))
        compose.runOnIdle { players.single().failDecoder() }

        compose.runOnIdle {
            val player = players.last()
            controller.selectAudioTrack(1)
            player.embeddedTracks = players.first().embeddedTracks
            player.reportTracks()
            player.reportTracks()
            assertEquals("Japanese", player.selected(C.TRACK_TYPE_AUDIO)?.label)
        }
    }
}
