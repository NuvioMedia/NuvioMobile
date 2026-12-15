package com.nuvio.app.features.home

import kotlin.random.Random

private val HERO_YEAR_REGEX = Regex("""\b(19|20)\d{2}\b""")
private val HERO_TRENDING_KEYWORDS = listOf(
    "trending",
    "popular",
    "latest",
    "new",
    "now",
    "top",
    "رائج",
    "شائع",
    "حديث",
    "أحدث",
    "جديد",
)

private data class HeroCandidate(
    val item: MetaPreview,
    val score: Int,
)

/**
 * Selects balanced, high-visual-quality hero items from enabled home catalog sections,
 * prioritizing recent releases, trending/popular catalogs, landscape backdrops, and logos,
 * while alternating between movies and series.
 */
internal fun selectBalancedHeroItems(
    sections: List<HomeCatalogSection>,
    limit: Int,
    random: Random,
): List<MetaPreview> {
    if (limit <= 0 || sections.isEmpty()) return emptyList()

    val normalizedSections = sections
        .filter { section -> section.items.isNotEmpty() }
    if (normalizedSections.isEmpty()) return emptyList()

    val maxDiscoveredYear = normalizedSections
        .flatMap { it.items }
        .mapNotNull(::extractHeroYear)
        .maxOrNull() ?: 2025

    val bestByKey = linkedMapOf<String, HeroCandidate>()
    normalizedSections.forEach { section ->
        val isTrendingSection = section.isTrendingOrRecentSection()
        section.items.forEachIndexed { index, item ->
            val key = "${item.type.trim().lowercase()}:${item.id}"
            val score = scoreHeroCandidate(
                item = item,
                indexInSection = index,
                isTrendingSection = isTrendingSection,
                referenceYear = maxDiscoveredYear,
                jitter = random.nextInt(6),
            )
            val existing = bestByKey[key]
            if (existing == null || score > existing.score) {
                bestByKey[key] = HeroCandidate(item = item, score = score)
            }
        }
    }

    val sorted = bestByKey.values
        .sortedByDescending { it.score }
        .map { it.item }

    val movies = sorted.filter { it.isHeroMovie() }.toMutableList()
    val series = sorted.filter { it.isHeroSeries() }.toMutableList()
    val others = sorted.filter { !it.isHeroMovie() && !it.isHeroSeries() }.toMutableList()

    val balanced = ArrayList<MetaPreview>(limit)
    var preferMovie = true
    while (balanced.size < limit && (movies.isNotEmpty() || series.isNotEmpty())) {
        val next = when {
            preferMovie && movies.isNotEmpty() -> movies.removeAt(0)
            !preferMovie && series.isNotEmpty() -> series.removeAt(0)
            movies.isNotEmpty() -> movies.removeAt(0)
            series.isNotEmpty() -> series.removeAt(0)
            else -> null
        }
        if (next != null) {
            balanced += next
        }
        preferMovie = !preferMovie
    }

    while (balanced.size < limit && others.isNotEmpty()) {
        balanced += others.removeAt(0)
    }

    return balanced
}

private fun HomeCatalogSection.isTrendingOrRecentSection(): Boolean {
    val haystack = "$key $title".lowercase()
    return HERO_TRENDING_KEYWORDS.any { keyword -> haystack.contains(keyword) }
}

private fun scoreHeroCandidate(
    item: MetaPreview,
    indexInSection: Int,
    isTrendingSection: Boolean,
    referenceYear: Int,
    jitter: Int,
): Int {
    var score = 0
    val year = extractHeroYear(item)
    if (year != null) {
        score += when {
            year >= referenceYear - 1 -> 45
            year >= referenceYear - 2 -> 25
            year >= referenceYear - 4 -> 8
            else -> 0
        }
    }
    val rating = item.imdbRating?.trim()?.toDoubleOrNull()
    if (rating != null && rating > 0.0) {
        score += when {
            rating >= 7.5 -> 35
            rating >= 6.8 -> 25
            rating >= 6.0 -> 10
            else -> -45
        }
    }
    val votes = item.voteCount ?: 0
    if (votes in 1..49) {
        score -= 25
    } else if (votes >= 500 || (item.popularity ?: 0.0) >= 50.0) {
        score += 20
    }
    if (isTrendingSection) {
        score += 25
    }
    if (!item.banner.isNullOrBlank() || !item.landscapePoster.isNullOrBlank()) {
        score += 30
    }
    if (!item.logo.isNullOrBlank()) {
        score += 20
    }
    score += (10 - minOf(indexInSection, 10))
    score += jitter
    return score
}

internal fun extractHeroYear(item: MetaPreview): Int? {
    val raw = item.rawReleaseDate?.takeIf { it.isNotBlank() }
        ?: item.releaseInfo?.takeIf { it.isNotBlank() }
        ?: return null
    return HERO_YEAR_REGEX.findAll(raw)
        .mapNotNull { it.value.toIntOrNull() }
        .maxOrNull()
}

private fun MetaPreview.isHeroMovie(): Boolean =
    type.trim().equals("movie", ignoreCase = true)

private fun MetaPreview.isHeroSeries(): Boolean {
    val normalized = type.trim().lowercase()
    return normalized == "series" || normalized == "tv"
}
