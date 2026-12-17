package com.nuvio.app.features.tmdb

import kotlin.test.Test
import kotlin.test.assertEquals

class TmdbAltTitlesParsingTest {
    @Test
    fun parsesArabicTranslationAndPrioritizesLatinAlternativeTitlesWithDedupeAndCap() {
        val staticJson = """
            {
              "name": "The Apothecary Diaries",
              "original_name": "薬屋のひとりごと",
              "translations": {
                "translations": [
                  { "iso_639_1": "en", "data": { "name": "The Apothecary Diaries" } },
                  { "iso_639_1": "ar", "data": { "name": "مذكرات الصيدلانية" } }
                ]
              },
              "alternative_titles": {
                "results": [
                  { "iso_3166_1": "FR", "title": "Les Carnets de l'Apothicaire" },
                  { "iso_3166_1": "GB", "title": "Apothecary Diaries GB" },
                  { "iso_3166_1": "US", "title": "The Apothecary Diaries!" },
                  { "iso_3166_1": "US", "title": "Maomao US Alt" },
                  { "iso_3166_1": "JP", "title": "薬屋のひとりごと" },
                  { "iso_3166_1": "JP", "title": "Kusuriya no Hitorigoto" },
                  { "iso_3166_1": "JP", "title": "KNH" },
                  { "iso_3166_1": "DE", "title": "Die Tagebücher der Apothekerin" },
                  { "iso_3166_1": "ES", "title": "Los diarios de la boticaria" },
                  { "iso_3166_1": "IT", "title": "Il diario della speziale" }
                ]
              }
            }
        """.trimIndent()

        val (arabicTitle, altTitles) = parseTmdbEnrichmentTitlesFromDetailsJson(staticJson)

        assertEquals("مذكرات الصيدلانية", arabicTitle)
        assertEquals(
            listOf(
                "Kusuriya no Hitorigoto",
                "Maomao US Alt",
                "Apothecary Diaries GB",
                "Les Carnets de l'Apothicaire",
                "Die Tagebücher der Apothekerin",
            ),
            altTitles,
        )
    }

    @Test
    fun filtersOutNonLatinAndDuplicateNormalizedTitles() {
        val staticJson = """
            {
              "title": "Demon Slayer: Kimetsu no Yaiba",
              "original_title": "鬼滅の刃",
              "alternative_titles": {
                "titles": [
                  { "iso_3166_1": "RU", "title": "Клинок, рассекающий демонов" },
                  { "iso_3166_1": "AR", "title": "قاتل الشياطين" },
                  { "iso_3166_1": "US", "title": "Demon Slayer - Kimetsu no Yaiba" },
                  { "iso_3166_1": "JP", "title": "Kimetsu no Yaiba" },
                  { "iso_3166_1": "US", "title": "Kimetsu no Yaiba!" }
                ]
              }
            }
        """.trimIndent()

        val (arabicTitle, altTitles) = parseTmdbEnrichmentTitlesFromDetailsJson(staticJson)

        assertEquals(null, arabicTitle)
        assertEquals(listOf("Kimetsu no Yaiba"), altTitles)
    }
}
