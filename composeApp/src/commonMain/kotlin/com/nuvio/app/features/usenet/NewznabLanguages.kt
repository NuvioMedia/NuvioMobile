package com.nuvio.app.features.usenet

import com.nuvio.app.features.player.AvailableLanguageOptions
import com.nuvio.app.features.player.normalizeLanguageCode

/**
 * Indexer track labels, and the language words of release names, as the language codes the
 * settings offer: "Japanese" and "jpn" are ja, "Portuguese (BR)" is pt-br.
 */
internal object NewznabLanguages {
    /** The codes the settings offer, lowercase. */
    private val known: Set<String> by lazy { AvailableLanguageOptions.mapTo(mutableSetOf()) { it.code.lowercase() } }

    /** Labels that name no single language: several, two, a dub, or the title's own. */
    private val special = mapOf(
        "multi" to "multi", "multi audio" to "multi", "multi subs" to "multi",
        "dual" to "dual", "dual audio" to "dual", "dubbed" to "dubbed", "original" to "original",
        "zh-hans" to "zh-cn", "zh-hant" to "zh-tw",
    )

    /** [label]'s language code, lowercase; null when it names no language the settings offer. */
    private fun code(label: String): String? {
        val text = label.trim().lowercase().replace('_', '-')
        if (text.isEmpty()) return null
        special[text]?.let { return it }
        val code = normalizeLanguageCode(text) ?: return null
        return code.takeIf { it in known || it.substringBefore('-') in known }
    }

    private fun tag(pattern: String) = Regex("(?i)(?<![\\p{L}\\p{N}])(?:$pattern)(?![\\p{L}\\p{N}])")
    private val multiSubs = tag("multi[ ._-]*sub(?:title)?s?")
    private val audioTags = mapOf(
        "dual" to tag("dual(?:[ ._-]*(?:audio|aac2?|ac3))?"),
        "multi" to tag("multi(?:[ ._-]*audio)?"),
        "dubbed" to tag("dub(?:s|bed|bing)?"),
    )
    private val yearOrEpisode = tag("(?:19|20)[0-9]{2}|s[0-9]{1,2}(?:e[0-9]{1,3})?")
    private val resolution = tag("[0-9]{3,4}[pi]|4k")
    private val words = Regex("[\\p{L}]+")

    /**
     * The languages of [release]'s audio, or with [subtitles] its subtitles: those the indexer
     * reported, else the ones its name gives after the title; "unknown" when none is known.
     */
    fun releaseTags(release: UsenetRelease, subtitles: Boolean): Set<String> = buildSet {
        val reported = if (subtitles) release.subtitleLanguages else release.audioLanguages
        addAll(reported)
        val title = yearOrEpisode.find(release.title)?.let { release.title.substring(it.range.last + 1) } ?: release.title
        if (subtitles) {
            if (multiSubs.containsMatchIn(title)) add("multi")
        } else {
            val audioTitle = multiSubs.replace(title, " ")
            for ((code, pattern) in audioTags) if (pattern.containsMatchIn(audioTitle)) add(code)
            if (reported.isEmpty()) {
                // Short language codes in a movie's own title are often just ordinary words.
                val languageTitle = ITUNES_SOURCE_TAG.replace(audioTitle, " ")
                val start = if (title != release.title) 0 else resolution.find(languageTitle)?.range?.last ?: languageTitle.length
                for (word in words.findAll(languageTitle)) {
                    val token = word.value.lowercase()
                    if ((word.range.first >= start || token.length >= 3) && token !in audioTags && token != "original") {
                        code(token)?.let(::add)
                    }
                }
            }
        }
        if (isEmpty()) add("unknown")
    }

    /** The languages in an indexer's language or subs attributes, each a list as "Japanese, ENG". */
    fun parse(attributes: List<String>): Set<String> = buildSet {
        for (attribute in attributes) {
            for (value in attribute.split(',', ';', '/', '|')) code(value)?.let(::add)
        }
    }
}

/** Whether a track of language [actual] is [selected], Original standing for [originalLanguage] in both, exclusions included. */
internal fun languageMatches(actual: String, selected: String, originalLanguage: String?): Boolean {
    val track = if (actual == "original" && originalLanguage != null) originalLanguage else actual
    val choice = if (selected == "original" && originalLanguage != null) originalLanguage else selected
    return track.equals(choice, ignoreCase = true) || track.startsWith("$choice-", ignoreCase = true)
}
