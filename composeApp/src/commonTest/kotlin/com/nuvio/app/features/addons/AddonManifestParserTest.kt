package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals

class AddonManifestParserTest {
    @Test
    fun `parses showInHome and retains all catalog descriptors`() {
        val manifest = AddonManifestParser.parse(
            manifestUrl = "https://example.test/manifest.json",
            payload = """{
                "id": "addon",
                "name": "Addon",
                "version": "1.0.0",
                "resources": ["catalog"],
                "types": ["movie", "series"],
                "catalogs": [
                    {"type": "movie", "id": "hidden-movies", "name": "Movies", "showInHome": false},
                    {"type": "series", "id": "series", "name": "Series"}
                ]
            }""",
        )

        assertEquals(listOf("hidden-movies", "series"), manifest.catalogs.map { it.id })
        assertEquals(listOf(false, true), manifest.catalogs.map { it.showInHome })
    }
}
