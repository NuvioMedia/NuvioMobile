package com.nuvio.app.features.streams

import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonResource
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.plugins.PluginsUiState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamVideoIdResolverTest {
    @Test
    fun `tmdb movie and episode video ids map to their imdb form`() {
        assertEquals("tt123", tmdbVideoIdToImdb("tmdb:456", "tt123"))
        assertEquals("tt123:2:4", tmdbVideoIdToImdb("tmdb:456:2:4", " tt123 "))
    }

    @Test
    fun `non tmdb or malformed ids do not map`() {
        assertNull(tmdbVideoIdToImdb("tt123", "tt123"))
        assertNull(tmdbVideoIdToImdb("mal:123", "tt123"))
        assertNull(tmdbVideoIdToImdb("tmdb:abc", "tt123"))
        assertNull(tmdbVideoIdToImdb("tmdb:456", "imdb-123"))
        assertNull(tmdbVideoIdToImdb("tmdb:456", null))
    }

    @Test
    fun `metadata supplies the imdb id only for the title it describes`() {
        val meta = meta(id = "tmdb:456", imdbId = "tt123")
        assertEquals("tt123", meta.alternateStreamVideoId("movie", "tmdb:456", parentMetaId = "tmdb:456"))
        assertEquals("tt123", meta.imdbIdForStreamVideo("movie", "tmdb:456:2:4"))
        val seriesMeta = meta.copy(type = "series")
        assertEquals("tt123", seriesMeta.imdbIdForStreamVideo("series", "tmdb:456:2:4"))
        assertEquals("tt123:2:4", seriesMeta.alternateStreamVideoId("series", "tmdb:456:2:4"))
        assertNull(meta.alternateStreamVideoId("movie", "tmdb:999", parentMetaId = "tmdb:999"))
        assertNull(meta.alternateStreamVideoId("series", "tmdb:456"))
    }

    @Test
    fun `imdb metadata id or cached tmdb mapping resolves the alternate id`() {
        val meta = meta(id = "tmdb:456", imdbId = "tt123")
        assertEquals(
            "tt123",
            resolveAlternateStreamVideoId("movie", "tmdb:456", meta = meta, cachedTmdbToImdb = { _, _ -> null }),
        )
        assertEquals(
            "tt777:1:2",
            resolveAlternateStreamVideoId(
                "series",
                "tmdb:456:1:2",
                parentMetaId = "tmdb:456",
                meta = null,
                cachedTmdbToImdb = { tmdbId, mediaType ->
                    assertEquals(456, tmdbId)
                    assertEquals("series", mediaType)
                    "tt777"
                },
            ),
        )
        assertNull(resolveAlternateStreamVideoId("movie", "tmdb:456", meta = null, cachedTmdbToImdb = { _, _ -> null }))
    }

    @Test
    fun `each addon receives the id its manifest accepts`() {
        val imdbOnly = manifest(prefixes = listOf("tt"))
        val tmdbOnly = manifest(prefixes = listOf("tmdb:"))
        val both = manifest(prefixes = listOf("tmdb:", "tt"))
        val unrestricted = manifest(prefixes = emptyList())

        assertEquals("tt123", imdbOnly.streamRequestVideoId("movie", "tmdb:456", "tt123"))
        assertEquals("tmdb:456", tmdbOnly.streamRequestVideoId("movie", "tmdb:456", "tt123"))
        assertEquals("tmdb:456", both.streamRequestVideoId("movie", "tmdb:456", "tt123"))
        assertEquals("tmdb:456", unrestricted.streamRequestVideoId("movie", "tmdb:456", "tt123"))
        assertNull(manifest(prefixes = listOf("kitsu:")).streamRequestVideoId("movie", "tmdb:456", "tt123"))
        assertNull(imdbOnly.streamRequestVideoId("movie", "tmdb:456", null))
    }

    @Test
    fun `playback availability accepts an addon that serves the alternate id`() {
        val addon = ManagedAddon(
            manifestUrl = "https://example.com/manifest.json",
            manifest = manifest(prefixes = listOf("tt")),
        )
        assertFalse(hasCompatiblePlaybackSource(listOf(addon), PluginsUiState(), "movie", "tmdb:456"))
        assertTrue(
            hasCompatiblePlaybackSource(
                addons = listOf(addon),
                plugins = PluginsUiState(),
                type = "movie",
                videoId = "tmdb:456",
                alternateVideoId = "tt123",
            ),
        )
        val playback = PlaybackAvailability(addons = listOf(addon), plugins = PluginsUiState())
        assertTrue(playback.canStream("movie", "tmdb:456", alternateVideoId = "tt123"))
    }

    private fun meta(id: String, imdbId: String?) = MetaDetails(
        id = id,
        type = "movie",
        name = "Test",
        imdbId = imdbId,
    )

    private fun manifest(prefixes: List<String>) = AddonManifest(
        id = "test",
        name = "Test",
        description = "",
        version = "1.0.0",
        resources = listOf(AddonResource("stream", listOf("movie", "series"), prefixes)),
        types = listOf("movie", "series"),
        transportUrl = "https://example.com",
    )
}
