package com.nuvio.app.features.home

import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonExtraProperty
import com.nuvio.app.features.addons.canBeRequestedWith
import com.nuvio.app.features.addons.requiredGenreDefault
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HomeCatalogEligibilityTest {
    private fun catalog(
        extra: List<AddonExtraProperty> = emptyList(),
        extraRequired: List<String> = emptyList(),
        showInHome: Boolean? = null,
    ) = AddonCatalog(
        type = "movie",
        id = "catalog",
        name = "Catalog",
        extra = extra,
        extraRequired = extraRequired,
        showInHome = showInHome,
    )

    private val requiredGenre = AddonExtraProperty(name = "genre", isRequired = true, options = listOf("Action"))

    @Test
    fun `catalog without required extras is shown`() {
        assertTrue(catalog(extra = listOf(AddonExtraProperty(name = "skip"))).shouldShowOnHome())
    }

    @Test
    fun `required genre without default is hidden`() {
        assertFalse(catalog(extra = listOf(requiredGenre)).shouldShowOnHome())
    }

    @Test
    fun `short-form required extra is hidden`() {
        assertFalse(catalog(extraRequired = listOf("genre")).shouldShowOnHome())
        assertFalse(catalog(extraRequired = listOf("calendarVideosIds")).shouldShowOnHome())
    }

    @Test
    fun `explicit showInHome is honored`() {
        assertTrue(catalog(extra = listOf(requiredGenre), showInHome = true).shouldShowOnHome())
        assertFalse(catalog(showInHome = false).shouldShowOnHome())
        assertFalse(
            catalog(extra = listOf(requiredGenre.copy(defaultValue = "Action")), showInHome = false)
                .shouldShowOnHome()
        )
    }

    @Test
    fun `search-only catalogs stay hidden even with showInHome`() {
        val requiredSearch = AddonExtraProperty(name = "search", isRequired = true)
        assertFalse(catalog(extra = listOf(requiredSearch), showInHome = true).shouldShowOnHome())
        assertFalse(catalog(extraRequired = listOf(" Search "), showInHome = true).shouldShowOnHome())
    }

    @Test
    fun `required genre with default is shown and requested with that genre`() {
        val withDefault = catalog(extra = listOf(requiredGenre.copy(defaultValue = " Action ")))
        assertTrue(withDefault.shouldShowOnHome())
        assertEquals("Action", withDefault.requiredGenreDefault())

        val explicitlyShown = catalog(
            extra = listOf(requiredGenre.copy(defaultValue = "Action")),
            showInHome = true,
        )
        assertEquals("Action", explicitlyShown.requiredGenreDefault())
    }

    @Test
    fun `short-form required genre uses the default of the genre extra`() {
        val mixedForm = catalog(
            extra = listOf(AddonExtraProperty(name = "Genre", options = listOf("Drama"), defaultValue = "Drama")),
            extraRequired = listOf(" genre "),
        )
        assertTrue(mixedForm.shouldShowOnHome())
        assertEquals("Drama", mixedForm.requiredGenreDefault())
    }

    @Test
    fun `defaults of other extras do not make a catalog requestable`() {
        val requiredYear = AddonExtraProperty(name = "year", isRequired = true, defaultValue = "2025")
        assertFalse(catalog(extra = listOf(requiredYear)).shouldShowOnHome())

        val optionalGenre = catalog(extra = listOf(AddonExtraProperty(name = "genre", defaultValue = "Action")))
        assertTrue(optionalGenre.shouldShowOnHome())
        assertNull(optionalGenre.requiredGenreDefault())
    }

    @Test
    fun `a request with a genre satisfies only a required genre`() {
        assertTrue(catalog(extra = listOf(requiredGenre)).canBeRequestedWith("Action"))
        assertFalse(catalog(extra = listOf(requiredGenre)).canBeRequestedWith(null))
        assertFalse(catalog(extraRequired = listOf("genre", "year")).canBeRequestedWith("Action"))
        assertFalse(catalog(extra = listOf(requiredGenre)).canBeRequestedWith("   "))
        assertTrue(catalog().canBeRequestedWith(null))
    }

    @Test
    fun `a genre default does not cover another required extra`() {
        val genreAndYear = catalog(
            extra = listOf(AddonExtraProperty(name = "genre", defaultValue = "Action")),
            extraRequired = listOf("genre", "year"),
        )
        assertFalse(genreAndYear.shouldShowOnHome())
    }

    @Test
    fun `the required genre entry's default wins over an optional one`() {
        val duplicated = catalog(
            extra = listOf(
                AddonExtraProperty(name = "genre", defaultValue = "Drama"),
                AddonExtraProperty(name = "genre", isRequired = true, defaultValue = "Action"),
            ),
        )
        assertEquals("Action", duplicated.requiredGenreDefault())
    }
}
