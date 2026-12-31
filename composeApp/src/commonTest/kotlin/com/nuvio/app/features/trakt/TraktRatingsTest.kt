package com.nuvio.app.features.trakt

import com.nuvio.app.features.addons.RawHttpResponse
import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.tracking.buildTrackingMediaReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TraktRatingsTest {

    private val now = ms("2026-12-09T10:00:00Z")
    private val shawshankRating = TraktSyncRating(
        type = TraktRatingType.MOVIE,
        media = TraktSyncMedia(TraktSyncIds(trakt = 234, imdb = "tt0111161", tmdb = 278), "The Shawshank Redemption"),
        rating = 9,
    )
    private val jjkEpisodeRating = TraktSyncRating(
        type = TraktRatingType.EPISODE,
        media = TraktSyncMedia(TraktSyncIds(trakt = 158594, imdb = "tt12343534"), "Jujutsu Kaisen"),
        rating = 8,
        season = 1,
        number = 25,
    )
    private val requests = mutableListOf<Pair<String, String>>()
    private var respond: () -> RawHttpResponse = { response("{}") }
    private val defaultHttp = TraktHistoryService.http
    private val defaultHeaders = TraktHistoryService.headers
    private val defaultEpisode = TraktRatings.traktEpisode
    private lateinit var store: MemoryTraktSyncStore

    @BeforeTest
    fun setUp() {
        store = resetTraktSyncRepository { now }
        TraktHistoryService.http = TraktWriteHttp { _, url, _, body ->
            requests += url.substringAfter("api.trakt.tv") to body
            respond()
        }
        TraktHistoryService.headers = { mapOf("Authorization" to "Bearer token") }
        TraktRatings.traktEpisode = { media ->
            when {
                media.catalog?.videoId == "kitsu:45857:1" && media.episode?.season == 2 && media.episode?.number == 1 ->
                    TraktEpisodeResolution.Mapped(EpisodeMappingEntry(1, 25))
                media.catalog?.videoId == "kitsu:45857:9" -> TraktEpisodeResolution.Unavailable
                else -> TraktEpisodeResolution.Unchanged
            }
        }
    }

    @AfterTest
    fun tearDown() {
        TraktHistoryService.http = defaultHttp
        TraktHistoryService.headers = defaultHeaders
        TraktRatings.traktEpisode = defaultEpisode
        resetTraktSyncRepository(authenticated = false)
    }

    private fun response(body: String, status: Int = 200) =
        RawHttpResponse(status = status, statusText = "", url = "", body = body, headers = emptyMap())

    private fun seed(vararg ratings: TraktSyncRating) {
        store.seed(syncedSnapshot(ratings = ratings.toList()))
        reloadTraktSyncRepository()
    }

    private fun movie(): TrackingMediaReference =
        buildTrackingMediaReference(contentType = "movie", parentMetaId = "tt0111161", title = "The Shawshank Redemption")

    private fun jjkEpisode(): TrackingMediaReference = buildTrackingMediaReference(
        contentType = "series",
        parentMetaId = "tt12343534",
        videoId = "kitsu:45857:1",
        title = "Jujutsu Kaisen",
        seasonNumber = 2,
        episodeNumber = 1,
    )

    @Test
    fun `a stored movie rating is read by any id`() {
        seed(shawshankRating)

        assertEquals(9.0, TraktRatings.rating(movie()))
        assertEquals(9.0, TraktRatings.rating(buildTrackingMediaReference(contentType = "movie", parentMetaId = "tmdb:278")))
    }

    @Test
    fun `an anime episode rating is read in addon numbering`() = runBlocking {
        seed(jjkEpisodeRating)

        withTimeout(2_000) {
            while (TraktRatings.rating(jjkEpisode()) == null) delay(10)
        }

        assertEquals(8.0, TraktRatings.rating(jjkEpisode()))
    }

    @Test
    fun `rating an anime episode writes Trakt numbering and applies locally`() = runBlocking {
        seed()
        respond = { response("""{"added":{"movies":0,"shows":0,"seasons":0,"episodes":1},"not_found":{"movies":[],"shows":[],"seasons":[],"episodes":[]}}""") }

        val result = TraktRatings.rate(1, jjkEpisode(), 7)

        assertTrue(result.isComplete)
        val (path, body) = requests.single()
        assertEquals("/sync/ratings", path)
        val season = traktTestJson.parseToJsonElement(body).jsonObject
            .getValue("shows").jsonArray.single().jsonObject
            .getValue("seasons").jsonArray.single().jsonObject
        val episode = season.getValue("episodes").jsonArray.single().jsonObject
        assertEquals(1, season.getValue("number").jsonPrimitive.int)
        assertEquals(25, episode.getValue("number").jsonPrimitive.int)
        assertEquals(7, episode.getValue("rating").jsonPrimitive.int)
        assertEquals(7.0, TraktRatings.rating(jjkEpisode()))
    }

    @Test
    fun `an episode whose Trakt numbering is unknown is not rated`() = runBlocking {
        seed()
        val episode = jjkEpisode().copy(catalog = jjkEpisode().catalog?.copy(videoId = "kitsu:45857:9"))

        val result = TraktRatings.rate(1, episode, 7)

        assertFalse(result.isComplete)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `an id Trakt does not know is not saved`() = runBlocking {
        seed()
        respond = { response("""{"added":{"movies":0},"not_found":{"movies":[{"ids":{"imdb":"tt0111161"}}]}}""") }

        val result = TraktRatings.rate(1, movie(), 5)

        assertFalse(result.isComplete)
        assertNull(TraktRatings.rating(movie()))
    }

    @Test
    fun `removing a rating clears it`() = runBlocking {
        seed(shawshankRating)
        respond = { response("""{"deleted":{"movies":1}}""") }

        assertTrue(TraktRatings.rate(1, movie(), null).isComplete)
        assertEquals("/sync/ratings/remove", requests.single().first)
        assertNull(TraktRatings.rating(movie()))
    }

    @Test
    fun `a failed request keeps the rating`() = runBlocking {
        seed(shawshankRating)
        respond = { response("", status = 502) }

        assertFalse(TraktRatings.rate(1, movie(), 3).isComplete)
        assertEquals(9.0, TraktRatings.rating(movie()))
    }

    @Test
    fun `a movie and a show sharing a tmdb id keep separate ratings`() {
        val show = TraktSyncRating(
            type = TraktRatingType.SHOW,
            media = TraktSyncMedia(TraktSyncIds(trakt = 1, tmdb = 278), "Some Show"),
            rating = 3,
        )
        seed(shawshankRating, show)

        assertEquals(9.0, TraktRatings.rating(buildTrackingMediaReference(contentType = "movie", parentMetaId = "tmdb:278")))
        assertEquals(3.0, TraktRatings.rating(buildTrackingMediaReference(contentType = "series", parentMetaId = "tmdb:278")))
    }
}
