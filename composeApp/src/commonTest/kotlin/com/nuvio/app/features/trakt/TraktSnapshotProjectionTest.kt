package com.nuvio.app.features.trakt

import com.nuvio.app.features.watched.watchedItemKey
import com.nuvio.app.features.watchprogress.WatchProgressSourceTraktHistory
import com.nuvio.app.features.watchprogress.WatchProgressSourceTraktPlayback
import com.nuvio.app.features.watchprogress.WatchProgressSourceTraktShowProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TraktSnapshotProjectionTest {

    @Test
    fun `a playback change projects the same as a full rebuild`() {
        val before = snapshot(
            movies = listOf(shawshank),
            shows = listOf(truthBeTold, sugar),
            playback = listOf(episodePlayback(1, sugar, 1, 8, 30f, "2026-12-08T20:00:00Z")),
        )
        val after = before.copy(
            playback = listOf(
                episodePlayback(1, sugar, 1, 8, 95f, "2026-12-09T20:00:00Z"),
                episodePlayback(2, truthBeTold, 1, 4, 20f, "2026-12-09T21:00:00Z"),
                moviePlayback(3, shawshank, 50f, "2026-12-09T22:00:00Z"),
            ),
        )

        val updated = TraktSnapshotProjection.create(before).withUpdatedPlayback(after)
        val rebuilt = TraktSnapshotProjection.create(after)

        assertEquals(rebuilt.progress, updated.progress)
        assertEquals(rebuilt.nextUp(true), updated.nextUp(true))
        assertEquals(rebuilt.watchedItems, updated.watchedItems)
        assertEquals(rebuilt.extraWatchedKeys, updated.extraWatchedKeys)
    }

    private fun snapshot(
        movies: List<TraktSyncMovie> = emptyList(),
        shows: List<TraktSyncShow> = emptyList(),
        playback: List<TraktSyncPlayback> = emptyList(),
        dropped: List<TraktSyncMedia> = emptyList(),
    ) = TraktSyncSnapshot(
        schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
        isInitialized = true,
        watchedMovies = movies,
        watchedShows = shows,
        playback = playback,
        droppedShows = dropped,
    )

    @Test
    fun `watched episodes are published under every show id`() {
        val projection = TraktSnapshotProjection.create(snapshot(shows = listOf(truthBeTold)))

        val expected = setOf(1 to 1, 1 to 2, 1 to 3)
        assertEquals(expected, projection.watchedShowEpisodes["tt7821582"])
        assertEquals(expected, projection.watchedShowEpisodes["tmdb:80054"])
        assertEquals(expected, projection.watchedShowEpisodes["trakt:152693"])
        assertEquals(setOf("tmdb:80054", "trakt:152693"), projection.showIdSiblings["tt7821582"])
    }

    @Test
    fun `watched items carry every episode and their keys are announced`() {
        val projection = TraktSnapshotProjection.create(snapshot(movies = listOf(shawshank), shows = listOf(truthBeTold)))

        val episodes = projection.watchedItems.filter { it.type == "series" }
        assertEquals(setOf(1 to 1, 1 to 2, 1 to 3), episodes.map { it.season to it.episode }.toSet())
        assertEquals(setOf("tt7821582"), episodes.map { it.id }.toSet())
        projection.watchedItems.forEach { item ->
            assertTrue(watchedItemKey(item.type, item.id, item.season, item.episode) in projection.extraWatchedKeys)
        }
        assertTrue(watchedItemKey("series", "tmdb:80054", 1, 2) in projection.extraWatchedKeys)
        assertTrue(watchedItemKey("movie", "tmdb:278", null, null) in projection.extraWatchedKeys)
    }

    @Test
    fun `episodes watched before a reset no longer count`() {
        val rewatch = traktShow(
            imdb = "tt0903747",
            tmdb = 1396,
            trakt = 1388,
            title = "Breaking Bad",
            resetAt = "2026-01-01T00:00:00Z",
            episodes = listOf(
                watchedEpisode(1, 1, "2020-03-01T20:00:00Z"),
                watchedEpisode(1, 2, "2020-03-02T20:00:00Z"),
                watchedEpisode(1, 1, "2026-02-01T20:00:00Z").copy(number = 3),
            ),
        )
        val projection = TraktSnapshotProjection.create(snapshot(shows = listOf(rewatch)))

        assertEquals(setOf(1 to 3), projection.watchedShowEpisodes["tt0903747"])
        assertEquals(setOf(1 to 3), projection.watchedItems.map { it.season to it.episode }.toSet())
        assertTrue(watchedItemKey("series", "tt0903747", 1, 3) in projection.extraWatchedKeys)
        assertFalse(watchedItemKey("series", "tt0903747", 1, 1) in projection.extraWatchedKeys)
        assertEquals(3, projection.nextUp(preferFurthestEpisode = false).single().episodeNumber)
    }

    @Test
    fun `a show reset with nothing watched since has no seed`() {
        val reset = traktShow(
            imdb = "tt0903747",
            tmdb = 1396,
            trakt = 1388,
            title = "Breaking Bad",
            resetAt = "2026-01-01T00:00:00Z",
            episodes = listOf(watchedEpisode(1, 1, "2020-03-01T20:00:00Z")),
        )
        val projection = TraktSnapshotProjection.create(snapshot(shows = listOf(reset)))

        assertTrue(projection.nextUp(preferFurthestEpisode = true).isEmpty())
        assertTrue(projection.progress.isEmpty())
        assertNull(projection.watchedShowEpisodes["tt0903747"])
    }

    @Test
    fun `next up follows the latest or the furthest episode`() {
        val show = traktShow(
            imdb = "tt1",
            tmdb = 1,
            trakt = 1,
            title = "Show",
            episodes = listOf(
                watchedEpisode(2, 4, "2026-01-01T00:00:00Z"),
                watchedEpisode(1, 2, "2026-03-01T00:00:00Z"),
            ),
        )
        val projection = TraktSnapshotProjection.create(snapshot(shows = listOf(show)))

        val recent = projection.nextUp(preferFurthestEpisode = false).single()
        val furthest = projection.nextUp(preferFurthestEpisode = true).single()
        assertEquals(1 to 2, recent.seasonNumber to recent.episodeNumber)
        assertEquals(2 to 4, furthest.seasonNumber to furthest.episodeNumber)
        assertEquals(WatchProgressSourceTraktShowProgress, recent.source)
    }

    @Test
    fun `specials do not seed next up`() {
        val show = traktShow(
            imdb = "tt1",
            tmdb = 1,
            trakt = 1,
            title = "Show",
            episodes = listOf(
                watchedEpisode(0, 1, "2026-03-01T00:00:00Z"),
                watchedEpisode(1, 1, "2026-01-01T00:00:00Z"),
            ),
        )
        val projection = TraktSnapshotProjection.create(snapshot(shows = listOf(show)))

        assertEquals(1, projection.nextUp(preferFurthestEpisode = false).single().seasonNumber)
    }

    @Test
    fun `an id shared by two shows is ambiguous and seeds by tmdb`() {
        val firstSeason = traktShow("tt2356777", 46648, 46263, "True Detective", episodes = listOf(watchedEpisode(1, 8, "2026-01-01T00:00:00Z")))
        val anthology = traktShow("tt2356777", 99999, 99999, "True Detective Night Country", episodes = listOf(watchedEpisode(1, 2, "2026-02-01T00:00:00Z")))
        val projection = TraktSnapshotProjection.create(snapshot(shows = listOf(firstSeason, anthology)))

        assertEquals(setOf(AMBIGUOUS_SIBLING), projection.showIdSiblings["tt2356777"])
        assertNull(projection.watchedShowEpisodes["tt2356777"])
        assertEquals(setOf(1 to 8), projection.watchedShowEpisodes["tmdb:46648"])
        assertEquals(setOf(1 to 2), projection.watchedShowEpisodes["tmdb:99999"])
        assertEquals(
            setOf("tmdb:46648", "tmdb:99999"),
            projection.nextUp(preferFurthestEpisode = false).map { it.parentMetaId }.toSet(),
        )
        assertFalse(projection.watchedItems.any { it.id == "tt2356777" })
    }

    @Test
    fun `continue watching keeps one history row per show and the paused playback`() {
        val projection = TraktSnapshotProjection.create(
            snapshot(
                shows = listOf(truthBeTold, sugar),
                playback = listOf(episodePlayback(1782072247, sugar, 2, 1, 18.05f, "2026-06-21T18:33:04Z")),
            ),
        )

        val playback = projection.progress.first()
        assertEquals(WatchProgressSourceTraktPlayback, playback.source)
        assertEquals("tt16418808", playback.parentMetaId)
        assertEquals(2 to 1, playback.seasonNumber to playback.episodeNumber)
        assertEquals(18.05f, playback.progressPercent)
        assertEquals("Episode 1", playback.episodeTitle)
        val history = projection.progress.filter { it.source == WatchProgressSourceTraktHistory }
        assertEquals(listOf("tt16418808", "tt7821582"), history.map { it.parentMetaId })
        assertEquals(1 to 8, history.first().seasonNumber to history.first().episodeNumber)
    }

    @Test
    fun `a playback of an episode already watched is hidden once it is complete`() {
        val projection = TraktSnapshotProjection.create(
            snapshot(
                shows = listOf(sugar),
                playback = listOf(
                    episodePlayback(1, sugar, 1, 7, 95f, "2026-06-12T20:00:00Z"),
                    episodePlayback(2, sugar, 1, 8, 40f, "2026-06-12T21:00:00Z"),
                ),
            ),
        )

        val playback = projection.progress.filter { it.source == WatchProgressSourceTraktPlayback }
        assertEquals(listOf(1 to 8), playback.map { it.seasonNumber to it.episodeNumber })
    }

    @Test
    fun `a paused episode shows as resume over its history row`() {
        val projection = TraktSnapshotProjection.create(
            snapshot(
                shows = listOf(sugar),
                playback = listOf(episodePlayback(5, sugar, 1, 8, 30f, "2026-06-12T21:00:00Z")),
            ),
        )

        val row = projection.progress.single()
        assertEquals(WatchProgressSourceTraktPlayback, row.source)
        assertEquals(1 to 8, row.seasonNumber to row.episodeNumber)
        assertEquals(30f, row.progressPercent)
    }

    @Test
    fun `dropped shows leave continue watching and next up`() {
        val projection = TraktSnapshotProjection.create(
            snapshot(
                shows = listOf(truthBeTold, sugar),
                playback = listOf(episodePlayback(5, sugar, 2, 1, 30f, "2026-06-12T21:00:00Z")),
                dropped = listOf(TraktSyncMedia(TraktSyncIds(trakt = 196180, imdb = "tt16418808", tmdb = 203744))),
            ),
        )

        assertTrue(projection.isHidden("tt16418808"))
        assertTrue(projection.isHidden("tmdb:203744"))
        assertFalse(projection.isHidden("tt7821582"))
        assertEquals(listOf("tt7821582"), projection.progress.map { it.parentMetaId })
        assertEquals(listOf("tt7821582"), projection.nextUp(false).map { it.parentMetaId })
        assertEquals(setOf(1 to 7, 1 to 8), projection.watchedShowEpisodes["tt16418808"])
    }

    @Test
    fun `watched movies match by any id and paused movies stay in progress`() {
        val other = traktMovie("tt0068646", 238, 223, "The Godfather", "2026-01-01T00:00:00Z")
        val projection = TraktSnapshotProjection.create(
            snapshot(
                movies = listOf(shawshank),
                playback = listOf(moviePlayback(9, other, 40f, "2026-06-01T00:00:00Z")),
            ),
        )

        assertTrue("tt0111161" in projection.watchedMovieIds)
        assertTrue("tmdb:278" in projection.watchedMovieIds)
        assertTrue("trakt:234" in projection.watchedMovieIds)
        assertFalse("tt0068646" in projection.watchedMovieIds)
        val movie = projection.progress.single()
        assertEquals("movie", movie.contentType)
        assertEquals("tt0068646", movie.parentMetaId)
        assertFalse(movie.isCompleted)
    }

    @Test
    fun `a movie with no plays is not watched`() {
        val projection = TraktSnapshotProjection.create(snapshot(movies = listOf(shawshank.copy(plays = 0))))

        assertTrue(projection.watchedMovieIds.isEmpty())
        assertTrue(projection.watchedItems.isEmpty())
    }
}
