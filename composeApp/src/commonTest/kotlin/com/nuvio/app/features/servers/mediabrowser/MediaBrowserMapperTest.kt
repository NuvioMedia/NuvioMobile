package com.nuvio.app.features.servers.mediabrowser

import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.servers.ServerMediaFacts
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaBrowserMapperTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val mapper = MediaBrowserMapper("https://media.example.com/jellyfin", "cabc")

    private val movie = json.decodeFromString(
        BaseItem.serializer(),
        """
        {
          "Id": "f1c9a0",
          "Name": "Director's Cut",
          "Type": "Movie",
          "ProductionYear": 2007,
          "CommunityRating": 7.84,
          "RunTimeTicks": 72000000000,
          "ProviderIds": {"Imdb": "tt0111161", "Tmdb": "278", "Tvdb": null},
          "ImageTags": {"Primary": "p1"},
          "BackdropImageTags": ["b1"],
          "MediaSources": [
            {"Id": "ms1", "Name": "4K Remux", "Path": "/media/movie.mkv", "Container": "mkv", "Size": 50000000000,
             "Bitrate": 60000000,
             "MediaStreams": [{"Type": "Video", "Codec": "hevc", "Width": 3840, "Height": 1600, "DisplayTitle": "4K HEVC HDR"},
               {"Type": "Audio", "Codec": "truehd", "Language": "eng", "DisplayTitle": "English - Dolby TrueHD + Dolby Atmos - 7.1"}]},
            {"Id": "ms2", "Name": "1080p", "Path": "/media/movie-1080p.mp4", "Container": "mp4"}
          ]
        }
        """,
    )

    @Test
    fun mapsPreviewWithNativeIdentityAndUnauthenticatedArtwork() {
        val preview = mapper.preview(movie)!!
        assertEquals(ServerItemRef("cabc", "f1c9a0"), ServerItemRef.parse(preview.id))
        assertEquals("movie", preview.type)
        assertEquals("Director's Cut", preview.name)
        assertEquals("2007", preview.releaseInfo)
        assertEquals("7.8", preview.imdbRating)
        assertTrue(preview.poster!!.startsWith("https://media.example.com/jellyfin/Items/f1c9a0/Images/Primary?tag=p1"))
        assertFalse(preview.poster!!.contains("api_key"))
    }

    @Test
    fun keepsExternalIdsSeparateFromNativeId() {
        val ids = movie.externalIds()
        assertEquals("tt0111161", ids.imdb)
        assertEquals(278L, ids.tmdb)
        assertNull(ids.tvdb)
        assertEquals("tt0111161", mapper.details(movie, emptyList()).imdbId)
    }

    @Test
    fun listsEveryVersionAsCandidate() {
        val candidates = mapper.candidates(movie)
        assertEquals(listOf("ms1", "ms2"), candidates.map { it.target.mediaSourceId })
        assertEquals("4K Remux", candidates.first().title)
        assertEquals("movie.mkv", candidates.first().filename)
        val media = candidates.first().media
        assertEquals(2160, media.resolution)
        assertEquals("HEVC", media.videoCodec)
        assertEquals(60_000L, media.bitrateKbps)
        assertEquals(listOf("4K HEVC HDR", "English - Dolby TrueHD + Dolby Atmos - 7.1", "truehd", "eng"), media.labels)
        assertEquals(ServerMediaFacts(), candidates.last().media)
    }

    @Test
    fun leavesTrackTitlesOutOfTheFormatterLabels() {
        // DisplayTitle starts with the track's own title, free text its owner sets.
        val source = json.decodeFromString(MediaSource.serializer(), """
            {"Id": "ms3", "Path": "/media/movie.mkv",
             "MediaStreams": [{"Type": "Video", "Codec": "h264", "Width": 1920, "Height": 1080,
                 "Title": "Extended commentary cut", "DisplayTitle": "Extended commentary cut - 1080p H264 SDR"},
               {"Type": "Audio", "Codec": "ac3", "Language": "eng", "Title": "Commentary with Stan Lee",
                 "ChannelLayout": "stereo", "DisplayTitle": "Commentary with Stan Lee - English - Dolby Digital - Stereo"}]}
        """)
        val labels = mapper.candidates(movie.copy(mediaSources = listOf(source))).single().media.labels

        assertEquals(listOf("1080p H264 SDR", "English - Dolby Digital - Stereo", "ac3", "stereo", "eng"), labels)
    }

    @Test
    fun skipsVersionsThatCannotPlay() {
        val withNotices = movie.copy(
            mediaSources = movie.mediaSources + json.decodeFromString(
                MediaSource.serializer(),
                """{"Id": "notice", "Type": "Placeholder", "Name": "Torrentio: rate limited"}""",
            ),
        )
        assertEquals(listOf("ms1", "ms2"), mapper.candidates(withNotices).map { it.target.mediaSourceId })

        val onlyNotice = movie.copy(mediaSources = withNotices.mediaSources.takeLast(1))
        assertTrue(mapper.candidates(onlyNotice).isEmpty())
    }

    @Test
    fun missingItemsHaveNoCandidates() {
        assertTrue(mapper.candidates(movie.copy(locationType = "Virtual")).isEmpty())
    }

    @Test
    fun mapsEpisodesWithNativeIdsAndAvailability() {
        val episode = json.decodeFromString(
            BaseItem.serializer(),
            """{"Id": "e42", "Name": "Pilot", "Type": "Episode", "ParentIndexNumber": 0, "IndexNumber": 1, "LocationType": "Virtual"}""",
        )
        val video = mapper.video(episode)
        assertEquals(ServerItemRef("cabc", "e42").encode(), video.id)
        assertEquals(0, video.season)
        assertEquals(1, video.episode)
        assertFalse(video.available)
    }

    @Test
    fun mapsCollectionsAndCollectionLibraries() {
        assertEquals("collection", mapper.preview(movie.copy(type = "BoxSet"))!!.type)
        assertEquals("collection", mapper.preview(movie.copy(type = "Folder"))!!.type)
        assertEquals(com.nuvio.app.features.servers.ServerMediaKind.COLLECTION, libraryKind("boxsets"))
        assertNull(libraryKind("music"))
        assertEquals(com.nuvio.app.features.servers.ServerMediaKind.MIXED, libraryKind(null, "CollectionFolder"))
        assertEquals(com.nuvio.app.features.servers.ServerMediaKind.MIXED, libraryKind("mixed", "CollectionFolder"))
        assertNull(libraryKind(null, "UserView"))
    }

    @Test
    fun readsEveryKnownProviderId() {
        val ids = movie.copy(
            providerIds = mapOf("Imdb" to "tt1", "AniList" to "21", "Kitsu" to "7442", "MyAnimeList" to "5114", "Zap2It" to "EP1"),
        ).externalIds()
        assertEquals("tt1", ids.imdb)
        assertEquals(21L, ids.anilist)
        assertEquals(7442L, ids.kitsu)
        assertEquals(5114L, ids.mal)
        assertNull(ids.trakt)
    }

    @Test
    fun ignoresUnsupportedItemTypes() {
        assertNull(mapper.preview(movie.copy(type = "MusicAlbum")))
    }
}
