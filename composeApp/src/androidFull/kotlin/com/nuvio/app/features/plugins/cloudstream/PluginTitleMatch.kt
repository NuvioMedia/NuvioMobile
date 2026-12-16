package com.nuvio.app.features.plugins.cloudstream

private val PART_NUMBER = Regex("\\b(?:part|parte)\\s*(\\d+)\\b")

internal fun calculateSimilarity(s1: String, s2: String): Double {
    val a = s1.lowercase().trim()
    val b = s2.lowercase().trim()
    if (a == b) return 1.0
    if (a.isEmpty() || b.isEmpty()) return 0.0

    val aNorm = normalizeTitleForMatch(a)
    val bNorm = normalizeTitleForMatch(b)
    // A title that is only a number, like "1917", normalizes to nothing.
    if (aNorm.isEmpty() || bNorm.isEmpty()) return 0.0
    if (differentPartNumbers(a, b)) return 0.0
    if (aNorm == bNorm) return 0.95

    if (aNorm.contains(bNorm) || bNorm.contains(aNorm)) {
        // Length-ratio-weighted containment. Prevents "Boys" âŠ‚ "Fantasy Boys" or
        // "Invincible" âŠ‚ "The Boys: DiÃ¡bolico Latino" from scoring 0.85, since those
        // are different works. Only treat as strong match when the strings are
        // close in length (trivial punctuation/articles diff).
        val shortLen = minOf(aNorm.length, bNorm.length).toDouble()
        val longLen = maxOf(aNorm.length, bNorm.length).toDouble()
        val ratio = shortLen / longLen
        if (ratio >= 0.8) return 0.85
        // else fall through to Levenshtein, which naturally scores lower for
        // significant length mismatches.
    }

    val distance = levenshteinDistance(aNorm, bNorm)
    val maxLen = maxOf(aNorm.length, bNorm.length)
    return 1.0 - (distance.toDouble() / maxLen)
}

/**
 * Sites often list a release as the title plus quality and language tags, which scores low on edit
 * distance. The whole title appearing word for word is real evidence; a similar-looking title is not.
 */
internal fun titleContainedWholeWords(s1: String, s2: String): Boolean {
    val a = normalizeTitleForMatch(s1.lowercase().trim())
    val b = normalizeTitleForMatch(s2.lowercase().trim())
    if (a.isEmpty() || b.isEmpty()) return false
    return " $a ".contains(" $b ") || " $b ".contains(" $a ")
}

private fun differentPartNumbers(a: String, b: String): Boolean {
    val partA = PART_NUMBER.find(a)?.groupValues?.get(1) ?: return false
    val partB = PART_NUMBER.find(b)?.groupValues?.get(1) ?: return false
    return partA != partB
}

/**
 * Strip noise that provider titles commonly add: release year, season/part
 * markers, language/dub tags. Lets "Invincible S4 Castellano" normalize to
 * "Invincible" so it matches the TMDB primary title cleanly.
 */
private val ARABIC_NOISE_WORDS = Regex(
    "(?<!\\p{L})(?:مشاهدة|فيلم|مسلسل|انمي|أنمي|مترجم|مترجمة|مدبلج|مدبلجة|اون\\s+لاين|اونلاين|كامل|كاملة|تحميل)(?!\\p{L})"
)
private val VIDEO_QUALITY_TAGS = Regex(
    "\\b(?:fhd|uhd|hd|4k|2160p|1080p|720p|480p)\\b"
)
private val EPISODE_MARKER = Regex(
    "(?<!\\p{L})(?:الحلقة|حلقة|الحلقه|حلقه)(?!\\p{L})\\s*\\d+|\\b(?:episode|ep)\\.?\\s*\\d+\\b|\\bs\\d{1,2}\\s*e\\d{1,3}\\b",
    RegexOption.IGNORE_CASE,
)

internal fun hasEpisodeMarker(title: String): Boolean = EPISODE_MARKER.containsMatchIn(title)

private val SEASON_MARKER = Regex(
    "\\b(?:\\d+(?:st|nd|rd|th)\\s+season|season\\s+\\d+|part\\s+\\d+)\\b|(?<!\\p{L})(?:الموسم|الجزء)(?!\\p{L})",
    RegexOption.IGNORE_CASE,
)

internal fun hasSeasonMarker(title: String): Boolean = SEASON_MARKER.containsMatchIn(title)

private val SEASON_NUMBER_EN = Regex(
    "\\bseason\\s*(\\d+)\\b|\\b(\\d+)(?:st|nd|rd|th)\\s+season\\b",
    RegexOption.IGNORE_CASE,
)
private val SEASON_NUMBER_AR = Regex(
    "(?<!\\p{L})(?:الموسم|الجزء)\\s*(?:ال)?(\\d+|اول|أول|اولى|أولى|ثاني|ثانية|ثالث|ثالثة|رابع|رابعة|خامس|خامسة|سادس|سادسة|سابع|سابعة|ثامن|ثامنة|تاسع|تاسعة|عاشر|عاشرة)(?!\\p{L})"
)

internal fun extractSeasonNumber(title: String): Int? {
    SEASON_NUMBER_EN.find(title)?.let { m ->
        return (m.groupValues[1].ifEmpty { m.groupValues[2] }).toIntOrNull()
    }
    SEASON_NUMBER_AR.find(title)?.let { m ->
        return when (val v = m.groupValues[1]) {
            "أول", "اول", "أولى", "اولى" -> 1
            "ثاني", "ثانية" -> 2
            "ثالث", "ثالثة" -> 3
            "رابع", "رابعة" -> 4
            "خامس", "خامسة" -> 5
            "سادس", "سادسة" -> 6
            "سابع", "سابعة" -> 7
            "ثامن", "ثامنة" -> 8
            "تاسع", "تاسعة" -> 9
            "عاشر", "عاشرة" -> 10
            else -> v.toIntOrNull()
        }
    }
    return null
}

private val ANIME_RESULT_WRAPPER_WORDS = Regex("(?<!\\p{L})(?:جميع|حلقات)(?!\\p{L})")

internal fun stripAnimeResultWrapperWords(title: String): String = title
    .replace(ANIME_RESULT_WRAPPER_WORDS, " ")
    .replace(Regex("\\s+"), " ")
    .trim()

internal fun stripSeasonMarkersForAnime(title: String): String = title
    .replace(SEASON_NUMBER_EN, " ")
    .replace(SEASON_NUMBER_AR, " ")
    .replace(Regex("\\b(?:temporada|season)\\s*\\d+\\b", RegexOption.IGNORE_CASE), " ")
    .replace(Regex("\\b[st]\\d{1,2}\\b", RegexOption.IGNORE_CASE), " ")
    .replace(Regex("\\s+"), " ")
    .trim()

private fun normalizeTitleForMatch(lowered: String): String {
    return lowered
        .replace(Regex("\\(\\d{4}\\)"), " ")
        .replace(Regex("\\b\\d{4}\\b"), " ") // bare year
        .replace(Regex("\\b(temporada|season)\\s*\\d+\\b"), " ")
        .replace(Regex("\\b[st]\\d{1,2}\\b"), " ") // s1, t2, s04
        .replace(Regex("\\b(part|parte)\\s*\\d+\\b"), " ")
        .replace(Regex("\\b(latino|castellano|subtitulado|sub\\s*espa(\u00f1|n)ol|espa(\u00f1|n)ol|dual|vose|vostfr|subbed|dubbed)\\b"), " ")
        .replace(ARABIC_NOISE_WORDS, " ")
        .replace(VIDEO_QUALITY_TAGS, " ")
        .replace(Regex("[:\\-\u2013\u2014]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
}

private fun levenshteinDistance(s1: String, s2: String): Int {
    val m = s1.length
    val n = s2.length
    val dp = Array(m + 1) { IntArray(n + 1) }

    for (i in 0..m) dp[i][0] = i
    for (j in 0..n) dp[0][j] = j

    for (i in 1..m) {
        for (j in 1..n) {
            val cost = if (s1[i - 1] == s2[j - 1]) 0 else 1
            dp[i][j] = minOf(
                dp[i - 1][j] + 1,
                dp[i][j - 1] + 1,
                dp[i - 1][j - 1] + cost
            )
        }
    }
    return dp[m][n]
}

