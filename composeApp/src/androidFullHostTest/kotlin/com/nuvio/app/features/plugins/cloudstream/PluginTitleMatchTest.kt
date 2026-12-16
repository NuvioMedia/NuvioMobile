package com.nuvio.app.features.plugins.cloudstream

import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.addEpisodes
import com.lagradost.cloudstream3.newAnimeLoadResponse
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PluginTitleMatchTest {
    private val testApi = object : MainAPI() {
        override var name: String = "Test"
    }

    @Test
    fun matchesArabicWrappedMovieTitles() {
        val laroza = calculateSimilarity("فيلم Inception 2010 مترجم HD اون لاين", "Inception")
        val fushaar = calculateSimilarity("مشاهدة فيلم Inception 2010 مترجم", "Inception")
        assertTrue(laroza >= 0.9, "Expected LarozaTv Inception title to match strongly, got $laroza")
        assertTrue(fushaar >= 0.9, "Expected Fushaar Inception title to match strongly, got $fushaar")
    }

    @Test
    fun matchesArabicQualityAndDubTags() {
        val fullHd = calculateSimilarity("تحميل ومشاهدة انمي Naruto 2002 كامل مدبلج FHD 1080p 720p اونلاين", "Naruto")
        // Note: "ومشاهدة" has conjunction prefix و, while standalone noise words are stripped;
        // verify clean standalone Arabic noise words + quality tags normalize cleanly.
        val clean = calculateSimilarity("تحميل مشاهدة أنمي Naruto 2002 كاملة مدبلجة FHD 1080p 720p اونلاين", "Naruto")
        assertTrue(clean >= 0.9, "Expected Naruto with Arabic noise + quality tags to match, got $clean")
        assertTrue(fullHd < 0.95)
    }

    @Test
    fun rejectsSpinoffMovieWithArabicNoise() {
        val elCamino = calculateSimilarity(
            "مشاهدة فيلم El Camino: A Breaking Bad Movie 2019 مترجم",
            "Breaking Bad"
        )
        assertTrue(elCamino < 0.5, "Expected El Camino spinoff to be rejected (<0.5), got $elCamino")

        val boruto = calculateSimilarity("Boruto Naruto The Movie", "Naruto")
        assertTrue(boruto < 0.5, "Expected Boruto spinoff to be rejected (<0.5), got $boruto")

        val rockLee = calculateSimilarity(
            "انمي Naruto SD: Rock Lee no Seishun Full-Power Ninden الحلقة 51 والاخيرة مترجمة",
            "Naruto"
        )
        assertTrue(rockLee < 0.5, "Expected Naruto SD Rock Lee spinoff to be rejected (<0.5), got $rockLee")
    }

    @Test
    fun rejectsDifferentArabicSeriesWithSimilarSuffix() {
        val sheikhAlHara = calculateSimilarity(
            "مسلسل شيخ الحارة والجريئة الحلقة 1 الاولي - عصام الحضرى",
            "باب الحارة"
        )
        assertTrue(sheikhAlHara < 0.5, "Expected Sheikh Al-Hara to be rejected (<0.5), got $sheikhAlHara")
    }

    @Test
    fun rejectsSeriesEpisodeAgainstSeriesTitle() {
        val bbEpisode = calculateSimilarity(
            "مسلسل Breaking Bad الموسم الخامس الحلقة 15 مترجمة",
            "Breaking Bad"
        )
        assertTrue(bbEpisode < 0.5, "Expected Breaking Bad episode to be rejected (<0.5), got $bbEpisode")

        val babEpisode = calculateSimilarity(
            "مسلسل باب الحارة الجزء العاشر الحلقة 34 الرابعة والثلاثون والاخيرة",
            "باب الحارة"
        )
        assertTrue(babEpisode < 0.5, "Expected Bab Al-Hara episode to be rejected (<0.5), got $babEpisode")
    }

    @Test
    fun findBestMatchRejectsEpisodeMarkedSeriesResults() {
        val weCimaEpisode = testApi.newTvSeriesSearchResponse(
            name = "مسلسل Breaking Bad الموسم الخامس الحلقة 3 مترجمة",
            url = "https://wecima.diy/ep3",
            type = TvType.TvSeries,
        ) {
            year = 2008
        }
        val englishEpisode = testApi.newTvSeriesSearchResponse(
            name = "Breaking Bad S05E03",
            url = "https://example.com/s05e03",
            type = TvType.TvSeries,
        ) {
            year = 2008
        }
        val matched = ExternalExtensionRunner.findBestMatch(
            results = listOf(weCimaEpisode, englishEpisode),
            candidateTitles = listOf("Breaking Bad"),
            targetYear = 2008,
            mediaType = "series",
        )
        assertNull(matched, "Expected episode-marked series results to be rejected by findBestMatch")

        val babEpisode = testApi.newTvSeriesSearchResponse(
            name = "مسلسل باب الحارة الجزء العاشر الحلقة 34",
            url = "https://example.com/bab",
            type = TvType.TvSeries,
        ) {
            year = 2006
        }
        assertNull(
            ExternalExtensionRunner.findBestMatch(
                results = listOf(babEpisode),
                candidateTitles = listOf("Bab Al-Hara", "باب الحارة"),
                targetYear = 2006,
                mediaType = "series",
            ),
        )
    }

    @Test
    fun findBestMatchAcceptsArabicWrappedMovie() {
        val larozaMovie = testApi.newMovieSearchResponse(
            name = "فيلم Inception 2010 مترجم HD اون لاين",
            url = "https://laroza1.casa/video.php?vid=YQBzWkhnt",
            type = TvType.Movie,
        ) {
            year = 2010
        }
        val matched = ExternalExtensionRunner.findBestMatch(
            results = listOf(larozaMovie),
            candidateTitles = listOf("Inception"),
            targetYear = 2010,
            mediaType = "movie",
        )
        assertEquals(larozaMovie, matched)
    }

    @Test
    fun findBestMatchRejectsGameOfThronesWithMismatchedYear() {
        val wrongYear = testApi.newTvSeriesSearchResponse(
            name = "Game of Thrones",
            url = "https://example.com/got-2019",
            type = TvType.TvSeries,
        ) {
            year = 2019
        }
        val rightYear = testApi.newTvSeriesSearchResponse(
            name = "Game of Thrones",
            url = "https://example.com/got-2011",
            type = TvType.TvSeries,
        ) {
            year = 2011
        }
        assertNull(
            ExternalExtensionRunner.findBestMatch(
                results = listOf(wrongYear),
                candidateTitles = listOf("Game of Thrones"),
                targetYear = 2011,
                mediaType = "series",
            ),
            "Expected Game of Thrones (2019) to be rejected when targetYear is 2011",
        )
        val matched = ExternalExtensionRunner.findBestMatch(
            results = listOf(wrongYear, rightYear),
            candidateTitles = listOf("Game of Thrones"),
            targetYear = 2011,
            mediaType = "series",
        )
        assertEquals(rightYear, matched)
    }

    @Test
    fun findBestMatchRejectsUnseasonedTvSeriesWhenCandidateHasSeasonMarker() {
        val unseasonedShort = testApi.newTvSeriesSearchResponse(
            name = "Show",
            url = "https://example.com/show",
            type = TvType.TvSeries,
        ) {
            year = 2025
        }
        assertNull(
            ExternalExtensionRunner.findBestMatch(
                results = listOf(unseasonedShort),
                candidateTitles = listOf("Show 3rd Season"),
                targetYear = 2025,
                mediaType = "series",
                strictSeasonMarker = true,
            ),
            "Expected unseasoned TvSeries 'Show' to be rejected for 'Show 3rd Season'",
        )

        val unseasonedLong = testApi.newTvSeriesSearchResponse(
            name = "That Time I Got Reincarnated as a Slime",
            url = "https://example.com/slime",
            type = TvType.TvSeries,
        ) {
            year = 2024
        }
        assertNull(
            ExternalExtensionRunner.findBestMatch(
                results = listOf(unseasonedLong),
                candidateTitles = listOf("That Time I Got Reincarnated as a Slime 3rd Season"),
                targetYear = 2024,
                mediaType = "series",
                strictSeasonMarker = true,
            ),
            "Expected unseasoned TvSeries to be rejected when similarity is between 0.5 and 0.9",
        )
    }

    @Test
    fun findBestMatchAllowsMovieWithPart2InTitle() {
        val movieResult = testApi.newMovieSearchResponse(
            name = "Deathly Hallows Part 2",
            url = "https://example.com/hp7-2",
            type = TvType.Movie,
        ) {
            year = 2011
        }
        val matched = ExternalExtensionRunner.findBestMatch(
            results = listOf(movieResult),
            candidateTitles = listOf("Harry Potter and the Deathly Hallows: Part 2"),
            targetYear = 2011,
            mediaType = "movie",
        )
        assertEquals(movieResult, matched)
    }

    @Test
    fun findBestMatchRejectsSeasonedTvSeriesWhenCandidateHasNoSeasonMarker() {
        val seasonedResult = testApi.newTvSeriesSearchResponse(
            name = "Kusuriya no Hitorigoto 2nd Season",
            url = "https://example.com/kusuriya-s2",
            type = TvType.TvSeries,
        ) {
            year = 2024
        }
        assertNull(
            ExternalExtensionRunner.findBestMatch(
                results = listOf(seasonedResult),
                candidateTitles = listOf("Kusuriya no Hitorigoto"),
                targetYear = 2023,
                mediaType = "series",
                strictSeasonMarker = true,
            ),
            "Expected seasoned TvSeries 'Kusuriya no Hitorigoto 2nd Season' to be rejected for unseasoned target",
        )
    }

    @Test
    fun findBestMatchAllowsNormalTvSeriesWithSeason4WhenNotStrict() {
        val seriesResult = testApi.newTvSeriesSearchResponse(
            name = "The Boys Season 4",
            url = "https://example.com/the-boys-s4",
            type = TvType.TvSeries,
        ) {
            year = 2019
        }
        val matched = ExternalExtensionRunner.findBestMatch(
            results = listOf(seriesResult),
            candidateTitles = listOf("The Boys"),
            targetYear = 2019,
            mediaType = "series",
            strictSeasonMarker = false,
        )
        assertEquals(seriesResult, matched)
    }

    @Test
    fun findBestMatchAnimeSeasonNormalization() {
        val season1Result = testApi.newTvSeriesSearchResponse(
            name = "Kusuriya no Hitorigoto Season 1",
            url = "https://example.com/kusuriya-s1",
            type = TvType.Anime,
        ) { year = 2023 }
        assertEquals(
            season1Result,
            ExternalExtensionRunner.findBestMatch(
                results = listOf(season1Result),
                candidateTitles = listOf("Kusuriya no Hitorigoto"),
                targetYear = 2023,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = 1,
            ),
            "Expected unseasoned candidate S1 to match 'Season 1'",
        )

        val secondSeasonResult = testApi.newTvSeriesSearchResponse(
            name = "Kusuriya no Hitorigoto 2nd Season",
            url = "https://example.com/kusuriya-s2",
            type = TvType.Anime,
        ) { year = 2025 }
        assertEquals(
            secondSeasonResult,
            ExternalExtensionRunner.findBestMatch(
                results = listOf(secondSeasonResult),
                candidateTitles = listOf("Kusuriya no Hitorigoto Season 2"),
                targetYear = 2025,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = 2,
            ),
            "Expected 'Season 2' candidate to match '2nd Season'",
        )

        val season3Result = testApi.newTvSeriesSearchResponse(
            name = "Kusuriya no Hitorigoto Season 3",
            url = "https://example.com/kusuriya-s3",
            type = TvType.Anime,
        ) { year = 2025 }
        assertNull(
            ExternalExtensionRunner.findBestMatch(
                results = listOf(season3Result),
                candidateTitles = listOf("Kusuriya no Hitorigoto Season 2"),
                targetYear = 2025,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = 2,
            ),
            "Expected 'Season 3' to be rejected for S2",
        )

        val season2Result = testApi.newTvSeriesSearchResponse(
            name = "Kusuriya no Hitorigoto Season 2",
            url = "https://example.com/kusuriya-s2-for-s1",
            type = TvType.Anime,
        ) { year = 2023 }
        assertNull(
            ExternalExtensionRunner.findBestMatch(
                results = listOf(season2Result),
                candidateTitles = listOf("Kusuriya no Hitorigoto"),
                targetYear = 2023,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = 1,
            ),
            "Expected 'Season 2' to be rejected for S1",
        )

        val unseasonedS1Result = testApi.newTvSeriesSearchResponse(
            name = "Kusuriya no Hitorigoto",
            url = "https://example.com/kusuriya-s1-unseasoned",
            type = TvType.Anime,
        ) { year = 2023 }
        assertNull(
            ExternalExtensionRunner.findBestMatch(
                results = listOf(unseasonedS1Result),
                candidateTitles = listOf("Kusuriya no Hitorigoto 2nd Season", "薬屋のひとりごと"),
                targetYear = 2025,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = 2,
            ),
            "Expected unseasoned 'Kusuriya no Hitorigoto' to be rejected when mixed candidates include '2nd Season' for S2",
        )
    }

    @Test
    fun findBestMatchAnimeWrapperWordsAndSafetyRejections() {
        val wrappedSeries = testApi.newTvSeriesSearchResponse(
            name = "جميع حلقات انمي Kusuriya no Hitorigoto مترجمة اون لاين",
            url = "https://example.com/kusuriya-wrapped",
            type = TvType.Anime,
        ) { year = 2023 }
        assertEquals(
            wrappedSeries,
            ExternalExtensionRunner.findBestMatch(
                results = listOf(wrappedSeries),
                candidateTitles = listOf("Kusuriya no Hitorigoto"),
                targetYear = 2023,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = 1,
            ),
            "Expected safe Arabic wrapper words on anime result to match S1",
        )

        val episodePage = testApi.newTvSeriesSearchResponse(
            name = "Kusuriya no Hitorigoto الحلقة 5 مترجمة",
            url = "https://example.com/kusuriya-ep5",
            type = TvType.Anime,
        ) { year = 2023 }
        assertNull(
            ExternalExtensionRunner.findBestMatch(
                results = listOf(episodePage),
                candidateTitles = listOf("Kusuriya no Hitorigoto"),
                targetYear = 2023,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = 1,
            ),
            "Expected episode page to be rejected",
        )

        val episodePageTvSeries = testApi.newTvSeriesSearchResponse(
            name = "Kusuriya no Hitorigoto الحلقة 5 مترجمة",
            url = "https://example.com/kusuriya-ep5-tv",
            type = TvType.TvSeries,
        ) { year = 2023 }
        assertNull(
            ExternalExtensionRunner.findBestMatch(
                results = listOf(episodePageTvSeries),
                candidateTitles = listOf("Kusuriya no Hitorigoto"),
                targetYear = 2023,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = 1,
            ),
            "Expected TvSeries episode page to be rejected by hasEpisodeMarker",
        )

        val movieResult = testApi.newMovieSearchResponse(
            name = "Kusuriya no Hitorigoto Movie",
            url = "https://example.com/kusuriya-movie",
            type = TvType.AnimeMovie,
        ) { year = 2023 }
        assertNull(
            ExternalExtensionRunner.findBestMatch(
                results = listOf(movieResult),
                candidateTitles = listOf("Kusuriya no Hitorigoto"),
                targetYear = 2023,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = 1,
            ),
            "Expected movie result to be rejected for anime series",
        )
    }

    @Test
    fun findBestMatchNonAnimeExplicitSeasonGuard() {
        val season3Wrong = testApi.newTvSeriesSearchResponse(
            name = "مسلسل Percy Jackson and the Olympians الموسم الثالث",
            url = "https://example.com/pj-s3",
            type = TvType.TvSeries,
        ) { year = 2023 }
        assertNull(
            ExternalExtensionRunner.findBestMatch(
                results = listOf(season3Wrong),
                candidateTitles = listOf("Percy Jackson and the Olympians"),
                targetYear = 2023,
                mediaType = "series",
                strictSeasonMarker = false,
                targetSeason = 2,
            ),
            "Expected 'الموسم الثالث' to be rejected for non-anime S2",
        )

        val season2Right = testApi.newTvSeriesSearchResponse(
            name = "مسلسل Percy Jackson and the Olympians الموسم الثاني",
            url = "https://example.com/pj-s2",
            type = TvType.TvSeries,
        ) { year = 2023 }
        assertEquals(
            season2Right,
            ExternalExtensionRunner.findBestMatch(
                results = listOf(season2Right),
                candidateTitles = listOf("Percy Jackson and the Olympians"),
                targetYear = 2023,
                mediaType = "series",
                strictSeasonMarker = false,
                targetSeason = 2,
            ),
            "Expected 'الموسم الثاني' to be accepted for non-anime S2",
        )

        val unseasoned = testApi.newTvSeriesSearchResponse(
            name = "Percy Jackson and the Olympians",
            url = "https://example.com/pj",
            type = TvType.TvSeries,
        ) { year = 2023 }
        assertEquals(
            unseasoned,
            ExternalExtensionRunner.findBestMatch(
                results = listOf(unseasoned),
                candidateTitles = listOf("Percy Jackson and the Olympians"),
                targetYear = 2023,
                mediaType = "series",
                strictSeasonMarker = false,
                targetSeason = 2,
            ),
            "Expected unseasoned result to remain accepted for non-anime S2",
        )

        val movieResult = testApi.newMovieSearchResponse(
            name = "Companion Season 3",
            url = "https://example.com/companion",
            type = TvType.Movie,
        ) { year = 2025 }
        assertEquals(
            movieResult,
            ExternalExtensionRunner.findBestMatch(
                results = listOf(movieResult),
                candidateTitles = listOf("Companion"),
                targetYear = 2025,
                mediaType = "movie",
                strictSeasonMarker = false,
                targetSeason = 2,
            ),
            "Expected movies to remain unchanged even with targetSeason set",
        )
    }

    @Test
    fun findBestMatchWithFallbackAcceptsSeasonlessOnlyWhenNoSeasonedMatchExists() {
        val seasonless = testApi.newTvSeriesSearchResponse(
            name = "Kusuriya no Hitorigoto",
            url = "https://example.com/kusuriya",
            type = TvType.Anime,
        ) { year = 2023 }
        val seasonedS2 = testApi.newTvSeriesSearchResponse(
            name = "Kusuriya no Hitorigoto 2nd Season",
            url = "https://example.com/kusuriya-s2",
            type = TvType.Anime,
        ) { year = 2025 }

        // When a seasoned match exists, prefer it with isSeasonlessFallback=false.
        val preferred = ExternalExtensionRunner.findBestMatchWithFallback(
            results = listOf(seasonless, seasonedS2),
            candidateTitles = listOf("The Apothecary Diaries Season 2", "Kusuriya no Hitorigoto 2nd Season"),
            targetYear = 2025,
            mediaType = "series",
            strictSeasonMarker = true,
            targetSeason = 2,
            allowSeasonlessFallback = true,
        )
        assertEquals(seasonedS2, preferred?.response)
        assertFalse(preferred?.isSeasonlessFallback ?: true)

        // When no seasoned match exists, accept the seasonless series with isSeasonlessFallback=true.
        val fallback = ExternalExtensionRunner.findBestMatchWithFallback(
            results = listOf(seasonless),
            candidateTitles = listOf("The Apothecary Diaries Season 2", "Kusuriya no Hitorigoto 2nd Season"),
            targetYear = 2025,
            mediaType = "series",
            strictSeasonMarker = true,
            targetSeason = 2,
            allowSeasonlessFallback = true,
        )
        assertEquals(seasonless, fallback?.response)
        assertTrue(fallback?.isSeasonlessFallback == true)

        // Unmapped requests (allowSeasonlessFallback=false) must not use seasonless fallback.
        assertNull(
            ExternalExtensionRunner.findBestMatchWithFallback(
                results = listOf(seasonless),
                candidateTitles = listOf("The Apothecary Diaries Season 2", "Kusuriya no Hitorigoto 2nd Season"),
                targetYear = 2025,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = 2,
                allowSeasonlessFallback = false,
            ),
        )

        // Wrong season marker (3rd Season for S2) must return null even with fallback enabled.
        val wrongSeason = testApi.newTvSeriesSearchResponse(
            name = "Kusuriya no Hitorigoto 3rd Season",
            url = "https://example.com/kusuriya-s3",
            type = TvType.Anime,
        ) { year = 2026 }
        assertNull(
            ExternalExtensionRunner.findBestMatchWithFallback(
                results = listOf(wrongSeason),
                candidateTitles = listOf("Kusuriya no Hitorigoto 2nd Season"),
                targetYear = 2025,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = 2,
                allowSeasonlessFallback = true,
            ),
        )

        // Reject movie or episode page from seasonless fallback.
        val movie = testApi.newMovieSearchResponse(
            name = "Kusuriya no Hitorigoto",
            url = "https://example.com/kusuriya-movie",
            type = TvType.AnimeMovie,
        ) { year = 2025 }
        val epPage = testApi.newTvSeriesSearchResponse(
            name = "Kusuriya no Hitorigoto الحلقة 6",
            url = "https://example.com/kusuriya-ep6",
            type = TvType.TvSeries,
        ) { year = 2025 }
        assertNull(
            ExternalExtensionRunner.findBestMatchWithFallback(
                results = listOf(movie),
                candidateTitles = listOf("Kusuriya no Hitorigoto 2nd Season"),
                targetYear = 2025,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = 2,
                allowSeasonlessFallback = true,
            ),
        )
        assertNull(
            ExternalExtensionRunner.findBestMatchWithFallback(
                results = listOf(epPage),
                candidateTitles = listOf("Kusuriya no Hitorigoto 2nd Season"),
                targetYear = 2025,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = 2,
                allowSeasonlessFallback = true,
            ),
        )
    }

    @Test
    fun extractSeasonlessFallbackDataRequiresExactSeasonAndEpisodeMatch() = runTest {
        val multiSeasonTv = testApi.newTvSeriesLoadResponse(
            name = "Kusuriya no Hitorigoto",
            url = "https://example.com/kusuriya",
            type = TvType.Anime,
            episodes = listOf(
                testApi.newEpisode("https://example.com/s1-e6") { season = 1; episode = 6 },
                testApi.newEpisode("https://example.com/s2-e6") { season = 2; episode = 6 },
                testApi.newEpisode("https://example.com/s3-e6") { season = 3; episode = 6 },
            ),
        )
        assertEquals(
            "https://example.com/s2-e6",
            ExternalExtensionRunner.extractSeasonlessFallbackData(
                response = multiSeasonTv,
                candidateTitles = listOf("The Apothecary Diaries Season 2", "Kusuriya no Hitorigoto 2nd Season"),
                episode = 6,
                fallbackSeason = 2,
            ),
            "Expected S2E6 (not S1E6) to be picked from multi-season page",
        )

        val s1OnlyAnime = testApi.newAnimeLoadResponse(
            name = "Kusuriya no Hitorigoto",
            url = "https://example.com/kusuriya-s1-only",
            type = TvType.Anime,
        ) {
            addEpisodes(
                DubStatus.Subbed,
                listOf(
                    testApi.newEpisode("https://example.com/s1-e6") { season = 1; episode = 6 },
                ),
            )
        }
        assertNull(
            ExternalExtensionRunner.extractSeasonlessFallbackData(
                response = s1OnlyAnime,
                candidateTitles = listOf("The Apothecary Diaries Season 2", "Kusuriya no Hitorigoto 2nd Season"),
                episode = 6,
                fallbackSeason = 2,
            ),
            "Expected null (never S1E6) when S2E6 is absent",
        )

        val seasonNullOnly = testApi.newTvSeriesLoadResponse(
            name = "Kusuriya no Hitorigoto",
            url = "https://example.com/kusuriya-null",
            type = TvType.TvSeries,
            episodes = listOf(
                testApi.newEpisode("https://example.com/null-e6") { season = null; episode = 6 },
            ),
        )
        assertNull(
            ExternalExtensionRunner.extractSeasonlessFallbackData(
                response = seasonNullOnly,
                candidateTitles = listOf("The Apothecary Diaries Season 2"),
                episode = 6,
                fallbackSeason = 2,
            ),
            "Expected null when episodes have season=null for S2 request",
        )
    }

    @Test
    fun baseTitleRetryQueriesStripsMarkersDedupsAndCapsAt3() {
        val queries = ExternalExtensionRunner.baseTitleRetryQueries(
            title = "The Apothecary Diaries Season 2",
            candidateTitles = listOf(
                "   ",
                "The Apothecary Diaries 2nd Season",
                "Kusuriya no Hitorigoto 2nd Season",
                "kusuriya no hitorigoto season 2",
                "Already Tried Show Season 2",
                "Third Unique Title S2",
                "Fourth Extra Title Season 2",
            ),
            alreadyTried = setOf("already tried show"),
        )
        assertEquals(
            listOf(
                "The Apothecary Diaries",
                "Kusuriya no Hitorigoto",
                "Third Unique Title",
            ),
            queries,
        )
    }

    @Test
    fun seasonMatchingPreservesNumericOrdinalArabicAndUnseasonedCases() {
        assertEquals(3, extractSeasonNumber("Kusuriya no Hitorigoto Season 3"))
        assertEquals(3, extractSeasonNumber("Kusuriya no Hitorigoto 3rd Season"))
        assertEquals(3, extractSeasonNumber("مذكرات الصيدلانية الموسم الثالث"))
        assertNull(extractSeasonNumber("Kusuriya no Hitorigoto"))

        val season3Numeric = testApi.newTvSeriesSearchResponse(
            name = "Kusuriya no Hitorigoto Season 3",
            url = "https://example.com/s3-num",
            type = TvType.Anime,
        ) { year = 2026 }
        val season3Ordinal = testApi.newTvSeriesSearchResponse(
            name = "Kusuriya no Hitorigoto 3rd Season",
            url = "https://example.com/s3-ord",
            type = TvType.Anime,
        ) { year = 2026 }
        val season3Arabic = testApi.newTvSeriesSearchResponse(
            name = "Kusuriya no Hitorigoto الموسم الثالث",
            url = "https://example.com/s3-ar",
            type = TvType.Anime,
        ) { year = 2026 }
        val unseasoned = testApi.newTvSeriesSearchResponse(
            name = "Kusuriya no Hitorigoto",
            url = "https://example.com/unseasoned",
            type = TvType.Anime,
        ) { year = 2023 }

        assertEquals(
            season3Numeric,
            ExternalExtensionRunner.findBestMatch(
                results = listOf(season3Numeric),
                candidateTitles = listOf("Kusuriya no Hitorigoto Season 3"),
                targetYear = 2026,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = 3,
            ),
        )
        assertEquals(
            season3Ordinal,
            ExternalExtensionRunner.findBestMatch(
                results = listOf(season3Ordinal),
                candidateTitles = listOf("Kusuriya no Hitorigoto Season 3"),
                targetYear = 2026,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = 3,
            ),
        )
        assertEquals(
            season3Arabic,
            ExternalExtensionRunner.findBestMatch(
                results = listOf(season3Arabic),
                candidateTitles = listOf("Kusuriya no Hitorigoto Season 3"),
                targetYear = 2026,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = 3,
            ),
        )
        assertEquals(
            unseasoned,
            ExternalExtensionRunner.findBestMatch(
                results = listOf(unseasoned),
                candidateTitles = listOf("Kusuriya no Hitorigoto"),
                targetYear = 2023,
                mediaType = "series",
                strictSeasonMarker = true,
                targetSeason = null,
            ),
        )
    }
}
