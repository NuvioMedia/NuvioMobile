package com.nuvio.app.features.home

import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.TimeSource

/**
 * Limits the Home rows to one or more selected catalog sources.
 *
 * By default (selection = empty) Home shows only the main catalog addon (Cinemeta / TMDB, else the
 * first addon with Home catalogs). Long-pressing the Home tab lets the user toggle which addons
 * appear on Home, keeping at least one source active.
 */
object HomeAddonFilter {
    internal const val MAIN_PENDING_TIMEOUT_MS = 4_000L

    private val json = Json { ignoreUnknownKeys = true }
    private val _selectedGroups = MutableStateFlow<Set<String>>(loadPersistedGroups())
    val selectedGroups: StateFlow<Set<String>> = _selectedGroups.asStateFlow()
    private var mainPendingMark: kotlin.time.TimeMark? = null
    private var mainPendingStartMsForTest: Long? = null

    data class Option(
        val group: String,
        val name: String,
        val catalogCount: Int,
        val isMain: Boolean,
    )

    private fun loadPersistedGroups(): Set<String> {
        val raw = HomeCatalogSettingsStorage.loadAddonFilterGroups()?.trim().orEmpty()
        if (raw.isEmpty()) return emptySet()
        return runCatching {
            json.decodeFromString<List<String>>(raw)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toCollection(linkedSetOf())
        }.getOrDefault(emptySet())
    }

    private fun savePersistedGroups(groups: Set<String>) {
        if (groups.isEmpty()) {
            HomeCatalogSettingsStorage.saveAddonFilterGroups(null)
        } else {
            HomeCatalogSettingsStorage.saveAddonFilterGroups(json.encodeToString(groups.toList()))
        }
    }

    fun onProfileChanged() {
        _selectedGroups.value = loadPersistedGroups()
        mainPendingMark = null
        mainPendingStartMsForTest = null
    }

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

    /** The groups Home is showing right now (ignores removed addons; falls back to main when empty). */
    fun activeGroups(definitions: List<HomeCatalogDefinition>): Set<String> {
        val chosen = _selectedGroups.value
        if (chosen.isNotEmpty()) {
            val available = definitions.mapTo(mutableSetOf(), ::groupOf)
            val valid = chosen.filterTo(linkedSetOf()) { it in available }
            if (valid.isNotEmpty()) return valid
        }
        return mainGroup(definitions)?.let(::setOf) ?: emptySet()
    }

    fun activeGroup(definitions: List<HomeCatalogDefinition>): String? =
        activeGroups(definitions).firstOrNull()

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
        if (_selectedGroups.value.isNotEmpty()) {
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
        val groups = activeGroups(definitions)
        if (groups.isEmpty()) return definitions
        return definitions.filter { groupOf(it) in groups }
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

    /** Toggles an addon group; prevents turning off the last active group. Returns true if changed. */
    fun toggle(group: String, definitions: List<HomeCatalogDefinition>): Boolean {
        val currentActive = activeGroups(definitions)
        val next = if (group in currentActive) {
            if (currentActive.size <= 1) return false
            currentActive - group
        } else {
            currentActive + group
        }
        if (next == _selectedGroups.value) return false
        _selectedGroups.value = next
        savePersistedGroups(next)
        HomeRepository.refresh(AddonRepository.uiState.value.addons.enabledAddons())
        return true
    }

    /** Resets selection back to the default main addon catalogs. */
    fun resetToMain() {
        if (_selectedGroups.value.isEmpty()) return
        _selectedGroups.value = emptySet()
        savePersistedGroups(emptySet())
        HomeRepository.refresh(AddonRepository.uiState.value.addons.enabledAddons())
    }

    internal fun setSelectedGroupsForTest(groups: Set<String>) {
        _selectedGroups.value = groups
        mainPendingMark = null
        mainPendingStartMsForTest = null
    }

    internal fun setSelectedGroupForTest(group: String?) {
        setSelectedGroupsForTest(group?.let(::setOf).orEmpty())
    }
}
