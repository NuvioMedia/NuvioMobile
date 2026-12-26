package com.nuvio.app.features.downloads

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.home.MetaPreview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalMediaMetadataParserTest {

    @Test
    fun parsesFoundationExampleFilename() {
        val fileName = "Foundation (2021) - S01E08 - The Missing Piece (1080p ATVP WEB-DL x265 t3nzin).mkv"
        val parsed = assertNotNull(LocalMediaMetadataParser.parse(fileName))

        assertEquals(fileName, parsed.fileName)
        assertEquals("mkv", parsed.extension)
        assertEquals("Foundation", parsed.title)
        assertEquals(2021, parsed.year)
        assertTrue(parsed.isEpisode)
        assertEquals("series", parsed.contentType)
        assertEquals(1, parsed.seasonNumber)
        assertEquals(8, parsed.episodeNumber)
        assertEquals("The Missing Piece", parsed.episodeTitle)
        assertEquals("1080p", parsed.resolution)
        assertEquals("ATVP", parsed.streamingService)
        assertEquals("WEB-DL", parsed.source)
        assertEquals("x265", parsed.videoCodec)
        assertEquals("t3nzin", parsed.releaseGroup)
        assertEquals("1080p • ATVP • WEB-DL • x265", parsed.streamTitle)
    }

    @Test
    fun parsesSceneStyleSeriesFilename() {
        val fileName = "Foundation.2021.S01E08.The.Missing.Piece.2160p.ATVP.WEB-DL.DDP5.1.Atmos.DV.HEVC-GROUP.mkv"
        val parsed = assertNotNull(LocalMediaMetadataParser.parse(fileName))

        assertEquals("Foundation", parsed.title)
        assertEquals(2021, parsed.year)
        assertEquals(1, parsed.seasonNumber)
        assertEquals(8, parsed.episodeNumber)
        assertEquals("The Missing Piece", parsed.episodeTitle)
        assertEquals("2160p", parsed.resolution)
        assertEquals("ATVP", parsed.streamingService)
        assertEquals("WEB-DL", parsed.source)
        assertEquals("DV", parsed.hdr)
        assertEquals("HEVC", parsed.videoCodec)
        assertEquals("GROUP", parsed.releaseGroup)
    }

    @Test
    fun parsesMovieFilename() {
        val fileName = "Dune Part Two (2024) (2160p BluRay REMUX HDR10 x265).mkv"
        val parsed = assertNotNull(LocalMediaMetadataParser.parse(fileName))

        assertEquals("Dune Part Two", parsed.title)
        assertEquals(2024, parsed.year)
        assertFalse(parsed.isEpisode)
        assertEquals("movie", parsed.contentType)
        assertNull(parsed.seasonNumber)
        assertNull(parsed.episodeNumber)
        assertEquals("2160p", parsed.resolution)
        assertEquals("HDR10", parsed.hdr)
        assertEquals("x265", parsed.videoCodec)
    }

    @Test
    fun parsesAlternate1x08EpisodeFormat() {
        val parsed = assertNotNull(LocalMediaMetadataParser.parse("Breaking Bad - 1x08 - Pilot.mp4"))

        assertEquals("Breaking Bad", parsed.title)
        assertEquals(1, parsed.seasonNumber)
        assertEquals(8, parsed.episodeNumber)
        assertEquals("Pilot", parsed.episodeTitle)
        assertEquals("mp4", parsed.extension)
    }

    @Test
    fun rejectsUnsupportedExtensions() {
        assertNull(LocalMediaMetadataParser.parse("Foundation.S01E08.srt"))
        assertNull(LocalMediaMetadataParser.parse("notes.txt"))
        assertFalse(LocalMediaMetadataParser.isSupportedVideoFile("poster.jpg"))
        assertTrue(LocalMediaMetadataParser.isSupportedVideoFile("video.mkv"))
    }

    @Test
    fun selectsBestCandidateByTitleAndYear() {
        val parsed = assertNotNull(
            LocalMediaMetadataParser.parse("Foundation (2021) - S01E08 - The Missing Piece (1080p ATVP WEB-DL x265 t3nzin).mkv"),
        )
        val candidates = listOf(
            MetaPreview(id = "tt9999999", type = "series", name = "Foundation Documentary", releaseInfo = "2019"),
            MetaPreview(id = "tt0804484", type = "series", name = "Foundation", releaseInfo = "2021–"),
            MetaPreview(id = "tt1111111", type = "series", name = "Foundation", releaseInfo = "2015"),
        )

        val best = assertNotNull(LocalMediaMetadataFetcher.selectBestCandidate(parsed, candidates))
        assertEquals("tt0804484", best.id)
    }

    @Test
    fun buildsMatchedDownloadItemWithEpisodeMetadata() {
        val fileName = "Foundation (2021) - S01E08 - The Missing Piece (1080p ATVP WEB-DL x265 t3nzin).mkv"
        val source = LocalMediaImportSource(
            fileName = fileName,
            localFileUri = "content://downloads/foundation-s01e08.mkv",
            sizeBytes = 2_400_000_000L,
        )
        val parsed = assertNotNull(LocalMediaMetadataParser.parse(fileName))
        val match = MetaPreview(
            id = "tt0804484",
            type = "series",
            name = "Foundation",
            poster = "https://img.example/poster.jpg",
            releaseInfo = "2021–",
        )
        val details = MetaDetails(
            id = "tt0804484",
            type = "series",
            name = "Foundation",
            poster = "https://img.example/poster.jpg",
            background = "https://img.example/bg.jpg",
            logo = "https://img.example/logo.png",
            videos = listOf(
                MetaVideo(
                    id = "tt0804484:1:8",
                    title = "The Missing Piece",
                    season = 1,
                    episode = 8,
                    thumbnail = "https://img.example/ep8.jpg",
                ),
            ),
        )

        val item = LocalMediaMetadataFetcher.buildDownloadItem(
            source = source,
            parsed = parsed,
            match = match,
            details = details,
            nowEpochMs = 1_700_000_000_000L,
            id = "local_test_1",
        )

        assertTrue(item.isLocalImport)
        assertTrue(item.isPlayable)
        assertEquals(DownloadStatus.Completed, item.status)
        assertEquals("tt0804484", item.parentMetaId)
        assertEquals("series", item.parentMetaType)
        assertEquals("tt0804484:1:8", item.videoId)
        assertEquals("Foundation", item.title)
        assertEquals(1, item.seasonNumber)
        assertEquals(8, item.episodeNumber)
        assertEquals("The Missing Piece", item.episodeTitle)
        assertEquals("https://img.example/ep8.jpg", item.episodeThumbnail)
        assertEquals("1080p • ATVP • WEB-DL • x265", item.streamTitle)
        assertEquals(2_400_000_000L, item.totalBytes)
        assertEquals("Local Storage", item.providerName)
    }

    @Test
    fun buildsOfflineFallbackDownloadItemWhenUnmatched() {
        val fileName = "Foundation (2021) - S01E08 - The Missing Piece (1080p ATVP WEB-DL x265 t3nzin).mkv"
        val source = LocalMediaImportSource(
            fileName = fileName,
            localFileUri = "file:///storage/emulated/0/Movies/$fileName",
            sizeBytes = 1_900_000_000L,
        )
        val parsed = assertNotNull(LocalMediaMetadataParser.parse(fileName))

        val item = LocalMediaMetadataFetcher.buildDownloadItem(
            source = source,
            parsed = parsed,
            match = null,
            details = null,
            nowEpochMs = 1_700_000_000_000L,
            id = "local_test_2",
        )

        assertTrue(item.isLocalImport)
        assertEquals("local:series:foundation-2021", item.parentMetaId)
        assertEquals("local:series:foundation-2021:1:8", item.videoId)
        assertEquals("Foundation", item.title)
        assertEquals("The Missing Piece", item.episodeTitle)
        assertEquals(1, item.seasonNumber)
        assertEquals(8, item.episodeNumber)
        assertEquals("1080p • ATVP • WEB-DL • x265", item.streamTitle)
    }

    @Test
    fun parsesFromParentFolderWhenFileNameIsShort() {
        val parsed = assertNotNull(
            LocalMediaMetadataParser.parse(
                rawFileName = "S01E08.mkv",
                parentFolderPath = "TV Shows/Foundation (2021)/Season 1",
            ),
        )
        assertEquals("Foundation", parsed.title)
        assertEquals(2021, parsed.year)
        assertEquals(1, parsed.seasonNumber)
        assertEquals(8, parsed.episodeNumber)
        assertEquals("series", parsed.contentType)

        val epOnly = assertNotNull(
            LocalMediaMetadataParser.parse(
                rawFileName = "Episode 08.mkv",
                parentFolderPath = "Foundation (2021)/Season 1",
            ),
        )
        assertEquals("Foundation", epOnly.title)
        assertEquals(2021, epOnly.year)
        assertEquals(1, epOnly.seasonNumber)
        assertEquals(8, epOnly.episodeNumber)
    }

    @Test
    fun matchesSidecarSubtitlesAndInfersLanguage() {
        val video = "Foundation (2021) - S01E08 - The Missing Piece (1080p ATVP WEB-DL x265 t3nzin).mkv"
        val exactSub = "Foundation (2021) - S01E08 - The Missing Piece (1080p ATVP WEB-DL x265 t3nzin).srt"
        val enSub = "Foundation (2021) - S01E08 - The Missing Piece (1080p ATVP WEB-DL x265 t3nzin).en.srt"
        val otherSub = "Foundation (2021) - S01E07 - Other.en.srt"

        assertTrue(LocalMediaMetadataParser.isSidecarSubtitleMatch(video, exactSub))
        assertTrue(LocalMediaMetadataParser.isSidecarSubtitleMatch(video, enSub))
        assertFalse(LocalMediaMetadataParser.isSidecarSubtitleMatch(video, otherSub))
        assertEquals("und", LocalMediaMetadataParser.inferSubtitleLanguage(video, exactSub))
        assertEquals("en", LocalMediaMetadataParser.inferSubtitleLanguage(video, enSub))
    }
}
