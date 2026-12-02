package com.nuvio.app.features.addons

import com.nuvio.app.features.usenet.UsenetSourceConfiguration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AddonListRowsTest {
    private val addons = listOf("https://a/manifest.json", "https://b/manifest.json").map { ManagedAddon(manifestUrl = it) }

    @Test
    fun withoutUsenetTheRowsAreTheAddons() {
        assertEquals(
            listOf("addon-row:https://a/manifest.json", "addon-row:https://b/manifest.json"),
            buildAddonListRows(addons, usenetSources = null).map { it.reorderKey },
        )
    }

    @Test
    fun usenetIsListedBelowTheAddonsPlacedAboveIt() {
        val rows = buildAddonListRows(
            addons,
            UsenetSourceConfiguration(addonsAbove = listOf("https://a/manifest.json")),
        )

        assertEquals(
            listOf("addon-row:https://a/manifest.json", BUILT_IN_USENET_ROW_KEY, "addon-row:https://b/manifest.json"),
            rows.map { it.reorderKey },
        )
    }

    @Test
    fun usenetNeverMovedIsListedLast() {
        assertEquals(
            BUILT_IN_USENET_ROW_KEY,
            buildAddonListRows(addons, UsenetSourceConfiguration()).last().reorderKey,
        )
    }

    @Test
    fun onlyAddonRowKeysAreAddonRows() {
        assertTrue(isAddonListRowKey("addon-row:https://a/manifest.json"))
        assertTrue(isAddonListRowKey(BUILT_IN_USENET_ROW_KEY))
        assertFalse(isAddonListRowKey("homescreen-catalog-row:a:movie:a1"))
    }
}
