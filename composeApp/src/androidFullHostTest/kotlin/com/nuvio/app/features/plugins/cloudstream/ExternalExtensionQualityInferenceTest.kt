package com.nuvio.app.features.plugins.cloudstream

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ExternalExtensionQualityInferenceTest {
    @Test
    fun infersExplicitResolutionsFromNameSourceAndUrl() {
        assertEquals("4K", inferQualityFromMetadata("4K", "Main", "https://example.com/v.m3u8"))
        assertEquals("4K", inferQualityFromMetadata("Stream", "Main", "https://example.com/2160p/v.m3u8"))
        assertEquals("1440p", inferQualityFromMetadata("Stream 1440p", "Main", "https://example.com/v.m3u8"))
        assertEquals("1080p", inferQualityFromMetadata("[1080P]", "Main", "https://example.com/v.m3u8"))
        assertEquals("1080p", inferQualityFromMetadata("Stream", "Main", "https://example.com/1080p/index.m3u8"))
        assertEquals("720p", inferQualityFromMetadata("Server 720p", "Main", "https://example.com/v.m3u8"))
        assertEquals("480p", inferQualityFromMetadata("Stream 480p", "Main", "https://example.com/v.m3u8"))
        assertEquals("360p", inferQualityFromMetadata("Low 360p", "Main", "https://example.com/v.m3u8"))
        assertEquals("240p", inferQualityFromMetadata("Low 240p", "Main", "https://example.com/v.m3u8"))
    }

    @Test
    fun prefersExplicitResolutionOverBareEpisodeOrIdNumbers() {
        assertEquals(
            "720p",
            inferQualityFromMetadata("One Piece Episode 1080", "Server 720p", "https://example.com/v.m3u8"),
        )
    }

    @Test
    fun ignoresBareNumbersAndNumbersEmbeddedInIdentifiersOrUrls() {
        assertNull(inferQualityFromMetadata("One Piece Episode 1080", "Main", "https://example.com/v.m3u8"))
        assertNull(inferQualityFromMetadata("Stream", "Main", "https://example.com/one-piece-episode-720/master.m3u8"))
        assertNull(inferQualityFromMetadata("x264", "Main", "https://example.com/watch?id=1080"))
        assertNull(inferQualityFromMetadata("Server1", "tt1080123", "https://example.com/id720x/ep480/h264/master.m3u8"))
        assertNull(inferQualityFromMetadata("video720", "stream1080", "https://example.com/v360abc/playlist.m3u8"))
        assertNull(inferQualityFromMetadata("Episode 24", "KickAssAnime", "https://example.com/a1440b/1080x1920.m3u8"))
    }
}
