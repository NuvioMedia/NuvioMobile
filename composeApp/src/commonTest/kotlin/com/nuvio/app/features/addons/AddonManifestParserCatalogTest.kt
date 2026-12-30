package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AddonManifestParserCatalogTest {
    private fun parseCatalogs(catalogsJson: String): List<AddonCatalog> =
        AddonManifestParser.parse(
            manifestUrl = "https://example.test/manifest.json",
            payload = """
                {
                  "id": "test.addon",
                  "name": "Test",
                  "version": "1.0.0",
                  "resources": ["catalog"],
                  "types": ["movie"],
                  "catalogs": $catalogsJson
                }
            """.trimIndent(),
        ).catalogs

    @Test
    fun `parses showInHome extraRequired and extra defaults`() {
        val catalogs = parseCatalogs(
            """
            [
              {
                "type": "movie", "id": "by-genre", "name": "By genre", "showInHome": true,
                "extra": [{ "name": "genre", "options": ["Action"], "isRequired": true, "default": "Action" }],
                "extraRequired": ["genre"]
              },
              {
                "type": "movie", "id": "by-year", "name": "By year", "showInHome": false,
                "extra": [{ "name": "year", "isRequired": true, "default": 2025 }]
              },
              {
                "type": "movie", "id": "plain", "name": "Plain",
                "extra": [
                  { "name": "genre", "default": " " },
                  { "name": "skip", "default": {"x": 1} },
                  { "name": "year", "default": false },
                  { "name": "rating", "default": null }
                ]
              }
            ]
            """.trimIndent(),
        )

        val byGenre = catalogs[0]
        assertEquals(true, byGenre.showInHome)
        assertEquals(listOf("genre"), byGenre.extraRequired)
        assertEquals("Action", byGenre.extra.single().defaultValue)

        val byYear = catalogs[1]
        assertEquals(false, byYear.showInHome)
        assertEquals(emptyList(), byYear.extraRequired)
        assertEquals("2025", byYear.extra.single().defaultValue)

        val plain = catalogs[2]
        assertNull(plain.showInHome)
        assertEquals(listOf(null, null, null, null), plain.extra.map { it.defaultValue })
    }

    @Test
    fun `ignores malformed extraRequired entries instead of failing the manifest`() {
        val catalog = parseCatalogs(
            """
            [{ "type": "movie", "id": "odd", "name": "Odd", "extraRequired": [{ "name": "genre" }, true, 1, null, "genre", " "] }]
            """.trimIndent(),
        ).single()

        assertEquals(listOf("genre"), catalog.extraRequired)
    }

    @Test
    fun `ignores behaviorHints that are not an object`() {
        listOf("null", "[]").forEach { behaviorHints ->
            val manifest = AddonManifestParser.parse(
                manifestUrl = "https://example.test/manifest.json",
                payload = """
                    {
                      "id": "test.addon", "name": "Test", "version": "1.0.0",
                      "resources": ["stream"], "types": ["movie"], "behaviorHints": $behaviorHints
                    }
                """.trimIndent(),
            )

            assertEquals(AddonBehaviorHints(), manifest.behaviorHints)
        }
    }
}
