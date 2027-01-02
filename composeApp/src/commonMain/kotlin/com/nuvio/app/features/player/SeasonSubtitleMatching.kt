package com.nuvio.app.features.player

/** Match only explicit, single-episode numbering within the user-selected work and season. */
internal data class SeasonSubtitleMatch(
    val index: Int,
    val fileName: String,
    val episode: Int?,
    val rejection: SeasonSubtitleRejection? = null,
)

internal enum class SeasonSubtitleRejection {
    UnsupportedFormat, MissingOrAmbiguousNumber, WrongSeason, UnknownEpisode, DuplicateEpisode,
}

private val seasonEpisodePattern = Regex("""(?i)(?<![a-z0-9])s(\d{1,3})[ ._-]*e(\d{1,4})(?![a-z0-9])""")
private val crossEpisodePattern = Regex("""(?i)(?<![a-z0-9])(\d{1,3})x(\d{1,4})(?![a-z0-9])""")
private val multiEpisodeTail = Regex("""(?i)^(?:[ ._]*e\d{1,4}(?![a-z0-9])|[ ._]*[-+&][ ._]*(?:e)?\d{1,4}(?![a-z0-9]))""")

internal fun matchSeasonSubtitleFiles(
    names: List<String>,
    season: Int,
    knownEpisodes: Set<Int>,
): List<SeasonSubtitleMatch> {
    require(season >= 0)
    val matches = names.mapIndexed { index, path ->
        val name = path.substringAfterLast('/').substringAfterLast('\\')
        fun reject(reason: SeasonSubtitleRejection) = SeasonSubtitleMatch(index, name, null, reason)
        val extension = name.substringAfterLast('.', "").lowercase()
        if (extension !in LocalSubtitleExtensions && extension != "txt") {
            return@mapIndexed reject(SeasonSubtitleRejection.UnsupportedFormat)
        }
        val stem = name.substringBeforeLast('.')
        val numbers = (seasonEpisodePattern.findAll(stem) + crossEpisodePattern.findAll(stem)).toList()
        val number = numbers.singleOrNull() ?: return@mapIndexed reject(SeasonSubtitleRejection.MissingOrAmbiguousNumber)
        if (multiEpisodeTail.containsMatchIn(stem.substring(number.range.last + 1))) {
            return@mapIndexed reject(SeasonSubtitleRejection.MissingOrAmbiguousNumber)
        }
        val parsedSeason = number.groupValues[1].toInt()
        val episode = number.groupValues[2].toInt()
        if (parsedSeason != season) return@mapIndexed reject(SeasonSubtitleRejection.WrongSeason)
        if (episode !in knownEpisodes) return@mapIndexed reject(SeasonSubtitleRejection.UnknownEpisode)
        SeasonSubtitleMatch(index, name, episode)
    }
    // Never choose between release variants or languages just because one appears first.
    val duplicates = matches.mapNotNull { it.episode }.groupingBy { it }.eachCount()
    return matches.map {
        if (it.episode != null && duplicates[it.episode] != 1) {
            it.copy(episode = null, rejection = SeasonSubtitleRejection.DuplicateEpisode)
        } else it
    }
}
