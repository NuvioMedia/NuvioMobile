package com.nuvio.app.features.settings

import com.nuvio.app.features.addons.isAddonListRowKey
import com.nuvio.app.features.addons.moveAddonListRow
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.mdblist.MdbListSettingsRepository

internal const val HOMESCREEN_CATALOGS_HEADER_KEY = "homescreen-catalogs-header"
private const val HOMESCREEN_CATALOG_ROW_KEY_PREFIX = "homescreen-catalog-row:"
private const val HOMESCREEN_CATALOG_BLOCK_KEY_PREFIX = "homescreen-catalog-block:"
internal const val MDBLIST_RATING_PROVIDERS_HEADER_KEY = "mdblist-rating-providers-header"
private const val MDBLIST_RATING_ROW_KEY_PREFIX = "mdblist-rating-row:"

internal fun homescreenCatalogRowKey(catalogKey: String): String =
    HOMESCREEN_CATALOG_ROW_KEY_PREFIX + catalogKey

internal fun homescreenCatalogBlockKey(firstCatalogKey: String): String =
    HOMESCREEN_CATALOG_BLOCK_KEY_PREFIX + firstCatalogKey

internal fun mdbListRatingRowKey(providerId: String): String =
    MDBLIST_RATING_ROW_KEY_PREFIX + providerId

private fun homescreenCatalogKeyOf(listKey: String): String? = when {
    listKey.startsWith(HOMESCREEN_CATALOG_ROW_KEY_PREFIX) -> listKey.removePrefix(HOMESCREEN_CATALOG_ROW_KEY_PREFIX)
    listKey.startsWith(HOMESCREEN_CATALOG_BLOCK_KEY_PREFIX) -> listKey.removePrefix(HOMESCREEN_CATALOG_BLOCK_KEY_PREFIX)
    else -> null
}

private fun mdbListRatingProviderOf(listKey: String): String? =
    listKey.takeIf { it.startsWith(MDBLIST_RATING_ROW_KEY_PREFIX) }
        ?.removePrefix(MDBLIST_RATING_ROW_KEY_PREFIX)

internal fun moveSettingsListRow(fromKey: Any, toKey: Any): Boolean {
    if (fromKey !is String || toKey !is String) return false
    val fromCatalogKey = homescreenCatalogKeyOf(fromKey)
    val toCatalogKey = homescreenCatalogKeyOf(toKey)
    val fromMdbListProvider = mdbListRatingProviderOf(fromKey)
    val toMdbListProvider = mdbListRatingProviderOf(toKey)
    return when {
        fromCatalogKey != null && toCatalogKey != null ->
            HomeCatalogSettingsRepository.moveByKey(fromCatalogKey, toCatalogKey)
        fromMdbListProvider != null && toMdbListProvider != null ->
            MdbListSettingsRepository.moveRatingProvider(fromMdbListProvider, toMdbListProvider)
        isAddonListRowKey(fromKey) && isAddonListRowKey(toKey) -> moveAddonListRow(fromKey, toKey)
        else -> false
    }
}
