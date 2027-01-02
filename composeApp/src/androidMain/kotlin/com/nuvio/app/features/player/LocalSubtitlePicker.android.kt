package com.nuvio.app.features.player

import android.content.Context
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioMediaDialog
import com.nuvio.app.features.autosync.SubtitleCharsetDetector
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.subtitle_load_from_device_choose_zip_message
import nuvio.composeapp.generated.resources.subtitle_load_from_device_choose_zip_title
import org.jetbrains.compose.resources.stringResource
import java.io.ByteArrayOutputStream

private data class PreparedLocalSubtitle(
    val fileName: String,
    val text: String,
    val extension: String,
)

private data class PendingArchiveSelection(
    val target: LocalSubtitleTarget,
    val generation: Long,
    val retainedUrl: String?,
    val retainedWorks: Set<String>?,
    val entries: List<PreparedLocalSubtitle>,
)

private fun isZipMagic(bytes: ByteArray): Boolean =
    bytes.size >= 4 &&
        bytes[0] == 0x50.toByte() &&
        bytes[1] == 0x4B.toByte() &&
        bytes[2] == 0x03.toByte() &&
        bytes[3] == 0x04.toByte()

private fun prepareSingleLocalSubtitle(displayName: String, bytes: ByteArray): PreparedLocalSubtitle {
    if (bytes.isEmpty()) {
        throw LocalSubtitleImportException(LocalSubtitleImportReason.Empty, "Subtitle file is empty")
    }
    // Store as UTF-8 so every renderer reads Arabic and other legacy encodings
    // (for example Windows-1256) correctly.
    val text = SubtitleCharsetDetector.decode(
        bytes,
        languageHint = guessLanguageFromSubtitleFileName(displayName).ifBlank { null },
    )
    if (text.isBlank()) {
        throw LocalSubtitleImportException(LocalSubtitleImportReason.Empty, "Subtitle file is empty")
    }
    val extension = localSubtitleFileExtension(displayName, text)
        ?: throw LocalSubtitleImportException(
            LocalSubtitleImportReason.UnsupportedFormat,
            "This file is not a subtitle (SRT, VTT, ASS, SSA or TTML)",
        )
    if (PlayerSubtitleCueParser.parse(text, "subtitle.$extension").isEmpty()) {
        throw LocalSubtitleImportException(LocalSubtitleImportReason.InvalidContent, "Invalid subtitle")
    }
    return PreparedLocalSubtitle(fileName = displayName, text = text, extension = extension)
}

private fun savePreparedLocalSubtitle(
    context: Context,
    target: LocalSubtitleTarget,
    generation: Long,
    retainedUrl: String?,
    retainedWorks: Set<String>?,
    prepared: PreparedLocalSubtitle,
): PickedLocalSubtitle {
    DeviceSubtitleCache.forProcess(context.cacheDir).removeOldCopies()
    val store = DeviceSubtitleStorage.requireStore()
    val url = store.save(
        target = target,
        text = prepared.text,
        extension = prepared.extension,
        generation = generation,
        retainedUrl = retainedUrl,
        displayName = prepared.fileName,
    )
    // Cleanup is deliberately skipped when the watch history or download snapshot is incomplete.
    retainedWorks?.let { store.prune(target.profileId, it, generation) }
    return PickedLocalSubtitle(url = url, fileName = prepared.fileName)
}

@Composable
internal actual fun rememberLocalSubtitlePicker(
    target: LocalSubtitleTarget,
    onResult: (Result<PickedLocalSubtitle>) -> Unit,
): (() -> Unit)? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestResult = rememberUpdatedState(onResult)
    val latestTarget = rememberUpdatedState(target)
    var requestedTarget by remember { mutableStateOf<LocalSubtitleTarget?>(null) }
    var requestedGeneration by remember { mutableStateOf(0L) }
    var pendingArchive by remember { mutableStateOf<PendingArchiveSelection?>(null) }

    val archiveDialog = pendingArchive
    if (archiveDialog != null) {
        if (archiveDialog.target != latestTarget.value ||
            ProfileRepository.activeProfileId != archiveDialog.target.profileId
        ) {
            pendingArchive = null
        } else {
            NuvioMediaDialog(
                onDismissRequest = { pendingArchive = null },
                title = { Text(stringResource(Res.string.subtitle_load_from_device_choose_zip_title)) },
                text = {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(Res.string.subtitle_load_from_device_choose_zip_message))
                        archiveDialog.entries.forEach { entry ->
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    val selected = archiveDialog
                                    pendingArchive = null
                                    scope.launch {
                                        val result = withContext(Dispatchers.IO) {
                                            runCatching {
                                                savePreparedLocalSubtitle(
                                                    context = context,
                                                    target = selected.target,
                                                    generation = selected.generation,
                                                    retainedUrl = selected.retainedUrl,
                                                    retainedWorks = selected.retainedWorks,
                                                    prepared = entry,
                                                )
                                            }
                                        }
                                        if (selected.target == latestTarget.value &&
                                            ProfileRepository.activeProfileId == selected.target.profileId
                                        ) {
                                            latestResult.value(result)
                                        }
                                    }
                                },
                            ) {
                                Text(entry.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { pendingArchive = null }) {
                        Text(stringResource(Res.string.action_cancel))
                    }
                },
            )
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val pickedTarget = requestedTarget
        val generation = requestedGeneration
        requestedTarget = null
        if (uri != null && pickedTarget != null && pickedTarget == latestTarget.value) scope.launch {
            val retainedUrl = pickedTarget.devicePreference()?.addonSubtitleUrl
            val history = WatchProgressRepository.uiState.value
            val recentWorks = history.entries.sortedByDescending { it.lastUpdatedEpochMs }
                .map { it.parentMetaId }.filter { it.isNotBlank() }.distinct().take(30)
            val retained = if (history.hasLoadedRemoteProgress && recentWorks.size == 30 &&
                DownloadsRepository.isLoaded && ProfileRepository.activeProfileId == pickedTarget.profileId
            ) (recentWorks + DownloadsRepository.uiState.value.items.map { it.parentMetaId } + pickedTarget.parentMetaId).toSet() else null

            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = context.contentResolver
                    val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                        ?.takeIf { it.isNotBlank() }
                        ?: uri.lastPathSegment?.substringAfterLast('/')
                        ?: "subtitle.srt"

                    val looksLikeZipByName = displayName.endsWith(".zip", ignoreCase = true)
                    if (looksLikeZipByName) {
                        val rawEntries = try {
                            val stream = resolver.openInputStream(uri)
                                ?: throw LocalSubtitleImportException(LocalSubtitleImportReason.ReadError, "Cannot open $uri")
                            stream.use(::readSeasonSubtitleZip)
                        } catch (e: LocalSubtitleImportException) {
                            throw e
                        } catch (e: IllegalArgumentException) {
                            val reason = if (e.message.orEmpty().contains("large", ignoreCase = true) ||
                                e.message.orEmpty().contains("limit", ignoreCase = true)
                            ) LocalSubtitleImportReason.TooLarge else LocalSubtitleImportReason.ReadError
                            throw LocalSubtitleImportException(reason, e.message ?: "Archive read failed")
                        }
                        val validEntries = rawEntries.mapNotNull { doc ->
                            runCatching { prepareSingleLocalSubtitle(doc.fileName, doc.bytes) }.getOrNull()
                        }
                        if (validEntries.isEmpty()) {
                            throw LocalSubtitleImportException(
                                LocalSubtitleImportReason.EmptyArchive,
                                "Archive contains no valid subtitles",
                            )
                        }
                        return@runCatching validEntries
                    }

                    val bytes = (resolver.openInputStream(uri)
                        ?: throw LocalSubtitleImportException(LocalSubtitleImportReason.ReadError, "Cannot open $uri")
                    ).use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (output.size() + count > MaxLocalSubtitleBytes) {
                                throw LocalSubtitleImportException(
                                    LocalSubtitleImportReason.TooLarge,
                                    "Subtitle file is too large",
                                )
                            }
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }

                    if (isZipMagic(bytes)) {
                        val rawEntries = try {
                            bytes.inputStream().use(::readSeasonSubtitleZip)
                        } catch (e: IllegalArgumentException) {
                            throw LocalSubtitleImportException(
                                LocalSubtitleImportReason.TooLarge,
                                e.message ?: "Archive read failed",
                            )
                        }
                        val validEntries = rawEntries.mapNotNull { doc ->
                            runCatching { prepareSingleLocalSubtitle(doc.fileName, doc.bytes) }.getOrNull()
                        }
                        if (validEntries.isEmpty()) {
                            throw LocalSubtitleImportException(
                                LocalSubtitleImportReason.EmptyArchive,
                                "Archive contains no valid subtitles",
                            )
                        }
                        return@runCatching validEntries
                    }

                    listOf(prepareSingleLocalSubtitle(displayName, bytes))
                }
            }

            if (pickedTarget != latestTarget.value || ProfileRepository.activeProfileId != pickedTarget.profileId) {
                return@launch
            }

            outcome.fold(
                onSuccess = { entries ->
                    if (entries.size == 1) {
                        val saved = withContext(Dispatchers.IO) {
                            runCatching {
                                savePreparedLocalSubtitle(
                                    context = context,
                                    target = pickedTarget,
                                    generation = generation,
                                    retainedUrl = retainedUrl,
                                    retainedWorks = retained,
                                    prepared = entries.single(),
                                )
                            }
                        }
                        if (pickedTarget == latestTarget.value && ProfileRepository.activeProfileId == pickedTarget.profileId) {
                            latestResult.value(saved)
                        }
                    } else {
                        pendingArchive = PendingArchiveSelection(
                            target = pickedTarget,
                            generation = generation,
                            retainedUrl = retainedUrl,
                            retainedWorks = retained,
                            entries = entries,
                        )
                    }
                },
                onFailure = { error ->
                    latestResult.value(Result.failure(error))
                },
            )
        }
    }
    return {
        requestedTarget = latestTarget.value
        requestedGeneration = DeviceSubtitleStorage.requireStore().generation(latestTarget.value.profileId)
        launcher.launch(arrayOf("*/*"))
    }
}
