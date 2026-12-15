package com.nuvio.app.core.ui

internal fun orderedArtworkCandidates(vararg candidates: String?): List<String> {
    val seen = LinkedHashSet<String>()
    for (candidate in candidates) {
        val trimmed = candidate?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        seen.add(trimmed)
    }
    return seen.toList()
}
