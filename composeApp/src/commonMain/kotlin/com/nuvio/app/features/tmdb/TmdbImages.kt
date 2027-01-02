package com.nuvio.app.features.tmdb

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

internal fun tmdbImageLanguages(language: String): String {
    val normalizedLanguage = normalizeTmdbLanguage(language)
    return listOf(normalizedLanguage.substringBefore("-"), normalizedLanguage, "en", "null")
        .distinct()
        .joinToString(",")
}

internal fun List<TmdbImage>.selectBestLocalizedImagePath(
    normalizedLanguage: String,
    preferTextlessBeforeEnglish: Boolean = false,
): String? {
    val languageCode = normalizedLanguage.substringBefore("-").lowercase()
    val regionCode = normalizedLanguage.substringAfter("-", "").uppercase().takeIf { it.length == 2 }
        ?: defaultRegionForLanguage(languageCode)
    return filter { !it.filePath.isNullOrBlank() }.sortedWith(
        compareByDescending<TmdbImage> { it.iso6391.equals(languageCode, ignoreCase = true) && it.iso31661.equals(regionCode, ignoreCase = true) && regionCode != null }
            .thenByDescending { it.iso6391.equals(languageCode, ignoreCase = true) && it.iso31661 == null }
            .thenByDescending { it.iso6391.equals(languageCode, ignoreCase = true) }
            .thenByDescending { if (preferTextlessBeforeEnglish) it.iso6391 == null else it.iso6391.equals("en", ignoreCase = true) }
            .thenByDescending { if (preferTextlessBeforeEnglish) it.iso6391.equals("en", ignoreCase = true) else it.iso6391 == null }
            .thenByDescending { it.voteAverage }
            .thenByDescending { it.voteCount }
            .thenByDescending { it.width.toLong() * it.height.toLong() },
    ).firstOrNull()?.filePath?.trim()
}

internal fun defaultRegionForLanguage(language: String): String? = when (language.lowercase()) {
    "en" -> "US"
    "pt" -> "PT"
    "es" -> "ES"
    "zh" -> "CN"
    else -> null
}

@Serializable
internal data class TmdbImagesResponse(
    val logos: List<TmdbImage> = emptyList(),
    val backdrops: List<TmdbImage> = emptyList(),
    val posters: List<TmdbImage> = emptyList(), // Nuvio Plus: poster language choice
)

@Serializable
internal data class TmdbImage(
    @SerialName("file_path") val filePath: String? = null,
    @SerialName("iso_639_1") val iso6391: String? = null,
    @SerialName("iso_3166_1") val iso31661: String? = null,
    @SerialName("vote_average") val voteAverage: Double = 0.0,
    @SerialName("vote_count") val voteCount: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
)
