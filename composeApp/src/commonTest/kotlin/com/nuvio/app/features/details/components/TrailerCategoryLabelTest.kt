package com.nuvio.app.features.details.components

import com.nuvio.app.features.details.MetaTrailer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TrailerCategoryLabelTest {
    @Test
    fun `only the standard trailer group can use the translated label`() {
        val groups = listOf("Custom Trailer", "TRAILER").associateWith { listOf(trailer(it)) }

        assertEquals("TRAILER", trailerCategoryToLocalize(groups, "Localized"))
        assertNull(trailerCategoryToLocalize(groups, "Custom Trailer"))
        assertNull(trailerCategoryToLocalize(groups + ("Trailer" to listOf(trailer("Trailer"))), "Localized"))
    }

    @Test
    fun `a blank type can follow a language change without renaming a custom group`() {
        val groups = mapOf("Previous" to listOf(trailer("")))

        assertEquals("Previous", trailerCategoryToLocalize(groups, "Current"))
        assertNull(trailerCategoryToLocalize(mapOf("Previous" to listOf(trailer("Previous"))), "Current"))
    }

    private fun trailer(type: String) = MetaTrailer(id = type, key = type, name = "Video", site = "Direct", type = type)
}
