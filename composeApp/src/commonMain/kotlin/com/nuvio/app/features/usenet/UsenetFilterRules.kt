package com.nuvio.app.features.usenet

import kotlinx.serialization.Serializable

/**
 * What one criterion keeps, hides and prefers. [required]: a release must match one of them.
 * [excluded]: a release matching one is hidden. [included]: a release matching one is kept
 * whatever the other filters say. [preferred], in order: a release matching an earlier one sorts
 * first, when [sortEnabled].
 */
@Serializable
data class UsenetFilterRules(
    val required: List<String> = emptyList(),
    val excluded: List<String> = emptyList(),
    val included: List<String> = emptyList(),
    val preferred: List<String> = emptyList(),
    val sortEnabled: Boolean = true,
) {
    val filters get() = required.isNotEmpty() || excluded.isNotEmpty()

    /** Whether the title's original language is needed to read these rules. */
    fun needsOriginal(sortActive: Boolean) = "original" in required || "original" in excluded ||
        "original" in included || (sortActive && "original" in preferred)

    private fun matches(tags: Set<String>, choice: String, language: Boolean, originalLanguage: String?) =
        if (language) tags.any { languageMatches(it, choice, originalLanguage) } else choice in tags

    internal fun includes(tags: Set<String>, language: Boolean, originalLanguage: String?) =
        included.any { matches(tags, it, language, originalLanguage) }

    /** A language filter hides a release only when every one of its languages is excluded. */
    internal fun allows(tags: Set<String>, language: Boolean, originalLanguage: String?): Boolean {
        if (required.isNotEmpty() && required.none { matches(tags, it, language, originalLanguage) }) return false
        return if (language) tags.any { tag -> excluded.none { languageMatches(tag, it, originalLanguage) } }
            else tags.none { it in excluded }
    }

    /** The position of the first preferred value the release matches; after all of them when none. */
    internal fun rank(tags: Set<String>, language: Boolean, originalLanguage: String?): Int =
        preferred.indexOfFirst { matches(tags, it, language, originalLanguage) }.let { if (it < 0) preferred.size else it }
}

/** What results can be filtered and sorted by; [choices] are a categorical criterion's values. */
enum class UsenetCriterion(val choices: List<String> = emptyList()) {
    RESOLUTION(listOf("2160p", "1440p", "1080p", "720p", "576p", "480p", "360p", "240p", "144p", "Unknown")),
    QUALITY(listOf("BluRay REMUX", "BluRay", "WEB-DL", "WEBRip", "HDRip", "HC HD-Rip", "DVD REMUX", "DVDRip", "HDTV", "CAM", "TS", "TC", "SCR", "Unknown")),
    ENCODE(listOf("AV1", "HEVC", "AVC", "VC-1", "XviD", "DivX", "MPEG-4", "Unknown")),
    VISUAL(listOf("HDR+DV", "DV Only", "HDR Only", "HDR10+", "HDR10", "DV", "HDR", "HLG", "10bit", "3D", "IMAX", "AI", "Upscaled", "SDR", "H-OU", "H-SBS", "Unknown")),
    AUDIO(listOf("Atmos", "DD+", "DD", "DTS:X", "DTS-HD MA", "DTS-HD", "DTS-ES", "DTS", "TrueHD", "PCM", "Opus", "FLAC", "AAC", "Unknown")),
    CHANNEL(listOf("1.0", "2.0", "2.1", "5.1", "6.1", "7.1", "Unknown")),
    AUDIO_LANGUAGE, SUBTITLE_LANGUAGE, INDEXER, SIZE, AGE, INDEXER_PRIORITY;

    val language get() = this == AUDIO_LANGUAGE || this == SUBTITLE_LANGUAGE

    /** Filtered by its values; size, age and indexer priority only sort. */
    val categorical get() = this != SIZE && this != AGE && this != INDEXER_PRIORITY

    internal fun tags(release: UsenetRelease): Set<String> = when (this) {
        AUDIO_LANGUAGE -> release.audioTags
        SUBTITLE_LANGUAGE -> release.subtitleTags
        INDEXER -> setOf(release.indexerId)
        RESOLUTION -> setOf(if (release.resolution > 0) "${release.resolution}p" else "Unknown")
        else -> release.filterTags[this].orEmpty().ifEmpty { setOf("Unknown") }
    }
}

/** The filters and the sort priority of [config], applied to a search's releases. */
internal class UsenetResultOrder(config: UsenetSourceConfiguration, seasonEpisodes: Map<Int, Int>?) {
    private val rules: Map<UsenetCriterion, UsenetFilterRules> =
        UsenetCriterion.entries.filter { it.categorical }.associateWith(config::rules)
    private val include = rules.filterValues { it.included.isNotEmpty() }
    private val restrictions: Map<UsenetCriterion, UsenetFilterRules> = rules.filterValues { it.filters }

    /** Kept whatever the other filters say. */
    fun includes(release: UsenetRelease) = include.any { (key, rules) ->
        rules.includes(key.tags(release), key.language, release.originalLanguage)
    }

    fun allows(release: UsenetRelease) = restrictions.all { (key, rules) ->
        rules.allows(key.tags(release), key.language, release.originalLanguage)
    }

    /** The sort priority's order; null when it has no criterion. */
    val comparator: Comparator<UsenetRelease>? = config.effectivePriority.mapNotNull { key ->
        when (key) {
            UsenetCriterion.SIZE -> numeric(config.smallestFirst) { it.episodeSize(seasonEpisodes) }
            UsenetCriterion.AGE -> numeric(config.oldestFirst) { it.publishedAt }
            UsenetCriterion.INDEXER_PRIORITY -> {
                val order = config.indexers.associate { it.id to it.priority }
                compareBy { release: UsenetRelease -> order[release.indexerId] ?: Int.MAX_VALUE }
            }
            else -> rules.getValue(key).takeIf { it.preferred.isNotEmpty() }?.let { selected ->
                compareBy { release: UsenetRelease -> selected.rank(key.tags(release), key.language, release.originalLanguage) }
            }
        }
    }.reduceOrNull { first, next -> first.then(next) }

    /** Unknown values (zero) last either way. */
    private fun numeric(ascending: Boolean, value: (UsenetRelease) -> Long): Comparator<UsenetRelease> =
        compareBy { release ->
            val n = value(release)
            when {
                n <= 0 -> Long.MAX_VALUE
                ascending -> n
                else -> -n
            }
        }
}
