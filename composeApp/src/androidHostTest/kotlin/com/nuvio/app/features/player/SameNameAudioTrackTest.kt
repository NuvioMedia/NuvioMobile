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
class SameNameAudioTrackTest : ExoPlayerSurfaceTestBase() {
    @Test
    fun reloadKeepsTheChosenOneOfTwoAudioTracksWithTheSameName() {
        PlayerSettingsRepository.setLibassRenderMode("OVERLAY")
        openPlayer(audio("1", "English", "en"), audio("2", "English", "en"))
        val player = players.single()
        compose.runOnIdle {
            controller.selectAudioTrack(1)
            player.reportTracks()
            controller.setSubtitleUri("https://example.test/subtitle.ass")
        }

        compose.runOnIdle {
            player.reportTracks()
            player.reportTracks()
            assertEquals("0:2", player.selected(C.TRACK_TYPE_AUDIO)?.id)
        }
    }

    @Test
    fun reloadFindsTheChosenAudioTrackByNameWhenTheOrderChanged() {
        PlayerSettingsRepository.setLibassRenderMode("OVERLAY")
        openPlayer(audio("1", "English", "en"), audio("2", "Commentary", "en"))
        val player = players.single()
        compose.runOnIdle {
            controller.selectAudioTrack(1)
            player.reportTracks()
            controller.setSubtitleUri("https://example.test/subtitle.ass")
        }

        compose.runOnIdle {
            player.embeddedTracks = player.embeddedTracks.reversed()
            player.reportTracks()
            player.reportTracks()
            assertEquals("0:2", player.selected(C.TRACK_TYPE_AUDIO)?.id)
        }
    }

    @Test
    fun reloadKeepsTheChosenOneOfTwoAudioTracksWithTheSameId() {
        PlayerSettingsRepository.setLibassRenderMode("OVERLAY")
        // SmoothStreaming numbers the tracks of every language from 0.
        openPlayer(audio("0", "English", "en"), audio("0", "Japanese", "ja"))
        val player = players.single()
        compose.runOnIdle { controller.setSubtitleUri("https://example.test/first.ass") }
        compose.runOnIdle {
            player.reportTracks()
            controller.selectAudioTrack(1)
            player.reportTracks()
            controller.setSubtitleUri("https://example.test/second.ass")
        }

        compose.runOnIdle {
            player.reportTracks()
            player.reportTracks()
            assertEquals("Japanese", player.selected(C.TRACK_TYPE_AUDIO)?.label)
        }
    }
}
