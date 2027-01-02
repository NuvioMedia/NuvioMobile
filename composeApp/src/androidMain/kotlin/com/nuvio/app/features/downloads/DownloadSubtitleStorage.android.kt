package com.nuvio.app.features.downloads

import android.util.AtomicFile
import com.nuvio.app.features.streams.StreamSubtitle
import java.io.File
import java.net.URI

internal actual class DownloadSubtitleStorage actual constructor(private val localVideoUri: String) {
    private val directory = if (DownloadDocuments.isDocumentUri(localVideoUri)) {
        // Downloads saved in a picked folder keep their subtitles in app storage.
        DocumentDownloads.subtitleDirectory(
            checkNotNull(DownloadsPlatformDownloader.contextOrNull()) { "Downloads are not initialized" },
            localVideoUri,
        )
    } else {
        File(File(URI(localVideoUri)).path + ".subtitles")
    }

    actual fun read(fileName: String): String? =
        runCatching { AtomicFile(file(fileName)).readFully().decodeToString() }.getOrNull()

    actual fun write(fileName: String, text: String) {
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create subtitle directory" }
        val file = AtomicFile(file(fileName))
        val output = file.startWrite()
        try {
            output.write(text.toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
    }

    actual fun localFileUri(fileName: String): String? =
        file(fileName).takeIf { it.isFile }?.toURI()?.toString()

    actual fun removeOrphans(keep: Set<String>) {
        directory.listFiles()?.filter { it.isFile && isSubtitleFileName(it.name) && it.name !in keep }
            ?.forEach { it.delete() }
    }

    actual fun remove() {
        directory.deleteRecursively()
    }

    actual fun removeExportedTrack(language: String, extension: String) {
        if (!DownloadDocuments.isDocumentUri(localVideoUri)) return
        val context = DownloadsPlatformDownloader.contextOrNull() ?: return
        runCatching { DocumentDownloads.removeExportedTrack(context, localVideoUri, language, extension) }
    }

    actual fun fallbackSidecarSubtitles(): List<StreamSubtitle> {
        if (!DownloadDocuments.isDocumentUri(localVideoUri)) return emptyList()
        val context = DownloadsPlatformDownloader.contextOrNull() ?: return emptyList()
        return runCatching { DocumentDownloads.findBesideVideoSubtitles(context, localVideoUri) }.getOrDefault(emptyList())
    }

    private fun file(fileName: String): File {
        require(fileName.isNotBlank() && File(fileName).name == fileName && fileName != "." && fileName != "..")
        return File(directory, fileName)
    }
}
