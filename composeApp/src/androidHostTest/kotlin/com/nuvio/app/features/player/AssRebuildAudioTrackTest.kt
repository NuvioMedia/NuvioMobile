package com.nuvio.app.features.player

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** An ASS subtitle rendered as a video effect rebuilds the player; the audio track has to survive that. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssRebuildAudioTrackTest {
    @get:Rule
    val compose = createComposeRule()

    private val players = mutableListOf<FakeExoPlayer>()
    private lateinit var controller: PlayerEngineController
    private lateinit var previousSettings: PlayerSettingsUiState

    @BeforeTest
    fun setUp() {
        PlayerSettingsStorage.initialize(RuntimeEnvironment.getApplication())
        PlayerSettingsRepository.ensureLoaded()
        previousSettings = PlayerSettingsRepository.uiState.value
        PlayerSettingsRepository.setUseLibass(true)
        PlayerSettingsRepository.setLibassRenderMode("VIDEO_EFFECT")
        mockkStatic(LIBASS_COMPAT)
        every {
            any<ExoPlayer.Builder>().buildWithAssSupportCompat(any(), any(), any(), any(), any(), any())
        } answers { FakeExoPlayer().also(players::add).player }
    }

    @AfterTest
    fun tearDown() {
        unmockkStatic(LIBASS_COMPAT)
        PlayerSettingsRepository.setUseLibass(previousSettings.useLibass)
        PlayerSettingsRepository.setLibassRenderMode(previousSettings.libassRenderMode)
    }

    @Test
    fun embeddedAssSubtitleKeepsTheChosenAudioTrack() {
        openPlayerWithSecondAudioTrack()

        compose.runOnIdle {
            controller.selectSubtitleTrack(0)
            players.single().reportTracks()
        }

        assertRebuiltWithSecondAudioTrack()
        assertEquals(EMBEDDED_ASS, players.last().selected(C.TRACK_TYPE_TEXT))
    }

    @Test
    fun addonAssSubtitleKeepsTheChosenAudioTrack() {
        openPlayerWithSecondAudioTrack()
        reloadWithAddonSubtitle()

        // The reload starts on the default audio track, with the add-on subtitle already selected.
        compose.runOnIdle { players.single().reportTracks() }

        assertRebuiltWithSecondAudioTrack()
    }

    @Test
    fun trackChangeBeforeTheRebuildDoesNotUseUpTheChosenAudioTrack() {
        openPlayerWithSecondAudioTrack()
        reloadWithAddonSubtitle()

        compose.runOnIdle {
            players.single().reportTracks()
            // Restoring the audio track changes the tracks again before the new player is there.
            players.single().reportTracks()
        }

        assertRebuiltWithSecondAudioTrack()
    }

    @Test
    fun audioTrackChosenRightBeforeTheAddonSubtitleIsKept() {
        openPlayer()

        // A stored preference is restored like this, before the player has switched the audio track.
        compose.runOnIdle { controller.selectAudioTrack(1) }
        reloadWithAddonSubtitle()
        compose.runOnIdle { players.single().reportTracks() }

        assertRebuiltWithSecondAudioTrack()
    }

    @Test
    fun removingTheSubtitleWhileTheNewPlayerLoadsKeepsTheChosenAudioTrack() {
        openPlayerWithSecondAudioTrack()
        reloadWithAddonSubtitle()
        compose.runOnIdle { players.single().reportTracks() }

        compose.runOnIdle { controller.clearExternalSubtitle() }

        assertRebuiltWithSecondAudioTrack()
    }

    @Test
    fun automaticAudioTrackDoesNotOverrideNewLanguagePreferences() {
        openPlayer()
        compose.runOnIdle {
            controller.selectSubtitleTrack(0)
            players.single().reportTracks()
        }

        compose.runOnIdle { controller.applyAudioLanguagePreferences(listOf(SECOND_LANGUAGE)) }

        assertRebuiltWithSecondAudioTrack()
    }

    private fun openPlayer() {
        compose.setContent {
            PlatformPlayerSurface(
                sourceUrl = "https://example.test/video.mkv",
                playbackEngine = AndroidPlaybackEngine.ExoPlayer,
                onControllerReady = { controller = it },
                onSnapshot = {},
                onError = {},
            )
        }
        compose.runOnIdle {
            val player = players.single()
            player.reportTracks()
            assertEquals(FIRST_AUDIO, player.selected(C.TRACK_TYPE_AUDIO))
        }
    }

    private fun openPlayerWithSecondAudioTrack() {
        openPlayer()
        compose.runOnIdle {
            controller.selectAudioTrack(1)
            players.single().reportTracks()
            assertEquals(SECOND_AUDIO, players.single().selected(C.TRACK_TYPE_AUDIO))
        }
    }

    private fun reloadWithAddonSubtitle() {
        compose.runOnIdle { controller.setSubtitleUri("https://example.test/subtitle.ass") }
        compose.runOnIdle {
            // Media3 numbers the tracks per source once a subtitle is attached, so the old choice no longer matches.
            players.single().trackIdPrefix = "0:"
            players.single().hasAddonSubtitle = true
        }
    }

    private fun assertRebuiltWithSecondAudioTrack() {
        compose.runOnIdle {
            assertEquals(2, players.size, "the player was not rebuilt once")
            val (old, new) = players
            new.trackIdPrefix = old.trackIdPrefix
            new.hasAddonSubtitle = old.hasAddonSubtitle
            new.reportTracks()
            new.reportTracks()
            assertEquals(SECOND_AUDIO, new.selected(C.TRACK_TYPE_AUDIO))
        }
    }

    /** Selects tracks from its parameters like ExoPlayer: the chosen track, the preferred language or the default. */
    private class FakeExoPlayer {
        private val listeners = linkedSetOf<Player.Listener>()
        private var parameters: TrackSelectionParameters = TrackSelectionParameters.DEFAULT
        private var tracks = Tracks.EMPTY
        private var mediaItem: MediaItem? = null
        var trackIdPrefix = ""
        var hasAddonSubtitle = false

        val player: ExoPlayer = mockk(relaxed = true) {
            every { trackSelectionParameters } answers { parameters }
            every { trackSelectionParameters = any() } answers { parameters = firstArg() }
            every { currentTracks } answers { tracks }
            every { currentMediaItem } answers { mediaItem }
            every { setMediaItem(any()) } answers { mediaItem = firstArg() }
            every { setMediaItem(any(), any<Long>()) } answers { mediaItem = firstArg() }
            every { addListener(any()) } answers { listeners += firstArg<Player.Listener>() }
            every { removeListener(any()) } answers { listeners -= firstArg<Player.Listener>() }
            every { applicationLooper } returns Looper.getMainLooper()
            every { playbackState } returns Player.STATE_BUFFERING
            every { playbackParameters } returns PlaybackParameters.DEFAULT
            every { videoSize } returns VideoSize.UNKNOWN
            every { videoFormat } returns null
            every { audioFormat } returns null
            every { playerError } returns null
        }

        fun reportTracks() {
            val text = buildList {
                add(EMBEDDED_ASS to false)
                if (hasAddonSubtitle) add(ADDON_ASS to true)
            }
            tracks = Tracks(
                groups(MimeTypes.AUDIO_AAC, listOf(FIRST_AUDIO to true, SECOND_AUDIO to false)) +
                    groups(MimeTypes.TEXT_SSA, text),
            )
            listeners.toList().forEach { it.onTracksChanged(tracks) }
        }

        fun selected(type: Int): String? =
            tracks.groups.singleOrNull { it.type == type && it.isSelected }?.getTrackFormat(0)?.label

        private fun groups(mimeType: String, labels: List<Pair<String, Boolean>>): List<Tracks.Group> {
            val groups = labels.map { (label, _) ->
                val id = trackIdPrefix + label
                TrackGroup(id, Format.Builder().setId(id).setLabel(label).setLanguage(LANGUAGES[label]).setSampleMimeType(mimeType).build())
            }
            val selected = sequenceOf(
                groups.indexOfFirst { it in parameters.overrides },
                groups.indexOfFirst { it.type == C.TRACK_TYPE_AUDIO && it.getFormat(0).language in parameters.preferredAudioLanguages },
                labels.indexOfFirst { it.second },
            ).firstOrNull { it >= 0 }
            return groups.mapIndexed { index, group ->
                Tracks.Group(group, false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(index == selected))
            }
        }
    }

    private companion object {
        const val LIBASS_COMPAT = "com.nuvio.app.features.player.PlayerLibassCompatKt"
        const val FIRST_AUDIO = "First audio"
        const val SECOND_AUDIO = "Second audio"
        const val SECOND_LANGUAGE = "ja"
        val LANGUAGES = mapOf(FIRST_AUDIO to "en", SECOND_AUDIO to SECOND_LANGUAGE)
        const val EMBEDDED_ASS = "Embedded ASS"
        const val ADDON_ASS = "Add-on ASS"
    }
}
