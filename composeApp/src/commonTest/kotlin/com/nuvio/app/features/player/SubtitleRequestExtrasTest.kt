package com.nuvio.app.features.player

import com.nuvio.app.features.streams.StreamBehaviorHints
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SubtitleRequestExtrasTest {

    @Test
    fun blankHintsDoNotMaskPlaybackFilenameOrDisableHashEnrichment() {
        val extras = SubtitleRequestExtras.from(StreamBehaviorHints(filename = "  ", videoHash = " ", videoSize = 0L), "https://cdn.example/The%20Middle.S04E17.mkv?token=private")
        assertEquals("The Middle.S04E17.mkv", extras?.filename)
        assertNull(extras?.videoHash)
        assertNull(extras?.videoSize)
        assertEquals("filename=The%20Middle.S04E17.mkv", extras?.toPathSegment())
    }

    @Test
    fun validHintsRemainAuthoritative() {
        val extras = SubtitleRequestExtras.from(StreamBehaviorHints(filename = " Actual.S04E17.mkv ", videoHash = " abc123 ", videoSize = 42L), "https://cdn.example/other.mkv")
        assertEquals("Actual.S04E17.mkv", extras?.filename)
        assertEquals("abc123", extras?.videoHash)
        assertEquals(42L, extras?.videoSize)
    }

    @Test
    fun normalizesHintsWithoutPlaybackUrl() {
        val extras = SubtitleRequestExtras.from(StreamBehaviorHints(filename = " Actual.mkv ", videoHash = " abc123 ", videoSize = -1L))
        assertEquals("Actual.mkv", extras?.filename)
        assertEquals("abc123", extras?.videoHash)
        assertNull(extras?.videoSize)
    }

    @Test
    fun decodedCompoundFilenameKeepsRequestExtrasAndAddonQuery() {
        val extras = SubtitleRequestExtras.from(
            StreamBehaviorHints(filename = " ", videoHash = " hash ", videoSize = 42L),
            "https://cdn.example/Movie.2024.1080p.%5BWEB%5D.A%26B.mkv?token=private#fragment",
        )
        assertEquals(
            "https://addon.example/subtitles/movie/tt123/videoHash=hash&videoSize=42&filename=Movie.2024.1080p.%5BWEB%5D.A%26B.mkv.json?key=val",
            buildSubtitleRequestUrl("https://addon.example/manifest.json?key=val", "movie", "tt123", extras),
        )
    }

    @Test
    fun buildsExtrasSegmentInStremioFieldOrderWithEncodedValues() {
        val extras = SubtitleRequestExtras(
            filename = "John.Wick.Chapter.4.2023.720p.WEBRip.x264.AAC-[YTS.MX].mp4",
            videoSize = 1_632_335_363L,
            videoHash = "9d8c1e6c3d434f50",
        )

        assertEquals(
            "videoHash=9d8c1e6c3d434f50&videoSize=1632335363&filename=John.Wick.Chapter.4.2023.720p.WEBRip.x264.AAC-%5BYTS.MX%5D.mp4",
            extras.toPathSegment(),
        )
    }

    @Test
    fun includesOnlyProvidedExtras() {
        assertEquals(
            "filename=Movie.2024.1080p.mkv",
            SubtitleRequestExtras(filename = "Movie.2024.1080p.mkv").toPathSegment(),
        )
        assertEquals(
            "videoSize=1632335363",
            SubtitleRequestExtras(videoSize = 1_632_335_363L).toPathSegment(),
        )
        assertEquals(
            "videoHash=9d8c1e6c3d434f50",
            SubtitleRequestExtras(videoHash = "9d8c1e6c3d434f50").toPathSegment(),
        )
    }

    @Test
    fun ignoresBlankAndNonPositiveValues() {
        assertNull(SubtitleRequestExtras().toPathSegment())
        assertNull(SubtitleRequestExtras(filename = "   ", videoHash = "").toPathSegment())
        assertNull(SubtitleRequestExtras(videoSize = 0L).toPathSegment())
        assertEquals(
            "videoSize=1",
            SubtitleRequestExtras(filename = " ", videoSize = 1L).toPathSegment(),
        )
    }

    @Test
    fun buildsExtrasFromStreamBehaviorHints() {
        assertEquals(
            "videoHash=abc123&videoSize=42&filename=Movie.2024.mkv",
            SubtitleRequestExtras.from(
                StreamBehaviorHints(filename = "Movie.2024.mkv", videoSize = 42L, videoHash = "abc123"),
            )?.toPathSegment(),
        )
        assertNull(SubtitleRequestExtras.from(StreamBehaviorHints()))
    }

    @Test
    fun subtitleRequestUrlAppendsExtrasBeforeJsonSuffix() {
        val url = buildSubtitleRequestUrl(
            manifestUrl = "https://addon.example.com/manifest.json",
            type = "tv",
            videoId = "tt37532893:1:5",
            extras = SubtitleRequestExtras(
                filename = "Episode Five.mkv",
                videoSize = 123L,
                videoHash = "deadbeef",
            ),
        )

        assertEquals(
            "https://addon.example.com/subtitles/series/tt37532893%3A1%3A5/videoHash=deadbeef&videoSize=123&filename=Episode%20Five.mkv.json",
            url,
        )
    }

    @Test
    fun subtitleRequestUrlKeepsExistingShapeWhenNoUsableExtrasExist() {
        assertEquals(
            "https://addon.example.com/subtitles/series/tt37532893%3A1%3A5.json",
            buildSubtitleRequestUrl(
                manifestUrl = "https://addon.example.com/manifest.json",
                type = "series",
                videoId = "tt37532893:1:5",
                extras = SubtitleRequestExtras(filename = "  "),
            ),
        )
    }

    @Test
    fun enrichingExtrasWithComputedHashPreservesExistingFields() {
        val original = SubtitleRequestExtras(
            filename = "Movie.2024.mkv",
            videoSize = 1_500_000L,
        )
        val enriched = original.copy(
            videoHash = "cafebabe01234567",
        )
        assertEquals("cafebabe01234567", enriched.videoHash)
        assertEquals("Movie.2024.mkv", enriched.filename)
        assertEquals(1_500_000L, enriched.videoSize)
        assertEquals(
            "videoHash=cafebabe01234567&videoSize=1500000&filename=Movie.2024.mkv",
            enriched.toPathSegment(),
        )
    }

    @Test
    fun enrichingExtrasPreservesAddonVideoSizeOverComputedFileSize() {
        val addonExtras = SubtitleRequestExtras(
            filename = "Movie.mkv",
            videoSize = 999L,
        )
        // Simulate hash computation returning a different fileSize — addon-provided
        // videoSize takes priority (same logic as fetchAddonSubtitlesWithHashComputation).
        val enriched = addonExtras.copy(
            videoHash = "0011223344556677",
            videoSize = addonExtras.videoSize ?: 123_456L,
        )
        assertEquals(999L, enriched.videoSize)
    }

    @Test
    fun enrichingNullExtrasCreatesNewExtrasFromHashResult() {
        val original: SubtitleRequestExtras? = null
        val enriched = (original ?: SubtitleRequestExtras()).copy(
            videoHash = "aabbccdd",
            videoSize = (original?.videoSize ?: 42L),
        )
        assertEquals("aabbccdd", enriched.videoHash)
        assertEquals(42L, enriched.videoSize)
        assertNull(enriched.filename)
        assertEquals(
            "videoHash=aabbccdd&videoSize=42",
            enriched.toPathSegment(),
        )
    }

    @Test
    fun fromReturnsNullWhenHintsHaveOnlyBlankValues() {
        assertNull(SubtitleRequestExtras.from(StreamBehaviorHints(filename = "  ", videoSize = 0L, videoHash = "")))
    }

    @Test
    fun fromRetainsVideoHashFromHints() {
        val extras = SubtitleRequestExtras.from(
            StreamBehaviorHints(videoHash = "prehashed", videoSize = 100L),
        )
        assertEquals("prehashed", extras?.videoHash)
        assertEquals(100L, extras?.videoSize)
    }

    @Test
    fun subtitleRequestUrlPassesNullExtrasCleanly() {
        assertEquals(
            "https://addon.example.com/subtitles/movie/tt1234567.json",
            buildSubtitleRequestUrl(
                manifestUrl = "https://addon.example.com/manifest.json",
                type = "movie",
                videoId = "tt1234567",
                extras = null,
            ),
        )
    }

    @Test
    fun subtitleRequestUrlPreservesAddonQueryParameters() {
        assertEquals(
            "https://addon.example.com/subtitles/movie/tt1234567/videoHash=abc.json?key=val",
            buildSubtitleRequestUrl(
                manifestUrl = "https://addon.example.com/manifest.json?key=val",
                type = "movie",
                videoId = "tt1234567",
                extras = SubtitleRequestExtras(videoHash = "abc"),
            ),
        )
    }

    // --- sourceFilenameFromUrl tests (already covered in AutoPlaybackEngineResolverTest,
    // but verified here for subtitle extras integration) ---

    @Test
    fun sourceFilenameFromUrlExtractsLastPathSegment() {
        assertEquals(
            "Movie.2024.1080p.mkv",
            sourceFilenameFromUrl("https://cdn.example.com/files/Movie.2024.1080p.mkv"),
        )
    }

    @Test
    fun sourceFilenameFromUrlStripsQueryParameters() {
        assertEquals(
            "video.mp4",
            sourceFilenameFromUrl("https://cdn.example.com/video.mp4?token=abc&expires=123"),
        )
    }

    @Test
    fun sourceFilenameFromUrlReturnsNullWhenNoExtension() {
        assertNull(sourceFilenameFromUrl("https://cdn.example.com/stream"))
    }

    @Test
    fun sourceFilenameFromUrlReturnsNullForEmptyPath() {
        assertNull(sourceFilenameFromUrl("https://cdn.example.com/"))
    }

    @Test
    fun sourceFilenameFromUrlReturnsNullForNull() {
        assertNull(sourceFilenameFromUrl(null))
    }

    // --- from(hints, sourceUrl) tests ---

    @Test
    fun fromWithUrlFallsBackToUrlFilenameWhenHintsHaveNone() {
        val extras = SubtitleRequestExtras.from(
            StreamBehaviorHints(videoSize = 42L),
            "https://cdn.example.com/files/Movie.2024.mkv",
        )
        assertEquals("Movie.2024.mkv", extras?.filename)
        assertEquals(42L, extras?.videoSize)
    }

    @Test
    fun fromWithUrlPrefersHintFilenameOverUrl() {
        val extras = SubtitleRequestExtras.from(
            StreamBehaviorHints(filename = "RealName.mkv", videoSize = 10L),
            "https://cdn.example.com/files/hash123.mp4",
        )
        assertEquals("RealName.mkv", extras?.filename)
    }

    @Test
    fun fromWithUrlReturnsNullWhenNothingUsable() {
        assertNull(SubtitleRequestExtras.from(StreamBehaviorHints(), "https://cdn.example.com/"))
    }

    @Test
    fun fromWithUrlCreatesExtrasFromUrlFilenameAlone() {
        val extras = SubtitleRequestExtras.from(
            StreamBehaviorHints(),
            "https://cdn.example.com/Episode.S01E05.720p.mkv",
        )
        assertEquals("Episode.S01E05.720p.mkv", extras?.filename)
        assertNull(extras?.videoHash)
        assertNull(extras?.videoSize)
    }
}
