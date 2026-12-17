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

    @Test
    fun multiSelectAppliesMultipleAddons() {
        val defs = listOf(
            def("com.linvo.cinemeta", "Cinemeta", "top"),
            def("addon.a", "Addon A", "a1"),
            def("addon.b", "Addon B", "b1"),
        )
        HomeAddonFilter.setSelectedGroupsForTest(setOf("com.linvo.cinemeta", "addon.b"))

        assertEquals(setOf("com.linvo.cinemeta", "addon.b"), HomeAddonFilter.activeGroups(defs))
        assertEquals(listOf("top", "b1"), HomeAddonFilter.apply(defs).map { it.catalogId })
    }

    @Test
    fun preventsTurningOffLastActiveAddon() {
        val defs = listOf(
            def("com.linvo.cinemeta", "Cinemeta", "top"),
            def("addon.a", "Addon A", "a1"),
        )
        HomeAddonFilter.setSelectedGroupsForTest(setOf("addon.a"))

        assertFalse(HomeAddonFilter.toggle("addon.a", defs))
        assertEquals(setOf("addon.a"), HomeAddonFilter.activeGroups(defs))
    }

    @Test
    fun ignoresRemovedAddonsAndFallsBackToMainWhenNoneRemain() {
        val defs = listOf(
            def("com.linvo.cinemeta", "Cinemeta", "top"),
            def("addon.a", "Addon A", "a1"),
        )
        HomeAddonFilter.setSelectedGroupsForTest(setOf("addon.a", "deleted.addon"))
        assertEquals(setOf("addon.a"), HomeAddonFilter.activeGroups(defs))
        assertEquals(listOf("a1"), HomeAddonFilter.apply(defs).map { it.catalogId })

        HomeAddonFilter.setSelectedGroupsForTest(setOf("deleted.one", "deleted.two"))
        assertEquals(setOf("com.linvo.cinemeta"), HomeAddonFilter.activeGroups(defs))
        assertEquals(listOf("top"), HomeAddonFilter.apply(defs).map { it.catalogId })
    }

    @Test
    fun defaultSelectionShowsOnlyMainAddon() {
        val defs = listOf(
            def("addon.a", "Addon A", "a1"),
            def("com.linvo.cinemeta", "Cinemeta", "top"),
            def("addon.b", "Addon B", "b1"),
        )
        HomeAddonFilter.setSelectedGroupsForTest(emptySet())

        assertEquals(setOf("com.linvo.cinemeta"), HomeAddonFilter.activeGroups(defs))
        assertEquals(listOf("top"), HomeAddonFilter.apply(defs).map { it.catalogId })
    }

    @Test
    fun resetToMainClearsSelectionAndRestoresMainOnly() {
        val defs = listOf(
            def("com.linvo.cinemeta", "Cinemeta", "top"),
            def("addon.a", "Addon A", "a1"),
        )
        HomeAddonFilter.setSelectedGroupsForTest(setOf("com.linvo.cinemeta", "addon.a"))
        assertEquals(listOf("top", "a1"), HomeAddonFilter.apply(defs).map { it.catalogId })

        HomeAddonFilter.resetToMain()
        assertTrue(HomeAddonFilter.selectedGroups.value.isEmpty())
        assertEquals(listOf("top"), HomeAddonFilter.apply(defs).map { it.catalogId })
    }

    @Test
    fun multiSelectPreservesDefinitionOrder() {
        val defs = listOf(
            def("addon.first", "First", "first_1"),
            def("com.linvo.cinemeta", "Cinemeta", "main_1"),
            def("addon.first", "First", "first_2"),
            def("addon.last", "Last", "last_1"),
        )
        HomeAddonFilter.setSelectedGroupsForTest(setOf("addon.last", "addon.first"))

        assertEquals(
            listOf("first_1", "first_2", "last_1"),
            HomeAddonFilter.apply(defs).map { it.catalogId },
        )
    }

    @Test
    fun toggleEnablesAdditionalAddonFromDefault() {
        val defs = listOf(
            def("com.linvo.cinemeta", "Cinemeta", "top"),
            def("addon.a", "Addon A", "a1"),
        )
        HomeAddonFilter.setSelectedGroupsForTest(emptySet())

        assertTrue(HomeAddonFilter.toggle("addon.a", defs))
        assertEquals(setOf("com.linvo.cinemeta", "addon.a"), HomeAddonFilter.selectedGroups.value)
        assertEquals(listOf("top", "a1"), HomeAddonFilter.apply(defs).map { it.catalogId })
    }

    @Test
    fun toggleCollapsesToEmptyWhenOnlyMainRemains() {
        val defs = listOf(
            def("com.linvo.cinemeta", "Cinemeta", "top"),
            def("addon.a", "Addon A", "a1"),
        )
        HomeAddonFilter.setSelectedGroupsForTest(setOf("com.linvo.cinemeta", "addon.a"))

        assertTrue(HomeAddonFilter.toggle("addon.a", defs))
        assertTrue(HomeAddonFilter.selectedGroups.value.isEmpty())
        assertEquals(setOf("com.linvo.cinemeta"), HomeAddonFilter.activeGroups(defs))
    }

    @Test
    fun includesMainReflectsWhetherMainAddonIsActive() {
        val defs = listOf(
            def("com.linvo.cinemeta", "Cinemeta", "top"),
            def("addon.a", "Addon A", "a1"),
        )
        HomeAddonFilter.setSelectedGroupsForTest(emptySet())
        assertTrue(HomeAddonFilter.includesMain(defs))

        HomeAddonFilter.setSelectedGroupsForTest(setOf("com.linvo.cinemeta", "addon.a"))
        assertTrue(HomeAddonFilter.includesMain(defs))

        HomeAddonFilter.setSelectedGroupsForTest(setOf("addon.a"))
        assertFalse(HomeAddonFilter.includesMain(defs))
    }

    @Test
    fun encodeAndDecodeGroupsRoundTripAndSanitization() {
        val encoded = HomeAddonFilter.encodeGroups(setOf(" com.linvo.cinemeta ", "", "addon.a"))
        assertEquals(
            setOf("com.linvo.cinemeta", "addon.a"),
            HomeAddonFilter.decodeGroups(encoded),
        )
        assertEquals(null, HomeAddonFilter.encodeGroups(setOf("", "   ")))
        assertTrue(HomeAddonFilter.decodeGroups("{corrupted json").isEmpty())
        assertTrue(HomeAddonFilter.decodeGroups(null).isEmpty())
        assertEquals(
            setOf("addon.a"),
            HomeAddonFilter.decodeGroups("""["", "  ", " addon.a "]"""),
        )
    }

    @Test
    fun buildPickerUiStateReflectsDefaultMultiSingleAndRemovedSelections() {
        val defs = listOf(
            def("com.linvo.cinemeta", "Cinemeta", "top"),
            def("addon.a", "Addon A", "a1"),
            def("addon.b", "Addon B", "b1"),
        )

        val defaultState = HomeAddonFilter.buildPickerUiState(defs, emptySet())
        assertEquals(1, defaultState.activeCount)
        assertFalse(defaultState.canReset)
        assertEquals(listOf(true, false, false), defaultState.rows.map { it.isOn })
        assertEquals(listOf(true, false, false), defaultState.rows.map { it.isLockedLast })

        val multiState = HomeAddonFilter.buildPickerUiState(defs, setOf("com.linvo.cinemeta", "addon.a"))
        assertEquals(2, multiState.activeCount)
        assertTrue(multiState.canReset)
        assertEquals(listOf(true, true, false), multiState.rows.map { it.isOn })
        assertEquals(listOf(false, false, false), multiState.rows.map { it.isLockedLast })

        val singleCustomState = HomeAddonFilter.buildPickerUiState(defs, setOf("addon.a"))
        assertEquals(1, singleCustomState.activeCount)
        assertTrue(singleCustomState.canReset)
        assertEquals(listOf(false, true, false), singleCustomState.rows.map { it.isOn })
        assertEquals(listOf(false, true, false), singleCustomState.rows.map { it.isLockedLast })

        val removedState = HomeAddonFilter.buildPickerUiState(defs, setOf("deleted.addon"))
        assertEquals(1, removedState.activeCount)
        assertTrue(removedState.canReset)
        assertEquals(listOf(true, false, false), removedState.rows.map { it.isOn })
        assertEquals(listOf(true, false, false), removedState.rows.map { it.isLockedLast })
    }

    @Test
    fun buildPickerUiStateUpdatesAfterToggleAndReset() {
        val defs = listOf(
            def("com.linvo.cinemeta", "Cinemeta", "top"),
            def("addon.a", "Addon A", "a1"),
        )
        HomeAddonFilter.setSelectedGroupsForTest(emptySet())

        assertTrue(HomeAddonFilter.toggle("addon.a", defs))
        val afterEnable = HomeAddonFilter.buildPickerUiState(defs, HomeAddonFilter.selectedGroups.value)
        assertEquals(2, afterEnable.activeCount)
        assertTrue(afterEnable.canReset)
        assertEquals(listOf(true, true), afterEnable.rows.map { it.isOn })
        assertEquals(listOf(false, false), afterEnable.rows.map { it.isLockedLast })

        assertTrue(HomeAddonFilter.toggle("com.linvo.cinemeta", defs))
        val onlyAddonA = HomeAddonFilter.buildPickerUiState(defs, HomeAddonFilter.selectedGroups.value)
        assertEquals(1, onlyAddonA.activeCount)
        assertEquals(listOf(false, true), onlyAddonA.rows.map { it.isOn })
        assertEquals(listOf(false, true), onlyAddonA.rows.map { it.isLockedLast })

        HomeAddonFilter.resetToMain()
        val afterReset = HomeAddonFilter.buildPickerUiState(defs, HomeAddonFilter.selectedGroups.value)
        assertEquals(1, afterReset.activeCount)
        assertFalse(afterReset.canReset)
        assertEquals(listOf(true, false), afterReset.rows.map { it.isOn })
        assertEquals(listOf(true, false), afterReset.rows.map { it.isLockedLast })
    }

    @Test
    fun buildPickerUiStateDistinguishesEnabledDisabledAndLockedRows() {
        val defs = listOf(
            def("com.linvo.cinemeta", "Cinemeta", "top"),
            def("addon.a", "Addon A", "a1"),
            def("addon.b", "Addon B", "b1"),
        )

        // 2 enabled + 1 disabled -> enabled rows are NOT locked
        val twoEnabled = HomeAddonFilter.buildPickerUiState(defs, setOf("com.linvo.cinemeta", "addon.a"))
        val cinemetaEnabled = twoEnabled.rows[0]
        val addonAEnabled = twoEnabled.rows[1]
        val addonBDisabled = twoEnabled.rows[2]
        assertTrue(cinemetaEnabled.isOn && !cinemetaEnabled.isLockedLast)
        assertTrue(addonAEnabled.isOn && !addonAEnabled.isLockedLast)
        assertTrue(!addonBDisabled.isOn && !addonBDisabled.isLockedLast)

        // 1 enabled (locked) + 2 disabled -> only the single enabled row is locked
        val oneLocked = HomeAddonFilter.buildPickerUiState(defs, emptySet())
        val cinemetaLocked = oneLocked.rows[0]
        val addonADisabled = oneLocked.rows[1]
        assertTrue(cinemetaLocked.isOn && cinemetaLocked.isLockedLast)
        assertTrue(!addonADisabled.isOn && !addonADisabled.isLockedLast)
    }
}
