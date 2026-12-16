package com.nuvio.app.features.search

import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.plugins.isAnimeGenreList

internal enum class SearchTypeFilter { ALL, MOVIE, SERIES, ANIME }

internal enum class SearchViewMode { GRID, SHELVES }

internal data class SearchFilterCounts(
    val all: Int,
    val movies: Int,
    val series: Int,
    val anime: Int,
)

internal fun isAnimeResult(section: HomeCatalogSection, item: MetaPreview): Boolean {
    if (item.type.equals("anime", ignoreCase = true)) return true
    if (section.title.contains("anime", ignoreCase = true) ||
        section.title.contains("انمي") ||
        section.title.contains("أنمي") ||
        section.key.contains("anime", ignoreCase = true)
    ) {
        return true
    }
    return isAnimeGenreList(item.genres)
}

internal fun matchesTypeFilter(
    section: HomeCatalogSection,
    item: MetaPreview,
    filter: SearchTypeFilter,
): Boolean = when (filter) {
    SearchTypeFilter.ALL -> true
    SearchTypeFilter.MOVIE -> item.type.equals("movie", ignoreCase = true) && !isAnimeResult(section, item)
    SearchTypeFilter.SERIES -> item.type.equals("series", ignoreCase = true) && !isAnimeResult(section, item)
    SearchTypeFilter.ANIME -> isAnimeResult(section, item)
}

internal fun computeSearchFilterCounts(sections: List<HomeCatalogSection>): SearchFilterCounts {
    val seenIds = HashSet<String>()
    val seenTitleYear = HashSet<String>()
    var all = 0
    var movies = 0
    var series = 0
    var anime = 0
    for (section in sections) {
        for (item in section.items) {
            val idKey = item.id.takeIf { it.isNotBlank() }?.let { "${item.type.lowercase()}:$it" }
            val year = item.releaseInfo?.trim()?.take(4).orEmpty()
            val normalizedName = normalizeTitle(item.name)
            val titleKey = "${item.type.lowercase()}:$normalizedName:$year"
            val duplicateId = idKey != null && !seenIds.add(idKey)
            val duplicateTitle = normalizedName.isNotEmpty() && !seenTitleYear.add(titleKey)
            if (duplicateId || duplicateTitle) continue

            all++
            when {
                isAnimeResult(section, item) -> anime++
                item.type.equals("movie", ignoreCase = true) -> movies++
                item.type.equals("series", ignoreCase = true) -> series++
            }
        }
    }
    return SearchFilterCounts(all = all, movies = movies, series = series, anime = anime)
}

internal fun filterSearchSections(
    sections: List<HomeCatalogSection>,
    filter: SearchTypeFilter,
): List<HomeCatalogSection> {
    if (filter == SearchTypeFilter.ALL) return sections
    return sections.mapNotNull { section ->
        val filtered = section.items.filter { item -> matchesTypeFilter(section, item, filter) }
        if (filtered.isEmpty()) null else section.copy(items = filtered)
    }
}

internal fun dedupeAndRankSearchItems(
    sections: List<HomeCatalogSection>,
    query: String,
): List<MetaPreview> {
    val seenIds = HashSet<String>()
    val seenTitleYear = HashSet<String>()
    val deduped = mutableListOf<MetaPreview>()
    for (section in sections) {
        for (item in section.items) {
            val idKey = item.id.takeIf { it.isNotBlank() }?.let { "${item.type.lowercase()}:$it" }
            val year = item.releaseInfo?.trim()?.take(4).orEmpty()
            val normalizedName = normalizeTitle(item.name)
            val titleKey = "${item.type.lowercase()}:$normalizedName:$year"
            val duplicateId = idKey != null && !seenIds.add(idKey)
            val duplicateTitle = normalizedName.isNotEmpty() && !seenTitleYear.add(titleKey)
            if (!duplicateId && !duplicateTitle) {
                deduped.add(item)
            }
        }
    }
    val q = normalizeTitle(query)
    if (q.isBlank()) return deduped
    return deduped.sortedBy { item ->
        val name = normalizeTitle(item.name)
        when {
            name == q -> 0
            name.startsWith(q) -> 1
            name.contains(q) -> 2
            else -> 3
        }
    }
}
