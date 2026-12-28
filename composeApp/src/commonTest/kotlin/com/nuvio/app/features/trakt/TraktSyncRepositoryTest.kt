package com.nuvio.app.features.trakt

import com.nuvio.app.features.tracking.TrackingRefreshIntent
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class TraktSyncRepositoryTest {

    private val now = ms("2026-12-09T10:00:00Z")
    private val remote = FakeTraktSyncRemote()

    @AfterTest
    fun tearDown() {
        resetTraktSyncRepository(authenticated = false)
    }

    @Test
    fun `a stored snapshot is served before any request`() = runBlocking {
        val store = resetTraktSyncRepository(remote) { now }
        store.seed(syncedSnapshot(shows = listOf(truthBeTold), lastCheckedAtEpochMs = now))

        reloadTraktSyncRepository()

        assertTrue(TraktSyncRepository.state.value.hasLoaded)
        assertEquals(setOf(1 to 1, 1 to 2, 1 to 3), TraktSyncRepository.projection.value.watchedShowEpisodes["tt7821582"])
        TraktSyncRepository.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(0, remote.activitiesCalls)
    }

    @Test
    fun `a sync is stored for the profile and survives a restart`() = runBlocking {
        val store = resetTraktSyncRepository(remote) { now }

        TraktSyncRepository.refresh(TrackingRefreshIntent.INVALIDATED)

        assertTrue(TraktSyncRepository.state.value.snapshot.isInitialized)
        val stored = store.payloads.getValue(1)
        val restarted = resetTraktSyncRepository(remote) { now }
        restarted.payloads[1] = stored
        reloadTraktSyncRepository()
        assertEquals(setOf(1 to 7, 1 to 8), TraktSyncRepository.projection.value.watchedShowEpisodes["tt16418808"])
        assertTrue("tt0111161" in TraktSyncRepository.projection.value.watchedMovieIds)
    }

    @Test
    fun `a sync without changes does not rewrite the stored snapshot`() = runBlocking {
        val store = resetTraktSyncRepository(remote) { now }
        TraktSyncRepository.refresh(TrackingRefreshIntent.INVALIDATED)
        val saves = store.saves

        TraktSyncRepository.refresh(TrackingRefreshIntent.USER_INITIATED)
        assertEquals(saves, store.saves)

        assertEquals(0, store.playbackSaves)

        remote.activities = remote.activities.copy(all = "2026-12-09T09:30:00.000Z")
        TraktSyncRepository.refresh(TrackingRefreshIntent.USER_INITIATED)
        assertEquals(saves, store.saves)
        assertEquals(1, store.playbackSaves)
        reloadTraktSyncRepository()
        assertEquals("2026-12-09T09:30:00.000Z", TraktSyncRepository.state.value.snapshot.activities?.all)
    }

    @Test
    fun `a pause stores only the playback and survives a restart`() = runBlocking {
        val store = resetTraktSyncRepository(remote) { now }
        TraktSyncRepository.refresh(TrackingRefreshIntent.INVALIDATED)
        val saves = store.saves
        val paused = episodePlayback(7, sugar, 1, 8, 40f, "2026-12-09T10:00:00Z")

        TraktSyncRepository.commit(TraktMutationReceipt.PlaybackPaused(paused))

        assertEquals(saves, store.saves)
        assertEquals(1, store.playbackSaves)
        assertEquals(setOf(1 to 7, 1 to 8), TraktSyncRepository.projection.value.watchedShowEpisodes["tt16418808"])
        reloadTraktSyncRepository()
        assertEquals(listOf(paused), TraktSyncRepository.state.value.snapshot.playback)
    }

    @Test
    fun `playback stored for an older snapshot is ignored`() = runBlocking {
        val store = resetTraktSyncRepository(remote) { now }
        TraktSyncRepository.refresh(TrackingRefreshIntent.INVALIDATED)
        TraktSyncRepository.commit(TraktMutationReceipt.PlaybackPaused(episodePlayback(7, sugar, 1, 8, 40f, "2026-12-09T10:00:00Z")))
        val stalePlayback = store.playback.getValue(1)
        TraktSyncRepository.commit(
            TraktMutationReceipt.HistoryAdded(
                shows = listOf(TraktReceiptShow(sugar.media, listOf(2 to 1))),
                watchedAtMs = now,
            ),
        )
        store.playback[1] = stalePlayback.replace("\"progress\":40.0", "\"progress\":75.0")
        assertTrue("\"progress\":75.0" in store.playback.getValue(1))

        reloadTraktSyncRepository()

        assertEquals(listOf(40f), TraktSyncRepository.state.value.snapshot.playback.map { it.progress })
        assertEquals(3, TraktSyncRepository.state.value.snapshot.watchedShows.single().episodes.size)
    }

    @Test
    fun `a failed sync keeps the stored snapshot and reports the error`() = runBlocking {
        val store = resetTraktSyncRepository(remote) { now }
        store.seed(syncedSnapshot(shows = listOf(truthBeTold)))
        reloadTraktSyncRepository()
        remote.failure = IllegalStateException("offline")

        TraktSyncRepository.refresh(TrackingRefreshIntent.USER_INITIATED)

        assertEquals("offline", TraktSyncRepository.state.value.errorMessage)
        assertEquals(listOf(truthBeTold), TraktSyncRepository.state.value.snapshot.watchedShows)
        assertTrue(TraktSyncRepository.projection.value.watchedShowEpisodes.isNotEmpty())
    }

    @Test
    fun `automatic refreshes back off after a failure`() = runBlocking {
        resetTraktSyncRepository(remote) { now }
        remote.failure = IllegalStateException("offline")
        TraktSyncRepository.refresh(TrackingRefreshIntent.USER_INITIATED)
        val callsAfterFailure = remote.activitiesCalls

        TraktSyncRepository.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(callsAfterFailure, remote.activitiesCalls)

        TraktSyncRepository.refresh(TrackingRefreshIntent.USER_INITIATED)
        assertEquals(callsAfterFailure + 1, remote.activitiesCalls)
    }

    @Test
    fun `activity limits keep cached progress and block every refresh until expiry`() = runBlocking {
        var clock = now
        val store = resetTraktSyncRepository(remote) { clock }
        TraktSyncRepository.refresh(TrackingRefreshIntent.INVALIDATED)
        val snapshot = TraktSyncRepository.state.value.snapshot
        val projection = TraktSyncRepository.projection.value
        remote.failure = TraktActivityRateLimit(420, 900_000L)
        TraktSyncRepository.refresh(TrackingRefreshIntent.USER_INITIATED)

        remote.failure = null
        clock += 1_800_000L // Moving the wall clock cannot shorten a server deadline.
        store.timeSource += 899_999.milliseconds
        for (intent in TrackingRefreshIntent.entries) TraktSyncRepository.refresh(intent)
        assertEquals(2, remote.activitiesCalls)
        assertEquals(snapshot, TraktSyncRepository.state.value.snapshot)
        assertEquals(projection, TraktSyncRepository.projection.value)
        assertFalse(TraktSyncRepository.state.value.isLoading)

        store.timeSource += 1.milliseconds
        TraktSyncRepository.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(3, remote.activitiesCalls)
        assertNull(TraktSyncRepository.state.value.errorMessage)
    }

    @Test
    fun `an activity limit follows the account once its identity is known`() = runBlocking {
        val store = resetTraktSyncRepository(remote) { now }
        remote.failure = TraktActivityRateLimit(429, 120_000L)
        TraktSyncRepository.refresh(TrackingRefreshIntent.INVALIDATED)

        remote.failure = null
        store.account = "alice"
        TraktSyncRepository.refresh(TrackingRefreshIntent.AUTOMATIC)
        store.profile = 2
        reloadTraktSyncRepository()
        TraktSyncRepository.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(1, remote.activitiesCalls)

        store.account = "bob"
        TraktSyncRepository.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(2, remote.activitiesCalls)
    }

    @Test
    fun `a response after a profile switch limits only the requesting account`() = runBlocking {
        lateinit var store: MemoryTraktSyncStore
        val switchingRemote = object : FakeTraktSyncRemote() {
            override suspend fun fetchActivities(): TraktSyncActivities {
                if (activitiesCalls == 0) {
                    store.profile = 2
                    store.account = "bob"
                    TraktSyncRepository.onProfileChanged()
                    failure = TraktActivityRateLimit(429, 120_000L)
                }
                return super.fetchActivities()
            }
        }
        store = resetTraktSyncRepository(switchingRemote) { now }
        store.account = "alice"
        TraktSyncRepository.refresh(TrackingRefreshIntent.INVALIDATED)

        switchingRemote.failure = null
        TraktSyncRepository.refresh(TrackingRefreshIntent.USER_INITIATED)
        assertEquals(2, switchingRemote.activitiesCalls)

        store.profile = 1
        store.account = "alice"
        reloadTraktSyncRepository()
        TraktSyncRepository.refresh(TrackingRefreshIntent.USER_INITIATED)
        assertEquals(2, switchingRemote.activitiesCalls)
    }

    @Test
    fun `automatic refreshes wait for the interval`() = runBlocking {
        var clock = now
        resetTraktSyncRepository(remote) { clock }
        TraktSyncRepository.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(1, remote.activitiesCalls)

        clock += TRAKT_AUTOMATIC_REFRESH_INTERVAL_MS - 1
        TraktSyncRepository.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(1, remote.activitiesCalls)

        clock += 1
        TraktSyncRepository.refresh(TrackingRefreshIntent.AUTOMATIC)
        assertEquals(2, remote.activitiesCalls)
    }

    @Test
    fun `nothing is requested while signed out`() = runBlocking {
        resetTraktSyncRepository(remote, authenticated = false) { now }

        TraktSyncRepository.refresh(TrackingRefreshIntent.USER_INITIATED)

        assertEquals(0, remote.activitiesCalls)
        assertFalse(TraktSyncRepository.state.value.snapshot.isInitialized)
    }

    @Test
    fun `a committed receipt is projected and stored`() = runBlocking {
        val store = resetTraktSyncRepository(remote) { now }
        TraktSyncRepository.refresh(TrackingRefreshIntent.INVALIDATED)

        TraktSyncRepository.commit(
            TraktMutationReceipt.HistoryAdded(
                shows = listOf(TraktReceiptShow(sugar.media, listOf(2 to 1))),
                watchedAtMs = now,
            ),
        )

        assertEquals(setOf(1 to 7, 1 to 8, 2 to 1), TraktSyncRepository.projection.value.watchedShowEpisodes["tt16418808"])
        assertEquals(3, store.stored()?.watchedShows?.single()?.episodes?.size)
    }

    @Test
    fun `profiles keep separate snapshots`() = runBlocking {
        val store = resetTraktSyncRepository(remote) { now }
        store.seed(syncedSnapshot(shows = listOf(truthBeTold)), profileId = 2)
        TraktSyncRepository.refresh(TrackingRefreshIntent.INVALIDATED)

        store.profile = 2
        reloadTraktSyncRepository()

        assertNull(TraktSyncRepository.projection.value.watchedShowEpisodes["tt16418808"])
        assertEquals(setOf(1 to 1, 1 to 2, 1 to 3), TraktSyncRepository.projection.value.watchedShowEpisodes["tt7821582"])
        assertTrue(store.payloads.containsKey(1))
    }

    @Test
    fun `signing out clears the profile snapshot`() = runBlocking {
        val store = resetTraktSyncRepository(remote) { now }
        TraktSyncRepository.refresh(TrackingRefreshIntent.INVALIDATED)

        TraktSyncRepository.clearCurrentProfile()

        assertNull(store.payloads[1])
        assertFalse(TraktSyncRepository.state.value.snapshot.isInitialized)
        assertTrue(TraktSyncRepository.projection.value.watchedShowEpisodes.isEmpty())
    }
}
