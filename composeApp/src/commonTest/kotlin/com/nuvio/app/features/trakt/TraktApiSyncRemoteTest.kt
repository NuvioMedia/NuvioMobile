package com.nuvio.app.features.trakt

import com.nuvio.app.features.addons.RawHttpResponse
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TraktApiSyncRemoteTest {

    private val watchedShowsJson = """
        [
          {
            "plays": 3,
            "last_watched_at": "2026-02-01T20:00:00.000Z",
            "last_updated_at": "2026-02-01T20:00:00.000Z",
            "reset_at": "2026-01-01T00:00:00.000Z",
            "show": {
              "title": "Breaking Bad",
              "year": 2008,
              "ids": {"trakt": 1388, "slug": "breaking-bad", "tvdb": 81189, "imdb": "tt0903747", "tmdb": 1396, "plex": {"guid": "5d9c086c46115600200aa2fe", "slug": "breaking-bad"}},
              "aired_episodes": 62
            },
            "seasons": [
              {"number": 1, "episodes": [
                {"number": 1, "plays": 1, "last_watched_at": "2020-03-01T20:00:00.000Z"},
                {"number": 2, "plays": 2, "last_watched_at": "2026-02-01T20:00:00.000Z"}
              ]}
            ]
          }
        ]
    """.trimIndent()

    private val playbackJson = """
        [
          {
            "progress": 18.0503,
            "paused_at": "2026-06-21T18:33:04.000Z",
            "id": 1782072247,
            "type": "episode",
            "episode": {"season": 2, "number": 1, "title": "Home Away from Home", "ids": {"trakt": 13964385, "tvdb": 11585254, "imdb": "tt33566895", "tmdb": 6900379}},
            "show": {"title": "Sugar", "year": 2024, "ids": {"trakt": 196180, "slug": "sugar-2024", "tvdb": 421070, "imdb": "tt16418808", "tmdb": 203744}}
          }
        ]
    """.trimIndent()

    private val activitiesJson = """
        {
          "all": "2026-12-09T09:10:19.000Z",
          "movies": {"watched_at": "2026-05-07T10:54:36.000Z", "paused_at": "2026-03-30T08:20:05.000Z", "hidden_at": "2026-03-30T07:42:46.000Z"},
          "episodes": {"watched_at": "2026-09-22T06:01:31.000Z", "paused_at": "2026-12-09T09:10:19.000Z"},
          "shows": {"hidden_at": "2026-04-03T20:56:58.000Z", "dropped_at": "2026-05-28T21:42:11.000Z"}
        }
    """.trimIndent()

    private val requests = mutableListOf<String>()

    private fun remote(respond: (String) -> RawHttpResponse) = TraktApiSyncRemote(
        pageClient = TraktWatchedPageClient(
            engine = TraktWatchedHttpEngine { url, _, _ ->
                requests += url
                respond(url)
            },
            sleep = {},
        ),
        headers = { mapOf("Authorization" to "Bearer token") },
    )

    private fun response(body: String, status: Int = 200, page: Int? = null, pageCount: Int? = null) = RawHttpResponse(
        status = status,
        statusText = "",
        url = "",
        body = body,
        headers = buildMap {
            page?.let { put("X-Pagination-Page", "$it") }
            pageCount?.let { put("X-Pagination-Page-Count", "$it") }
        },
    )

    @Test
    fun `activities keep the show dropped and hidden markers`() = runTest {
        val activities = remote { response(activitiesJson) }.fetchActivities()

        assertEquals("2026-12-09T09:10:19.000Z", activities.all)
        assertEquals("2026-05-28T21:42:11.000Z", activities.showsDroppedAt)
        assertEquals("2026-04-03T20:56:58.000Z", activities.showsHiddenAt)
        assertEquals("2026-12-09T09:10:19.000Z", activities.episodesPausedAt)
    }

    @Test
    fun `activity limits return the full delay without retrying`() = runTest {
        suspend fun checkLimit(status: Int, header: String?, expectedMs: Long) {
            val before = requests.size
            val api = remote {
                response("", status).copy(headers = header?.let { mapOf("ReTrY-AfTeR" to it) }.orEmpty())
            }
            val error = assertFailsWith<TraktActivityRateLimit> { api.fetchActivities() }
            assertEquals(expectedMs, error.retryAfterMs)
            assertEquals(before + 1, requests.size)
        }

        checkLimit(420, "900", 900_000L)
        checkLimit(429, "120", 120_000L)
        checkLimit(429, "2", TRAKT_ERROR_RETRY_INTERVAL_MS)
        checkLimit(420, null, TRAKT_AUTOMATIC_REFRESH_INTERVAL_MS)
        checkLimit(429, "invalid", TRAKT_AUTOMATIC_REFRESH_INTERVAL_MS)
    }

    @Test
    fun `activity checks still retry transient server errors`() = runTest {
        val api = remote { if (requests.size == 1) response("", 503) else response(activitiesJson) }

        assertEquals("2026-12-09T09:10:19.000Z", api.fetchActivities().all)
        assertEquals(2, requests.size)
    }

    @Test
    fun `watched shows keep the reset and every episode`() = runTest {
        val show = remote { response(watchedShowsJson, page = 1, pageCount = 1) }.fetchWatchedShows().single()

        assertEquals(ms("2026-01-01T00:00:00Z"), show.resetAtMs)
        assertEquals(TraktSyncIds(trakt = 1388, slug = "breaking-bad", imdb = "tt0903747", tmdb = 1396, tvdb = 81189), show.media.ids)
        assertEquals(listOf(1 to 1, 1 to 2), show.episodes.map { it.season to it.number })
        assertEquals(listOf(1 to 2), show.countedEpisodes().map { it.season to it.number })
        assertTrue(requests.single().contains("extended=full,progress"))
    }

    @Test
    fun `every page is read with an explicit limit`() = runTest {
        val shows = remote { url ->
            val page = if ("page=2" in url) 2 else 1
            response(watchedShowsJson, page = page, pageCount = 2)
        }.fetchWatchedShows()

        assertEquals(2, shows.size)
        assertEquals(2, requests.size)
        assertTrue(requests.all { "limit=250" in it })
        assertTrue(requests.none { "page=3" in it })
    }

    @Test
    fun `playback rows keep the episode and the position`() = runTest {
        val playback = remote { url ->
            if ("/sync/playback/episodes" in url) response(playbackJson, page = 1, pageCount = 1) else response("[]", page = 1, pageCount = 1)
        }.fetchPlayback().single()

        assertEquals(1782072247L, playback.id)
        assertEquals(18.0503f, playback.progress)
        assertEquals(ms("2026-06-21T18:33:04Z"), playback.pausedAtMs)
        assertEquals(TraktSyncPlaybackEpisode(2, 1, "Home Away from Home", 13964385), playback.episode)
        assertEquals("tt16418808", playback.show?.ids?.imdb)
        assertNull(playback.movie)
        assertTrue(requests.all { "limit=250" in it })
    }

    @Test
    fun `a failed page fails the whole read`() = runTest {
        assertFailsWith<TraktWatchedHttpException> {
            remote { response("", status = 502) }.fetchWatchedMovies()
        }
    }

    @Test
    fun `nothing is read without a token`() = runTest {
        val remote = TraktApiSyncRemote(
            pageClient = TraktWatchedPageClient(TraktWatchedHttpEngine { url, _, _ -> requests += url; response("[]") }),
            headers = { null },
        )

        assertFailsWith<IllegalStateException> { remote.fetchWatchedShows() }
        assertTrue(requests.isEmpty())
    }

    private fun moviePage(trakt: Int) =
        """[{"plays":1,"last_watched_at":"2026-01-01T00:00:00.000Z","movie":{"title":"Movie $trakt","year":2000,"ids":{"trakt":$trakt}}}]"""

    @Test
    fun `later pages are read in parallel and kept in order`() = runTest {
        var running = 0
        var peak = 0
        val remote = TraktApiSyncRemote(
            pageClient = TraktWatchedPageClient(
                engine = TraktWatchedHttpEngine { url, _, _ ->
                    running += 1
                    peak = maxOf(peak, running)
                    delay(50)
                    running -= 1
                    val page = url.substringAfter("page=").substringBefore('&').toInt()
                    response(moviePage(page), page = page, pageCount = 10)
                },
                sleep = {},
            ),
            headers = { mapOf("Authorization" to "Bearer token") },
        )

        val movies = remote.fetchWatchedMovies()

        assertEquals((1..10).toList(), movies.map { it.media.ids.trakt })
        assertTrue(peak in 2..4, "peak $peak")
    }

    @Test
    fun `a failed later page fails the whole read`() = runTest {
        assertFailsWith<TraktWatchedHttpException> {
            remote { url ->
                when {
                    "page=3" in url -> response("", status = 404)
                    "page=2" in url -> response(moviePage(2), page = 2, pageCount = 3)
                    else -> response(moviePage(1), page = 1, pageCount = 3)
                }
            }.fetchWatchedMovies()
        }
    }

    @Test
    fun `pages without a page count are read until a short page`() = runTest {
        val full = (1..250).joinToString(",", "[", "]") { moviePage(it).removePrefix("[").removeSuffix("]") }
        val movies = remote { url -> if ("page=1&" in url) response(full) else response(moviePage(251)) }.fetchWatchedMovies()

        assertEquals(251, movies.size)
        assertEquals(2, requests.size)
    }
}
