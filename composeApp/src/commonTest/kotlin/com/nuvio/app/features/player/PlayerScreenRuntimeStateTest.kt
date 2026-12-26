package com.nuvio.app.features.player

import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.Modifier
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamsUiState
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PlayerScreenRuntimeStateTest {

    @AfterTest
    fun tearDown() {
        WatchProgressRepository.clearLocalState()
    }

    @Test
    fun providerRowSurvivesRuntimeResolutionAndPlaybackOptionSynchronization() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        val providers = listOf("OpenSubtitles v3", "AIOStreams | ElfHosted", "Third provider")
        runtime.addonSubtitles = providers.map { provider ->
            AddonSubtitle(
                id = "11742948",
                url = "https://example.com/shared.srt",
                language = "ind",
                display = "Indonesian",
                addonName = provider,
            )
        }
        val options = buildSubtitleSelectionOptions("id", emptyList(), runtime.visibleAddonSubtitles)
            .filterIsInstance<SubtitleSelectionOption.Addon>()
        assertEquals(3, options.size)
        assertEquals(3, options.map { it.id }.distinct().size)

        // The row callback writes selectionKey; the modal later replaces its pending
        // option with selectedSubtitleOptionId derived from the runtime's resolved addon.
        // Starting with B reproduces the first-tap jump, not just the warm A/B case.
        for (index in listOf(1, 0, 1, 0, 1, 2)) {
            val tapped = options[index]
            runtime.selectedAddonSubtitleId = tapped.subtitle.selectionKey
            runtime.selectedSubtitleIndex = -1

            val effective = runtime.selectedAddonSubtitle
            assertEquals(providers[index], effective?.addonName)
            assertEquals("https://example.com/shared.srt", effective?.url)
            assertEquals(tapped.id, selectedSubtitleOptionId(emptyList(), -1, effective))
        }

        // Off -> B must not synchronize the highlight back to provider A.
        runtime.selectedAddonSubtitleId = null
        assertNull(runtime.selectedAddonSubtitle)
        assertNull(selectedSubtitleOptionId(emptyList(), -1, runtime.selectedAddonSubtitle))
        runtime.selectedAddonSubtitleId = options[1].subtitle.selectionKey
        assertEquals("AIOStreams | ElfHosted", runtime.selectedAddonSubtitle?.addonName)
        assertEquals(options[1].id, selectedSubtitleOptionId(emptyList(), -1, runtime.selectedAddonSubtitle))
    }

    @Test
    fun legacyUrlSelectionRemainsReadableUntilAProviderRowIsSelected() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        val first = AddonSubtitle("shared", "https://example.com/shared.srt", "en", "English", "First")
        val second = first.copy(addonName = "Second")
        runtime.addonSubtitles = listOf(first, second)
        runtime.selectedAddonSubtitleId = first.url
        assertEquals(first, runtime.selectedAddonSubtitle)
        assertEquals(first.url, runtime.selectedAddonSubtitleId)

        runtime.selectedAddonSubtitleId = second.selectionKey
        assertEquals(second, runtime.selectedAddonSubtitle)
        runtime.addonSubtitles = listOf(second.copy(), first.copy())
        assertEquals(second, runtime.selectedAddonSubtitle)
    }

    @Test
    fun controlsStartHidden() {
        assertFalse(PlayerScreenRuntime(testPlayerScreenArgs()).controlsVisible)
    }

    @Test
    fun subtitleAppearanceUpdatesWithoutAPlaybackSnapshot() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        val visibleStyle = derivedStateOf { runtime.subtitleStyle }
        assertEquals(SubtitleAppearance(), visibleStyle.value.appearance)
        val style = runtime.subtitleStyle.copy(appearance = SubtitleAppearance(fontId = "serif", shadowEnabled = true))
        runtime.playerSettingsUiState = runtime.playerSettingsUiState.copy(subtitleStyle = style)
        assertEquals(style, visibleStyle.value)
    }

    @Test
    fun endedSnapshotRetainsDurationOnlyForTheSamePlayback() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        runtime.updatePlaybackSnapshot(PlayerPlaybackSnapshot(durationMs = 30_000L))
        runtime.updatePlaybackSnapshot(PlayerPlaybackSnapshot(isLoading = false, isEnded = true))
        assertEquals(30_000L, runtime.playbackSnapshot.durationMs)
        assertFalse(runtime.isAtNextEpisodeThreshold())

        runtime.activeSourceUrl = "https://example.com/another.mp4"
        runtime.updatePlaybackSnapshot(PlayerPlaybackSnapshot())
        assertEquals(0L, runtime.playbackSnapshot.durationMs)

        runtime.updatePlaybackSnapshot(
            PlayerPlaybackSnapshot(isLoading = false, isPlaying = true, positionMs = 120_800L, durationMs = 121_000L),
        )
        runtime.updatePlaybackSnapshot(PlayerPlaybackSnapshot(isLoading = false, isEnded = true, positionMs = 121_000L))
        assertTrue(runtime.isAtNextEpisodeThreshold())
    }

    @Test
    fun shortErrorClipsDoNotStartOrCompleteScrobbling() = runTest {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs()).apply { scope = backgroundScope }
        runtime.updatePlaybackSnapshot(PlayerPlaybackSnapshot(
            isLoading = false, isPlaying = true, positionMs = 29_000L, durationMs = 30_000L,
        ))
        runtime.emitTrackingScrobbleStart()
        assertFalse(runtime.hasRequestedScrobbleStartForCurrentItem)
        runtime.emitStopScrobbleForCurrentProgress()
        assertFalse(runtime.hasSentCompletionScrobbleForCurrentItem)

        runtime.hasRequestedScrobbleStartForCurrentItem = true
        runtime.scrobbleStartRequestGeneration = 1L
        runtime.emitTrackingScrobblePause()
        runtime.emitTrackingScrobbleStop()
        assertEquals(1L, runtime.scrobbleStartRequestGeneration)
    }

    @Test
    fun bufferedScrubKeepsReleasedPositionUntilThePlayerAcknowledgesIt() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        val buffering = PlayerPlaybackSnapshot(isLoading = true, positionMs = 30_000L, durationMs = 120_000L)
        runtime.playbackSnapshot = buffering
        runtime.isScrubbingTimeline = true
        runtime.scrubbingPositionMs = 80_000L

        runtime.finishTimelineScrub(80_000L)
        assertFalse(runtime.isScrubbingTimeline)
        assertEquals(80_000L, runtime.scrubbingPositionMs)
        runtime.updatePlaybackSnapshot(buffering)
        assertEquals(80_000L, runtime.scrubbingPositionMs)
        runtime.updatePlaybackSnapshot(buffering.copy(positionMs = 30_250L))
        assertEquals(80_000L, runtime.scrubbingPositionMs)

        runtime.updatePlaybackSnapshot(buffering.copy(positionMs = 80_000L))
        assertNull(runtime.scrubbingPositionMs)
        assertEquals(80_000L, runtime.playbackSnapshot.positionMs)
    }

    @Test
    fun backwardScrubAlsoKeepsTheTargetDuringBuffering() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        val buffering = PlayerPlaybackSnapshot(isLoading = true, positionMs = 90_000L, durationMs = 120_000L)
        runtime.playbackSnapshot = buffering

        runtime.finishTimelineScrub(20_000L)
        runtime.updatePlaybackSnapshot(buffering)
        assertEquals(20_000L, runtime.scrubbingPositionMs)

        runtime.updatePlaybackSnapshot(buffering.copy(positionMs = 20_100L))
        assertNull(runtime.scrubbingPositionMs)
    }

    @Test
    fun bufferingEndReleasesThePreviewEvenWhenThePlayerLandsOnAnotherKeyframe() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        runtime.playbackSnapshot = PlayerPlaybackSnapshot(isLoading = true, positionMs = 30_000L)
        runtime.finishTimelineScrub(80_000L)

        runtime.updatePlaybackSnapshot(PlayerPlaybackSnapshot(isLoading = false, positionMs = 78_000L))

        assertNull(runtime.scrubbingPositionMs)
        assertEquals(78_000L, runtime.playbackSnapshot.positionMs)
    }

    @Test
    fun activePlaybackKeepsItsExistingScrubReleaseBehavior() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        runtime.playbackSnapshot = PlayerPlaybackSnapshot(isLoading = false, isPlaying = true, positionMs = 30_000L)
        runtime.isScrubbingTimeline = true
        runtime.scrubbingPositionMs = 80_000L

        runtime.finishTimelineScrub(80_000L)

        assertFalse(runtime.isScrubbingTimeline)
        assertNull(runtime.scrubbingPositionMs)
        assertEquals(30_000L to 80_000L, runtime.lastManualSkipSeekPositions)
    }

    @Test
    fun oldSeekUpdatesDoNotOverrideANewerScrub() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        runtime.playbackSnapshot = PlayerPlaybackSnapshot(isLoading = true, positionMs = 30_000L)
        runtime.finishTimelineScrub(80_000L)
        runtime.isScrubbingTimeline = true
        runtime.scrubbingPositionMs = 100_000L

        runtime.updatePlaybackSnapshot(PlayerPlaybackSnapshot(isLoading = false, positionMs = 80_000L))

        assertTrue(runtime.isScrubbingTimeline)
        assertEquals(100_000L, runtime.scrubbingPositionMs)
    }

    @Test
    fun tappingNextEpisodeDuringSearchKeepsTheCurrentJob() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        val job = Job()
        runtime.nextEpisodeAutoPlayJob = job
        runtime.nextEpisodeAutoPlaySearching = true

        runtime.playNextEpisode()

        assertSame(job, runtime.nextEpisodeAutoPlayJob)
        assertTrue(job.isActive)
        job.cancel()
    }

    @Test
    fun tappingNextEpisodeDuringCountdownKeepsTheCurrentJob() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        val job = Job()
        runtime.nextEpisodeAutoPlayJob = job
        runtime.nextEpisodeAutoPlayCountdown = 2

        runtime.playNextEpisode()

        assertSame(job, runtime.nextEpisodeAutoPlayJob)
        assertTrue(job.isActive)
        job.cancel()
    }

    @Test
    fun parentalGuideDoesNotRevealPlaybackControls() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        runtime.parentalWarnings = listOf(ParentalWarning(label = "Violence", severity = "Mild"))

        runtime.tryShowParentalGuide()

        assertTrue(runtime.showParentalGuide)
        assertFalse(runtime.controlsVisible)
    }

    @Test
    fun sourceFilterUpdatesInvalidateUiWithoutPlaybackUpdates() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        val selectedFilter = derivedStateOf { runtime.sourceStreamsState.selectedFilter }

        assertNull(selectedFilter.value)

        runtime.sourceStreamsState = StreamsUiState(selectedFilter = "addon-id")

        assertEquals("addon-id", selectedFilter.value)
    }

    @Test
    fun addonSubtitleUpdatesInvalidateUiWithoutPlaybackUpdates() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        val visible = derivedStateOf { runtime.addonSubtitles.map { it.id } to runtime.isLoadingAddonSubtitles }

        assertEquals(emptyList<String>() to false, visible.value)

        runtime.isLoadingAddonSubtitles = true
        runtime.addonSubtitles = listOf(AddonSubtitle(id = "ro", url = "https://example.com/ro.srt", language = "ro", display = "Romanian"))

        assertEquals(listOf("ro") to true, visible.value)
    }

    @Test
    fun episodeFilterUpdatesInvalidateUiWithoutPlaybackUpdates() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        val selectedFilter = derivedStateOf { runtime.episodeStreamsRepoState.selectedFilter }

        assertNull(selectedFilter.value)

        runtime.episodeStreamsRepoState = StreamsUiState(selectedFilter = "addon-id")

        assertEquals("addon-id", selectedFilter.value)
    }

    @Test
    fun restoredLaunchResumesFromTheCurrentPosition() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs().copy(initialPositionMs = 351_000L))

        assertEquals(351_000L, runtime.currentLaunch(testPlayerLaunch()).initialPositionMs)

        runtime.initialSeekApplied = true
        runtime.updatePlaybackSnapshot(
            PlayerPlaybackSnapshot(isPlaying = true, positionMs = 442_000L, durationMs = 1_200_000L),
        )

        assertEquals(442_000L, runtime.currentLaunch(testPlayerLaunch()).initialPositionMs)
    }

    @Test
    fun restoredLaunchFollowsTheActiveEpisode() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        runtime.updatePlaybackSnapshot(
            PlayerPlaybackSnapshot(isPlaying = true, positionMs = 442_000L, durationMs = 1_200_000L),
        )
        runtime.activeSourceUrl = "https://example.com/episode-2.mp4"
        runtime.activeVideoId = "tt1234567:1:2"
        runtime.activeSeasonNumber = 1
        runtime.activeEpisodeNumber = 2
        runtime.activeInitialPositionMs = 60_000L

        val launch = runtime.currentLaunch(testPlayerLaunch())

        assertEquals("https://example.com/episode-2.mp4", launch.sourceUrl)
        assertEquals("tt1234567:1:2", launch.videoId)
        assertEquals(1, launch.seasonNumber)
        assertEquals(2, launch.episodeNumber)
        assertEquals(60_000L, launch.initialPositionMs)
    }

    @Test
    fun seekScrobbleUpdate_requiresActiveIncompletePlayback() {
        assertTrue(
            shouldUpdateTrackingScrobbleAfterSeek(
                hasActiveScrobble = true,
                progressPercent = 50f,
            ),
        )
        assertFalse(
            shouldUpdateTrackingScrobbleAfterSeek(
                hasActiveScrobble = false,
                progressPercent = 50f,
            ),
        )
        assertFalse(
            shouldUpdateTrackingScrobbleAfterSeek(
                hasActiveScrobble = true,
                progressPercent = 80f,
            ),
        )
    }

    @Test
    fun stopScrobble_closesActiveSessionBelowOnePercent() {
        assertTrue(
            shouldSendStopScrobble(
                hasActiveScrobble = true,
                progressPercent = 0f,
            ),
        )
        assertTrue(
            shouldSendStopScrobble(
                hasActiveScrobble = true,
                progressPercent = 0.5f,
            ),
        )
    }

    @Test
    fun stopScrobble_skipsEarlyProgressWithoutActiveSession() {
        assertFalse(
            shouldSendStopScrobble(
                hasActiveScrobble = false,
                progressPercent = 0.5f,
            ),
        )
        assertFalse(
            shouldSendStopScrobble(
                hasActiveScrobble = false,
                progressPercent = 79.99f,
            ),
        )
    }

    @Test
    fun stopScrobble_allowsCompletionWithoutActiveSession() {
        assertTrue(
            shouldSendStopScrobble(
                hasActiveScrobble = false,
                progressPercent = 80f,
            ),
        )
        assertTrue(
            shouldSendStopScrobble(
                hasActiveScrobble = false,
                progressPercent = 100f,
            ),
        )
    }

    @Test
    fun stillWatchingPromptPausesLikeAManualPause() = runTest {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs()).apply { scope = backgroundScope }
        runtime.enterStillWatchingPrompt()
        assertFalse(runtime.shouldPlay)
        assertEquals(STILL_WATCHING_COUNTDOWN_SECONDS, runtime.stillWatchingCountdown)
    }

    @Test
    fun stillWatchingPromptIgnoresThePlayingSnapshotFromBeforeItsPause() = runTest {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs()).apply { scope = backgroundScope }
        runtime.enterStillWatchingPrompt()
        runtime.onStillWatchingPlaybackChanged(isPlaying = true)
        assertEquals(STILL_WATCHING_COUNTDOWN_SECONDS, runtime.stillWatchingCountdown)
    }

    @Test
    fun resumingPlaybackAnswersTheStillWatchingPrompt() = runTest {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs()).apply {
            scope = backgroundScope
            consecutiveAutoPlayCount = 3
            showNextEpisodeCard = true
        }
        runtime.enterStillWatchingPrompt()
        runtime.onStillWatchingPlaybackChanged(isPlaying = false)
        runtime.onStillWatchingPlaybackChanged(isPlaying = true)

        assertNull(runtime.stillWatchingCountdown)
        assertEquals(0, runtime.consecutiveAutoPlayCount)
        assertTrue(runtime.shouldPlay)
        assertTrue(runtime.nextEpisodeCardDismissed)
        assertFalse(runtime.showNextEpisodeCard)
    }

    @Test
    fun stillWatchingCountdownClosesThePlayer() = runTest {
        var closed = false
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs().copy(onBack = { closed = true })).apply {
            scope = backgroundScope
            consecutiveAutoPlayCount = 3
        }
        runtime.enterStillWatchingPrompt()
        advanceTimeBy(STILL_WATCHING_COUNTDOWN_SECONDS * 1_000L - 1L)
        assertFalse(closed)
        assertEquals(1, runtime.stillWatchingCountdown)

        advanceTimeBy(2L)
        assertTrue(closed)
        assertNull(runtime.stillWatchingCountdown)
        assertEquals(0, runtime.consecutiveAutoPlayCount)
    }

    @Test
    fun onlyAutoPlayedEpisodeSwitchesCountTowardsStillWatching() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs())
        val episode = MetaVideo(id = "tt1234567:1:2", title = "Episode 2", season = 1, episode = 2)
        val stream = StreamItem(url = "https://example.com/episode.mp4", addonName = "Addon", addonId = "addon")

        runtime.switchToEpisodeStream(stream, episode, isAutoPlay = true)
        runtime.switchToEpisodeStream(stream, episode, isAutoPlay = true)
        assertEquals(2, runtime.consecutiveAutoPlayCount)

        runtime.switchToEpisodeStream(stream, episode)
        assertEquals(0, runtime.consecutiveAutoPlayCount)
    }

    @Test
    fun runtimeCarriesSubtitleRequestExtrasFromItsLaunch() {
        val extras = SubtitleRequestExtras(filename = "Movie.2024.mkv", videoSize = 42L)
        assertEquals(extras, PlayerScreenRuntime(testPlayerScreenArgs(subtitleExtras = extras)).activeSubtitleExtras)
        assertNull(PlayerScreenRuntime(testPlayerScreenArgs()).activeSubtitleExtras)
    }

    @Test
    fun activeSubtitleExtrasIsMutableForHashEnrichment() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs(
            subtitleExtras = SubtitleRequestExtras(filename = "Movie.mkv", videoSize = 500L),
        ))
        assertEquals("Movie.mkv", runtime.activeSubtitleExtras?.filename)
        assertNull(runtime.activeSubtitleExtras?.videoHash)

        // Simulate hash computation enrichment (as done by onExtrasUpdated callback).
        val enriched = runtime.activeSubtitleExtras!!.copy(videoHash = "0011223344556677")
        runtime.activeSubtitleExtras = enriched

        assertEquals("0011223344556677", runtime.activeSubtitleExtras?.videoHash)
        assertEquals("Movie.mkv", runtime.activeSubtitleExtras?.filename)
        assertEquals(500L, runtime.activeSubtitleExtras?.videoSize)
    }

    @Test
    fun activeSubtitleExtrasCanBeResetToNull() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs(
            subtitleExtras = SubtitleRequestExtras(filename = "Movie.mkv", videoHash = "abc"),
        ))
        assertEquals("abc", runtime.activeSubtitleExtras?.videoHash)

        // Simulate switching to a downloaded episode (no stream extras).
        runtime.activeSubtitleExtras = null
        assertNull(runtime.activeSubtitleExtras)
    }

    @Test
    fun activeSubtitleExtrasCanBeReplacedWithNewStreamExtras() {
        val runtime = PlayerScreenRuntime(testPlayerScreenArgs(
            subtitleExtras = SubtitleRequestExtras(filename = "OldFile.mkv", videoHash = "oldhash", videoSize = 100L),
        ))

        // Simulate switching to a new source with different behavior hints.
        val newExtras = SubtitleRequestExtras(filename = "NewFile.mkv", videoSize = 999L)
        runtime.activeSubtitleExtras = newExtras

        assertEquals("NewFile.mkv", runtime.activeSubtitleExtras?.filename)
        assertEquals(999L, runtime.activeSubtitleExtras?.videoSize)
        assertNull(runtime.activeSubtitleExtras?.videoHash, "Old hash must not carry over")
    }

    private fun testPlayerScreenArgs(subtitleExtras: SubtitleRequestExtras? = null) = PlayerScreenArgs(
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
        subtitleExtras = subtitleExtras,
    )

    private fun testPlayerLaunch() = PlayerLaunch(
        profileId = 1,
        title = "Title",
        sourceUrl = "https://example.com/video.mp4",
        streamTitle = "Source",
        providerName = "Provider",
        contentType = "movie",
        videoId = "tt1234567",
        parentMetaId = "tt1234567",
        parentMetaType = "movie",
    )
}
