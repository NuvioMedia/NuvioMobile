package com.nuvio.app.features.home

import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.ManagedAddon
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeAddonFilterTest {
    @AfterTest
    fun resetSelection() {
        HomeAddonFilter.setSelectedGroupForTest(null)
    }

    private fun def(addonId: String, addonName: String, catalogId: String): HomeCatalogDefinition =
        HomeCatalogDefinition(
            key = "$addonId:movie:$catalogId",
            defaultTitle = catalogId,
            catalogName = catalogId,
            addonName = addonName,
            manifestUrl = "https://example.com/$addonId/manifest.json",
            type = "movie",
            catalogId = catalogId,
            supportsPagination = true,
            descriptorSignature = "$addonId:movie:$catalogId",
        )

    private fun addon(id: String?, url: String, refreshing: Boolean = false): ManagedAddon =
        ManagedAddon(
            manifestUrl = url,
            enabled = true,
            isRefreshing = refreshing,
            manifest = id?.let {
                AddonManifest(
                    id = it,
                    name = it,
                    description = "",
                    version = "1.0.0",
                    resources = emptyList(),
                    types = listOf("movie"),
                    catalogs = listOf(AddonCatalog(type = "movie", id = "top", name = "Top")),
                    transportUrl = url,
                )
            },
        )

    @Test
    fun defaultsToCinemetaMainGroupAndAppliesSingleAddonFilter() {
        val defs = listOf(
            def("other.addon", "Other Addon", "pop"),
            def("com.linvo.cinemeta", "Cinemeta", "top"),
            def("com.linvo.cinemeta", "Cinemeta", "new"),
        )

        assertEquals("com.linvo.cinemeta", HomeAddonFilter.mainGroup(defs))
        assertEquals(listOf("top", "new"), HomeAddonFilter.apply(defs).map { it.catalogId })

        HomeAddonFilter.setSelectedGroupForTest("other.addon")
        assertEquals(listOf("pop"), HomeAddonFilter.apply(defs).map { it.catalogId })
    }

    @Test
    fun fallsBackToMainGroupWhenSelectedAddonIsRemoved() {
        val defs = listOf(
            def("com.linvo.cinemeta", "Cinemeta", "top"),
            def("other.addon", "Other Addon", "pop"),
        )
        HomeAddonFilter.setSelectedGroupForTest("removed.addon")

        assertEquals("com.linvo.cinemeta", HomeAddonFilter.activeGroup(defs))
        assertEquals(listOf("top"), HomeAddonFilter.apply(defs).map { it.catalogId })
    }

    @Test
    fun optionsListsMainFirstWithCatalogCounts() {
        val defs = listOf(
            def("other.addon", "Other Addon", "pop"),
            def("com.linvo.cinemeta", "Cinemeta", "top"),
            def("com.linvo.cinemeta", "Cinemeta", "new"),
        )
        val options = HomeAddonFilter.options(defs)
        assertEquals(2, options.size)
        assertTrue(options[0].isMain)
        assertEquals("com.linvo.cinemeta", options[0].group)
        assertEquals(2, options[0].catalogCount)
        assertFalse(options[1].isMain)
        assertEquals(1, options[1].catalogCount)
    }

    @Test
    fun isMainPendingWaitsForLoadingCinemetaUnlessCustomGroupSelected() {
        val defs = listOf(def("other.addon", "Other Addon", "pop"))
        val addons = listOf(
            addon(id = null, url = "https://v3-cinemeta.strem.io/manifest.json", refreshing = true),
            addon(id = "other.addon", url = "https://example.com/manifest.json", refreshing = false),
        )

        assertTrue(HomeAddonFilter.isMainPending(defs, addons, nowMsForTest = 1_000L))
        assertTrue(HomeAddonFilter.isMainPending(defs, addons, nowMsForTest = 4_999L))
        assertFalse(HomeAddonFilter.isMainPending(defs, addons, nowMsForTest = 5_000L))

        HomeAddonFilter.setSelectedGroupForTest("other.addon")
        assertFalse(HomeAddonFilter.isMainPending(defs, addons, nowMsForTest = 1_000L))
    }
}
