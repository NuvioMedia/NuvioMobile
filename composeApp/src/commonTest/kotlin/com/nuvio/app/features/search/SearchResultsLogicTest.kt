package com.nuvio.app.features.search

import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.MetaPreview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SearchResultsLogicTest {

    private fun section(
        key: String = "addon:movie:top",
        title: String = "Cinemeta - Movies",
        items: List<MetaPreview>,
    ): HomeCatalogSection = HomeCatalogSection(
        key = key,
        title = title,
        subtitle = "Addon",
        addonName = "Addon",
        target = CatalogTarget.Addon(
            manifestUrl = "https://example.com/manifest.json",
            contentType = "movie",
            catalogId = "top",
            supportsPagination = false,
        ),
        items = items,
        availableItemCount = items.size,
        hasMore = false,
    )

    private fun item(
        id: String,
        name: String,
        type: String = "movie",
        releaseInfo: String? = "2024",
        genres: List<String> = emptyList(),
    ): MetaPreview = MetaPreview(
        id = id,
        type = type,
        name = name,
        releaseInfo = releaseInfo,
        genres = genres,
    )

    @Test
    fun normalizeTitleUnifiesArabicVariantsAndPreservesLatin() {
        assertEquals("الموسم الاول", normalizeTitle("المَوْسِمُ الأَوَّلُ"))
        assertEquals("اداره الاعمال", normalizeTitle("إدارةُ الأَعْمَالِ"))
        assertEquals("مذكرات الصيدلانيه", normalizeTitle("مُـذَكِّرَاتُ الصَّيْدَلَانِيَّةِ"))
        assertEquals("لولوه", normalizeTitle("لُؤْلُؤَة"))
        assertEquals("attack on titan season 3", normalizeTitle("Attack on Titan: Season 3!"))
    }

    @Test
    fun isAnimeResultMatchesTypeSectionTitleKeyAndGenreSignal() {
        val plainSection = section(key = "tmdb:search:series", title = "TMDB - Series", items = emptyList())
        val animeSection = section(key = "kitsu:anime", title = "أنمي", items = emptyList())

        assertTrue(isAnimeResult(plainSection, item("1", "Show", type = "anime")))
        assertTrue(isAnimeResult(plainSection, item("2", "Show", type = "series", genres = listOf("Animation"))))
        assertTrue(isAnimeResult(plainSection, item("3", "Show", type = "series", genres = listOf("Anime"))))
        assertTrue(isAnimeResult(animeSection, item("4", "Show", type = "series")))
        assertFalse(isAnimeResult(plainSection, item("5", "Breaking Bad", type = "series", genres = listOf("Drama"))))
    }

    @Test
    fun computeCountsAndFilterSectionsCategorizeMoviesSeriesAndAnime() {
        val s1 = section(
            key = "cinemeta:mixed",
            title = "Cinemeta",
            items = listOf(
                item("m1", "Inception", type = "movie", genres = listOf("Sci-Fi")),
                item("s1", "Severance", type = "series", genres = listOf("Drama")),
                item("a1", "Frieren", type = "series", genres = listOf("Anime")),
                item("a2", "Spirited Away", type = "movie", genres = listOf("Animation")),
            ),
        )
        val counts = computeSearchFilterCounts(listOf(s1))
        assertEquals(SearchFilterCounts(all = 4, movies = 1, series = 1, anime = 2), counts)

        val moviesOnly = filterSearchSections(listOf(s1), SearchTypeFilter.MOVIE)
        assertEquals(listOf("Inception"), moviesOnly.flatMap { it.items }.map { it.name })

        val seriesOnly = filterSearchSections(listOf(s1), SearchTypeFilter.SERIES)
        assertEquals(listOf("Severance"), seriesOnly.flatMap { it.items }.map { it.name })

        val animeOnly = filterSearchSections(listOf(s1), SearchTypeFilter.ANIME)
        assertEquals(listOf("Frieren", "Spirited Away"), animeOnly.flatMap { it.items }.map { it.name })
    }

    @Test
    fun dedupeAndRankSearchItemsDeduplicatesArabicVariantsAndRanksExactPrefixContains() {
        val s1 = section(
            key = "s1",
            items = listOf(
                item("id1", "The Apothecary Diaries", type = "series", releaseInfo = "2023"),
                item("id2", "مُذَكِّرَاتُ الصَّيْدَلَانِيَّةِ", type = "series", releaseInfo = "2023"),
                item("id3", "أحمد يبحث", type = "movie", releaseInfo = "2024"),
                item("id4", "الأمل", type = "movie", releaseInfo = "2024"),
                item("id5", "فيلم الأمل الجديد", type = "movie", releaseInfo = "2024"),
            ),
        )
        val s2 = section(
            key = "s2",
            items = listOf(
                item("id1", "The Apothecary Diaries DuplicateId", type = "series", releaseInfo = "2023"),
                item("id_other", "مذكرات الصيدلانية", type = "series", releaseInfo = "2023"),
            ),
        )

        val ranked = dedupeAndRankSearchItems(listOf(s1, s2), query = "الامل")
        assertEquals(
            listOf("الأمل", "فيلم الأمل الجديد", "The Apothecary Diaries", "مُذَكِّرَاتُ الصَّيْدَلَانِيَّةِ", "أحمد يبحث"),
            ranked.map { it.name },
        )
    }

    @Test
    fun buildTmdbSearchUrlUsesTmdbHostIncludeAdultFalseAndOptionalLanguage() {
        val withLang = buildTmdbSearchUrl(
            endpoint = "tv",
            apiKey = "test-key",
            query = "Apothecary Diaries",
            language = "ar-SA",
            page = 2,
        )
        assertTrue(withLang.startsWith("https://api.themoviedb.org/3/search/tv?"))
        assertTrue(withLang.contains("include_adult=false"))
        assertTrue(withLang.contains("language=ar-SA"))
        assertTrue(withLang.contains("query=Apothecary%20Diaries"))
        assertTrue(withLang.contains("page=2"))

        val withoutLang = buildTmdbSearchUrl(
            endpoint = "movie",
            apiKey = "test-key",
            query = "Mugen",
            language = "",
            page = 1,
        )
        assertTrue(withoutLang.startsWith("https://api.themoviedb.org/3/search/movie?"))
        assertTrue(withoutLang.contains("include_adult=false"))
        assertFalse(withoutLang.contains("language="))
    }

    @Test
    fun computeSearchFilterCountsCountsDuplicateItemsAcrossSectionsOnlyOnce() {
        val sec1 = section(
            key = "cinemeta:top",
            title = "Cinemeta",
            items = listOf(
                item("tt1", "The Apothecary Diaries", type = "series", releaseInfo = "2023", genres = listOf("Anime")),
                item("tt2", "Inception", type = "movie", releaseInfo = "2010", genres = listOf("Sci-Fi")),
            ),
        )
        val sec2 = section(
            key = "tmdb:top",
            title = "TMDB",
            items = listOf(
                item("tt1", "The Apothecary Diaries", type = "series", releaseInfo = "2023", genres = listOf("Anime")),
                item("tmdb:27205", "Inception", type = "movie", releaseInfo = "2010", genres = listOf("Sci-Fi")),
                item("tt3", "Severance", type = "series", releaseInfo = "2022", genres = listOf("Drama")),
            ),
        )
        val counts = computeSearchFilterCounts(listOf(sec1, sec2))
        assertEquals(SearchFilterCounts(all = 3, movies = 1, series = 1, anime = 1), counts)
    }
}
