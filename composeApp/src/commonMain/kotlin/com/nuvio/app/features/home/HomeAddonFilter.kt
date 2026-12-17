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
    private val _selectedGroups = MutableStateFlow<Set<String>>(emptySet())
    private val readOnlySelectedGroups = _selectedGroups.asStateFlow()
    private var loadedFromStorage = false
    val selectedGroups: StateFlow<Set<String>>
        get() {
            ensureLoaded()
            return readOnlySelectedGroups
        }
    private var mainPendingMark: kotlin.time.TimeMark? = null
    private var mainPendingStartMsForTest: Long? = null

    data class Option(
        val group: String,
        val name: String,
        val catalogCount: Int,
        val isMain: Boolean,
    )

    internal fun decodeGroups(raw: String?): Set<String> {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return emptySet()
        return runCatching {
            json.decodeFromString<List<String>>(trimmed)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toCollection(linkedSetOf())
        }.getOrDefault(emptySet())
    }

    internal fun encodeGroups(groups: Set<String>): String? {
        val normalized = groups.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return if (normalized.isEmpty()) null else json.encodeToString(normalized)
    }

    private fun ensureLoaded() {
        if (loadedFromStorage) return
        if (!HomeCatalogSettingsStorage.isInitialized()) return
        loadedFromStorage = true
        _selectedGroups.value = decodeGroups(HomeCatalogSettingsStorage.loadAddonFilterGroups())
    }

    private fun savePersistedGroups(groups: Set<String>) {
        HomeCatalogSettingsStorage.saveAddonFilterGroups(encodeGroups(groups))
    }

    fun onProfileChanged() {
        loadedFromStorage = HomeCatalogSettingsStorage.isInitialized()
        _selectedGroups.value = if (loadedFromStorage) {
            decodeGroups(HomeCatalogSettingsStorage.loadAddonFilterGroups())
        } else {
            emptySet()
        }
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
    fun activeGroups(
        definitions: List<HomeCatalogDefinition>,
        selection: Set<String>,
    ): Set<String> {
        if (selection.isNotEmpty()) {
            val available = definitions.mapTo(mutableSetOf(), ::groupOf)
            val valid = selection.filterTo(linkedSetOf()) { it in available }
            if (valid.isNotEmpty()) return valid
        }
        return mainGroup(definitions)?.let(::setOf) ?: emptySet()
    }

    fun activeGroups(definitions: List<HomeCatalogDefinition>): Set<String> {
        ensureLoaded()
        return activeGroups(definitions, _selectedGroups.value)
    }

    fun includesMain(definitions: List<HomeCatalogDefinition>): Boolean {
        val main = mainGroup(definitions) ?: return true
        return main in activeGroups(definitions)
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
        ensureLoaded()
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

    internal data class PickerRowState(
        val option: Option,
        val isOn: Boolean,
        val isLockedLast: Boolean,
    )

    internal data class PickerUiState(
        val rows: List<PickerRowState>,
        val activeCount: Int,
        val canReset: Boolean,
    )

    internal fun buildPickerUiState(
        definitions: List<HomeCatalogDefinition>,
        selection: Set<String>,
    ): PickerUiState {
        val options = options(definitions)
        val active = activeGroups(definitions, selection)
        val locked = active.size <= 1
        val rows = options.map { option ->
            val isOn = option.group in active
            PickerRowState(
                option = option,
                isOn = isOn,
                isLockedLast = isOn && locked,
            )
        }
        return PickerUiState(
            rows = rows,
            activeCount = active.size,
            canReset = selection.isNotEmpty(),
        )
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

    private fun normalizeForStorage(groups: Set<String>, definitions: List<HomeCatalogDefinition>): Set<String> {
        val main = mainGroup(definitions)
        return if (main != null && groups.size == 1 && main in groups) emptySet() else groups
    }

    /** Toggles an addon group; prevents turning off the last active group. Returns true if changed. */
    fun toggle(group: String, definitions: List<HomeCatalogDefinition>): Boolean {
        ensureLoaded()
        val currentActive = activeGroups(definitions)
        val toggled = if (group in currentActive) {
            if (currentActive.size <= 1) return false
            currentActive - group
        } else {
            currentActive + group
        }
        val next = normalizeForStorage(toggled, definitions)
        if (next == _selectedGroups.value) return false
        loadedFromStorage = true
        _selectedGroups.value = next
        savePersistedGroups(next)
        HomeRepository.refresh(AddonRepository.uiState.value.addons.enabledAddons())
        return true
    }

    /** Resets selection back to the default main addon catalogs. */
    fun resetToMain() {
        ensureLoaded()
        if (_selectedGroups.value.isEmpty()) return
        loadedFromStorage = true
        _selectedGroups.value = emptySet()
        savePersistedGroups(emptySet())
        HomeRepository.refresh(AddonRepository.uiState.value.addons.enabledAddons())
    }

    internal fun setSelectedGroupsForTest(groups: Set<String>) {
        loadedFromStorage = true
        _selectedGroups.value = groups
        mainPendingMark = null
        mainPendingStartMsForTest = null
    }

    internal fun setSelectedGroupForTest(group: String?) {
        setSelectedGroupsForTest(group?.let(::setOf).orEmpty())
    }
}
