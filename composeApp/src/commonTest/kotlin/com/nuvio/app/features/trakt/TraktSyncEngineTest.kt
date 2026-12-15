package com.nuvio.app.features.trakt

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.Test

class TraktSyncEngineTest {

    private class FakeRemote(var activities: TraktSyncActivities) : TraktSyncRemote {
        val calls = mutableListOf<String>()
        var movies = listOf(shawshank)
        var shows = listOf(truthBeTold)
        var playback = emptyList<TraktSyncPlayback>()
        var dropped = emptyList<TraktSyncMedia>()
        var ratings = emptyList<TraktSyncRating>()

        override suspend fun fetchActivities() = activities.also { calls += "activities" }
        override suspend fun fetchWatchedMovies() = movies.also { calls += "movies" }
        override suspend fun fetchWatchedShows() = shows.also { calls += "shows" }
        override suspend fun fetchPlayback() = playback.also { calls += "playback" }
        override suspend fun fetchDroppedShows() = dropped.also { calls += "dropped" }
        override suspend fun fetchRatings() = ratings.also { calls += "ratings" }
    }

    private val base = TraktSyncActivities(
        all = "2026-12-09T09:00:00.000Z",
        moviesWatchedAt = "2026-05-07T10:54:36.000Z",
        moviesPausedAt = "2026-03-30T08:20:05.000Z",
        episodesWatchedAt = "2026-09-22T06:01:31.000Z",
        episodesPausedAt = "2026-12-09T09:00:00.000Z",
        showsHiddenAt = "2026-04-03T20:56:58.000Z",
        showsDroppedAt = "2026-05-28T21:42:11.000Z"
    )

    private suspend fun initialized(remote: FakeRemote, now: Long = 1L): TraktSyncSnapshot =
        TraktSyncEngine(remote) { now }.synchronize(TraktSyncSnapshot()).also { remote.calls.clear() }

    @Test
    fun `the first sync reads every domain after the activities`() = runTest {
        val remote = FakeRemote(base)

        val snapshot = TraktSyncEngine(remote) { 42L }.synchronize(TraktSyncSnapshot())

        assertEquals(listOf("activities", "movies", "shows", "playback", "dropped", "ratings"), remote.calls)
        assertTrue(snapshot.isInitialized)
        assertEquals(base, snapshot.activities)
        assertEquals(42L, snapshot.lastSyncedAtEpochMs)
        assertEquals(listOf(truthBeTold), snapshot.watchedShows)
    }

    @Test
    fun `nothing is read again while the activities are unchanged`() = runTest {
        val remote = FakeRemote(base)
        val current = initialized(remote)

        val snapshot = TraktSyncEngine(remote) { 99L }.synchronize(current)

        assertEquals(listOf("activities"), remote.calls)
        assertSame(current.watchedShows, snapshot.watchedShows)
        assertEquals(99L, snapshot.lastCheckedAtEpochMs)
        assertEquals(1L, snapshot.lastSyncedAtEpochMs)
    }

    @Test
    fun `a snapshot from an older schema is read again in full`() = runTest {
        val remote = FakeRemote(base)
        val current = initialized(remote).copy(schemaVersion = 0)

        val snapshot = TraktSyncEngine(remote) { 2L }.synchronize(current)

        assertEquals(listOf("activities", "movies", "shows", "playback", "dropped", "ratings"), remote.calls)
        assertEquals(TRAKT_SNAPSHOT_SCHEMA_VERSION, snapshot.schemaVersion)
    }

    @Test
    fun `a rating reads only the ratings`() = runTest {
        val remote = FakeRemote(base)
        val current = initialized(remote)
        remote.activities = base.copy(all = "2026-12-09T10:38:59.000Z", moviesRatedAt = "2026-12-09T10:38:59.000Z")

        TraktSyncEngine(remote) { 2L }.synchronize(current)

        assertEquals(listOf("activities", "ratings"), remote.calls)
    }

    @Test
    fun `a snapshot stored before ratings existed reads them once`() = runTest {
        val remote = FakeRemote(base)
        val current = initialized(remote).copy(ratings = null)

        val snapshot = TraktSyncEngine(remote) { 2L }.synchronize(current)

        assertEquals(listOf("activities", "ratings"), remote.calls)
        assertEquals(emptyList<TraktSyncRating>(), snapshot.ratings)
    }

    @Test
    fun `a pause reads only the playback`() = runTest {
        val remote = FakeRemote(base)
        val current = initialized(remote)
        remote.activities = base.copy(all = "2026-12-09T09:34:32.000Z", moviesPausedAt = "2026-12-09T09:34:32.000Z")

        TraktSyncEngine(remote) { 2L }.synchronize(current)

        assertEquals(listOf("activities", "playback"), remote.calls)
    }

    @Test
    fun `a watched movie reads the movies and the playback it cleared`() = runTest {
        val remote = FakeRemote(base)
        val current = initialized(remote)
        remote.activities = base.copy(
            all = "2026-12-09T09:34:38.000Z",
            moviesWatchedAt = "2026-12-09T09:34:38.000Z",
            moviesPausedAt = "2026-12-09T09:34:35.000Z"
        )
        remote.movies = emptyList()

        val snapshot = TraktSyncEngine(remote) { 2L }.synchronize(current)

        assertEquals(listOf("activities", "movies", "playback"), remote.calls)
        assertTrue(snapshot.watchedMovies.isEmpty())
        assertSame(current.watchedShows, snapshot.watchedShows)
    }

    @Test
    fun `an episode change reads the shows and the playback`() = runTest {
        val remote = FakeRemote(base)
        val current = initialized(remote)
        remote.activities = base.copy(all = "2026-12-09T09:35:01.000Z", episodesWatchedAt = "2026-12-09T09:35:01.000Z")
        remote.shows = listOf(truthBeTold, sugar)

        val snapshot = TraktSyncEngine(remote) { 2L }.synchronize(current)

        assertEquals(listOf("activities", "shows", "playback"), remote.calls)
        assertEquals(2, snapshot.watchedShows.size)
    }

    @Test
    fun `dropping a show reads only the dropped list`() = runTest {
        val remote = FakeRemote(base)
        val current = initialized(remote)
        remote.activities = base.copy(all = "2026-12-09T09:35:04.000Z", showsDroppedAt = "2026-12-09T09:35:04.000Z")

        TraktSyncEngine(remote) { 2L }.synchronize(current)

        assertEquals(listOf("activities", "dropped"), remote.calls)
    }

    @Test
    fun `an unrelated activity reads nothing more`() = runTest {
        val remote = FakeRemote(base)
        val current = initialized(remote)
        remote.activities = base.copy(all = "2026-12-09T10:00:00.000Z")

        val snapshot = TraktSyncEngine(remote) { 3L }.synchronize(current)

        assertEquals(listOf("activities"), remote.calls)
        assertEquals("2026-12-09T10:00:00.000Z", snapshot.activities?.all)
    }

    @Test
    fun `the first sync reads the domains at the same time`() = runTest {
        var running = 0
        var peak = 0
        suspend fun <T> tracked(value: T): T {
            running += 1
            peak = maxOf(peak, running)
            delay(50)
            running -= 1
            return value
        }
        val remote = object : TraktSyncRemote {
            override suspend fun fetchActivities() = base
            override suspend fun fetchWatchedMovies() = tracked(listOf(shawshank))
            override suspend fun fetchWatchedShows() = tracked(listOf(truthBeTold))
            override suspend fun fetchPlayback() = tracked(emptyList<TraktSyncPlayback>())
            override suspend fun fetchDroppedShows() = tracked(emptyList<TraktSyncMedia>())
            override suspend fun fetchRatings() = tracked(emptyList<TraktSyncRating>())
        }

        val snapshot = TraktSyncEngine(remote) { 1L }.synchronize(TraktSyncSnapshot())

        assertEquals(listOf(shawshank), snapshot.watchedMovies)
        assertEquals(listOf(truthBeTold), snapshot.watchedShows)
        assertTrue(peak > 1, "peak $peak")
    }
}
