package com.nuvio.app.features.profiles

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProfileBackgroundUrlTest {
    @Test
    fun acceptsAndNormalizesHttpImageLinks() {
        assertEquals(
            "https://example.com/wallpaper.jpg",
            normalizedProfileBackgroundUrl("  https://example.com/wallpaper.jpg  "),
        )
        assertTrue("http://localhost:8080/background".isValidProfileBackgroundUrl())
    }

    @Test
    fun rejectsMalformedOrUnsupportedLinks() {
        assertNull(normalizedProfileBackgroundUrl(null))
        assertFalse("".isValidProfileBackgroundUrl())
        assertFalse("file:///background.jpg".isValidProfileBackgroundUrl())
        assertFalse("https:///background.jpg".isValidProfileBackgroundUrl())
        assertFalse("https://example.com/a b.jpg".isValidProfileBackgroundUrl())
        assertFalse(("https://" + "a".repeat(2048)).isValidProfileBackgroundUrl())
    }
}
