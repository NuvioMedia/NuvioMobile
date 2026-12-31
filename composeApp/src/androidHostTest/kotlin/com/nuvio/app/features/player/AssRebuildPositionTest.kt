package com.nuvio.app.features.player

import android.app.Application
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssRebuildPositionTest : ExoPlayerSurfaceTestBase() {
    @Test
    fun newPlayerStartsWhereTheOldOneWasWhenThatOneGetsReadyLate() {
        PlayerSettingsRepository.setLibassRenderMode("VIDEO_EFFECT")
        openPlayer(audio("1", "Audio"), subtitle("2", mimeType = MimeTypes.TEXT_SSA))

        compose.runOnIdle {
            val player = players.single()
            player.positionMs = 2_400_000L
            controller.selectSubtitleTrack(0)
            player.reportTracks()
            // The new player is only created with the next frame.
            player.reportState(Player.STATE_READY)
        }

        compose.runOnIdle {
            assertEquals(2, players.size)
            assertEquals(2_400_000L, players.last().startPositionMs)
        }
    }
}
