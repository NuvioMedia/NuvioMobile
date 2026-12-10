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
        val a = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { CatalogContentLanguages.localize(item, settings, lookup = lookup) }
        started.await()
        val b = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { CatalogContentLanguages.localize(item, settings, lookup = lookup) }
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
    fun sharedRawLookupJoinsConcurrentConsumersAndRetriesFailures() = kotlinx.coroutines.test.runTest {
        val shared = TmdbCombinedDetailsCache()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val finish = kotlinx.coroutines.CompletableDeferred<Unit>()
        var calls = 0
        val a = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            shared.get("movie:1:ar") { calls++; started.complete(Unit); finish.await(); "combined" }
        }
        started.await()
        val b = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            shared.get("movie:1:ar") { calls++; "duplicate" }
        }
        finish.complete(Unit)
        assertEquals("combined", a.await())
        assertEquals("combined", b.await())
        assertEquals("combined", shared.get("movie:1:ar") { calls++; "duplicate" })
        assertEquals(1, calls)
        assertNull(shared.get("movie:1:en") { calls++; null })
        assertEquals("retry", shared.get("movie:1:en") { calls++; "retry" })
        assertEquals(3, calls)
    }

    @Test
    fun oversizedRawResponseIsSharedWithWaitersButNotKeptInTheCache() = kotlinx.coroutines.test.runTest {
        val shared = TmdbCombinedDetailsCache()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val finish = kotlinx.coroutines.CompletableDeferred<Unit>()
        val body = "x".repeat(256_001)
        var calls = 0
        val a = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            shared.get("large") { calls++; started.complete(Unit); finish.await(); body }
        }
        started.await()
        val b = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            shared.get("large") { calls++; "duplicate" }
        }
        finish.complete(Unit)
        assertEquals(body, a.await())
        assertEquals(body, b.await())
        assertEquals(1, calls)
        assertEquals("new", shared.get("large") { calls++; "new" })
        assertEquals(2, calls)
    }

    @Test
    fun sharedQueryUsesActualDescriptionLanguageAndDoesNotGuessOriginalLanguage() {
        val settings = TmdbSettings(enabled = true, language = "en", contentLanguages =
            ContentLanguagePreferences(descriptions = ContentLanguage.Arabic, posters = ContentLanguage.Original))
        val query = combinedContentDetailsQuery(settings)
        assertEquals("translations,images", query["append_to_response"])
        assertEquals("ar", query["language"]?.substringBefore('-'))
        assertNull(query["include_image_language"])
        val details = CardDetails(overview = "Arabic description")
        assertEquals("Arabic description", details.toLocalized(settings.contentLanguages, "en",
            combinedContentDetailsLanguage(settings)).description)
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
    fun coldPreviewDoesNotShowUnresolvedSelectedFields() {
        val item = MetaPreview(id = "tt1", type = "movie", name = "Original", poster = "original", logo = "logo")
        val pending = item.awaitingContentLanguages(ContentLanguagePreferences(titles = ContentLanguage.English, posters = ContentLanguage.English))
        assertEquals("…", pending.name)
        assertNull(pending.poster)
        assertEquals("logo", pending.logo)
        assertEquals(item.id, pending.id)
    }

    @Test
    fun explicitCustomPosterWinsAndLocalizedPosterIsFallback() {
        val item = MetaPreview(id = "tt1", type = "movie", name = "Original", poster = "custom", rawPosterUrl = "original")
        val prefs = ContentLanguagePreferences(posters = ContentLanguage.English)
        assertEquals("custom", item.awaitingContentLanguages(prefs).poster)
        val shown = item.withLocalized(CatalogContentLanguages.Localized(poster = "translated"), prefs)
        assertEquals("custom", shown.poster)
        assertEquals("translated", shown.rawPosterUrl)
    }

    @Test
    fun restoredPosterDoesNotBecomeACustomOverlayAfterLocalization() {
        val item = MetaPreview(id = "tt1", type = "movie", name = "Title",
            poster = "original", rawPosterUrl = "original")
        val prefs = ContentLanguagePreferences(posters = ContentLanguage.English)
        val pending = item.awaitingContentLanguages(prefs)
        assertNull(pending.poster)
        assertNull(pending.rawPosterUrl)
        val english = item.withLocalized(CatalogContentLanguages.Localized(poster = "en"), prefs)
        assertEquals("en", english.poster)
        assertEquals("en", english.rawPosterUrl)
        val arabic = english.withLocalized(CatalogContentLanguages.Localized(poster = "ar"),
            ContentLanguagePreferences(posters = ContentLanguage.Arabic))
        assertEquals("ar", arabic.poster)
        assertEquals("ar", arabic.rawPosterUrl)
    }

    @Test
    fun missingPrimaryPosterIsNotACustomOverlay() {
        val item = MetaPreview(id = "tt1", type = "movie", name = "Title",
            rawPosterUrl = "old")
        val prefs = ContentLanguagePreferences(posters = ContentLanguage.English)
        val result = item.withLocalized(CatalogContentLanguages.Localized(poster = "en"), prefs)
        assertEquals("en", result.poster)
        assertEquals("en", result.rawPosterUrl)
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
}
