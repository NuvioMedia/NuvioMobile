package com.nuvio.app.features.tmdb

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TmdbImagesTest {
    @Test
    fun selectedLanguageBackdropTakesPriorityOverEnglishAndTextlessArtwork() {
        val images = Json { ignoreUnknownKeys = true }.decodeFromString<TmdbImagesResponse>(
            """{"backdrops":[
                {"file_path":"/textless.jpg","iso_639_1":null},
                {"file_path":"/english.jpg","iso_639_1":"en"},
                {"file_path":"/malayalam.jpg","iso_639_1":"ml"}
            ],"logos":[{"file_path":"/logo.png","iso_639_1":"ml"}]}""",
        )

        assertEquals("/malayalam.jpg", images.backdrops.selectBestLocalizedImagePath("ml"))
        assertEquals("/logo.png", images.logos.selectBestLocalizedImagePath("ml"))
    }

    @Test
    fun regionalArtworkTakesPriorityOverOtherRegions() {
        val images = listOf(
            TmdbImage("/brazil.jpg", "pt", "BR"),
            TmdbImage("/portuguese.jpg", "pt"),
            TmdbImage("/portugal.jpg", "pt", "PT"),
        )

        assertEquals("/portugal.jpg", images.selectBestLocalizedImagePath("pt-PT"))
        assertEquals("/brazil.jpg", images.selectBestLocalizedImagePath("pt-BR"))
        assertEquals("/portugal.jpg", images.selectBestLocalizedImagePath("pt"))
    }

    @Test
    fun missingRegionFallsBackToSameLanguageThenEnglishThenTextless() {
        val images = listOf(
            TmdbImage("/textless.jpg"),
            TmdbImage("/english.jpg", "en"),
            TmdbImage("/brazil.jpg", "pt", "BR"),
            TmdbImage("/portuguese.jpg", "pt"),
        )

        assertEquals("/portuguese.jpg", images.selectBestLocalizedImagePath("pt-PT"))
        assertEquals("/brazil.jpg", images.dropLast(1).selectBestLocalizedImagePath("pt-PT"))
        assertEquals("/english.jpg", images.take(2).selectBestLocalizedImagePath("pt-PT"))
        assertEquals("/textless.jpg", images.take(1).selectBestLocalizedImagePath("pt-PT"))
    }

    @Test
    fun unusableLocalizedImageDoesNotHideValidFallback() {
        val images = listOf(TmdbImage(" ", "ml"), TmdbImage(null, "ml"), TmdbImage("/english.jpg", "en"))
        assertEquals("/english.jpg", images.selectBestLocalizedImagePath("ml"))
        assertNull(emptyList<TmdbImage>().selectBestLocalizedImagePath("ml"))
        assertNull(images.take(2).selectBestLocalizedImagePath("ml"))
    }

    @Test
    fun imageLanguageQueryIncludesConfiguredLanguageAndFallbacks() {
        assertEquals("ml,en,null", tmdbImageLanguages("ml"))
        assertEquals("pt,pt-BR,en,null", tmdbImageLanguages("pt_BR"))
        assertEquals("es,es-MX,en,null", tmdbImageLanguages("es-419"))
        assertEquals("en,null", tmdbImageLanguages("en"))
    }

    @Test
    fun higherVotedAndHigherResolutionImageWinsWithinSameLanguage() {
        val images = listOf(
            TmdbImage("/low.jpg", "ar", voteAverage = 4.0, voteCount = 2, width = 500, height = 750),
            TmdbImage("/high.jpg", "ar", voteAverage = 8.5, voteCount = 40, width = 2000, height = 3000),
            TmdbImage("/mid.jpg", "ar", voteAverage = 8.5, voteCount = 10, width = 1000, height = 1500),
        )
        assertEquals("/high.jpg", images.selectBestLocalizedImagePath("ar"))
    }

    @Test
    fun backdropsCanPreferTextlessBeforeEnglishWhenRequested() {
        val images = listOf(
            TmdbImage("/english.jpg", "en", voteAverage = 9.0),
            TmdbImage("/textless.jpg", null, voteAverage = 7.0),
        )
        assertEquals("/textless.jpg", images.selectBestLocalizedImagePath("ar", preferTextlessBeforeEnglish = true))
        assertEquals("/english.jpg", images.selectBestLocalizedImagePath("ar", preferTextlessBeforeEnglish = false))
    }
}
