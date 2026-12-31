package com.nuvio.app.features.trakt

import kotlinx.coroutines.runBlocking
import kotlin.time.Instant
import kotlin.time.TestTimeSource
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal fun ms(iso: String): Long = Instant.parse(iso).toEpochMilliseconds()

internal fun traktShow(
    imdb: String?,
    tmdb: Int?,
    trakt: Int,
    title: String,
    slug: String? = title.lowercase().replace(' ', '-'),
    resetAt: String? = null,
    episodes: List<TraktSyncEpisode>
) = TraktSyncShow(
    media = TraktSyncMedia(TraktSyncIds(trakt = trakt, slug = slug, imdb = imdb, tmdb = tmdb), title),
    plays = episodes.sumOf { it.plays },
    lastWatchedAtMs = episodes.maxOfOrNull { it.lastWatchedAtMs ?: 0L },
    resetAtMs = resetAt?.let(::ms),
    episodes = episodes
)

internal fun watchedEpisode(season: Int, number: Int, watchedAt: String, plays: Int = 1) =
    TraktSyncEpisode(season = season, number = number, plays = plays, lastWatchedAtMs = ms(watchedAt))

internal fun traktMovie(imdb: String, tmdb: Int, trakt: Int, title: String, watchedAt: String, plays: Int = 1) =
    TraktSyncMovie(
        media = TraktSyncMedia(TraktSyncIds(trakt = trakt, imdb = imdb, tmdb = tmdb), title),
        plays = plays,
        lastWatchedAtMs = ms(watchedAt)
    )

internal fun episodePlayback(
    id: Long,
    show: TraktSyncShow,
    season: Int,
    number: Int,
    progress: Float,
    pausedAt: String
) = TraktSyncPlayback(
    id = id,
    progress = progress,
    pausedAtMs = ms(pausedAt),
    show = show.media,
    episode = TraktSyncPlaybackEpisode(season = season, number = number, title = "Episode $number")
)

internal fun moviePlayback(id: Long, movie: TraktSyncMovie, progress: Float, pausedAt: String) =
    TraktSyncPlayback(id = id, progress = progress, pausedAtMs = ms(pausedAt), movie = movie.media)

internal val truthBeTold = traktShow(
    imdb = "tt7821582",
    tmdb = 80054,
    trakt = 152693,
    title = "Truth Be Told",
    slug = "truth-be-told-2019",
    episodes = listOf(
        watchedEpisode(1, 1, "2021-01-24T21:23:00Z"),
        watchedEpisode(1, 2, "2021-01-25T21:48:00Z"),
        watchedEpisode(1, 3, "2021-01-25T21:48:00Z")
    )
)

internal val sugar = traktShow(
    imdb = "tt16418808",
    tmdb = 203744,
    trakt = 196180,
    title = "Sugar",
    slug = "sugar-2024",
    episodes = listOf(
        watchedEpisode(1, 7, "2026-06-10T20:00:00Z"),
        watchedEpisode(1, 8, "2026-06-11T20:00:00Z")
    )
)

internal val shawshank = traktMovie("tt0111161", 278, 234, "The Shawshank Redemption", "2026-05-07T10:54:36Z")

internal val traktTestJson = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }

internal class MemoryTraktSyncStore : TraktSyncPayloadStore {
    var profile = 1
    var account: String? = null
    val timeSource = TestTimeSource()
    val payloads = mutableMapOf<Int, String>()
    val playback = mutableMapOf<Int, String>()
    var saves = 0
    var playbackSaves = 0

    override fun load(profileId: Int): String? = payloads[profileId]

    override fun save(profileId: Int, payload: String) {
        saves += 1
        if (payload.isEmpty()) payloads.remove(profileId) else payloads[profileId] = payload
        playback.remove(profileId)
    }

    override fun loadPlayback(profileId: Int): String? = playback[profileId]

    override fun savePlayback(profileId: Int, payload: String) {
        playbackSaves += 1
        playback[profileId] = payload
    }

    fun seed(snapshot: TraktSyncSnapshot, profileId: Int = profile) {
        payloads[profileId] = traktTestJson.encodeToString(snapshot)
    }

    fun stored(profileId: Int = profile): TraktSyncSnapshot? =
        payloads[profileId]?.let { traktTestJson.decodeFromString<TraktSyncSnapshot>(it) }
}

internal open class FakeTraktSyncRemote(
    var activities: TraktSyncActivities = TraktSyncActivities(all = "2026-12-09T09:00:00.000Z"),
) : TraktSyncRemote {
    var failure: Exception? = null
    var activitiesCalls = 0
    var movies = listOf(shawshank)
    var shows = listOf(sugar)
    var playback = emptyList<TraktSyncPlayback>()
    var ratings = emptyList<TraktSyncRating>()

    override suspend fun fetchActivities(): TraktSyncActivities {
        activitiesCalls += 1
        failure?.let { throw it }
        return activities
    }
    override suspend fun fetchWatchedMovies() = movies
    override suspend fun fetchWatchedShows() = shows
    override suspend fun fetchPlayback() = playback
    override suspend fun fetchDroppedShows() = emptyList<TraktSyncMedia>()
    override suspend fun fetchRatings() = ratings
}

internal fun resetTraktSyncRepository(
    remote: TraktSyncRemote = FakeTraktSyncRemote(),
    authenticated: Boolean = true,
    now: () -> Long = { ms("2026-12-09T10:00:00Z") },
): MemoryTraktSyncStore {
    val store = MemoryTraktSyncStore()
    TraktSyncRepository.storage = store
    TraktSyncRepository.activeProfileId = { store.profile }
    TraktSyncRepository.clearLocalState()
    TraktSyncRepository.engine = TraktSyncEngine(remote, now)
    TraktSyncRepository.isAuthenticated = { authenticated }
    TraktSyncRepository.accountKey = { store.account }
    TraktSyncRepository.activityLimits = TraktActivityLimits(store.timeSource)
    TraktSyncRepository.now = now
    return store
}

internal fun syncedSnapshot(
    movies: List<TraktSyncMovie> = emptyList(),
    shows: List<TraktSyncShow> = emptyList(),
    ratings: List<TraktSyncRating>? = emptyList(),
    lastCheckedAtEpochMs: Long = 0L,
) = TraktSyncSnapshot(
    schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
    isInitialized = true,
    activities = TraktSyncActivities(all = "2026-12-09T09:00:00.000Z"),
    watchedMovies = movies,
    watchedShows = shows,
    ratings = ratings,
    lastCheckedAtEpochMs = lastCheckedAtEpochMs,
)

internal fun reloadTraktSyncRepository() {
    TraktSyncRepository.onProfileChanged()
    runBlocking { TraktSyncRepository.awaitLoaded() }
}
