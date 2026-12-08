package com.nuvio.app.features.downloads

/**
 * Looks inside the user's offline downloads folder for files written by an external
 * download manager. Only names the app can recognise are returned, keyed by the
 * expected name that produced the match.
 */
internal expect object DownloadsFolderScanner {
    suspend fun findMatchingFiles(
        folderUri: String,
        expectedNames: List<String>,
    ): Map<String, String>
}

/**
 * External managers rename files more aggressively than the built-in engine, so the
 * comparison ignores extensions, casing, and trailing " (1)" style duplicates.
 */
internal fun downloadFileNameMatches(candidate: String, expected: String): Boolean {
    val candidateName = normalizeDownloadFileName(candidate)
    val expectedName = normalizeDownloadFileName(expected)
    if (candidateName.isBlank() || expectedName.isBlank()) return false
    if (candidateName == expectedName) return true
    return candidateName.startsWith("$expectedName ") ||
        candidateName.startsWith("$expectedName(") ||
        candidateName.startsWith("${expectedName}_") ||
        expectedName.startsWith("$candidateName ") ||
        expectedName.startsWith("$candidateName(") ||
        expectedName.startsWith("${candidateName}_")
}

private fun normalizeDownloadFileName(raw: String): String {
    val trimmed = raw.trim()
    return trimmed
        .replace(Regex("\\.[A-Za-z0-9]{2,5}$"), "")
        .lowercase()
        .replace(Regex("[._]+"), " ")
        .replace(Regex("\\s*\\([1-9]\\)\\s*$"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
}
