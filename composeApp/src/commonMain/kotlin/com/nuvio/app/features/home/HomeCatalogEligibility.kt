package com.nuvio.app.features.home

import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.canBeRequestedWith
import com.nuvio.app.features.addons.isSearchOnlyCatalog
import com.nuvio.app.features.addons.requiredGenreDefault

/**
 * Whether the catalog belongs on Home. Search-only catalogs never do. An explicit `showInHome`
 * is honored; otherwise a catalog is shown only when Home can request it without user input.
 */
internal fun AddonCatalog.shouldShowOnHome(): Boolean {
    if (isSearchOnlyCatalog()) return false
    showInHome?.let { return it }
    return canBeRequestedWith(requiredGenreDefault())
}
