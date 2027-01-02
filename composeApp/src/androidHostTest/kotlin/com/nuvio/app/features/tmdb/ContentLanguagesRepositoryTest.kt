package com.nuvio.app.features.tmdb

import android.app.Application
import android.content.Context
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Nuvio Plus content languages: saved per profile, read back after a restart, absent = unchanged. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ContentLanguagesRepositoryTest {
    @BeforeTest
    fun initialize() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("nuvio_tmdb_settings", Context.MODE_PRIVATE).edit().clear().commit()
        TmdbSettingsStorage.initialize(context)
        TmdbSettingsRepository.onProfileChanged()
    }

    @AfterTest
    fun clearState() {
        initialize()
    }

    @Test
    fun existingUsersKeepAutomaticLanguagesUntilTheyChoose() {
        assertTrue(TmdbSettingsRepository.snapshot().contentLanguages.isDefault)
        assertNull(TmdbSettingsStorage.loadContentLanguages())
    }

    @Test
    fun choicesSurviveARestart() {
        TmdbSettingsRepository.setContentLanguages(ContentLanguagePreferences.EnglishTitlesArabicInfo)
        TmdbSettingsRepository.onProfileChanged()
        assertEquals(
            ContentLanguagePreferences.EnglishTitlesArabicInfo,
            TmdbSettingsRepository.snapshot().contentLanguages,
        )
        // The single TMDB language setting is untouched.
        assertEquals("en", TmdbSettingsRepository.snapshot().language)
    }

    @Test
    fun cardMetadataCacheUsesExplicitProfileAndIsNotSynced() {
        TmdbSettingsStorage.saveCardLanguageCache(1, "profile-one")
        TmdbSettingsStorage.saveCardLanguageCache(2, "profile-two")
        assertEquals("profile-one", TmdbSettingsStorage.loadCardLanguageCache(1))
        assertEquals("profile-two", TmdbSettingsStorage.loadCardLanguageCache(2))
        assertNull(TmdbSettingsStorage.exportToSyncPayload()["plus_card_language_cache_v1"])
    }

    @Test
    fun contentLanguagesRoundTripThroughAccountSync() {
        TmdbSettingsRepository.setContentLanguages(ContentLanguagePreferences.EnglishTitlesArabicInfo)
        val payload = TmdbSettingsStorage.exportToSyncPayload()
        assertTrue(payload["plus_content_languages"] != null)

        TmdbSettingsRepository.setContentLanguages(ContentLanguagePreferences())
        assertTrue(TmdbSettingsRepository.snapshot().contentLanguages.isDefault)

        TmdbSettingsStorage.replaceFromSyncPayload(payload)
        TmdbSettingsRepository.onProfileChanged()
        assertEquals(
            ContentLanguagePreferences.EnglishTitlesArabicInfo,
            TmdbSettingsRepository.snapshot().contentLanguages,
        )
    }
}
