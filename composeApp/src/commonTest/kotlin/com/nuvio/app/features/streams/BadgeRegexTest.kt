package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class BadgeRegexTest {
    @Test
    fun `matches the constructs badge packs use`() {
        fun matches(pattern: String, input: String): Boolean =
            assertNotNull(compileBadgeRegex(pattern), pattern).containsMatchIn(input)

        val remux = "(?i)\\bremux\\b"
        assertEquals(true, matches(remux, "Movie.2026.2160p.REMUX-GRP"))
        assertEquals(false, matches(remux, "Movie.2026.Remuxed-GRP"))

        val english = "(?i)(?<![^\\s\\[(_\\-.,])(english|eng)(?![ .\\-_]?sub(title)?s?)(?=[\\s\\)\\]_.\\-,]|$)"
        assertEquals(true, matches(english, "Movie.2026.ENG.AAC-GRP"))
        assertEquals(false, matches(english, "Movie.2026.ENG.Subs-GRP"))
        assertEquals(false, matches(english, "Movie.Bengal.2026"))

        val extended = "(?i)(?!.*\\bExtended\\s+Clip\\b)(?:\\u206d|\\bExtended(?:[\\s._-]?(?:Cut|Edition))?)"
        assertEquals(true, matches(extended, "Movie 2026 Extended Cut"))
        assertEquals(false, matches(extended, "Movie 2026 Extended Clip"))
        assertEquals(true, matches(extended, "Movie ⁭ 2026"))

        val uhdOnly = "(?i)^(?=.*(?:2160[pi]?|4k|uhd))(?!.*(?:1080[pi]?|720[pi]?))"
        assertEquals(true, matches(uhdOnly, "Movie.2026.2160p.WEB-DL"))
        assertEquals(false, matches(uhdOnly, "Movie.2026.2160p.1080p.WEB-DL"))
    }

    @Test
    fun `rejects an invalid pattern`() {
        assertNull(compileBadgeRegex("(unclosed"))
    }
}
