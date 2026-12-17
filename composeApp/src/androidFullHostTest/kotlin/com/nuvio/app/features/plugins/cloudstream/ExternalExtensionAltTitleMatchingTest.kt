package com.nuvio.app.features.plugins.cloudstream

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newAnimeSearchResponse
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ExternalExtensionAltTitleMatchingTest {
    private val testApi = object : MainAPI() {}

    @Test
    fun preservesAllFiveOldCandidatesAndCapsNewTmdbTitlesAtTwo() {
        val oldCandidates = listOf(
            "Primary Title",
            "Old Alt 1",
            "Old Alt 2",
            "Old Alt 3",
            "Old Alt 4",
            "Old Alt 5",
        )
        val newTmdbAlts = listOf("Tmdb Alt 1", "Tmdb Alt 2", "Tmdb Alt 3")

        val arabicAlts = ExternalExtensionRunner.buildProviderSearchAltTitles(
            primaryTitle = "Primary Title",
            candidateTitles = oldCandidates,
            tmdbAltTitles = newTmdbAlts,
            arabicTitle = "العنوان العربي",
            apiLang = "ar",
        )
        assertEquals(
            listOf(
                "Old Alt 1",
                "Old Alt 2",
                "Old Alt 3",
                "Old Alt 4",
                "Old Alt 5",
                "العنوان العربي",
                "Tmdb Alt 1",
            ),
            arabicAlts,
        )

        val englishAlts = ExternalExtensionRunner.buildProviderSearchAltTitles(
            primaryTitle = "Primary Title",
            candidateTitles = oldCandidates,
            tmdbAltTitles = newTmdbAlts,
            arabicTitle = "العنوان العربي",
            apiLang = "en",
        )
        assertEquals(
            listOf(
                "Old Alt 1",
                "Old Alt 2",
                "Old Alt 3",
                "Old Alt 4",
                "Old Alt 5",
                "Tmdb Alt 1",
                "Tmdb Alt 2",
            ),
            englishAlts,
        )
    }

    @Test
    fun altTitleFallbackRunsWhenPrimaryReturnsNonMatchingResults() = runTest {
        val queried = mutableListOf<String>()
        val meta = ExternalExtensionRunner.ResolvedSearchMetadata(
            title = "The Apothecary Diaries",
            year = 2025,
            candidateTitles = listOf("The Apothecary Diaries"),
            tmdbAltTitles = listOf("Kusuriya no Hitorigoto"),
            arabicTitle = "مذكرات الصيدلانية",
            genres = listOf("Animation"),
        )
        val flow = ExternalExtensionRunner.searchWithPrimaryAndAltFallback(
            providerName = "TestAr",
            apiLang = "ar",
            meta = meta,
            mediaType = "tv",
            effectiveSeason = 3,
            rawSeason = 3,
            searchFn = { q ->
                queried += q
                when (q) {
                    "The Apothecary Diaries" -> ExternalExtensionRunner.SearchOutcome(
                        items = listOf(
                            testApi.newAnimeSearchResponse("Unrelated Show Season 3", "https://example.com/unrelated", TvType.Anime),
                        ),
                    )
                    "Kusuriya no Hitorigoto" -> ExternalExtensionRunner.SearchOutcome(
                        items = listOf(
                            testApi.newAnimeSearchResponse("Kusuriya no Hitorigoto Season 3", "https://example.com/s3", TvType.Anime),
                        ),
                    )
                    else -> ExternalExtensionRunner.SearchOutcome(items = emptyList())
                }
            },
        )
        assertEquals(
            listOf("The Apothecary Diaries", "مذكرات الصيدلانية", "Kusuriya no Hitorigoto"),
            queried,
        )
        assertNotNull(flow.matchSelection)
        assertEquals("https://example.com/s3", flow.matchSelection?.response?.url)
    }

    @Test
    fun altTitleMatchingStillEnforcesSeasonGuardInBothPrimaryAndAltPaths() = runTest {
        val meta = ExternalExtensionRunner.ResolvedSearchMetadata(
            title = "The Apothecary Diaries",
            year = 2025,
            candidateTitles = listOf("The Apothecary Diaries"),
            tmdbAltTitles = listOf("Kusuriya no Hitorigoto"),
            arabicTitle = "مذكرات الصيدلانية",
            genres = listOf("Animation"),
        )

        val flow = ExternalExtensionRunner.searchWithPrimaryAndAltFallback(
            providerName = "TestAr",
            apiLang = "ar",
            meta = meta,
            mediaType = "tv",
            effectiveSeason = 3,
            rawSeason = 3,
            searchFn = { q ->
                when (q) {
                    "The Apothecary Diaries" -> ExternalExtensionRunner.SearchOutcome(
                        items = listOf(
                            testApi.newAnimeSearchResponse("The Apothecary Diaries Season 2", "https://example.com/p-s2", TvType.Anime),
                        ),
                    )
                    "Kusuriya no Hitorigoto" -> ExternalExtensionRunner.SearchOutcome(
                        items = listOf(
                            testApi.newAnimeSearchResponse("Kusuriya no Hitorigoto Season 1", "https://example.com/a-s1", TvType.Anime),
                        ),
                    )
                    else -> ExternalExtensionRunner.SearchOutcome(items = emptyList())
                }
            },
        )
        assertNull(flow.matchSelection)
    }
}
