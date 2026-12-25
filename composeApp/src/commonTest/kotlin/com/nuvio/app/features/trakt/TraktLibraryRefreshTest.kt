package com.nuvio.app.features.trakt

import com.nuvio.app.features.addons.RawHttpResponse
import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class TraktLibraryRefreshTest {
    private class MemoryLibraryStore(var payload: String? = null) : TraktLibraryPayloadStore {
        override fun load(): String? = payload

        override fun save(payload: String) {
            this.payload = payload
        }
    }

    private val defaultHttp = TraktLibraryRepository.http
    private val defaultHeaders = TraktLibraryRepository.headers
    private val defaultIsAuthenticated = TraktLibraryRepository.isAuthenticated
    private val defaultNow = TraktLibraryRepository.now
    private val defaultWatchlistTitle = TraktLibraryRepository.watchlistTitle

    private val lock = SynchronizedObject()
    private val requests = mutableListOf<String>()
    private val store = MemoryLibraryStore()
    private val remote = FakeTraktSyncRemote(activities(watchlist = "w1", lists = "l1"))
    private var clock = ms("2026-12-09T10:00:00Z")
    private var watchlist = listOf("tt0000001")
    private var listDates = mapOf(7 to "a1", 8 to "b1")
    private var beforeResponse: suspend (String) -> Unit = {}

    @BeforeTest
    fun setUp() {
        resetTraktSyncRepository(remote = remote, now = { clock })
        TraktLibraryRepository.storage = store
        TraktLibraryRepository.headers = { emptyMap() }
        TraktLibraryRepository.isAuthenticated = { true }
        TraktLibraryRepository.now = { clock }
        TraktLibraryRepository.watchlistTitle = { "Watchlist" }
        TraktLibraryRepository.http = TraktWriteHttp { method, url, _, _ ->
            val path = url.removePrefix("https://api.trakt.tv").substringBefore('?')
            synchronized(lock) { requests += "$method $path" }
            beforeResponse(path)
            RawHttpResponse(status = 200, statusText = "OK", url = url, body = bodyFor(path), headers = emptyMap())
        }
        TraktLibraryRepository.onProfileChanged()
        runBlocking {
            TraktSyncRepository.refresh(TrackingRefreshIntent.AUTOMATIC)
            TraktLibraryRepository.refreshNow()
        }
        takeRequests()
    }

    @AfterTest
    fun tearDown() {
        store.payload = null
        TraktLibraryRepository.onProfileChanged()
        TraktLibraryRepository.http = defaultHttp
        TraktLibraryRepository.headers = defaultHeaders
        TraktLibraryRepository.isAuthenticated = defaultIsAuthenticated
        TraktLibraryRepository.now = defaultNow
        TraktLibraryRepository.watchlistTitle = defaultWatchlistTitle
    }

    @Test
    fun `nothing is fetched again while the Trakt dates stay the same`() = runBlocking {
        clock += 6 * 60_000L

        TraktLibraryRepository.ensureFresh()

        assertEquals(2, remote.activitiesCalls)
        assertEquals(emptyList(), takeRequests())
    }

    @Test
    fun `a changed watchlist fetches only the watchlist`() = runBlocking {
        watchlist = listOf("tt0000001", "tt0000002")
        remote.activities = activities(watchlist = "w2", lists = "l1")
        clock += 6 * 60_000L

        TraktLibraryRepository.ensureFresh()
        waitUntil { TraktLibraryRepository.isInAnyList("tt0000002", "movie") }

        assertEquals(
            setOf("GET /users/me/watchlist/movies/rank", "GET /users/me/watchlist/shows/rank"),
            takeRequests().toSet(),
        )
        assertTrue(TraktLibraryRepository.isInAnyList("tt0000007", "movie"))
    }

    @Test
    fun `a changed list fetches only that list`() = runBlocking {
        listDates = mapOf(7 to "a1", 8 to "b2")
        remote.activities = activities(watchlist = "w1", lists = "l2")
        clock += 6 * 60_000L

        TraktLibraryRepository.ensureFresh()
        waitUntil { !TraktLibraryRepository.uiState.value.isLoading }

        assertEquals(
            setOf("GET /users/me/lists", "GET /users/me/lists/8/items/movie", "GET /users/me/lists/8/items/show"),
            takeRequests().toSet(),
        )
        assertTrue(TraktLibraryRepository.isInAnyList("tt0000007", "movie"))
    }

    @Test
    fun `a manual refresh fetches everything`() = runBlocking {
        clock += 6 * 60_000L

        TraktLibraryRepository.refreshNow()

        assertEquals(7, takeRequests().size)
    }

    @Test
    fun `a library stored without dates is fetched once`() = runBlocking {
        store.payload = """{"version":1,"listTabs":[{"key":"trakt:watchlist","title":"Watchlist","type":"WATCHLIST"}],""" +
            """"entriesByList":{"trakt:watchlist":[]}}"""
        TraktLibraryRepository.onProfileChanged()

        TraktLibraryRepository.ensureFresh()
        assertEquals(7, takeRequests().size)

        TraktLibraryRepository.onProfileChanged()
        TraktLibraryRepository.ensureFresh()
        assertEquals(emptyList(), takeRequests())
    }

    @Test
    fun `list membership does not wait for a running refresh`() = runBlocking {
        val release = CompletableDeferred<Unit>()
        beforeResponse = { release.await() }
        clock += 6 * 60_000L
        val refresh = async(Dispatchers.Default) { TraktLibraryRepository.refreshNow() }
        waitUntil { synchronized(lock) { requests.isNotEmpty() } }

        val membership = withTimeout(2_000L) { TraktLibraryRepository.getMembershipSnapshot(movie("tt0000001")) }

        assertEquals(true, membership.listMembership["trakt:watchlist"])
        release.complete(Unit)
        refresh.await()
    }

    @Test
    fun `a title added during a refresh is not lost`() = runBlocking {
        val release = CompletableDeferred<Unit>()
        beforeResponse = { path -> if (path == "/users/me/lists") release.await() }
        clock += 6 * 60_000L
        val refresh = async(Dispatchers.Default) { TraktLibraryRepository.refreshNow() }
        waitUntil { synchronized(lock) { requests.isNotEmpty() } }

        TraktLibraryRepository.applyMembershipChanges(
            item = movie("tt0000009"),
            changes = TraktMembershipChanges(mapOf("trakt:watchlist" to true)),
        )
        watchlist = listOf("tt0000001", "tt0000009")
        release.complete(Unit)
        refresh.await()

        assertTrue(TraktLibraryRepository.isInAnyList("tt0000009", "movie"))
        assertEquals(2, takeRequests().count { it == "GET /users/me/lists" })
    }

    @Test
    fun `lists missing from the saved choice stay unchanged`() = runBlocking {
        TraktLibraryRepository.applyMembershipChanges(
            item = movie("tt0000007"),
            changes = TraktMembershipChanges(mapOf("trakt:watchlist" to true)),
        )

        assertEquals(listOf("POST /sync/watchlist"), takeRequests().filter { it.startsWith("POST") })
        assertEquals(
            setOf("trakt:watchlist", "trakt:list:7"),
            TraktLibraryRepository.uiState.value.membershipByContent["movie:tt0000007"],
        )
    }

    @Test
    fun profileSwitchWhileGettingHeadersSkipsTheOldWrite() = runBlocking {
        val headers = CompletableDeferred<Map<String, String>>()
        TraktLibraryRepository.headers = { headers.await() }
        val write = async(start = CoroutineStart.UNDISPATCHED) {
            TraktLibraryRepository.applyMembershipChanges(
                item = movie("tt0000009"),
                changes = TraktMembershipChanges(mapOf("trakt:watchlist" to true)),
            )
        }

        TraktLibraryRepository.onProfileChanged()
        headers.complete(emptyMap())
        write.await()

        assertEquals(emptyList(), takeRequests())
        assertFalse(TraktLibraryRepository.isInAnyList("tt0000009", "movie"))
    }

    @Test
    fun profileSwitchKeepsPendingWatchlistSavesSeparate() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        beforeResponse = { path ->
            if (path == "/sync/watchlist") {
                entered.complete(Unit)
                release.await()
            }
        }
        val write = async(Dispatchers.Default) {
            TraktLibraryRepository.applyMembershipChanges(
                item = movie("tt0000009"),
                changes = TraktMembershipChanges(mapOf("trakt:watchlist" to true)),
            )
        }
        try {
            withTimeout(5_000L) { entered.await() }
            clock += 6 * 60_000L
            val oldRefresh = async(Dispatchers.Default) { TraktLibraryRepository.refreshNow() }
            waitUntil { TraktLibraryRepository.uiState.value.isLoading }
            store.payload = null
            watchlist = listOf("tt0000002")
            TraktLibraryRepository.onProfileChanged()
            withTimeout(5_000L) { TraktLibraryRepository.refreshNow() }
            withTimeout(5_000L) { oldRefresh.await() }
            assertTrue(TraktLibraryRepository.isInAnyList("tt0000002", "movie"))
        } finally {
            release.complete(Unit)
            write.await()
        }
        assertFalse(TraktLibraryRepository.isInAnyList("tt0000009", "movie"))
        clock += 6 * 60_000L
        watchlist = listOf("tt0000003")
        withTimeout(5_000L) { TraktLibraryRepository.refreshNow() }
        assertTrue(TraktLibraryRepository.isInAnyList("tt0000003", "movie"))
    }

    private fun activities(watchlist: String, lists: String) = TraktSyncActivities(
        all = "$watchlist$lists",
        watchlistUpdatedAt = watchlist,
        listsUpdatedAt = lists,
    )

    private fun bodyFor(path: String): String = when (path) {
        "/users/me/watchlist/movies/rank" -> watchlist.joinToString(",", "[", "]", transform = ::movieJson)
        "/users/me/lists" -> listDates.entries.joinToString(",", "[", "]") { (id, date) ->
            """{"name":"List $id","type":"personal","updated_at":"$date","ids":{"trakt":$id,"slug":"list-$id"}}"""
        }
        "/users/me/lists/7/items/movie" -> "[${movieJson("tt0000007")}]"
        "/users/me/lists/8/items/movie" -> "[${movieJson("tt0000008")}]"
        "/sync/watchlist" -> """{"added":{"movies":1}}"""
        else -> "[]"
    }

    private fun movieJson(imdb: String) =
        """{"rank":1,"listed_at":"2026-12-01T10:00:00.000Z","type":"movie",""" +
            """"movie":{"title":"$imdb","year":2026,"ids":{"imdb":"$imdb"}}}"""

    private fun movie(imdb: String) = LibraryItem(id = imdb, type = "movie", name = imdb, savedAtEpochMs = 1L)

    private fun takeRequests(): List<String> = synchronized(lock) { requests.toList().also { requests.clear() } }

    private suspend fun waitUntil(condition: () -> Boolean) = withTimeout(5_000L) {
        while (!condition()) delay(10L)
    }
}
