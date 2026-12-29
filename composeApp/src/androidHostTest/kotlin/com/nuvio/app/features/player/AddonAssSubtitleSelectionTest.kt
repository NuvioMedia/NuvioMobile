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
class AddonAssSubtitleSelectionTest : ExoPlayerSurfaceTestBase() {
    @Test
    fun addonSubtitleIsSelectedWithoutAPreferredLanguage() = addonSubtitleIsSelected(SubtitleLanguageOption.NONE)

    @Test
    fun addonSubtitleIsSelectedDespiteAPreferredLanguage() = addonSubtitleIsSelected("en")

    private fun addonSubtitleIsSelected(preferredLanguage: String) {
        PlayerSettingsRepository.setLibassRenderMode("VIDEO_EFFECT")
        PlayerSettingsRepository.setPreferredSubtitleLanguage(preferredLanguage)
        openPlayer(audio("1", "Audio"), subtitle("2", "fr"))
        compose.runOnIdle {
            // What the player screen applies once it found no subtitle in the preferred language.
            controller.applySubtitlePreferences(
                preferredLanguage = preferredLanguage,
                secondaryPreferredLanguage = null,
                useForcedSubtitles = true,
                autoSelectionApplied = true,
                hasActiveSubtitle = false,
                useCustomSubtitles = false,
            )
            controller.setSubtitleUri(URL)
        }

        compose.runOnIdle {
            players.single().reportTracks()
            assertEquals("1:" + addonSubtitleTrackId(URL), players.single().selected(C.TRACK_TYPE_TEXT)?.id)
        }
        // Showing it rebuilds the player, which has to select it as well.
        compose.runOnIdle {
            assertEquals(2, players.size)
            players.last().embeddedTracks = players.first().embeddedTracks
            players.last().reportTracks()
            players.last().reportTracks()
            assertEquals("1:" + addonSubtitleTrackId(URL), players.last().selected(C.TRACK_TYPE_TEXT)?.id)
        }
    }

    private companion object {
        const val URL = "https://example.test/subtitle.ass"
    }
}
