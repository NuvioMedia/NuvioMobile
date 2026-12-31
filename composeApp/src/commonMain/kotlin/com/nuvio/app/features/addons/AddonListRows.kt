package com.nuvio.app.features.addons

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.usenet.BuiltInUsenetOrder
import com.nuvio.app.features.usenet.UsenetRepository
import com.nuvio.app.features.usenet.UsenetSourceConfiguration
import kotlin.math.abs

internal const val ADDON_ROW_KEY_PREFIX = "addon-row:"
internal const val BUILT_IN_USENET_ROW_KEY = "addon-row-built-in-usenet"

internal sealed interface AddonListRow {
    val reorderKey: String

    data class Installed(val addon: ManagedAddon) : AddonListRow {
        override val reorderKey: String
            get() = ADDON_ROW_KEY_PREFIX + addon.manifestUrl
    }

    data class BuiltInUsenet(val sources: UsenetSourceConfiguration) : AddonListRow {
        override val reorderKey: String
            get() = BUILT_IN_USENET_ROW_KEY
    }
}

internal fun buildAddonListRows(
    addons: List<ManagedAddon>,
    usenetSources: UsenetSourceConfiguration?,
): List<AddonListRow> {
    val rows = addons.map<ManagedAddon, AddonListRow> { AddonListRow.Installed(it) }.toMutableList()
    if (usenetSources != null) {
        val usenetIndex = BuiltInUsenetOrder.index(addons.map { it.manifestUrl }, usenetSources.addonsAbove)
        rows.add(usenetIndex.coerceIn(0, rows.size), AddonListRow.BuiltInUsenet(usenetSources))
    }
    return rows
}

@Composable
internal fun rememberAddonListRows(): List<AddonListRow> {
    LaunchedEffect(Unit) {
        AddonRepository.initialize()
    }
    val uiState by AddonRepository.uiState.collectAsStateWithLifecycle()
    val usenetSources: UsenetSourceConfiguration? = if (UsenetRepository.isSupported) {
        val usenetState by remember {
            UsenetRepository.ensureLoaded()
            UsenetRepository.uiState
        }.collectAsStateWithLifecycle()
        usenetState.sources.takeIf { usenetState.loaded && it.configured }
    } else {
        null
    }
    return remember(uiState.addons, usenetSources) { buildAddonListRows(uiState.addons, usenetSources) }
}

internal fun isAddonListRowKey(key: String): Boolean =
    key == BUILT_IN_USENET_ROW_KEY || key.startsWith(ADDON_ROW_KEY_PREFIX)

internal fun moveAddonListRow(fromKey: Any, toKey: Any): Boolean {
    if (fromKey !is String || toKey !is String) return false
    val keys = currentAddonListRows().map { it.reorderKey }
    val fromIndex = keys.indexOf(fromKey)
    val toIndex = keys.indexOf(toKey)
    if (fromIndex < 0 || toIndex < 0 || fromIndex == toIndex) return false
    val url = fromKey.takeUnless { it == BUILT_IN_USENET_ROW_KEY }?.removePrefix(ADDON_ROW_KEY_PREFIX)
    val direction = if (toIndex > fromIndex) 1 else -1
    var moved = false
    repeat(abs(toIndex - fromIndex)) {
        if (!moveAddonListRowStep(url, direction)) return moved
        moved = true
    }
    return moved
}

private fun currentUsenetSources(): UsenetSourceConfiguration? {
    if (!UsenetRepository.isSupported) return null
    val usenetState = UsenetRepository.uiState.value
    return usenetState.sources.takeIf { usenetState.loaded && it.configured }
}

private fun currentAddonListRows(): List<AddonListRow> =
    buildAddonListRows(AddonRepository.uiState.value.addons, currentUsenetSources())

/** Moves an addon, or built-in Usenet when [url] is null, in the list that shows both. */
private fun moveAddonListRowStep(url: String?, direction: Int): Boolean {
    val addonUrls = AddonRepository.uiState.value.addons.map { it.manifestUrl }
    val usenetSources = currentUsenetSources()
    val usenetIndex = usenetSources?.let { BuiltInUsenetOrder.index(addonUrls, it.addonsAbove) }
    val from = url?.let(addonUrls::indexOf) ?: -1
    val moved = usenetIndex?.let { BuiltInUsenetOrder.move(addonUrls, it, url, direction) }
    return when {
        usenetIndex == null -> from >= 0 && AddonRepository.moveAddon(from, from + direction)
        moved == null -> false
        // Two addons swapped places: that is the synced addon order.
        moved.addonUrls != addonUrls -> from >= 0 && AddonRepository.moveAddon(from, from + direction)
        // Built-in Usenet and an addon swapped: only its place, kept on this device, changes.
        else -> UsenetRepository.updateSources { it.copy(addonsAbove = moved.addonsAbove) }.isSuccess
    }
}
