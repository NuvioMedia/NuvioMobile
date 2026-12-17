package com.nuvio.app.features.home

import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.TimeSource

/**
 * Limits the Home rows to one catalog source at a time.
 *
 * By default (selection = null) Home shows only the main catalog addon (Cinemeta / TMDB, else the
 * first addon with Home catalogs). Long-pressing the Home tab lets the user switch Home to another
 * addon's catalogs; turning that addon off again returns Home to the main catalogs.
 */
object HomeAddonFilter {
    internal const val MAIN_PENDING_TIMEOUT_MS = 4_000L

    private val _selectedGroup = MutableStateFlow<String?>(null)
    val selectedGroup: StateFlow<String?> = _selectedGroup.asStateFlow()
    private var mainPendingMark: kotlin.time.TimeMark? = null
    private var mainPendingStartMsForTest: Long? = null

    data class Option(
        val group: String,
        val name: String,
        val catalogCount: Int,
        val isMain: Boolean,
    )

    fun groupOf(definition: HomeCatalogDefinition): String =
        definition.serverConnectionId?.let { "server:$it" } ?: definition.key.substringBefore(':')

    private fun isPreferredMain(group: String): Boolean {
        val g = group.lowercase()
        return g == "com.linvo.cinemeta" || g.contains("cinemeta") || g.contains("tmdb")
    }

    fun mainGroup(definitions: List<HomeCatalogDefinition>): String? {
        val addonGroups = definitions.filter { it.serverConnectionId == null }.map(::groupOf).distinct()
        return addonGroups.firstOrNull(::isPreferredMain) ?: addonGroups.firstOrNull()
    }

    /** The group Home is showing right now (falls back to main when the chosen addon is gone). */
    fun activeGroup(definitions: List<HomeCatalogDefinition>): String? {
        val chosen = _selectedGroup.value
        if (chosen != null && definitions.any { groupOf(it) == chosen }) return chosen
        return mainGroup(definitions)
    }

    /**
     * At app start manifests arrive one by one. Until the real main addon (an earlier one in the
     * addon order, or Cinemeta/TMDB) has loaded, "main" would point at whichever addon answered
     * first and Home/the banner would flash its titles. True = wait.
     */
    fun isMainPending(
        definitions: List<HomeCatalogDefinition>,
        addons: List<com.nuvio.app.features.addons.ManagedAddon>,
        nowMsForTest: Long? = null,
    ): Boolean {
        if (_selectedGroup.value != null) {
            mainPendingMark = null
            mainPendingStartMsForTest = null
            return false
        }
        val main = mainGroup(definitions)
        val mainIndex = addons.indexOfFirst { it.manifest?.id == main }
        val pending = addons.withIndex().any { (index, addon) ->
            addon.manifest == null && addon.isRefreshing && (
                mainIndex < 0 || index < mainIndex ||
                    addon.manifestUrl.contains("cinemeta", ignoreCase = true) ||
                    addon.manifestUrl.contains("tmdb", ignoreCase = true)
                )
        }
        if (!pending) {
            mainPendingMark = null
            mainPendingStartMsForTest = null
            return false
        }
        if (nowMsForTest != null) {
            val startedAt = mainPendingStartMsForTest ?: nowMsForTest.also { mainPendingStartMsForTest = it }
            return (nowMsForTest - startedAt) < MAIN_PENDING_TIMEOUT_MS
        }
        val mark = mainPendingMark ?: TimeSource.Monotonic.markNow().also { mainPendingMark = it }
        return mark.elapsedNow().inWholeMilliseconds < MAIN_PENDING_TIMEOUT_MS
    }

    fun apply(definitions: List<HomeCatalogDefinition>): List<HomeCatalogDefinition> {
        val group = activeGroup(definitions) ?: return definitions
        return definitions.filter { groupOf(it) == group }
    }

    fun options(definitions: List<HomeCatalogDefinition>): List<Option> {
        val main = mainGroup(definitions)
        return definitions.groupBy(::groupOf).map { (group, defs) ->
            Option(
                group = group,
                name = defs.first().addonName,
                catalogCount = defs.size,
                isMain = group == main,
            )
        }.sortedByDescending { it.isMain }
    }

    /** null (or the main group) = back to the main catalogs. */
    fun select(group: String?) {
        if (_selectedGroup.value == group) return
        _selectedGroup.value = group
        HomeRepository.refresh(AddonRepository.uiState.value.addons.enabledAddons())
    }

    internal fun setSelectedGroupForTest(group: String?) {
        _selectedGroup.value = group
        mainPendingMark = null
        mainPendingStartMsForTest = null
    }
}
