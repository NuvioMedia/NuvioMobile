package com.nuvio.app.features.downloads

import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

@OptIn(ExperimentalForeignApi::class)
internal actual class DownloadSubtitleStorage actual constructor(localVideoUri: String) {
    private val directory = requireNotNull(NSURL(string = localVideoUri).path) + ".subtitles"

    actual fun read(fileName: String): String? =
        NSString.stringWithContentsOfFile(path(fileName), NSUTF8StringEncoding, null)

    actual fun write(fileName: String, text: String) {
        check(NSFileManager.defaultManager.createDirectoryAtPath(directory, true, null, null))
        check(NSString.create(string = text).writeToFile(path(fileName), true, NSUTF8StringEncoding, null))
    }

    actual fun localFileUri(fileName: String): String? =
        path(fileName).takeIf { NSFileManager.defaultManager.fileExistsAtPath(it) }
            ?.let { NSURL.fileURLWithPath(it).absoluteString }

    actual fun removeOrphans(keep: Set<String>) {
        NSFileManager.defaultManager.contentsOfDirectoryAtPath(directory, null)
            ?.filterIsInstance<String>()?.filter { isSubtitleFileName(it) && it !in keep }
            ?.forEach { NSFileManager.defaultManager.removeItemAtPath(path(it), null) }
    }

    actual fun remove() {
        NSFileManager.defaultManager.removeItemAtPath(directory, null)
    }

    actual fun removeExportedTrack(language: String, extension: String) = Unit

    actual fun fallbackSidecarSubtitles(): List<StreamSubtitle> = emptyList()

    private fun path(fileName: String): String {
        require(fileName.isNotBlank() && '/' !in fileName && fileName != "." && fileName != "..")
        return "$directory/$fileName"
    }
}
