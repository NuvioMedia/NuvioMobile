package com.nuvio.app.core.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class ArtworkCandidateOrderTest {
    @Test
    fun orderedArtworkCandidates_preservesOrderEpisodeThenBackgroundThenPoster() {
        val result = orderedArtworkCandidates(
            "https://episodes.metahub.space/tt26743760/3/6/w780.jpg",
            "https://images.metahub.space/background/medium/tt26743760/img",
            "https://images.metahub.space/poster/small/tt26743760/img",
        )
        assertEquals(
            listOf(
                "https://episodes.metahub.space/tt26743760/3/6/w780.jpg",
                "https://images.metahub.space/background/medium/tt26743760/img",
                "https://images.metahub.space/poster/small/tt26743760/img",
            ),
            result,
        )
    }

    @Test
    fun orderedArtworkCandidates_deduplicatesAndDropsBlanks() {
        val result = orderedArtworkCandidates(
            null,
            "   ",
            "  https://example.com/ep.jpg  ",
            "https://example.com/ep.jpg",
            "",
            "https://example.com/bg.jpg",
            "https://example.com/bg.jpg",
        )
        assertEquals(
            listOf(
                "https://example.com/ep.jpg",
                "https://example.com/bg.jpg",
            ),
            result,
        )
    }

    @Test
    fun orderedArtworkCandidates_returnsEmptyListWhenAllNullOrBlank() {
        assertEquals(emptyList(), orderedArtworkCandidates())
        assertEquals(emptyList(), orderedArtworkCandidates(null, "", "  "))
    }

    @Test
    fun orderedArtworkCandidates_handlesSingleCandidate() {
        assertEquals(
            listOf("https://example.com/poster.jpg"),
            orderedArtworkCandidates(null, "https://example.com/poster.jpg", null),
        )
    }
}
