package com.nuvio.app.features.downloads

import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.preferredSubtitleTargetsForSettings
import com.nuvio.app.features.player.SubtitleRequestExtras
import com.nuvio.app.features.player.addonSubtitleRequests
import com.nuvio.app.features.streams.StreamItem
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

object DownloadsRepository {
    private val _uiState = MutableStateFlow(DownloadsUiState())
    val uiState: StateFlow<DownloadsUiState> = _uiState.asStateFlow()

    private val _hasUnseenCompleted = MutableStateFlow(false)
    val hasUnseenCompleted: StateFlow<Boolean> = _hasUnseenCompleted.asStateFlow()

    private val stateLock = SynchronizedObject()
    private val activeHandles = mutableMapOf<String, DownloadsTaskHandle>()
    private var hasLoaded = false
    private var nextDownloadOrdinal = 0L
    private var lastProgressPersistAtEpochMs = 0L
    private const val PROGRESS_PERSIST_INTERVAL_MS = 15_000L

    internal val isLoaded: Boolean
        get() = synchronized(stateLock) { hasLoaded }

    fun ensureLoaded() {
        val shouldLoad = synchronized(stateLock) {
            if (hasLoaded) false else {
                hasLoaded = true
                true
            }
        }
        if (!shouldLoad) return
        loadFromDisk()
        SeasonDownloadQueue.ensureStarted()
    }

    fun onProfileChanged() {
        val previousHandles = synchronized(stateLock) {
            val copy = activeHandles.values.toList()
            activeHandles.clear()
            copy
        }
        previousHandles.forEach(DownloadsTaskHandle::detach)
        loadFromDisk()
    }

    fun markCompletedSeen() {
        _hasUnseenCompleted.value = false
    }

    /** Called on Main before a confirmed profile slot is reused. Other profiles' transfers keep running. */
    internal fun detachDeletedDownloads(stored: List<DownloadItem>, active: Boolean): List<DownloadItem> {
        val owned = if (active && hasLoaded) {
            (_uiState.value.items + stored).distinctBy { it.id }
        } else {
            stored
        }
        if (active) {
            hasLoaded = false
            _hasUnseenCompleted.value = false
            _uiState.value = DownloadsUiState()
        }
        owned.forEach { synchronized(stateLock) { activeHandles.remove(it.id) }?.cancel() }
        return owned
    }

    fun clearLocalState() {
        val handles = synchronized(stateLock) {
            val copy = activeHandles.values.toList()
            activeHandles.clear()
            deleting.clear()
            hasLoaded = false
            lastProgressPersistAtEpochMs = 0L
            _hasUnseenCompleted.value = false
            _uiState.value = DownloadsUiState()
            copy
        }
        handles.forEach(DownloadsTaskHandle::cancel)
        notifyLiveStatusPlatform()
    }

    fun findPlayableDownloadByVideoId(videoId: String?): DownloadItem? {
        ensureLoaded()
        val normalizedVideoId = videoId?.trim().orEmpty()
        if (normalizedVideoId.isBlank()) return null
        return _uiState.value.items.firstOrNull { item ->
            item.videoId == normalizedVideoId && item.hasPlayableLocalFile()
        }
    }

    fun findPlayableDownload(
        parentMetaId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
        videoId: String? = null,
    ): DownloadItem? {
        ensureLoaded()
        val items = _uiState.value.items
        val normalizedParentMetaId = parentMetaId.trim()

        findPlayableDownloadByVideoId(videoId)?.let { return it }

        return if (seasonNumber != null && episodeNumber != null) {
            items.firstOrNull { item ->
                item.parentMetaId == normalizedParentMetaId &&
                    item.seasonNumber == seasonNumber &&
                    item.episodeNumber == episodeNumber &&
                    item.hasPlayableLocalFile()
            }
        } else {
            items.firstOrNull { item ->
                item.parentMetaId == normalizedParentMetaId &&
                    item.seasonNumber == null &&
                    item.episodeNumber == null &&
                    item.hasPlayableLocalFile()
            }
        }
    }

    /** The download for an episode or movie in any state, if one exists. */
    fun findDownload(parentMetaId: String, seasonNumber: Int?, episodeNumber: Int?): DownloadItem? {
        ensureLoaded()
        val key = buildLogicalKey(parentMetaId, seasonNumber, episodeNumber)
        return _uiState.value.items.firstOrNull { it.logicalContentKey == key }
    }

    fun playableLocalFileUri(item: DownloadItem): String? {
        ensureLoaded()
        if (item.status != DownloadStatus.Completed) return null
        val resolvedUri = DownloadsPlatformDownloader.resolveLocalFileUri(
            localFileUri = item.localFileUri,
            destinationFileName = item.fileName,
        ) ?: return null

        if (resolvedUri != item.localFileUri) {
            mutateItem(item.id) { current ->
                if (current.fileName == item.fileName) {
                    current.copy(
                        localFileUri = resolvedUri,
                        updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                    )
                } else {
                    current
                }
            }
        }

        return resolvedUri
    }

    fun enqueueFromStream(
        contentType: String,
        videoId: String,
        parentMetaId: String,
        parentMetaType: String,
        title: String,
        logo: String?,
        poster: String?,
        background: String?,
        seasonNumber: Int?,
        episodeNumber: Int?,
        episodeTitle: String?,
        episodeThumbnail: String?,
        stream: StreamItem,
    ): DownloadEnqueueResult {
        ensureLoaded()

        val sourceUrl = stream.playableDirectUrl
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: return DownloadEnqueueResult.MissingUrl

        // A ClearKey file would be stored encrypted, with no keys to play it back.
        if (!sourceUrl.isSupportedDownloadUrl() || stream.behaviorHints.clearKeys != null) {
            return DownloadEnqueueResult.UnsupportedFormat
        }

        val preferences = DownloadPreferences.current()
        PlayerSettingsRepository.ensureLoaded()
        val subtitleExtras = SubtitleRequestExtras.from(stream.behaviorHints, sourceUrl)
        val preferredTargets = preferredSubtitleTargetsForSettings(PlayerSettingsRepository.uiState.value).take(2)
        val subtitlePolicy = DownloadSubtitlePolicy(
            languages = if (preferences.allSubtitleLanguages) null else preferredTargets,
            videoFileName = subtitleExtras?.filename,
            videoHash = subtitleExtras?.videoHash,
            preferredLanguages = preferredTargets,
        )
        val now = DownloadsClock.nowEpochMs()
        val logicalKey = buildLogicalKey(
            parentMetaId = parentMetaId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )

        // "Pause all" holds this profile: the download is added paused and starts with "resume all".
        val held = SeasonDownloadQueue.holdsNewDownloads()
        val downloadId = nextDownloadId(now)
        val fileName = buildFileName(
            title = title,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle,
            fallbackTitle = stream.streamLabel,
            sourceUrl = sourceUrl,
            sourceFileName = stream.behaviorHints.filename,
            downloadId = downloadId,
        )

        val item = DownloadItem(
            id = downloadId,
            contentType = contentType,
            parentMetaId = parentMetaId,
            parentMetaType = parentMetaType,
            videoId = videoId,
            title = title,
            logo = logo,
            poster = poster,
            background = background,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle,
            episodeThumbnail = episodeThumbnail,
            streamTitle = stream.streamLabel,
            streamSubtitle = stream.streamSubtitle,
            providerName = stream.addonName,
            providerAddonId = stream.addonId,
            sourceUrl = sourceUrl,
            sourceHeaders = sanitizeRequestHeaders(stream.behaviorHints.proxyHeaders?.request),
            sourceResponseHeaders = sanitizeResponseHeaders(stream.behaviorHints.proxyHeaders?.response),
            subtitleRequests = addonSubtitleRequests(
                type = contentType,
                videoId = videoId,
                extras = subtitleExtras,
            ),
            sourceSubtitles = stream.externalSubtitles,
            localFileUri = null,
            fileName = fileName,
            status = if (held) DownloadStatus.Paused else DownloadStatus.Downloading,
            downloadedBytes = 0L,
            totalBytes = null,
            errorMessage = null,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            targetFolderUri = preferences.folderUri,
            wifiOnly = preferences.wifiOnly,
            subtitlePolicy = subtitlePolicy,
            profileId = com.nuvio.app.features.profiles.ProfileRepository.activeProfileId,
        )

        val (existing, existingHandle) = synchronized(stateLock) {
            val currentItems = _uiState.value.items.toMutableList()
            val found = currentItems.firstOrNull { it.logicalContentKey == logicalKey }
            val handle = found?.let { activeHandles.remove(it.id) }
            if (found != null) {
                currentItems.removeAll { it.id == found.id }
            }
            currentItems.add(0, item)
            publishLocked(currentItems)
            found to handle
        }
        val replacedExisting = existing != null
        if (existing != null) {
            existingHandle?.cancel()
            DownloadsPlatformDownloader.removeFile(playableLocalFileUri(existing) ?: existing.localFileUri)
            DownloadsPlatformDownloader.removePartialFile(existing.fileName)
        }
        notifyLiveStatusPlatform()
        persist()
        if (held) {
            SeasonDownloadQueue.holdUntilResumeAll(item.id)
            return DownloadEnqueueResult.Held
        }
        startDownload(item)

        return if (replacedExisting) {
            DownloadEnqueueResult.Replaced
        } else {
            DownloadEnqueueResult.Started
        }
    }

    fun pauseDownload(downloadId: String) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        if (item.status != DownloadStatus.Downloading) return

        synchronized(stateLock) { activeHandles.remove(downloadId) }?.cancel()
        mutateItem(downloadId) { current ->
            current.copy(
                status = DownloadStatus.Paused,
                updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                errorMessage = null,
            )
        }
    }

    fun pauseActiveDownloads() {
        ensureLoaded()
        _uiState.value.items
            .filter { it.status == DownloadStatus.Downloading }
            .map { it.id }
            .forEach(::pauseDownload)
    }

    fun resumePausedDownloads() {
        ensureLoaded()
        _uiState.value.items
            .filter { it.status == DownloadStatus.Paused }
            .map { it.id }
            .forEach { resumeDownload(it) }
    }

    /**
     * Continues a paused or failed download from its partial file. A paused season-queue episode
     * resumed while another queue episode downloads waits for its turn instead (see
     * [SeasonDownloadQueue.holdResume]); the queue itself passes [fromQueue] when that turn comes.
     */
    fun resumeDownload(downloadId: String, fromQueue: Boolean = false) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        val isDeleting = synchronized(stateLock) { downloadId in deleting }
        if (isDeleting || (item.status != DownloadStatus.Paused && item.status != DownloadStatus.Failed)) return
        if (!fromQueue && item.status == DownloadStatus.Paused && SeasonDownloadQueue.holdResume(downloadId)) return
        // Resumed on its own, even during "pause all": a later pause of it is the user's own.
        if (!fromQueue) SeasonDownloadQueue.releaseFromPauseAll(downloadId)

        val reset = item.copy(
            status = DownloadStatus.Downloading,
            errorMessage = null,
            localFileUri = null,
            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
        )

        replaceItem(reset)
        persist()
        startDownload(reset)
    }

    fun retryDownload(downloadId: String) {
        resumeDownload(downloadId)
    }

    internal fun reattachBackgroundDownload(downloadId: String) {
        if (!hasLoaded) return
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        synchronized(stateLock) { activeHandles.remove(downloadId) }?.cancel()
        val restored = DownloadsPlatformDownloader.restoreItem(item)
        replaceItem(restored)
        persist()
        if (restored.status == DownloadStatus.Downloading) startDownload(restored)
    }

    private val deleting = mutableSetOf<String>()

    internal fun deleteSelected(items: List<DownloadItem>, pending: Set<String> = emptySet()) {
        val profile = com.nuvio.app.features.profiles.ProfileRepository.activeProfileId
        val targets = synchronized(stateLock) {
            items.distinctBy { it.id }.filter { deleting.add(it.id) }
        }
        SeasonDownloadQueue.launch {
            try {
                SeasonDownloadQueue.removePending(profile, pending)
                var failed = 0
                for (target in targets) {
                    if (profile != com.nuvio.app.features.profiles.ProfileRepository.activeProfileId) break
                    val item = uiState.value.items.firstOrNull { it.id == target.id && it.fileName == target.fileName }
                        ?: continue
                    pauseDownload(item.id)
                    val deleted = try {
                        DownloadsPlatformDownloader.deleteOwned(item)
                    } catch (cancel: kotlinx.coroutines.CancellationException) {
                        throw cancel
                    } catch (_: Exception) { false }
                    if (profile != com.nuvio.app.features.profiles.ProfileRepository.activeProfileId) break
                    if (deleted) {
                        synchronized(stateLock) {
                            publishLocked(_uiState.value.items.filterNot { it.id == item.id && it.fileName == item.fileName })
                        }
                        notifyLiveStatusPlatform()
                        persist()
                    } else failed++
                }
                if (failed > 0) com.nuvio.app.core.ui.NuvioToastController.show(getString(Res.string.plus_delete_failed, failed))
            } finally {
                synchronized(stateLock) { deleting.removeAll(targets.map { it.id }.toSet()) }
            }
        }
    }

    fun cancelDownload(downloadId: String) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return

        synchronized(stateLock) { activeHandles.remove(downloadId) }?.cancel()
        DownloadsPlatformDownloader.removeFile(playableLocalFileUri(item) ?: item.localFileUri)
        DownloadsPlatformDownloader.removePartialFile(item.fileName)

        publish(_uiState.value.items.filterNot { it.id == downloadId })
        persist()
    }

    private fun loadFromDisk() {
        _hasUnseenCompleted.value = false
        hasLoaded = true
        val payload = DownloadsStorage.loadPayload().orEmpty().trim()
        if (payload.isEmpty()) {
            _uiState.value = DownloadsUiState()
            notifyLiveStatusPlatform()
            return
        }

        var shouldPersistNormalized = false
        val normalized = DownloadsCodec.decodeItems(payload)
            .map { item ->
                val statusNormalized = DownloadsPlatformDownloader.restoreItem(item)

                val localUriNormalized = normalizeCompletedLocalFileUri(statusNormalized)
                if (localUriNormalized != item) {
                    shouldPersistNormalized = true
                }
                localUriNormalized
            }

        _uiState.value = DownloadsUiState(normalized)
        notifyLiveStatusPlatform()
        if (shouldPersistNormalized) {
            persist()
        }
        normalized.filter { it.status == DownloadStatus.Downloading && it.id !in activeHandles }
            .forEach(::startDownload)
    }

    private fun startDownload(item: DownloadItem) {
        val request = DownloadPlatformRequest(item)

        val handle = DownloadsPlatformDownloader.start(
            request = request,
            onProgress = { downloadedBytes, totalBytes ->
                val now = DownloadsClock.nowEpochMs()
                val shouldPersist = synchronized(stateLock) {
                    if (now - lastProgressPersistAtEpochMs >= PROGRESS_PERSIST_INTERVAL_MS) {
                        lastProgressPersistAtEpochMs = now
                        true
                    } else {
                        false
                    }
                }
                mutateItem(item.id, persistNow = shouldPersist) { current ->
                    current.withTransferProgress(downloadedBytes, totalBytes, now)
                }
            },
            onSuccess = { localFileUri, totalBytes ->
                synchronized(stateLock) { activeHandles.remove(item.id) }
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) return@mutateItem current
                    current.copy(
                        status = DownloadStatus.Completed,
                        localFileUri = localFileUri,
                        downloadedBytes = if (totalBytes != null && totalBytes > 0L) {
                            totalBytes
                        } else {
                            current.downloadedBytes
                        },
                        totalBytes = totalBytes?.takeIf { it > 0L } ?: current.totalBytes,
                        errorMessage = null,
                        updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                    )
                }
            },
            onFailure = { message ->
                synchronized(stateLock) { activeHandles.remove(item.id) }
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) {
                        current
                    } else {
                        current.copy(
                            status = DownloadStatus.Failed,
                            errorMessage = message.ifBlank { runBlocking { getString(Res.string.download_failed) } },
                            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                        )
                    }
                }
            },
            onPaused = {
                synchronized(stateLock) { activeHandles.remove(item.id) }
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) return@mutateItem current
                    current.copy(status = DownloadStatus.Paused, errorMessage = null)
                }
            },
        )

        synchronized(stateLock) { activeHandles[item.id] = handle }
    }

    private fun mutateItem(
        downloadId: String,
        persistNow: Boolean = true,
        transform: (DownloadItem) -> DownloadItem,
    ) {
        val changed = synchronized(stateLock) {
            var mutated = false
            val next = _uiState.value.items.map { item ->
                if (item.id == downloadId) {
                    transform(item).also { if (it != item) mutated = true }
                } else {
                    item
                }
            }
            if (mutated) {
                publishLocked(next)
            }
            mutated
        }

        if (changed) {
            notifyLiveStatusPlatform()
            if (persistNow) persist()
        }
    }

    private fun replaceItem(item: DownloadItem) {
        synchronized(stateLock) {
            publishLocked(_uiState.value.items.map { existing ->
                if (existing.id == item.id) item else existing
            })
        }
        notifyLiveStatusPlatform()
    }

    private fun publish(items: List<DownloadItem>) {
        synchronized(stateLock) {
            publishLocked(items)
        }
        notifyLiveStatusPlatform()
    }

    private fun publishLocked(items: List<DownloadItem>) {
        val previousStatuses = _uiState.value.items.associate { it.id to it.status }
        if (items.any { it.status == DownloadStatus.Completed && previousStatuses[it.id].let { status -> status != null && status != DownloadStatus.Completed } }) {
            _hasUnseenCompleted.value = true
        }
        _uiState.value = DownloadsUiState(
            items = items,
        )
    }

    private fun notifyLiveStatusPlatform() {
        runCatching {
            DownloadsLiveStatusPlatform.onItemsChanged(_uiState.value.items)
        }
    }

    private fun persist() {
        DownloadsStorage.savePayload(
            DownloadsCodec.encodeItems(_uiState.value.items),
        )
    }

    private fun nextDownloadId(nowEpochMs: Long): String = synchronized(stateLock) {
        nextDownloadOrdinal += 1L
        buildString {
            append(nowEpochMs.toString(36))
            append('_')
            append(nextDownloadOrdinal.toString(36))
        }
    }

    private fun normalizeCompletedLocalFileUri(item: DownloadItem): DownloadItem {
        if (item.status != DownloadStatus.Completed) return item
        val resolvedUri = DownloadsPlatformDownloader.resolveLocalFileUri(
            localFileUri = item.localFileUri,
            destinationFileName = item.fileName,
        ) ?: return item
        return if (resolvedUri != item.localFileUri) {
            item.copy(localFileUri = resolvedUri)
        } else {
            item
        }
    }

    private fun DownloadItem.hasPlayableLocalFile(): Boolean =
        status == DownloadStatus.Completed &&
            DownloadsPlatformDownloader.resolveLocalFileUri(
                localFileUri = localFileUri,
                destinationFileName = fileName,
            ) != null
}

@Serializable
internal data class StoredDownloadsPayload(
    val items: List<DownloadItem> = emptyList(),
)

internal object DownloadsCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun decodeItems(payload: String): List<DownloadItem> =
        runCatching {
            json.decodeFromString<StoredDownloadsPayload>(payload).items
        }.getOrDefault(emptyList())

    fun encodeItems(items: Collection<DownloadItem>): String =
        json.encodeToString(
            StoredDownloadsPayload(
                items = items.toList(),
            ),
        )
}

/** Duplicate observer snapshots must not advance timestamps or trigger another disk write. */
internal fun DownloadItem.withTransferProgress(downloaded: Long, total: Long?, now: Long): DownloadItem {
    if (status != DownloadStatus.Downloading) return this
    val normalizedDownloaded = downloaded.coerceAtLeast(0L)
    val normalizedTotal = total?.takeIf { it > 0L }
    if (downloadedBytes == normalizedDownloaded && totalBytes == normalizedTotal && errorMessage == null) return this
    return copy(downloadedBytes = normalizedDownloaded, totalBytes = normalizedTotal,
        updatedAtEpochMs = now, errorMessage = null)
}

private fun sanitizeRequestHeaders(headers: Map<String, String>?): Map<String, String> =
    headers
        .orEmpty()
        .mapNotNull { (key, value) ->
            val normalizedKey = key.trim()
            val normalizedValue = value.trim()
            if (
                normalizedKey.isBlank() ||
                normalizedValue.isBlank() ||
                normalizedKey.equals("Accept-Encoding", ignoreCase = true) ||
                normalizedKey.equals("Range", ignoreCase = true)
            ) {
                null
            } else {
                normalizedKey to normalizedValue
            }
        }
        .toMap()

private fun sanitizeResponseHeaders(headers: Map<String, String>?): Map<String, String> =
    headers
        .orEmpty()
        .mapNotNull { (key, value) ->
            val normalizedKey = key.trim()
            val normalizedValue = value.trim()
            if (normalizedKey.isBlank() || normalizedValue.isBlank()) {
                null
            } else {
                normalizedKey to normalizedValue
            }
        }
        .toMap()

private fun buildLogicalKey(
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
): String = if (seasonNumber != null && episodeNumber != null) {
    "${parentMetaId.trim()}|$seasonNumber|$episodeNumber"
} else {
    "${parentMetaId.trim()}|movie"
}

private fun buildFileName(
    title: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
    fallbackTitle: String,
    sourceUrl: String,
    sourceFileName: String?,
    downloadId: String,
): String {
    val baseTitle = if (seasonNumber != null && episodeNumber != null) {
        buildString {
            append(title)
            append(" S")
            append(seasonNumber.toString().padStart(2, '0'))
            append('E')
            append(episodeNumber.toString().padStart(2, '0'))
            if (!episodeTitle.isNullOrBlank()) {
                append(' ')
                append(episodeTitle)
            }
        }
    } else {
        title.ifBlank { fallbackTitle }
    }

    val extension = sourceUrl.fileExtensionFromUrl()
        ?: sourceFileName?.fileExtensionFromUrl()
        ?: "mp4"
    return buildString {
        append(baseTitle.sanitizeFileName().ifBlank { "download" }.take(92))
        append('_')
        append(downloadId)
        append('.')
        append(extension)
    }
}

private fun String.sanitizeFileName(): String =
    trim()
        .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_")
        .replace(Regex("\\s+"), " ")
        .trim('.', ' ')

private fun String.fileExtensionFromUrl(): String? {
    val withoutQuery = substringBefore('?').substringBefore('#')
    val suffix = withoutQuery.substringAfterLast('.', missingDelimiterValue = "")
        .lowercase()
        .trim()

    return suffix.takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) }
}

private fun String.isSupportedDownloadUrl(): Boolean {
    val normalized = trim().lowercase()
    if (normalized.startsWith("magnet:")) return false
    if (normalized.endsWith(".m3u8") || normalized.contains(".m3u8?")) return false
    if (normalized.endsWith(".mpd") || normalized.contains(".mpd?")) return false
    if (normalized.endsWith(".torrent") || normalized.contains(".torrent?")) return false
    return normalized.startsWith("http://") || normalized.startsWith("https://")
}
