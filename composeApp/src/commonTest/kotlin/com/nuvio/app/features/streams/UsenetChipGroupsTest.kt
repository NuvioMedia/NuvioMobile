package com.nuvio.app.features.streams

import com.nuvio.app.features.usenet.BUILT_IN_USENET_GROUP_ID
import com.nuvio.app.features.usenet.BUILT_IN_USENET_GROUP_NAME
import kotlin.test.Test
import kotlin.test.assertEquals

class UsenetChipGroupsTest {
    private fun result(title: String, label: String?) = StreamItem(title = title, addonName = BUILT_IN_USENET_GROUP_NAME,
        addonId = BUILT_IN_USENET_GROUP_ID, usenetLabel = label)
    private val addon = AddonStreamGroup("Addon", "addon", listOf(StreamItem(title = "a", addonName = "Addon", addonId = "addon")))

    @Test fun `built-in Usenet offers one chip per label and keeps its group whole in all results`() {
        val usenet = AddonStreamGroup(BUILT_IN_USENET_GROUP_NAME, BUILT_IN_USENET_GROUP_ID,
            listOf(result("1", "A"), result("2", "C"), result("3", "A")))
        val groups = listOf(addon, usenet)
        assertEquals(listOf("Addon", "A", "C"), groups.chipGroups().map { it.addonName })
        val state = StreamsUiState(groups = groups, selectedFilter = "$BUILT_IN_USENET_GROUP_ID:A")
        assertEquals(listOf("1", "3"), state.filteredGroups.single().streams.map { it.title })
        assertEquals(listOf(addon, usenet), StreamsUiState(groups = groups).filteredGroups)
        assertEquals(emptyList(), StreamsUiState(groups = groups, selectedFilter = BUILT_IN_USENET_GROUP_ID).filteredGroups)
    }

    @Test fun `with its own name, or before results, Usenet is one chip under its shown name`() {
        val named = AddonStreamGroup(BUILT_IN_USENET_GROUP_NAME, BUILT_IN_USENET_GROUP_ID,
            listOf(result("1", "Mine"), result("2", "Mine")), displayName = "Mine")
        assertEquals(listOf("Mine"), listOf(named).chipGroups().map { it.addonName })
        val loading = AddonStreamGroup(BUILT_IN_USENET_GROUP_NAME, BUILT_IN_USENET_GROUP_ID, emptyList(), isLoading = true,
            displayName = "Mine")
        assertEquals(listOf(BUILT_IN_USENET_GROUP_ID to "Mine"), listOf(loading).chipGroups().map { it.addonId to it.addonName })
    }
}
