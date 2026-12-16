package com.nuvio.app.features.plugins.cloudstream

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ExternalExtensionQualityInferenceTest {
    @Test
    fun infersStandardResolutionsFromNameSourceAndUrl() {
        assertEquals("4K", inferQualityFromMetadata("Server 4K", "Main", "https://example.com/v.m3u8"))
        assertEquals("4K", inferQualityFromMetadata("Stream", "UHD", "https://example.com/2160p/v.m3u8"))
        assertEquals("1440p", inferQualityFromMetadata("Stream 1440p", "Main", "https://example.com/v.m3u8"))
        assertEquals("1080p", inferQualityFromMetadata("VidStream", "FHD", "https://example.com/v.m3u8"))
        assertEquals("1080p", inferQualityFromMetadata("HD 1080p", "Main", "https://example.com/v.m3u8"))
        assertEquals("720p", inferQualityFromMetadata("Stream", "Main", "https://example.com/720p/master.m3u8"))
        assertEquals("480p", inferQualityFromMetadata("Stream 480p", "Main", "https://example.com/v.m3u8"))
        assertEquals("360p", inferQualityFromMetadata("Low 360p", "Main", "https://example.com/v.m3u8"))
    }

    @Test
    fun ignoresNumbersEmbeddedInIdentifiersOrNames() {
        assertNull(inferQualityFromMetadata("Server1", "tt1080123", "https://example.com/id720x/ep480/h264/master.m3u8"))
        assertNull(inferQualityFromMetadata("video720", "stream1080", "https://example.com/v360abc/playlist.m3u8"))
        assertNull(inferQualityFromMetadata("Episode 24", "KickAssAnime", "https://example.com/a1440b/1080x1920.m3u8"))
    }
}
