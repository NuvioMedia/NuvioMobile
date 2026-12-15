package com.nuvio.app.features.tmdb

import com.nuvio.app.features.details.MetaVideo
import kotlin.math.abs

internal fun buildCumulativeSeasonOffsets(videos: List<MetaVideo>): Map<Int, Int> {
    val seasonCounts = videos
        .mapNotNull { it.season?.takeIf { s -> s >= 1 } }
        .groupingBy { it }
        .eachCount()
    if (seasonCounts.isEmpty()) return emptyMap()

    val maxSeason = seasonCounts.keys.max()
    val offsets = HashMap<Int, Int>()
    var cumulative = 0
    for (season in 1..maxSeason) {
        if (season >= 2) {
            offsets[season] = cumulative
        }
        cumulative += seasonCounts[season] ?: 0
    }
    return offsets
}

internal fun resolveCumulativeTmdbEpisodeThumbnail(
    video: MetaVideo,
    seasonOffsets: Map<Int, Int>,
    episodeMap: Map<Pair<Int, Int>, TmdbEpisodeEnrichment>,
): String? {
    val season = video.season ?: return null
    val episode = video.episode ?: return null
    if (season < 2 || episode < 1) return null

    val offset = seasonOffsets[season] ?: return null
    if (offset <= 0) return null

    val candidate = episodeMap[1 to (offset + episode)] ?: return null
    val thumbnail = candidate.thumbnail?.trim()?.takeIf { it.isNotEmpty() } ?: return null

    val videoDays = parseIsoDateEpochDays(video.released) ?: return null
    val tmdbDays = parseIsoDateEpochDays(candidate.airDate) ?: return null
    if (abs(videoDays - tmdbDays) > 1L) return null

    return thumbnail
}

internal fun parseIsoDateEpochDays(raw: String?): Long? {
    val text = raw?.trim()?.takeIf { it.length >= 10 } ?: return null
    if (text[4] != '-' || text[7] != '-') return null
    val year = text.substring(0, 4).toIntOrNull() ?: return null
    val month = text.substring(5, 7).toIntOrNull() ?: return null
    val day = text.substring(8, 10).toIntOrNull() ?: return null
    if (month !in 1..12) return null
    val maxDay = daysInMonth(year, month)
    if (day !in 1..maxDay) return null
    return daysFromCivil(year, month, day)
}

private fun daysInMonth(year: Int, month: Int): Int = when (month) {
    1, 3, 5, 7, 8, 10, 12 -> 31
    4, 6, 9, 11 -> 30
    2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
    else -> 0
}

private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
    val y = year - if (month <= 2) 1 else 0
    val era = if (y >= 0) y / 400 else (y - 399) / 400
    val yoe = y - era * 400
    val doy = (153 * (month + if (month > 2) -3 else 9) + 2) / 5 + day - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return era * 146097L + doe - 719468L
}
