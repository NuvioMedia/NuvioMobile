package com.nuvio.app.features.player

import android.app.Application
import android.content.Context
import androidx.compose.ui.Modifier
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.WatchProgressStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayerSubtitleRestoreTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val episodeOneSubtitle = subtitle(1)
    private val episodeTwoSubtitle = subtitle(2)

    @Before
    fun initialize() {
        val context = RuntimeEnvironment.getApplication()
        listOf("nuvio_player_track_preferences", "nuvio_watch_progress", "nuvio_player_settings", "nuvio_personal_subtitle_choices").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        PlayerTrackPreferenceStorage.initialize(context)
        PlayerSettingsStorage.initialize(context)
        WatchProgressStorage.initialize(context)
        WatchProgressRepository.clearLocalState()
    }

    @After
    fun cleanup() {
        scope.cancel()
        WatchProgressRepository.clearLocalState()
    }

    @Test
    fun nextEpisodeReplacesManuallySelectedAddonSubtitle() {
        val runtime = runtime()
        runtime.persistAddonSubtitlePreference(episodeOneSubtitle)
        runtime.restorePersistedTrackPreferenceIfNeeded()
        assertTrue(runtime.isUserExplicitSubtitleSelection)

        val controller = advanceToEpisodeTwo(runtime)
        runtime.refreshTracks()
        runtime.refreshTracks()

        assertEquals("tt2026:1:2", runtime.activeVideoId)
        assertEquals(listOf(episodeTwoSubtitle.url), runtime.addonSubtitles.map { it.url })
        assertEquals(episodeTwoSubtitle.url, controller.subtitleUrls.lastOrNull())
    }

    @Test
    fun nextEpisodeSelectsCurrentSubtitleWithoutStoredManualSelection() {
        val runtime = runtime()
        val controller = advanceToEpisodeTwo(runtime)

        runtime.refreshTracks()

        assertEquals(listOf(episodeTwoSubtitle.url), controller.subtitleUrls)
    }

    @Test
    fun sameEpisodeRestoresItsStoredManualSelectionWhileOtherAddonsLoad() {
        runtime().persistAddonSubtitlePreference(episodeOneSubtitle)
        val reopened = runtime()
        val controller = RecordingController()
        reopened.playerController = controller
        reopened.isLoadingAddonSubtitles = true

        reopened.refreshTracks()

        assertEquals(listOf(episodeOneSubtitle.url), controller.subtitleUrls)
    }

    @Test
    fun restoreSelectsTheSavedProviderAsSoonAsItsSubtitlesArrive() {
        val runtime = runtime()
        runtime.persistAddonSubtitlePreference(episodeOneSubtitle)
        val controller = advanceToEpisodeTwo(runtime)
        val otherProvider = episodeTwoSubtitle.copy(url = "https://other.example/episode-2.srt", addonName = "Other")
        runtime.addonSubtitles = listOf(otherProvider)
        runtime.isLoadingAddonSubtitles = true

        runtime.refreshTracks()

        assertTrue(controller.subtitleUrls.isEmpty())
        assertFalse(runtime.trackPreferenceRestoreApplied)
        assertFalse(runtime.preferredSubtitleSelectionApplied)

        runtime.addonSubtitles = listOf(otherProvider, episodeTwoSubtitle)
        runtime.refreshTracks()

        assertEquals(listOf(episodeTwoSubtitle.url), controller.subtitleUrls)
        assertTrue(runtime.trackPreferenceRestoreApplied)

        runtime.isLoadingAddonSubtitles = false
        runtime.refreshTracks()

        assertEquals(listOf(episodeTwoSubtitle.url), controller.subtitleUrls)
    }

    @Test
    fun savedLanguageTakesPrecedenceOverGlobalLanguageAndTrackOrder() {
        val runtime = runtime()
        runtime.persistAddonSubtitlePreference(episodeOneSubtitle)
        val controller = advanceToEpisodeTwo(runtime)
        runtime.playerSettingsUiState = runtime.playerSettingsUiState.copy(preferredSubtitleLanguage = "fr")
        runtime.addonSubtitles = listOf(
            episodeTwoSubtitle.copy(url = "https://example.com/episode-2-fr.srt", language = "fr"),
            episodeTwoSubtitle,
        )

        runtime.refreshTracks()

        assertEquals(listOf(episodeTwoSubtitle.url), controller.subtitleUrls)
    }

    @Test
    fun missingSavedProviderFallsBackToCurrentEpisodeWithSameLanguage() {
        val runtime = runtime()
        runtime.persistAddonSubtitlePreference(episodeOneSubtitle)
        val controller = advanceToEpisodeTwo(runtime)
        val replacement = episodeTwoSubtitle.copy(addonName = "Other")
        runtime.addonSubtitles = listOf(replacement)
        runtime.isLoadingAddonSubtitles = true

        runtime.refreshTracks()

        assertTrue(controller.subtitleUrls.isEmpty())
        assertFalse(runtime.trackPreferenceRestoreApplied)

        runtime.isLoadingAddonSubtitles = false

        runtime.refreshTracks()

        assertEquals(listOf(replacement.url), controller.subtitleUrls)
    }

    @Test
    fun missingCurrentEpisodeSubtitlesNeverReopensTheSavedUrl() {
        val runtime = runtime()
        runtime.persistAddonSubtitlePreference(episodeOneSubtitle)
        val controller = advanceToEpisodeTwo(runtime)
        runtime.addonSubtitles = emptyList()

        runtime.refreshTracks()

        assertTrue(controller.subtitleUrls.isEmpty())
        assertFalse(runtime.isUserExplicitSubtitleSelection)
        assertTrue(runtime.trackPreferenceRestoreApplied)
    }

    @Test
    fun disabledSubtitlesStayDisabledOnNextEpisode() {
        val runtime = runtime()
        runtime.persistInternalSubtitlePreference(null)
        val controller = advanceToEpisodeTwo(runtime)

        runtime.refreshTracks()

        assertTrue(controller.subtitleUrls.isEmpty())
        assertEquals(listOf(-1), controller.subtitleSelections)
        assertTrue(runtime.isUserExplicitSubtitleSelection)
    }

    @Test
    fun preferredAddonSubtitleIsPickedWhenAddonsAnswerAfterTheFirstTrackScan() {
        val runtime = runtime()
        val controller = RecordingController()
        runtime.playerController = controller
        runtime.playerControllerSourceUrl = runtime.activeSourceUrl
        runtime.playbackSnapshot = PlayerPlaybackSnapshot(isLoading = false)
        runtime.addonSubtitles = emptyList()
        runtime.isLoadingAddonSubtitles = true

        runtime.refreshTracks()
        // The track retry effect stops once this is set, so it must stay open while add-ons load.
        assertFalse(runtime.preferredSubtitleSelectionApplied)

        runtime.addonSubtitles = listOf(episodeOneSubtitle)
        runtime.isLoadingAddonSubtitles = false
        runtime.refreshTracks()

        assertEquals(listOf(episodeOneSubtitle.url), controller.subtitleUrls)
    }

    @Test
    fun personalSubtitleWinsOverSavedRemotePreferenceAndChangesWithEpisode() {
        // Model a stored remote preference from an earlier player session, not a new
        // explicit choice made in the very session where the library is restored.
        runtime().persistAddonSubtitlePreference(episodeOneSubtitle)
        val runtime = runtime()
        val key = checkNotNull(runtime.personalSubtitleTarget)
        assertFalse(PersonalSubtitleStorage.isSuppressed(key), "Fresh episode must not inherit an opt-out")
        assertFalse(runtime.isUserExplicitSubtitleSelection)
        assertFalse(runtime.trackPreferenceRestoreApplied)
        val first = personalSubtitle(1)
        runtime.deviceSubtitleRestoreTarget = runtime.localSubtitleTarget
        runtime.deviceSubtitles = listOf(first)
        runtime.restoredDeviceSubtitle = first
        runtime.refreshTracks()
        assertEquals(first.url, (runtime.playerController as RecordingController).subtitleUrls.lastOrNull())
        val controller = advanceToEpisodeTwo(runtime)
        val second = personalSubtitle(2)
        runtime.deviceSubtitleRestoreTarget = runtime.localSubtitleTarget
        runtime.deviceSubtitles = listOf(second)
        runtime.restoredDeviceSubtitle = second
        runtime.refreshTracks()
        assertEquals(listOf(second.url), controller.subtitleUrls)
    }

    @Test
    fun manualOffSuppressesPersonalTrackOnSameEpisode() {
        val runtime = runtime()
        val key = checkNotNull(runtime.personalSubtitleTarget)
        val first = personalSubtitle(1)
        runtime.deviceSubtitleRestoreTarget = runtime.localSubtitleTarget
        runtime.deviceSubtitles = listOf(first)
        runtime.restoredDeviceSubtitle = first
        runtime.persistInternalSubtitlePreference(null)
        assertTrue(PersonalSubtitleStorage.isSuppressed(key))
        val reopened = runtime()
        reopened.deviceSubtitleRestoreTarget = reopened.localSubtitleTarget
        reopened.deviceSubtitles = listOf(first)
        reopened.restoredDeviceSubtitle = first
        reopened.refreshTracks()
        val controller = reopened.playerController as RecordingController
        assertTrue(controller.subtitleUrls.isEmpty())
        assertEquals(listOf(-1), controller.subtitleSelections)
        assertFalse(PersonalSubtitleStorage.isSuppressed(key.copy(episode = 2)))
    }

    @Test
    fun deletingActivePersonalSubtitleReturnsControlToOrdinarySelection() {
        val runtime = runtime()
        val first = personalSubtitle(1)
        runtime.deviceSubtitleRestoreTarget = runtime.localSubtitleTarget
        runtime.deviceSubtitles = listOf(first)
        runtime.restoredDeviceSubtitle = first
        runtime.refreshTracks()
        assertTrue(runtime.useCustomSubtitles)
        runtime.onPersonalSeasonDeleted()
        assertTrue(runtime.deviceSubtitles.isEmpty())
        assertFalse(runtime.useCustomSubtitles)
        assertFalse(runtime.isUserExplicitSubtitleSelection)
        assertFalse(runtime.trackPreferenceRestoreApplied)
    }

    private fun personalSubtitle(episode: Int) =
        PersonalSubtitleRecord("file:///personal-episode-$episode.srt", "Episode $episode.ar.srt", "ar")
            .toAddonSubtitle("Personal library")

    private fun advanceToEpisodeTwo(runtime: PlayerScreenRuntime): RecordingController {
        runtime.switchToEpisodeStream(
            StreamItem(url = "https://example.com/episode-2.mp4", addonName = "Test", addonId = "test"),
            MetaVideo(id = "tt2026:1:2", title = "Episode 2", season = 1, episode = 2),
        )
        runtime.resetIdentityStateIfNeeded()
        runtime.addonSubtitles = listOf(episodeTwoSubtitle)
        runtime.playbackSnapshot = PlayerPlaybackSnapshot(isLoading = false)
        return RecordingController().also {
            runtime.playerController = it
            runtime.playerControllerSourceUrl = runtime.activeSourceUrl
        }
    }

    private fun runtime() = PlayerScreenRuntime(
        PlayerScreenArgs(
            profileId = 1,
            title = "Series",
            sourceUrl = "https://example.com/episode-1.mp4",
            sourceAudioUrl = null,
            sourceHeaders = emptyMap(),
            sourceResponseHeaders = emptyMap(),
            streamType = null,
            providerName = "Test",
            streamTitle = "Episode 1",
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
            seasonNumber = 1,
            episodeNumber = 1,
            episodeTitle = "Episode 1",
            episodeThumbnail = null,
            contentType = "series",
            videoId = "tt2026:1:1",
            parentMetaId = "tt2026",
            parentMetaType = "series",
            providerAddonId = "test",
            torrentInfoHash = null,
            torrentFileIdx = null,
            torrentFilename = null,
            torrentTrackers = emptyList(),
            initialPositionMs = 0L,
            initialProgressFraction = null,
        ),
    ).apply {
        scope = this@PlayerSubtitleRestoreTest.scope
        // No audio tracks here, so forced subtitles would hold back the automatic pick.
        playerSettingsUiState = PlayerSettingsUiState(
            preferredSubtitleLanguage = "en",
            subtitleStyle = SubtitleStyleState(useForcedSubtitles = false),
        )
        addonSubtitles = listOf(episodeOneSubtitle)
        playerController = RecordingController()
        resetIdentityStateIfNeeded()
    }

    private fun subtitle(episode: Int) = AddonSubtitle(
        id = "episode-$episode",
        url = "https://example.com/episode-$episode.srt",
        language = "en",
        display = "English",
        addonName = "Test",
    )

    private class RecordingController : PlayerEngineController {
        val subtitleUrls = mutableListOf<String>()
        val subtitleSelections = mutableListOf<Int>()

        override fun setSubtitleUri(url: String) {
            subtitleUrls += url
        }

        override fun selectSubtitleTrack(index: Int) {
            subtitleSelections += index
        }

        override fun getAudioTracks() = emptyList<AudioTrack>()
        override fun getSubtitleTracks() = emptyList<SubtitleTrack>()
        override fun play() = Unit
        override fun pause() = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun seekBy(offsetMs: Long) = Unit
        override fun retry() = Unit
        override fun setPlaybackSpeed(speed: Float) = Unit
        override fun applyAudioLanguagePreferences(languages: List<String>) = Unit
        override fun selectAudioTrack(index: Int) = Unit
        override fun clearExternalSubtitle() = Unit
        override fun clearExternalSubtitleAndSelect(trackIndex: Int) = Unit
    }
}
