package com.nuvio.app.features.mdblist

import com.nuvio.app.features.tracking.TrackingExternalIds
import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.tracking.TrackingScrobbleEvent
import com.nuvio.app.features.tracking.TrackingSeekScrobblePolicy
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.watchedItemKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MdbListTrackingAdaptersTest {
    @Test
    fun progressAndWatchedPortsExposeCachedEpisodesAndClearOnProfileChange() = runTest {
        val h = MdbListSyncTestHarness(backgroundScope)
        h.seed(h.snapshot().copy(watched = listOf(mdbListTestEpisode())))
        h.repository.ensureLoaded()
        val scrobble = MdbListScrobbleService(h.http.api, h.repository)
        val mappings = mdbListTestEpisodeMappings(backgroundScope)
        val progress = MdbListTrackingProgressProvider(h.repository, scrobble, mappings, h.http.store, h.activeProfile, {})
        val watched = MdbListWatchedSyncAdapter(h.repository, MdbListHistoryService(h.http.api, h.repository), mappings, h.http.store, h.activeProfile)
        assertTrue(progress.snapshot().entries.single().isCompleted)
        assertTrue(progress.ownsCompletedHistoryProjection)
        assertEquals(setOf("tt1", "imdb:tt1", "tmdb:1"), progress.showIdSiblings()["tt1"])
        assertEquals("tt1:1:1", watched.pull(1, 100).single().videoId)
        assertTrue(watchedItemKey("series", "tmdb:1", 1, 1) in watched.pullExtraWatchedKeys(1))
        h.switch(2, 99)
        assertTrue(progress.snapshot().entries.isEmpty())
        expectMdbListFailure<CancellationException> { watched.pull(1, 100) }
    }

    private fun watchedAdapter(h: MdbListSyncTestHarness, mappings: MdbListEpisodeMappingService) =
        MdbListWatchedSyncAdapter(h.repository, MdbListHistoryService(h.http.api, h.repository), mappings, h.http.store, h.activeProfile)

    private fun mark(season: Int? = null, episode: Int? = null) =
        WatchedItem(id = "tt1", type = "series", name = "Show", season = season, episode = episode, markedAtEpochMs = 1_000L)

    private fun sentEpisodes(body: String?): List<Pair<Int, Int>> =
        mdbListResponseElement(body.orEmpty()).objectValue().arrayValue("shows").flatMap { show ->
            show.objectValue().arrayValue("seasons").flatMap { season ->
                season.objectValue().arrayValue("episodes").map { episode ->
                    season.objectValue().integer("number")!! to episode.objectValue().integer("number")!!
                }
            }
        }

    @Test
    fun aWholeSeriesMarkNeverReachesMdbList() = runTest {
        val h = MdbListSyncTestHarness(backgroundScope)
        h.seed(h.snapshot().copy(watched = listOf(mdbListTestEpisode())))
        h.repository.ensureLoaded()
        val watched = watchedAdapter(h, mdbListTestEpisodeMappings(backgroundScope))
        watched.push(1, listOf(mark()))
        watched.delete(1, listOf(mark()))
        assertTrue(h.http.engine.requests.isEmpty())
        assertEquals(1, h.repository.currentSnapshot()?.watched?.size)
    }

    @Test
    fun unmarkingASeriesByHandRemovesOnlyItsEpisodes() = runTest {
        val h = MdbListSyncTestHarness(backgroundScope)
        h.seed(h.snapshot().copy(watched = listOf(mdbListTestEpisode())))
        h.repository.ensureLoaded()
        h.http.reply(body = """{"deleted":{"episodes":2},"not_found":{}}""")
        watchedAdapter(h, mdbListTestEpisodeMappings(backgroundScope)).delete(1, listOf(mark(), mark(1, 1), mark(1, 2)))
        assertEquals("/sync/watched/remove", h.http.engine.requests.single().path)
        assertEquals(listOf(1 to 1, 1 to 2), sentEpisodes(h.http.engine.requests.single().body))
    }

    @Test
    fun markingSeveralEpisodesSkipsTheOnesMdbListAlreadyHas() = runTest {
        val h = MdbListSyncTestHarness(backgroundScope)
        h.seed(h.snapshot().copy(watched = listOf(mdbListTestEpisode())))
        h.repository.ensureLoaded()
        h.http.reply(body = """{"updated":{"episodes":1}}""")
        val watched = watchedAdapter(h, mdbListTestEpisodeMappings(backgroundScope))
        watched.push(1, listOf(mark(), mark(1, 1), mark(1, 2)))
        assertEquals(listOf(1 to 2), sentEpisodes(h.http.engine.requests.single().body))
        watched.push(1, listOf(mark(), mark(1, 1), mark(1, 2)))
        assertEquals(1, h.http.engine.requests.size)
    }

    @Test
    fun markingSeveralEpisodesComparesThemInTheAddonNumbering() = runTest {
        val h = MdbListSyncTestHarness(backgroundScope)
        h.seed(h.snapshot().copy(watched = listOf(mdbListTestEpisode(season = 1, episode = 3))))
        h.repository.ensureLoaded()
        h.http.reply(body = """{"updated":{"episodes":1}}""")
        val mappings = mdbListTestEpisodeMappings(backgroundScope, addonSeasons = listOf(2, 2), tmdbSeasons = listOf(4))
        watchedAdapter(h, mappings).push(1, listOf(mark(2, 1), mark(2, 2)))
        assertEquals(listOf(1 to 4), sentEpisodes(h.http.engine.requests.single().body))
    }

    @Test
    fun markingOneWatchedEpisodeAgainStillSendsIt() = runTest {
        val h = MdbListSyncTestHarness(backgroundScope)
        h.seed(h.snapshot().copy(watched = listOf(mdbListTestEpisode())))
        h.repository.ensureLoaded()
        h.http.reply(body = """{"updated":{"episodes":1}}""")
        watchedAdapter(h, mdbListTestEpisodeMappings(backgroundScope)).push(1, listOf(mark(1, 1)))
        assertEquals(listOf(1 to 1), sentEpisodes(h.http.engine.requests.single().body))
    }

    @Test
    fun sharedScrobblerUsesSeekPolicyAndRejectsWrongProfileBeforeWriting() = runTest {
        val h = MdbListSyncTestHarness(backgroundScope)
        val writer = MdbListTrackingWrites(h.repository, MdbListHistoryService(h.http.api, h.repository),
            MdbListScrobbleService(h.http.api, h.repository), mdbListTestEpisodeMappings(backgroundScope))
        assertEquals(TrackingSeekScrobblePolicy.STOP_AND_RESTART, writer.seekScrobblePolicy)
        val event = TrackingScrobbleEvent(TrackingMediaReference(TrackingMediaKind.MOVIE, ids = TrackingExternalIds(tmdb = 1)), 50.45989227294922)
        expectMdbListFailure<CancellationException> { writer.scrobble(2, TrackingScrobbleAction.PAUSE, event) }
        assertTrue(h.http.engine.requests.isEmpty())
        h.http.reply(body = """{"action":"pause","progress":50.45,"paused_at":"$MDBLIST_TEST_TIME"}""")
        writer.scrobble(1, TrackingScrobbleAction.PAUSE, event)
        assertEquals("50.45", mdbListResponseElement(h.http.engine.requests.single().body).objectValue().text("progress"))
        assertEquals(50.45f, h.repository.currentProjection().progress.single().progressPercent)
    }

    @Test
    fun scrobblerSendsTheUserThresholdOrAnEarlierCreditsMarker() = runTest {
        val h = MdbListSyncTestHarness(backgroundScope)
        val writer = MdbListTrackingWrites(h.repository, MdbListHistoryService(h.http.api, h.repository),
            MdbListScrobbleService(h.http.api, h.repository), mdbListTestEpisodeMappings(backgroundScope),
            completionThreshold = { 95 })
        val event = TrackingScrobbleEvent(TrackingMediaReference(TrackingMediaKind.MOVIE, ids = TrackingExternalIds(tmdb = 1)), 92.0)
        h.http.reply(body = """{"action":"pause","progress":92,"paused_at":"$MDBLIST_TEST_TIME"}""")
        writer.scrobble(1, TrackingScrobbleAction.STOP, event)
        assertEquals(mapOf("min_progress" to "95"), h.http.engine.requests.last().query)
        h.http.reply(body = """{"action":"scrobble","progress":92,"watched_at":"$MDBLIST_TEST_TIME"}""")
        writer.scrobble(1, TrackingScrobbleAction.STOP, event.copy(contentEndPercent = 91.6))
        assertEquals(mapOf("min_progress" to "91"), h.http.engine.requests.last().query)
    }

    @Test
    fun sessionlessPlaybackReachesMdbListOnlyWhenItResumedBelowTheThreshold() = runTest {
        val h = MdbListSyncTestHarness(backgroundScope)
        val writer = MdbListTrackingWrites(h.repository, MdbListHistoryService(h.http.api, h.repository),
            MdbListScrobbleService(h.http.api, h.repository), mdbListTestEpisodeMappings(backgroundScope),
            completionThreshold = { 80 })
        val tail = TrackingScrobbleEvent(TrackingMediaReference(TrackingMediaKind.MOVIE, ids = TrackingExternalIds(tmdb = 1)), 100.0)
            .copy(sessionless = true, startProgressPercent = 85.0)
        writer.scrobble(1, TrackingScrobbleAction.STOP, tail)
        writer.scrobble(1, TrackingScrobbleAction.STOP, tail.copy(startProgressPercent = null))
        assertTrue(h.http.engine.requests.isEmpty())
        h.http.reply(body = """{"action":"scrobble","progress":100,"watched_at":"$MDBLIST_TEST_TIME"}""")
        writer.scrobble(1, TrackingScrobbleAction.STOP, tail.copy(startProgressPercent = 86.0, contentEndPercent = 94.0))
        assertEquals(mapOf("min_progress" to "94"), h.http.engine.requests.single().query)
    }

    @Test
    fun libraryPortRetainsDistinctTabsAndHonorsMembershipProfile() = runTest {
        val h = MdbListSyncTestHarness(backgroundScope)
        h.seedLibrary()
        h.repository.ensureLoaded()
        val provider = MdbListTrackingLibraryProvider(h.libraryService(backgroundScope), h.repository, {})
        assertEquals(listOf(MDBLIST_WATCHLIST_KEY, MDBLIST_TEST_LIST_KEY), provider.snapshot().tabs.map { it.key })
        assertTrue(provider.toggledDefaultMembership(emptyMap())[MDBLIST_WATCHLIST_KEY] == true)
        expectMdbListFailure<CancellationException> {
            provider.applyMembership(2, com.nuvio.app.features.library.LibraryItem("tt1", "movie", "Movie", savedAtEpochMs = 0),
                mapOf(MDBLIST_WATCHLIST_KEY to true), false)
        }
        assertTrue(h.http.engine.requests.isEmpty())
    }
}
