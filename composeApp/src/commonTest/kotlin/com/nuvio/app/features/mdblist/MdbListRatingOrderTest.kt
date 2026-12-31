package com.nuvio.app.features.mdblist

import com.nuvio.app.features.details.MetaExternalRating
import kotlin.test.Test
import kotlin.test.assertEquals

class MdbListRatingOrderTest {
    @Test
    fun normalizeDedupesFiltersUnknownAndAppendsMissingProviders() {
        val normalized = normalizeMdbListRatingOrder(
            listOf("audience", "imdb", "unknown", "imdb", "metacritic"),
        )

        assertEquals(
            listOf(
                MdbListMetadataService.PROVIDER_AUDIENCE,
                MdbListMetadataService.PROVIDER_IMDB,
                MdbListMetadataService.PROVIDER_METACRITIC,
                MdbListMetadataService.PROVIDER_TMDB,
                MdbListMetadataService.PROVIDER_TOMATOES,
                MdbListMetadataService.PROVIDER_TRAKT,
                MdbListMetadataService.PROVIDER_LETTERBOXD,
                MdbListMetadataService.PROVIDER_MAL,
            ),
            normalized,
        )
    }

    @Test
    fun parseRatingOrderReadsCommaSeparatedTvFormat() {
        val parsed = parseMdbListRatingOrder("audience, imdb, metacritic, tomatoes")

        assertEquals(
            listOf("audience", "imdb", "metacritic", "tomatoes", "tmdb", "trakt", "letterboxd", "mal"),
            parsed,
        )
    }

    @Test
    fun enabledProvidersInPriorityOrderHonorsCustomOrderAndToggles() {
        val settings = MdbListSettings(
            enabled = true,
            useImdb = true,
            useMetacritic = true,
            useTomatoes = true,
            useTmdb = false,
            useTrakt = false,
            useLetterboxd = false,
            useAudience = false,
            useMal = false,
            ratingOrder = listOf("imdb", "metacritic", "tomatoes", "tmdb", "trakt", "letterboxd", "audience", "mal"),
        )

        assertEquals(
            listOf("imdb", "metacritic", "tomatoes"),
            settings.enabledProvidersInPriorityOrder(),
        )
    }

    @Test
    fun orderRatingsForDisplayRespectsCustomOrderAndMaxItems() {
        val ratings = listOf(
            MetaExternalRating("imdb", 8.1),
            MetaExternalRating("tomatoes", 92.0),
            MetaExternalRating("metacritic", 75.0),
            MetaExternalRating("audience", 89.0),
        )

        val ordered = orderRatingsForDisplay(
            ratings = ratings,
            order = listOf("audience", "imdb", "metacritic", "tomatoes"),
            maxItems = 3,
        )

        assertEquals(
            listOf("audience", "imdb", "metacritic"),
            ordered.map { it.source },
        )
    }
}
