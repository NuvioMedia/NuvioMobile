package com.nuvio.app.features.trakt

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test

class TraktMutationReceiptTest {

    private val now = ms("2026-12-09T10:00:00Z")

    @Test
    fun `marking an episode watched adds it and clears its playback like Trakt does`() {
        val snapshot = TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            watchedShows = listOf(sugar),
            playback = listOf(
                episodePlayback(1, sugar, 2, 1, 40f, "2026-06-21T18:33:04Z"),
                episodePlayback(2, sugar, 2, 2, 10f, "2026-06-21T19:00:00Z")
            )
        )
        val receipt = TraktMutationReceipt.HistoryAdded(
            shows = listOf(TraktReceiptShow(TraktSyncMedia(TraktSyncIds(imdb = "tt16418808")), listOf(2 to 1))),
            watchedAtMs = now
        )

        val updated = snapshot.applyReceipt(receipt)

        val show = updated.watchedShows.single()
        assertEquals(listOf(1 to 7, 1 to 8, 2 to 1), show.episodes.map { it.season to it.number })
        assertEquals(now, show.lastWatchedAtMs)
        assertEquals(listOf(2L), updated.playback.map { it.id })
        val projection = TraktSnapshotProjection.create(updated)
        assertEquals(2 to 1, projection.nextUp(false).single().let { it.seasonNumber to it.episodeNumber })
    }

    @Test
    fun `watching a show not in the snapshot yet adds it`() {
        val receipt = TraktMutationReceipt.HistoryAdded(
            shows = listOf(
                TraktReceiptShow(TraktSyncMedia(TraktSyncIds(imdb = "tt0903747", tmdb = 1396), "Breaking Bad"), listOf(1 to 1, 1 to 2))
            ),
            watchedAtMs = now
        )

        val updated = TraktSyncSnapshot(schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION, isInitialized = true).applyReceipt(receipt)

        assertEquals(setOf(1 to 1, 1 to 2), TraktSnapshotProjection.create(updated).watchedShowEpisodes["tmdb:1396"])
    }

    @Test
    fun `a rewatched movie counts one more play`() {
        val updated = TraktSyncSnapshot(schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION, isInitialized = true, watchedMovies = listOf(shawshank)).applyReceipt(
            TraktMutationReceipt.HistoryAdded(movies = listOf(TraktSyncMedia(TraktSyncIds(tmdb = 278))), watchedAtMs = now)
        )

        assertEquals(2, updated.watchedMovies.single().plays)
        assertEquals(now, updated.watchedMovies.single().lastWatchedAtMs)
    }

    @Test
    fun `removing history drops the episodes and an emptied show`() {
        val snapshot = TraktSyncSnapshot(schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION, isInitialized = true, watchedShows = listOf(truthBeTold, sugar), watchedMovies = listOf(shawshank))

        val updated = snapshot.applyReceipt(
            TraktMutationReceipt.HistoryRemoved(
                movies = listOf(TraktSyncIds(imdb = "tt0111161")),
                shows = listOf(
                    TraktReceiptShow(TraktSyncMedia(TraktSyncIds(tmdb = 80054)), listOf(1 to 2)),
                    TraktReceiptShow(TraktSyncMedia(TraktSyncIds(imdb = "tt16418808")), listOf(1 to 7, 1 to 8))
                )
            )
        )

        assertTrue(updated.watchedMovies.isEmpty())
        assertEquals(listOf("Truth Be Told"), updated.watchedShows.map { it.media.title })
        assertEquals(listOf(1 to 1, 1 to 3), updated.watchedShows.single().episodes.map { it.season to it.number })
    }

    @Test
    fun `a paused scrobble replaces the playback of the same episode`() {
        val snapshot = TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            playback = listOf(episodePlayback(1, sugar, 2, 1, 18f, "2026-06-21T18:33:04Z"))
        )
        val paused = episodePlayback(-now, sugar, 2, 1, 55f, "2026-12-09T10:00:00Z")

        val updated = snapshot.applyReceipt(TraktMutationReceipt.PlaybackPaused(paused))

        assertEquals(listOf(55f), updated.playback.map { it.progress })
    }

    @Test
    fun `removed playback sessions leave the snapshot`() {
        val snapshot = TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            playback = listOf(
                episodePlayback(1, sugar, 2, 1, 18f, "2026-06-21T18:33:04Z"),
                moviePlayback(2, shawshank, 30f, "2026-06-21T18:33:04Z")
            )
        )

        val updated = snapshot.applyReceipt(TraktMutationReceipt.PlaybackRemoved(setOf(2L)))

        assertEquals(listOf(1L), updated.playback.map { it.id })
    }
}
