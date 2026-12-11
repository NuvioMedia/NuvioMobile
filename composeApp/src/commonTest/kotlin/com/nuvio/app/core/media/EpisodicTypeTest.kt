package com.nuvio.app.core.media

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EpisodicTypeTest {
    @Test
    fun seriesLikeTypesAreEpisodicWhateverTheirCaseOrSpacing() {
        listOf("series", "SERIES", " tv ", "Show", "tvshow", "anime").forEach { type ->
            assertTrue(type.isEpisodicType(), type)
        }
    }

    @Test
    fun otherTypesAreNotEpisodic() {
        listOf("movie", "film", "people", "collections", "", "other").forEach { type ->
            assertFalse(type.isEpisodicType(), type)
        }
        assertFalse(null.isEpisodicType())
    }

    @Test
    fun animeCanBeLeftOutForLookupsByTmdbOrImdbId() {
        assertFalse("anime".isEpisodicType(includeAnime = false))
        assertFalse(" Anime ".isEpisodicType(includeAnime = false))
        listOf("series", "tv", "show", "tvshow").forEach { type ->
            assertTrue(type.isEpisodicType(includeAnime = false), type)
        }
    }
}
