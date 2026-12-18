package com.nuvio.app.features.home

import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonExtraProperty
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonResource
import com.nuvio.app.features.addons.ManagedAddon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class HomeCatalogDefinitionTest {
    private val definition = HomeCatalogDefinition(
        key = "addon:movie:popular",
        defaultTitle = "Popular - Movie",
        catalogName = "Popular",
        addonName = "Addon",
        manifestUrl = "https://example.com/manifest.json",
        type = "movie",
        catalogId = "popular",
        supportsPagination = true,
        descriptorSignature = "signature",
    )

    @Test
    fun `shows the type suffix by default`() {
        assertEquals("Popular - Movie", definition.titleFor(showCatalogType = true))
    }

    @Test
    fun `omits the type suffix when disabled`() {
        assertEquals("Popular", definition.titleFor(showCatalogType = false))
    }

    @Test
    fun `addon refresh signature tracks unresolved terminal and loaded manifest states`() {
        val pendingAddon = ManagedAddon(
            manifestUrl = "https://example.test/manifest.json",
            isRefreshing = true,
        )
        val failedAddon = pendingAddon.copy(
            isRefreshing = false,
            errorMessage = "Timed out",
        )
        val loadedAddon = pendingAddon.copy(
            manifest = AddonManifest(
                id = "addon",
                name = "Addon",
                description = "",
                version = "1.0.0",
                resources = listOf(AddonResource(name = "meta", types = listOf("movie"))),
                types = listOf("movie"),
                catalogs = emptyList(),
                transportUrl = pendingAddon.manifestUrl,
            ),
            isRefreshing = false,
        )

        val pendingSignature = buildAddonCatalogRefreshSignature(listOf(pendingAddon))
        val failedSignature = buildAddonCatalogRefreshSignature(listOf(failedAddon))
        val loadedSignature = buildAddonCatalogRefreshSignature(listOf(loadedAddon))

        assertTrue(pendingSignature.isNotEmpty())
        assertNotEquals(pendingSignature, failedSignature)
        assertNotEquals(pendingSignature, loadedSignature)
        assertNotEquals(failedSignature, loadedSignature)
    }

    @Test
    fun `addon refresh signature tracks showInHome extraRequired and extra defaults`() {
        fun signatureFor(catalog: AddonCatalog): List<String> =
            buildAddonCatalogRefreshSignature(
                listOf(
                    ManagedAddon(
                        manifestUrl = "https://example.test/manifest.json",
                        manifest = AddonManifest(
                            id = "addon",
                            name = "Addon",
                            description = "",
                            version = "1.0.0",
                            resources = listOf(AddonResource(name = "catalog", types = listOf("movie"))),
                            types = listOf("movie"),
                            catalogs = listOf(catalog),
                            transportUrl = "https://example.test/manifest.json",
                        ),
                    ),
                ),
            )

        val base = AddonCatalog(
            type = "movie",
            id = "by-genre",
            name = "By genre",
            extra = listOf(AddonExtraProperty(name = "genre", isRequired = true)),
        )
        val signatures = listOf(
            base,
            base.copy(extra = listOf(AddonExtraProperty(name = "genre", isRequired = true, defaultValue = "Action"))),
            base.copy(extraRequired = listOf("genre")),
            base.copy(showInHome = false),
            base.copy(showInHome = true),
        ).map(::signatureFor)

        assertEquals(signatures.size, signatures.toSet().size)
    }
}
