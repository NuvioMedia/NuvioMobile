package com.nuvio.app.features.trakt

import com.nuvio.app.features.addons.RawHttpResponse
import com.nuvio.app.features.watched.WatchedItem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TraktHistoryServiceTest {

    private data class Request(val method: String, val url: String, val body: String)

    private val now = ms("2026-12-09T10:00:00Z")
    private val requests = mutableListOf<Request>()
    private var respond: (Request) -> RawHttpResponse = { response("{}") }
    private val defaults = listOf(
        TraktHistoryService.http,
        TraktHistoryService.headers,
        TraktHistoryService.traktEpisode,
        TraktHistoryService.imdbForTmdb,
        TraktHistoryService.now,
    )
    private lateinit var store: MemoryTraktSyncStore

    @BeforeTest
    fun setUp() {
        store = resetTraktSyncRepository { now }
        TraktHistoryService.http = TraktWriteHttp { method, url, _, body ->
            val request = Request(method, url, body)
            requests += request
            respond(request)
        }
        TraktHistoryService.headers = { mapOf("Authorization" to "Bearer token") }
        TraktHistoryService.traktEpisode = { TraktEpisodeResolution.Unchanged }
        TraktHistoryService.imdbForTmdb = { _, _ -> null }
        TraktHistoryService.now = { now }
    }

    @Suppress("UNCHECKED_CAST")
    @AfterTest
    fun tearDown() {
        TraktHistoryService.http = defaults[0] as TraktWriteHttp
        TraktHistoryService.headers = defaults[1] as suspend () -> Map<String, String>?
        TraktHistoryService.traktEpisode = defaults[2] as suspend (WatchedItem) -> TraktEpisodeResolution
        TraktHistoryService.imdbForTmdb = defaults[3] as suspend (Int, String) -> String?
        TraktHistoryService.now = defaults[4] as () -> Long
        resetTraktSyncRepository(authenticated = false)
    }

    private fun response(body: String, status: Int = 200) =
        RawHttpResponse(status = status, statusText = "", url = "", body = body, headers = emptyMap())

    private fun seed(snapshot: TraktSyncSnapshot) {
        store.seed(snapshot)
        reloadTraktSyncRepository()
    }

    private fun movieItem(id: String = "tt0111161") =
        WatchedItem(id = id, type = "movie", name = "The Shawshank Redemption", markedAtEpochMs = 0L)

    @Test
    fun `a removal Trakt did not confirm keeps the movie watched`() = runBlocking {
        seed(syncedSnapshot(movies = listOf(shawshank)))
        respond = { response("", status = 503) }

        TraktHistoryService.removeFromHistory(listOf(movieItem()))

        assertEquals("/sync/history/remove", requests.single().url.substringAfter("api.trakt.tv"))
        assertTrue("tt0111161" in TraktSyncRepository.projection.value.watchedMovieIds)
    }

    @Test
    fun `a confirmed removal is applied locally`() = runBlocking {
        seed(syncedSnapshot(movies = listOf(shawshank)))
        respond = { response("""{"deleted":{"movies":1,"episodes":0},"not_found":{"movies":[],"shows":[],"seasons":[],"episodes":[]}}""") }

        TraktHistoryService.removeFromHistory(listOf(movieItem()))

        assertFalse("tt0111161" in TraktSyncRepository.projection.value.watchedMovieIds)
        assertTrue(store.stored()?.watchedMovies.orEmpty().isEmpty())
    }

    @Test
    fun `an episode is written in Trakt numbering with its watched time`() = runBlocking {
        seed(syncedSnapshot(shows = listOf(sugar)))
        TraktHistoryService.traktEpisode = { TraktEpisodeResolution.Mapped(EpisodeMappingEntry(1, 25)) }
        respond = { response("""{"added":{"movies":0,"episodes":1},"not_found":{"movies":[],"shows":[],"seasons":[],"episodes":[]}}""") }

        TraktHistoryService.addToHistory(
            listOf(
                WatchedItem(
                    id = "tt16418808",
                    type = "series",
                    name = "Sugar",
                    season = 2,
                    episode = 1,
                    markedAtEpochMs = ms("2026-12-08T20:00:00Z"),
                ),
            ),
        )

        val body = traktTestJson.parseToJsonElement(requests.single().body).jsonObject
        val show = body.getValue("shows").jsonArray.single().jsonObject
        val season = show.getValue("seasons").jsonArray.single().jsonObject
        val episode = season.getValue("episodes").jsonArray.single().jsonObject
        assertEquals("tt16418808", show.getValue("ids").jsonObject.getValue("imdb").jsonPrimitive.content)
        assertEquals(1, season.getValue("number").jsonPrimitive.int)
        assertEquals(25, episode.getValue("number").jsonPrimitive.int)
        assertEquals("2026-12-08T20:00:00Z", episode.getValue("watched_at").jsonPrimitive.content)
        assertEquals(setOf(1 to 7, 1 to 8, 1 to 25), TraktSyncRepository.projection.value.watchedShowEpisodes["tt16418808"])
    }

    @Test
    fun `an episode whose Trakt numbering is unknown is not written`() = runBlocking {
        seed(syncedSnapshot(shows = listOf(sugar)))
        TraktHistoryService.traktEpisode = { TraktEpisodeResolution.Unavailable }

        TraktHistoryService.addToHistory(
            listOf(
                WatchedItem(
                    id = "tt16418808",
                    type = "series",
                    name = "Sugar",
                    season = 2,
                    episode = 1,
                    markedAtEpochMs = ms("2026-12-08T20:00:00Z"),
                ),
            ),
        )

        assertTrue(requests.none { it.url.endsWith("/sync/history") })
        assertEquals(setOf(1 to 7, 1 to 8), TraktSyncRepository.projection.value.watchedShowEpisodes["tt16418808"])
    }

    @Test
    fun `an item Trakt does not know is not applied locally`() = runBlocking {
        seed(syncedSnapshot())
        respond = { response("""{"added":{"movies":0,"episodes":0},"not_found":{"movies":[{"ids":{"imdb":"tt0111161"}}]}}""") }

        TraktHistoryService.addToHistory(listOf(movieItem()))

        assertTrue(TraktSyncRepository.projection.value.watchedMovieIds.isEmpty())
    }

    @Test
    fun `an item without a time is written as watched now`() = runBlocking {
        seed(syncedSnapshot())
        respond = { response("""{"added":{"movies":1,"episodes":0}}""") }

        TraktHistoryService.addToHistory(listOf(movieItem()))

        val movie = traktTestJson.parseToJsonElement(requests.single().body).jsonObject
            .getValue("movies").jsonArray.single().jsonObject
        assertEquals("2026-12-09T10:00:00Z", movie.getValue("watched_at").jsonPrimitive.content)
        assertTrue("tt0111161" in TraktSyncRepository.projection.value.watchedMovieIds)
    }

    @Test
    fun `removing a movie by tmdb id leaves a show with the same tmdb id alone`() = runBlocking {
        val movie = traktMovie("tt9999999", 1399, 1, "A Movie", "2026-01-01T00:00:00Z")
        val show = traktShow("tt0944947", 1399, 1390, "Game of Thrones", episodes = listOf())
        seed(
            syncedSnapshot().copy(
                playback = listOf(
                    moviePlayback(11, movie.copy(media = movie.media.copy(ids = movie.media.ids.copy(imdb = null))), 30f, "2026-12-01T00:00:00Z"),
                    episodePlayback(22, show, 1, 2, 40f, "2026-12-02T00:00:00Z"),
                ),
            ),
        )
        respond = { response("", status = 204) }

        TraktHistoryService.removePlayback("tmdb:1399", null, null)

        assertEquals(listOf("DELETE /sync/playback/11"), requests.map { "${it.method} ${it.url.substringAfter("api.trakt.tv")}" })
        assertEquals(listOf(22L), TraktSyncRepository.state.value.snapshot.playback.map { it.id })
    }

    @Test
    fun `a playback Trakt already removed is dropped locally`() = runBlocking {
        seed(syncedSnapshot().copy(playback = listOf(episodePlayback(22, sugar, 2, 1, 40f, "2026-12-02T00:00:00Z"))))
        respond = { response("", status = 404) }

        TraktHistoryService.removePlayback("tt16418808", 2, 1)

        assertTrue(TraktSyncRepository.state.value.snapshot.playback.isEmpty())
    }

    private fun sugarItem(season: Int, episode: Int) = WatchedItem(
        id = "tt16418808",
        type = "series",
        name = "Sugar",
        season = season,
        episode = episode,
        markedAtEpochMs = ms("2026-12-08T20:00:00Z"),
    )

    private fun sentEpisodes(): List<Pair<Int, Int>> = requests.flatMap { request ->
        traktTestJson.parseToJsonElement(request.body).jsonObject.getValue("shows").jsonArray.flatMap { show ->
            show.jsonObject.getValue("seasons").jsonArray.flatMap { season ->
                season.jsonObject.getValue("episodes").jsonArray.map { episode ->
                    season.jsonObject.getValue("number").jsonPrimitive.int to
                        episode.jsonObject.getValue("number").jsonPrimitive.int
                }
            }
        }
    }

    @Test
    fun `marking several episodes sends only the ones Trakt does not have`() = runBlocking {
        seed(syncedSnapshot(shows = listOf(sugar)))
        respond = { response("""{"added":{"movies":0,"episodes":1},"not_found":{}}""") }

        TraktHistoryService.addToHistory(listOf(sugarItem(1, 7), sugarItem(1, 8), sugarItem(1, 9)))

        assertEquals(listOf(1 to 9), sentEpisodes())
    }

    @Test
    fun `watched episodes are recognised in Trakt numbering`() = runBlocking {
        seed(syncedSnapshot(shows = listOf(sugar)))
        TraktHistoryService.traktEpisode = { item ->
            TraktEpisodeResolution.Mapped(EpisodeMappingEntry(1, item.episode!! + 6))
        }
        respond = { response("""{"added":{"movies":0,"episodes":1},"not_found":{}}""") }

        TraktHistoryService.addToHistory(listOf(sugarItem(2, 1), sugarItem(2, 2), sugarItem(2, 3)))

        assertEquals(listOf(1 to 9), sentEpisodes())
    }

    @Test
    fun `marking several episodes Trakt already has sends nothing`() = runBlocking {
        seed(syncedSnapshot(shows = listOf(sugar)))

        TraktHistoryService.addToHistory(listOf(sugarItem(1, 7), sugarItem(1, 8)))

        assertTrue(requests.isEmpty())
    }

    @Test
    fun `a single watched episode is always sent`() = runBlocking {
        seed(syncedSnapshot(shows = listOf(sugar)))
        respond = { response("""{"added":{"movies":0,"episodes":1},"not_found":{}}""") }

        TraktHistoryService.addToHistory(listOf(sugarItem(1, 7)))

        assertEquals(listOf(1 to 7), sentEpisodes())
    }

    @Test
    fun `episodes watched before the show was reset are sent again`() = runBlocking {
        val reset = traktShow(
            "tt16418808",
            203744,
            196180,
            "Sugar",
            resetAt = "2026-07-01T00:00:00Z",
            episodes = sugar.episodes,
        )
        seed(syncedSnapshot(shows = listOf(reset)))
        respond = { response("""{"added":{"movies":0,"episodes":2},"not_found":{}}""") }

        TraktHistoryService.addToHistory(listOf(sugarItem(1, 7), sugarItem(1, 8)))

        assertEquals(listOf(1 to 7, 1 to 8), sentEpisodes())
    }
}
