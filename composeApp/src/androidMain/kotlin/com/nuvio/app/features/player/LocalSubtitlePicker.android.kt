package com.nuvio.app.features.player

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.nuvio.app.features.autosync.SubtitleCharsetDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream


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
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = context.contentResolver
                    val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                        ?.takeIf { it.isNotBlank() }
                        ?: uri.lastPathSegment?.substringAfterLast('/')
                        ?: "subtitle.srt"
                    val bytes = requireNotNull(resolver.openInputStream(uri)) { "Cannot open $uri" }.use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            require(output.size() + count <= MaxLocalSubtitleBytes) { "Subtitle file is too large" }
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                    require(bytes.isNotEmpty()) { "Subtitle file is empty" }
                    // Store as UTF-8 so every renderer reads Arabic and other legacy encodings
                    // (for example Windows-1256) correctly.
                    val text = SubtitleCharsetDetector.decode(
                        bytes,
                        languageHint = guessLanguageFromSubtitleFileName(displayName).ifBlank { null },
                    )
                    require(text.isNotBlank()) { "Subtitle file is empty" }
                    val extension = requireNotNull(localSubtitleFileExtension(displayName, text)) {
                        "This file is not a subtitle (SRT, VTT, ASS, SSA or TTML)"
                    }
                    require(PlayerSubtitleCueParser.parse(text, "subtitle.$extension").isNotEmpty()) { "Invalid subtitle" }
                    DeviceSubtitleCache.forProcess(context.cacheDir).removeOldCopies()
                    val store = DeviceSubtitleStorage.requireStore()
                    val url = store.save(pickedTarget, text, extension, generation, retainedUrl, displayName)
                    // Cleanup is deliberately skipped when the watch history or download snapshot is incomplete.
                    retained?.let { store.prune(pickedTarget.profileId, it, generation) }
                    PickedLocalSubtitle(url = url, fileName = displayName)
                }
            }
            if (pickedTarget == latestTarget.value && ProfileRepository.activeProfileId == pickedTarget.profileId) {
                latestResult.value(result)
            }
        }
    }
    return {
        requestedTarget = latestTarget.value
        requestedGeneration = DeviceSubtitleStorage.requireStore().generation(latestTarget.value.profileId)
        launcher.launch(arrayOf("*/*"))
    }
}
