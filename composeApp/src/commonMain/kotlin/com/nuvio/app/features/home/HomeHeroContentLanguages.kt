package com.nuvio.app.features.home

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.tmdb.CatalogContentLanguages
import com.nuvio.app.features.tmdb.withLocalized
import com.nuvio.app.features.tmdb.ContentLanguagePreferences

/**
 * Nuvio Plus: the home hero shows the title, description and artwork in the content languages
 * chosen in the TMDB settings. The hero already loads each item's details (TMDB-enriched, so in
 * those languages); this takes them from there, so no request is added. A field left on Auto
 * keeps what the catalog gave, exactly as before.
 */
internal fun MetaPreview.withContentLanguages(
    details: MetaDetails?,
    prefs: ContentLanguagePreferences,
): MetaPreview {
    if (details == null || prefs.isDefault) return this
    return withLocalized(CatalogContentLanguages.Localized(
        title = details.name.takeIf(String::isNotBlank),
        description = details.description?.takeIf(String::isNotBlank),
        poster = details.poster?.takeIf(String::isNotBlank),
        backdrop = details.background?.takeIf(String::isNotBlank),
        logo = details.logo?.takeIf(String::isNotBlank),
    ), prefs)
}
