package com.nuvio.app.features.player

import android.os.Looper
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.TrackSelector
import com.google.common.base.Supplier
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.Rule
import org.robolectric.RuntimeEnvironment
import kotlin.test.AfterTest
import kotlin.test.BeforeTest

/** Runs the real ExoPlayer surface on players that load nothing: a test reports their tracks and states. */
abstract class ExoPlayerSurfaceTestBase {
    @get:Rule
    val compose = createComposeRule()

    internal val players = mutableListOf<FakeExoPlayer>()
    internal lateinit var controller: PlayerEngineController
    private lateinit var previousSettings: PlayerSettingsUiState

    @BeforeTest
    fun setUpPlayers() {
        PlayerSettingsStorage.initialize(RuntimeEnvironment.getApplication())
        PlayerSettingsRepository.ensureLoaded()
        previousSettings = PlayerSettingsRepository.uiState.value
        PlayerSettingsRepository.setUseLibass(true)
        mockkStatic(LIBASS_COMPAT)
        every {
            any<ExoPlayer.Builder>().buildWithAssSupportCompat(any(), any(), any(), any(), any(), any())
        } answers { FakeExoPlayer(firstArg()).also(players::add).player }
    }

    @AfterTest
    fun tearDownPlayers() {
        unmockkStatic(LIBASS_COMPAT)
        PlayerSettingsRepository.setUseLibass(previousSettings.useLibass)
        PlayerSettingsRepository.setLibassRenderMode(previousSettings.libassRenderMode)
        PlayerSettingsRepository.setPreferredSubtitleLanguage(previousSettings.preferredSubtitleLanguage)
        PlayerSettingsRepository.setSubtitleStyle(previousSettings.subtitleStyle)
    }

    internal fun openPlayer(vararg tracks: Format) {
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
            players.single().embeddedTracks = tracks.toList()
            players.single().reportTracks()
        }
    }

    internal fun audio(id: String, label: String, language: String? = null): Format =
        Format.Builder().setId(id).setLabel(label).setLanguage(language).setSampleMimeType(MimeTypes.AUDIO_AAC).build()

    internal fun subtitle(id: String, language: String? = null, mimeType: String = MimeTypes.APPLICATION_SUBRIP): Format =
        Format.Builder().setId(id).setLabel(id).setLanguage(language).setSampleMimeType(mimeType).build()

    private companion object {
        const val LIBASS_COMPAT = "com.nuvio.app.features.player.PlayerLibassCompatKt"
    }
}

/** Selects tracks with the app's own track selector, but reports them only when a test asks for it. */
internal class FakeExoPlayer(builder: ExoPlayer.Builder) {
    private val appSelector: TrackSelector = builder.trackSelector().also { it.init({}, mockk(relaxed = true)) }
    private val listeners = linkedSetOf<Player.Listener>()
    private var mediaItem: MediaItem? = null
    private var tracks = Tracks.EMPTY
    private var state = Player.STATE_BUFFERING

    var embeddedTracks = emptyList<Format>()
    var positionMs = 0L
    var startPositionMs: Long? = null
        private set

    val player: ExoPlayer = mockk(relaxed = true) {
        every { trackSelectionParameters } answers { appSelector.parameters }
        every { trackSelectionParameters = any() } answers {
            appSelector.parameters = firstArg<TrackSelectionParameters>()
        }
        every { currentTracks } answers { tracks }
        every { currentMediaItem } answers { mediaItem }
        every { setMediaItem(any()) } answers { open(firstArg(), null) }
        every { setMediaItem(any(), any<Long>()) } answers { open(firstArg(), secondArg()) }
        every { currentPosition } answers { positionMs }
        every { addListener(any()) } answers { listeners += firstArg<Player.Listener>() }
        every { removeListener(any()) } answers { listeners -= firstArg<Player.Listener>() }
        every { applicationLooper } returns Looper.getMainLooper()
        every { playbackState } answers { state }
        every { playbackParameters } returns PlaybackParameters.DEFAULT
        every { videoSize } returns VideoSize.UNKNOWN
        every { videoFormat } returns null
        every { audioFormat } returns null
        every { playerError } returns null
    }

    /** Selects tracks with the current parameters. Attached subtitles become extra sources, which renames the tracks. */
    fun reportTracks() {
        val attached = mediaItem?.localConfiguration?.subtitleConfigurations.orEmpty()
        val formats = if (attached.isEmpty()) {
            embeddedTracks
        } else {
            embeddedTracks.map { it.buildUpon().setId("0:${it.id}").build() } +
                attached.mapIndexed { index, config ->
                    Format.Builder()
                        .setId("${index + 1}:${config.id}")
                        .setLanguage(config.language)
                        .setSelectionFlags(config.selectionFlags)
                        .setRoleFlags(config.roleFlags)
                        .setSampleMimeType(MimeTypes.APPLICATION_MEDIA3_CUES)
                        .setCodecs(config.mimeType)
                        .build()
                }
        }
        tracks = appSelector.selectTracks(
            arrayOf(Renderer(C.TRACK_TYPE_AUDIO), Renderer(C.TRACK_TYPE_TEXT)),
            TrackGroupArray(*formats.map { TrackGroup(it.id!!, it) }.toTypedArray()),
            MediaSource.MediaPeriodId(Any()),
            Timeline.EMPTY,
        ).tracks
        listeners.toList().forEach { it.onTracksChanged(tracks) }
    }

    fun reportState(playbackState: Int) {
        state = playbackState
        listeners.toList().forEach { it.onPlaybackStateChanged(playbackState) }
    }

    fun failDecoder() {
        state = Player.STATE_IDLE
        val error = ExoPlaybackException.createForUnexpected(
            RuntimeException("decoder"),
            PlaybackException.ERROR_CODE_DECODING_FAILED,
        )
        listeners.toList().forEach { it.onPlayerError(error) }
    }

    fun selected(type: Int): Format? =
        tracks.groups.singleOrNull { it.type == type && it.isSelected }?.getTrackFormat(0)

    private fun open(item: MediaItem, positionMs: Long?) {
        mediaItem = item
        startPositionMs = positionMs
        tracks = Tracks.EMPTY
        state = Player.STATE_BUFFERING
    }

    private class Renderer(private val type: Int) : RendererCapabilities {
        override fun getName() = "Fake"
        override fun getTrackType() = type
        override fun supportsMixedMimeTypeAdaptation() = RendererCapabilities.ADAPTIVE_NOT_SUPPORTED
        override fun supportsFormat(format: Format): Int = RendererCapabilities.create(
            if (MimeTypes.getTrackType(format.sampleMimeType) == type) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE,
        )
    }

    private companion object {
        fun ExoPlayer.Builder.trackSelector(): TrackSelector {
            val field = ExoPlayer.Builder::class.java.getDeclaredField("trackSelectorSupplier")
            field.isAccessible = true
            return (field.get(this) as Supplier<*>).get() as TrackSelector
        }
    }
}
