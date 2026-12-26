package com.nuvio.app.features.downloads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.uikit.LocalUIViewController
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSURL
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerMode
import platform.UIKit.UIDocumentPickerViewController
import platform.darwin.NSObject

@OptIn(ExperimentalForeignApi::class)
@Composable
internal actual fun rememberLocalMediaFileImporter(
    onResult: (List<LocalMediaImportSource>) -> Unit,
): () -> Unit = rememberIosMediaPicker(
    documentTypes = listOf("public.movie", "public.audiovisual-content", "public.data"),
    allowsMultipleSelection = true,
) { urls ->
    urls.flatMap { collectSourcesFromUrl(it, sourceFolderUri = null) }.also(onResult)
}

@OptIn(ExperimentalForeignApi::class)
@Composable
internal actual fun rememberLocalMediaFolderImporter(
    onResult: (SelectedLocalFolder) -> Unit,
): () -> Unit = rememberIosMediaPicker(
    documentTypes = listOf("public.folder"),
    allowsMultipleSelection = false,
) { urls ->
    val url = urls.firstOrNull() ?: return@rememberIosMediaPicker
    val folderUri = url.absoluteString ?: url.path ?: return@rememberIosMediaPicker
    val displayName = url.lastPathComponent?.takeIf { it.isNotBlank() } ?: folderUri
    onResult(
        SelectedLocalFolder(
            uri = folderUri,
            displayName = displayName,
            initialSources = collectSourcesFromUrl(url, sourceFolderUri = folderUri),
        ),
    )
}

internal actual object LocalMediaFolderScanner {
    actual suspend fun scanFolder(folderUri: String): List<LocalMediaImportSource> =
        withContext(Dispatchers.Default) {
            val url = NSURL.URLWithString(folderUri) ?: NSURL.fileURLWithPath(folderUri)
            collectSourcesFromUrl(url, sourceFolderUri = folderUri)
        }

    actual fun releaseFolderPermission(folderUri: String) {
        // Security-scoped access on iOS is scoped per scan call.
    }
}

@OptIn(ExperimentalForeignApi::class)
@Composable
private fun rememberIosMediaPicker(
    documentTypes: List<String>,
    allowsMultipleSelection: Boolean,
    onUrlsPicked: (List<NSURL>) -> Unit,
): () -> Unit {
    val presenter = LocalUIViewController.current
    val scope = rememberCoroutineScope()
    val latestHandler = rememberUpdatedState(onUrlsPicked)
    val delegate = remember {
        object : NSObject(), UIDocumentPickerDelegateProtocol {
            override fun documentPicker(
                controller: UIDocumentPickerViewController,
                didPickDocumentsAtURLs: List<*>,
            ) {
                val urls = didPickDocumentsAtURLs.filterIsInstance<NSURL>()
                if (urls.isEmpty()) return
                scope.launch {
                    withContext(Dispatchers.Default) {
                        latestHandler.value(urls)
                    }
                }
            }
        }
    }
    return {
        val picker = UIDocumentPickerViewController(
            documentTypes = documentTypes,
            inMode = UIDocumentPickerMode.UIDocumentPickerModeOpen,
        )
        picker.allowsMultipleSelection = allowsMultipleSelection
        picker.delegate = delegate
        presenter.presentViewController(picker, animated = true, completion = null)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun collectSourcesFromUrl(
    url: NSURL,
    sourceFolderUri: String?,
): List<LocalMediaImportSource> {
    val accessed = url.startAccessingSecurityScopedResource()
    return try {
        val path = url.path ?: return emptyList()
        val fileManager = NSFileManager.defaultManager
        val enumerator = fileManager.enumeratorAtPath(path)
        if (enumerator != null) {
            val rootName = url.lastPathComponent.orEmpty()
            val videos = mutableListOf<Triple<String, String, String>>() // name, relativeDir, fullPath
            val subtitlesByDir = mutableMapOf<String, MutableList<Pair<String, String>>>() // relativeDir -> (name, fullPath)
            while (true) {
                val relative = enumerator.nextObject() as? String ?: break
                val name = relative.substringAfterLast('/')
                val relDir = relative.substringBeforeLast('/', missingDelimiterValue = "")
                val fullPath = "$path/$relative"
                when {
                    LocalMediaMetadataParser.isSupportedVideoFile(name) -> {
                        videos += Triple(name, relDir, fullPath)
                    }
                    LocalMediaMetadataParser.isSupportedSubtitleFile(name) -> {
                        subtitlesByDir.getOrPut(relDir) { mutableListOf() } += name to fullPath
                    }
                }
            }
            videos.map { (name, relDir, fullPath) ->
                val fileUrl = NSURL.fileURLWithPath(fullPath)
                val size = (fileManager.attributesOfItemAtPath(fullPath, null)?.get(NSFileSize) as? Number)?.toLong()
                val parentPath = listOf(rootName, relDir).filter { it.isNotBlank() }.joinToString("/")
                val subs = subtitlesByDir[relDir].orEmpty()
                    .filter { (subName, _) -> LocalMediaMetadataParser.isSidecarSubtitleMatch(name, subName) }
                    .map { (subName, subPath) ->
                        val subUrl = NSURL.fileURLWithPath(subPath)
                        StreamSubtitle(
                            url = subUrl.absoluteString ?: subPath,
                            language = LocalMediaMetadataParser.inferSubtitleLanguage(name, subName),
                            name = subName,
                        )
                    }
                LocalMediaImportSource(
                    fileName = name,
                    localFileUri = fileUrl.absoluteString ?: fullPath,
                    sizeBytes = size?.takeIf { it > 0L },
                    parentFolderPath = parentPath,
                    sourceFolderUri = sourceFolderUri,
                    sidecarSubtitles = subs,
                )
            }
        } else {
            val name = url.lastPathComponent ?: return emptyList()
            if (!LocalMediaMetadataParser.isSupportedVideoFile(name)) return emptyList()
            val size = (fileManager.attributesOfItemAtPath(path, null)?.get(NSFileSize) as? Number)?.toLong()
            val parentPath = path.substringBeforeLast('/', missingDelimiterValue = "").ifBlank { null }
            listOf(
                LocalMediaImportSource(
                    fileName = name,
                    localFileUri = url.absoluteString ?: path,
                    sizeBytes = size?.takeIf { it > 0L },
                    parentFolderPath = parentPath,
                    sourceFolderUri = sourceFolderUri,
                ),
            )
        }
    } finally {
        if (accessed) url.stopAccessingSecurityScopedResource()
    }
}
