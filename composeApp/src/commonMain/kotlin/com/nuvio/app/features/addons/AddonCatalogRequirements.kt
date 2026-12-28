package com.nuvio.app.features.addons

/** Names of the catalog's required extras, from both `extra[].isRequired` and `extraRequired`. */
internal fun AddonCatalog.requiredExtraNames(): List<String> =
    (extra.filter { it.isRequired }.map { it.name } + extraRequired)
        .map { it.trim() }
        .filter { it.isNotEmpty() }

/** True when the catalog requires the extra [name], in either the full or the short manifest form. */
internal fun AddonCatalog.requiresExtra(name: String): Boolean =
    requiredExtraNames().any { it.equals(name, ignoreCase = true) }

/** True when the catalog can only be used through search (it requires a `search` extra). */
internal fun AddonCatalog.isSearchOnlyCatalog(): Boolean = requiresExtra("search")

/**
 * The manifest `default` of the catalog's required `genre`, so it can be requested without the
 * user picking a genre. Null when `genre` isn't required or has no default.
 */
internal fun AddonCatalog.requiredGenreDefault(): String? {
    if (!requiresExtra("genre")) return null
    val genresWithDefault = extra.filter { extra ->
        extra.name.trim().equals("genre", ignoreCase = true) && !extra.defaultValue.isNullOrBlank()
    }
    return (genresWithDefault.firstOrNull { it.isRequired } ?: genresWithDefault.firstOrNull())
        ?.defaultValue
        ?.trim()
}

/**
 * Whether a catalog request that sends only [genre] satisfies every required extra. Mobile
 * catalog requests can't fill in any other required extra.
 */
internal fun AddonCatalog.canBeRequestedWith(genre: String?): Boolean =
    requiredExtraNames().all { name -> name.equals("genre", ignoreCase = true) && !genre.isNullOrBlank() }
