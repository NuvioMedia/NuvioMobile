package com.nuvio.app.features.settings

import com.nuvio.app.features.addons.isAddonListRowKey
import com.nuvio.app.features.addons.moveAddonListRow
import com.nuvio.app.features.home.HomeCatalogSettingsRepository

internal const val HOMESCREEN_CATALOGS_HEADER_KEY = "homescreen-catalogs-header"
private const val HOMESCREEN_CATALOG_ROW_KEY_PREFIX = "homescreen-catalog-row:"
private const val HOMESCREEN_CATALOG_BLOCK_KEY_PREFIX = "homescreen-catalog-block:"

internal fun homescreenCatalogRowKey(catalogKey: String): String =
    HOMESCREEN_CATALOG_ROW_KEY_PREFIX + catalogKey

internal fun homescreenCatalogBlockKey(firstCatalogKey: String): String =
    HOMESCREEN_CATALOG_BLOCK_KEY_PREFIX + firstCatalogKey

private fun homescreenCatalogKeyOf(listKey: String): String? = when {
    listKey.startsWith(HOMESCREEN_CATALOG_ROW_KEY_PREFIX) -> listKey.removePrefix(HOMESCREEN_CATALOG_ROW_KEY_PREFIX)
    listKey.startsWith(HOMESCREEN_CATALOG_BLOCK_KEY_PREFIX) -> listKey.removePrefix(HOMESCREEN_CATALOG_BLOCK_KEY_PREFIX)
    else -> null
}

internal fun moveSettingsListRow(fromKey: Any, toKey: Any): Boolean {
    if (fromKey !is String || toKey !is String) return false
    val fromCatalogKey = homescreenCatalogKeyOf(fromKey)
    val toCatalogKey = homescreenCatalogKeyOf(toKey)
    return when {
        fromCatalogKey != null && toCatalogKey != null ->
            HomeCatalogSettingsRepository.moveByKey(fromCatalogKey, toCatalogKey)
        isAddonListRowKey(fromKey) && isAddonListRowKey(toKey) -> moveAddonListRow(fromKey, toKey)
        else -> false
    }
}
