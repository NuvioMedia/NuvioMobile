package com.nuvio.app.features.tmdb

import com.nuvio.app.features.home.MetaPreview
import kotlinx.coroutines.async
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CatalogContentLanguagesTest {
    private val prefs = ContentLanguagePreferences.EnglishTitlesArabicInfo

    @Test
    fun duplicateLookupsShareWorkAndInvalidationDropsStaleResults() = kotlinx.coroutines.test.runTest {
        val item = MetaPreview(id = "tt123", type = "movie", name = "Original")
        val settings = TmdbSettings(enabled = true, contentLanguages = prefs)
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val finish = kotlinx.coroutines.CompletableDeferred<Unit>()
        var calls = 0
        val lookup: suspend (MetaPreview, TmdbSettings) -> CatalogContentLanguages.Localized? = { _, _ ->
            calls++
            started.complete(Unit)
            finish.await()
            CatalogContentLanguages.Localized(title = "Old")
        }
        CatalogContentLanguages.clear()
        val a = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { CatalogContentLanguages.localize(item, settings, lookup) }
        started.await()
        val b = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { CatalogContentLanguages.localize(item, settings, lookup) }
        CatalogContentLanguages.clear()
        finish.complete(Unit)
        assertEquals(item, a.await())
        assertEquals(item, b.await())
        assertEquals(1, calls)
        assertNull(CatalogContentLanguages.cached(item, settings))
        repeat(2) { CatalogContentLanguages.localize(item, settings) { _, _ -> calls++; null } }
        assertEquals(2, calls)
        CatalogContentLanguages.clear()
    }

    @Test
    fun onlyExactIdsAreLookedUp() {
        assertEquals("tt0111161", exactTmdbIdCandidate("tt0111161"))
        assertEquals("tt0944947", exactTmdbIdCandidate("tt0944947:1:2"))
        assertEquals("1399", exactTmdbIdCandidate("tmdb:1399"))
        assertNull(exactTmdbIdCandidate("kitsu:12"))
        assertNull(exactTmdbIdCandidate("mal:5114"))
        assertNull(exactTmdbIdCandidate("1399"))
        assertNull(exactTmdbIdCandidate("ttabc"))
    }

    @Test
    fun cardTakesTheChosenLanguagesFromOneResponse() {
        val details = CardDetails(
            name = "لعبة الحبار",
            originalName = "오징어 게임",
            originalLanguage = "ko",
            overview = "وصف",
            translations = TmdbTranslationsResponse(
                listOf(
                    TmdbTranslation(iso6391 = "en", iso31661 = "US", data = TmdbTranslationData(name = "Squid Game", overview = "English")),
                ),
            ),
            images = TmdbImagesResponse(
                posters = listOf(TmdbImage(filePath = "/ko.jpg", iso6391 = "ko"), TmdbImage(filePath = "/en.jpg", iso6391 = "en")),
                logos = listOf(TmdbImage(filePath = "/logo-en.png", iso6391 = "en")),
            ),
        )
        val localized = details.toLocalized(prefs, "ar")
        assertEquals("Squid Game", localized.title)
        assertEquals("وصف", localized.description)
        assertEquals("https://image.tmdb.org/t/p/w500/en.jpg", localized.poster)
        assertEquals("https://image.tmdb.org/t/p/original/logo-en.png", localized.logo)
        assertNull(localized.backdrop)
    }

    @Test
    fun missingValuesAndAutomaticFieldsKeepTheAddonData() {
        val item = MetaPreview(id = "tt1", type = "movie", name = "Add-on name", poster = "addon-poster", logo = "addon-logo")
        val shown = item.withLocalized(
            CatalogContentLanguages.Localized(title = "English", poster = null, logo = "tmdb-logo"),
            ContentLanguagePreferences(titles = ContentLanguage.English),
        )
        assertEquals("English", shown.name)
        assertEquals("addon-poster", shown.poster)
        assertEquals("addon-logo", shown.logo)
    }

    @Test
    fun aCardWaitingForItsLanguagesHidesOnlyTheChosenFields() {
        val item = MetaPreview(
            id = "tt1", type = "movie", name = "Add-on name", poster = "addon-poster",
            rawPosterUrl = "raw", banner = "addon-banner", logo = "addon-logo", description = "Add-on text",
        )
        val held = item.heldFor(ContentLanguagePreferences(titles = ContentLanguage.English, posters = ContentLanguage.English))
        assertEquals("", held.name)
        assertNull(held.poster)
        assertNull(held.rawPosterUrl)
        assertEquals("addon-banner", held.banner)
        assertEquals("addon-logo", held.logo)
        assertEquals("Add-on text", held.description)
    }

    @Test
    fun onlyCardsStillToBeLookedUpAreHeld() = kotlinx.coroutines.test.runTest {
        val settings = TmdbSettings(enabled = true, contentLanguages = prefs)
        val item = MetaPreview(id = "tt456", type = "movie", name = "Original")
        CatalogContentLanguages.clear()
        assertEquals(false, CatalogContentLanguages.awaitsLookup(MetaPreview(id = "kitsu:1", type = "movie", name = "A"), settings))
        assertEquals(false, CatalogContentLanguages.awaitsLookup(item, settings.copy(enabled = false)))
        assertEquals(true, CatalogContentLanguages.awaitsLookup(item, settings))
        CatalogContentLanguages.localize(item, settings) { _, _ -> null }
        assertEquals(false, CatalogContentLanguages.awaitsLookup(item, settings))
        CatalogContentLanguages.clear()
    }
}
