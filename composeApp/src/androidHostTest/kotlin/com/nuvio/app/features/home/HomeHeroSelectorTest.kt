package com.nuvio.app.features.home

import com.nuvio.app.features.catalog.CatalogTarget
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HomeHeroSelectorTest {

    private fun preview(
        id: String,
        type: String,
        year: String,
        rating: String? = "7.8",
        banner: String? = "https://img.example/$id-bg.jpg",
        logo: String? = "https://img.example/$id-logo.png",
    ) = MetaPreview(
        id = id,
        type = type,
        name = "Title $id",
        poster = "https://img.example/$id-poster.jpg",
        banner = banner,
        logo = logo,
        releaseInfo = year,
        imdbRating = rating,
    )

    private fun section(
        catalogId: String,
        type: String,
        title: String,
        items: List<MetaPreview>,
    ) = HomeCatalogSection(
        key = "$type:$catalogId",
        title = title,
        subtitle = "TMDB",
        addonName = "TMDB",
        target = CatalogTarget.Addon(
            manifestUrl = "https://tmdb.example/manifest.json",
            contentType = type,
            catalogId = catalogId,
        ),
        items = items,
    )

    @Test
    fun `prioritizes recent movies and series with backdrops and alternates types`() {
        val movieSection = section(
            catalogId = "tmdb.trending",
            type = "movie",
            title = "Trending Movies",
            items = listOf(
                preview("old-movie", "movie", "2008"),
                preview("low-rated-2025", "movie", "2025", rating = "4.9"),
                preview("new-movie-1", "movie", "2026"),
                preview("new-movie-2", "movie", "2025"),
                preview("new-movie-no-bg", "movie", "2026", banner = null, logo = null),
            ),
        )
        val seriesSection = section(
            catalogId = "tmdb.popular",
            type = "series",
            title = "Popular Series",
            items = listOf(
                preview("old-series", "series", "2012"),
                preview("new-series-1", "series", "2026"),
                preview("new-series-2", "series", "2025"),
            ),
        )

        val selected = selectBalancedHeroItems(
            sections = listOf(movieSection, seriesSection),
            limit = 4,
            random = Random(42),
        )

        assertEquals(4, selected.size)
        assertEquals("movie", selected[0].type)
        assertEquals("series", selected[1].type)
        assertEquals("movie", selected[2].type)
        assertEquals("series", selected[3].type)
        assertTrue(selected.none { it.id == "old-movie" || it.id == "old-series" || it.id == "low-rated-2025" })
        assertTrue(selected.none { it.id == "new-movie-no-bg" })
    }
}
