package com.nuvio.app.features.downloads

internal actual object DownloadsFolderScanner {
    actual suspend fun findMatchingFiles(
        folderUri: String,
        expectedNames: List<String>,
    ): Map<String, String> = emptyMap()
}
