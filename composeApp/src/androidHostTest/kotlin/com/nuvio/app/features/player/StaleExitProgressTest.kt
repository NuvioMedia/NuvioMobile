package com.nuvio.app.features.player

import android.app.Application
import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsUiState
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.watching.sync.ProgressSyncAdapter
import com.nuvio.app.features.watching.sync.ProgressSyncRecord
import com.nuvio.app.features.watchprogress.WatchProgressClock
import com.nuvio.app.features.watchprogress.WatchProgressCodec
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.WatchProgressStorage
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals

/** Leaving the player must not save a position again that this player already saved. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StaleExitProgressTest {
    @get:Rule
    val compose = createComposeRule()
    private val scope = CoroutineScope(StandardTestDispatcher())
    private val playerVisible = mutableStateOf(true)
    private val episodes = (1..2).map {
        MetaVideo(id = "stale-exit-test:1:$it", title = "Episode $it", season = 1, episode = it)
    }
    private val server = RecordingSyncAdapter()
    private val originalSyncAdapter = WatchProgressRepository.syncAdapter
    private var nowMs = 1_800_000_000_000L

    @Before
    fun setup() {
        mockkObject(WatchProgressClock)
        every { WatchProgressClock.nowEpochMs() } answers { nowMs }
        WatchProgressStorage.initialize(RuntimeEnvironment.getApplication())
        WatchProgressRepository.clearLocalState()
        WatchProgressRepository.syncAdapter = server
    }

    @After
    fun cleanup() {
        playerVisible.value = false
        compose.waitForIdle()
        scope.cancel()
        WatchProgressRepository.clearLocalState()
        WatchProgressRepository.syncAdapter = originalSyncAdapter
        unmockkObject(WatchProgressClock)
        RuntimeEnvironment.getApplication()
            .getSharedPreferences("nuvio_watch_progress", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun leavingAPausedPlayerKeepsNewerProgressFromAnotherDevice() {
        val runtime = startRuntime()
        playThenPause(runtime, 300_000L)
        awaitAcknowledgedPush()
        val newer = saveOnAnotherDevice(600_000L)

        leaveLater()

        assertEquals(newer, storedRow())
        assertEquals(1, server.pushes.size)
    }

    @Test
    fun leavingBeforeAnythingPlayedChangesNothing() {
        val row = saveOnAnotherDevice(300_000L)
        val runtime = startRuntime(initialPositionMs = 300_000L)
        report(runtime, paused(300_000L))

        leaveLater()

        assertEquals(row, storedRow())
        assertEquals(0, server.pushes.size)
    }

    @Test
    fun leavingWhileStillLoadingChangesNothing() {
        val row = saveOnAnotherDevice(300_000L)
        val runtime = startRuntime(initialPositionMs = 300_000L)
        report(runtime, PlayerPlaybackSnapshot())

        leaveLater()

        assertEquals(row, storedRow())
        assertEquals(0, server.pushes.size)
    }

    @Test
    fun leavingAnEndedPlayerKeepsNewerProgressFromAnotherDevice() {
        val runtime = startRuntime()
        report(runtime, playing(1_190_000L))
        report(runtime, paused(1_200_000L).copy(isEnded = true))
        awaitAcknowledgedPush()
        val newer = saveOnAnotherDevice(600_000L)

        leaveLater()

        assertEquals(newer, storedRow())
        assertEquals(1, server.pushes.size)
    }

    @Test
    fun aPauseTheServerNeverGotIsSentAgainWithItsOwnTimestamp() {
        server.failing = true
        val runtime = startRuntime()
        playThenPause(runtime, 300_000L)
        awaitPushes(1)
        val pausedAtMs = nowMs
        server.failing = false
        nowMs += 60_000L

        // The back button saves, and disposing the player saves again.
        compose.runOnIdle { runtime.flushWatchProgress() }
        leave()
        awaitPushes(2)
        settle()

        assertEquals(2, server.pushes.size)
        assertEquals(300_000L, server.pushes[1].lastPositionMs)
        assertEquals(pausedAtMs, server.pushes[1].lastUpdatedEpochMs)
        assertEquals(pausedAtMs, storedRow().lastUpdatedEpochMs)
        awaitAcknowledgedPush(pausedAtMs)
    }

    @Test
    fun leavingWhilePlayingSaves() {
        val runtime = startRuntime()
        report(runtime, playing(300_000L))
        report(runtime, playing(360_000L))

        leaveLater()

        assertSaved(360_000L)
    }

    @Test
    fun leavingRightAfterASeekSavesTheNewPosition() {
        val runtime = startRuntime()
        playThenPause(runtime, 300_000L)
        awaitAcknowledgedPush()
        // The scope is never advanced, so the seek's own delayed save does not run.
        compose.runOnIdle { runtime.seekBy(120_000L) }
        report(runtime, paused(420_000L))

        leaveLater()

        assertSaved(420_000L)
    }

    @Test
    fun leavingAfterASystemSeekSavesTheNewPosition() {
        val runtime = startRuntime()
        playThenPause(runtime, 300_000L)
        awaitAcknowledgedPush()
        // Lock screen and notification seeks move the engine without telling the player screen.
        report(runtime, paused(420_000L))

        leaveLater()

        assertSaved(420_000L)
    }

    @Test
    fun leavingAfterResumingSaves() {
        val runtime = startRuntime()
        playThenPause(runtime, 300_000L)
        awaitAcknowledgedPush()
        report(runtime, playing(330_000L))

        leaveLater()

        assertSaved(330_000L)
    }

    @Test
    fun aReloadOfTheSameVideoDoesNotMakeItsPositionNewAgain() {
        val runtime = startRuntime()
        playThenPause(runtime, 300_000L)
        awaitAcknowledgedPush()
        val newer = saveOnAnotherDevice(600_000L)
        nowMs += 60_000L
        compose.runOnIdle {
            runtime.switchToSource(StreamItem(url = "https://example.com/other.mp4", addonName = "Test", addonId = "test"))
        }
        report(runtime, paused(300_000L))

        leaveLater()

        assertEquals(newer, storedRow())
        assertEquals(1, server.pushes.size)
    }

    private fun playing(positionMs: Long) = PlayerPlaybackSnapshot(
        isLoading = false, isPlaying = true, positionMs = positionMs, durationMs = 1_200_000L,
    )

    private fun paused(positionMs: Long) = playing(positionMs).copy(isPlaying = false)

    private fun report(runtime: PlayerScreenRuntime, snapshot: PlayerPlaybackSnapshot) {
        compose.runOnIdle { runtime.updatePlaybackSnapshot(snapshot) }
        compose.waitForIdle()
    }

    private fun playThenPause(runtime: PlayerScreenRuntime, positionMs: Long) {
        report(runtime, playing(positionMs))
        report(runtime, paused(positionMs))
    }

    private fun leave() {
        compose.runOnIdle { playerVisible.value = false }
        compose.waitForIdle()
    }

    /** Leaves well after the window in which an identical write is dropped anyway. */
    private fun leaveLater() {
        nowMs += 60_000L
        leave()
        settle()
    }

    /** Gives a push that should not happen the time to show up. */
    private fun settle() = Thread.sleep(200L)

    private fun awaitPushes(count: Int) {
        compose.waitUntil(5_000L) { server.pushes.size == count }
    }

    private fun awaitAcknowledgedPush(stampMs: Long = nowMs) {
        compose.waitUntil(5_000L) {
            val stored = WatchProgressCodec.decodePayload(
                WatchProgressStorage.loadPayload(ProfileRepository.activeProfileId).orEmpty(),
            )
            stored.lastSuccessfulPushEpochMs == stampMs && stored.dirtyProgressKeys.isEmpty()
        }
    }

    private fun saveOnAnotherDevice(positionMs: Long): WatchProgressEntry {
        WatchProgressRepository.applyExternalProgress(
            listOf(
                WatchProgressEntry(
                    contentType = "series",
                    parentMetaId = "stale-exit-test",
                    parentMetaType = "series",
                    videoId = episodes[0].id,
                    title = "Series",
                    seasonNumber = 1,
                    episodeNumber = 1,
                    lastPositionMs = positionMs,
                    durationMs = 1_200_000L,
                    lastUpdatedEpochMs = nowMs + 30_000L,
                ),
            ),
        )
        return storedRow()
    }

    private fun storedRow(): WatchProgressEntry =
        WatchProgressRepository.uiState.value.entries.single { it.videoId == episodes[0].id }

    private fun assertSaved(positionMs: Long) {
        assertEquals(positionMs, storedRow().lastPositionMs)
        assertEquals(nowMs, storedRow().lastUpdatedEpochMs)
        compose.waitUntil(5_000L) {
            server.pushes.any { it.lastPositionMs == positionMs && it.lastUpdatedEpochMs == nowMs }
        }
    }

    private fun startRuntime(initialPositionMs: Long = 0L): PlayerScreenRuntime {
        val runtime = runtime(initialPositionMs)
        compose.setContent { if (playerVisible.value) runtime.BindPlayerRuntimeEffects() }
        compose.runOnIdle { assertEquals(2, runtime.nextEpisodeInfo?.episode) }
        return runtime
    }

    private fun runtime(initialPositionMs: Long) = PlayerScreenRuntime(
        PlayerScreenArgs(
            profileId = ProfileRepository.activeProfileId,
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
            videoId = episodes[0].id,
            parentMetaId = "stale-exit-test",
            parentMetaType = "series",
            providerAddonId = "test",
            torrentInfoHash = null,
            torrentFileIdx = null,
            torrentFilename = null,
            torrentTrackers = emptyList(),
            initialPositionMs = initialPositionMs,
            initialProgressFraction = null,
        ),
    ).apply {
        scope = this@StaleExitProgressTest.scope
        playerSettingsUiState = PlayerSettingsUiState(
            skipIntroEnabled = false,
            streamAutoPlayNextEpisodeEnabled = false,
            streamReuseLastLinkEnabled = false,
        )
        metaUiState = MetaDetailsUiState(meta = MetaDetails(
            id = "stale-exit-test", type = "series", name = "Series", videos = episodes,
        ))
    }

    private class RecordingSyncAdapter : ProgressSyncAdapter {
        val pushes = CopyOnWriteArrayList<WatchProgressEntry>()

        @Volatile
        var failing = false

        override suspend fun pull(profileId: Int, sinceLastWatched: Long?, limit: Int?): List<ProgressSyncRecord> =
            emptyList()

        override suspend fun push(profileId: Int, entries: Collection<WatchProgressEntry>) {
            pushes.addAll(entries)
            check(!failing) { "Offline" }
        }

        override suspend fun delete(profileId: Int, entries: Collection<WatchProgressEntry>) = Unit
    }
}
