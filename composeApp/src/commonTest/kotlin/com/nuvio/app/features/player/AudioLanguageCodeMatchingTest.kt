package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AudioLanguageCodeMatchingTest {

    @Test
    fun varietyTagsFromMpvAndMedia3MatchTheirLanguage() {
        assertTrue(languageMatchesPreference("nob", "no"))
        assertTrue(languageMatchesPreference("nb", "no"))
        assertTrue(languageMatchesPreference("no-nob", "no"))
        assertTrue(languageMatchesPreference("cmn", "zh"))
        assertTrue(languageMatchesPreference("hbs-srp", "sr"))
        assertTrue(languageMatchesPreference("ms-ind", "id"))
        assertFalse(languageMatchesPreference("ms-ind", "ms"))
    }

    @Test
    fun threeLetterRegionIsNotTakenForALanguage() {
        assertEquals("es-arg", normalizeLanguageCode("es-arg"))
        assertEquals("fr-bel", normalizeLanguageCode("fr-bel"))
        assertEquals("en-ind", normalizeLanguageCode("en-ind"))
        assertEquals("ar-mar", normalizeLanguageCode("ar-mar"))
        assertEquals("zh-mac", normalizeLanguageCode("zh-mac"))
    }

    @Test
    fun cantoneseIsNotTakenForMandarin() {
        assertFalse(languageMatchesPreference("yue", "zh"))
        assertEquals("yue", resolveContentLanguage("cn", country = null))
        assertEquals("ro", resolveContentLanguage("mo", country = null))
    }

    @Test
    fun containerTagOfLanguageMissingFromSettingsListMatches() {
        assertTrue(languageMatchesPreference("kur", "ku"))
        assertTrue(languageMatchesPreference("lat", "la"))
    }
}
