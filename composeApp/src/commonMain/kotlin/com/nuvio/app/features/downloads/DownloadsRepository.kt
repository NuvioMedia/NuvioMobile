package com.nuvio.app.features.downloads

import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.p2p.buildP2pMagnetUri
import com.nuvio.app.features.player.SubtitleRequestExtras
import com.nuvio.app.features.player.addonSubtitleRequests
import com.nuvio.app.features.streams.StreamItem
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

    private val _isScanningFolders = MutableStateFlow(false)
    val isScanningFolders: StateFlow<Boolean> = _isScanningFolders.asStateFlow()

    private val _scanProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    val scanProgress: StateFlow<Pair<Int, Int>?> = _scanProgress.asStateFlow()

    private val activeHandles = mutableMapOf<String, DownloadsTaskHandle>()
    private var hasLoaded = false
    private var nextDownloadOrdinal = 0L

    fun ensureLoaded() {
        if (hasLoaded) return
        loadFromDisk()
    }

    fun onProfileChanged() {
        loadFromDisk()
    }

    fun markCompletedSeen() {
        _hasUnseenCompleted.value = false
    }

    fun clearLocalState() {
        activeHandles.values.forEach(DownloadsTaskHandle::cancel)
        activeHandles.clear()
        hasLoaded = false
        _hasUnseenCompleted.value = false
        _uiState.value = DownloadsUiState()
        notifyLiveStatusPlatform()
    }

    fun findPlayableDownloadByVideoId(videoId: String?): DownloadItem? {
        ensureLoaded()
        val normalizedVideoId = videoId?.trim().orEmpty()
        if (normalizedVideoId.isBlank()) return null
        val allowLocalImports = _uiState.value.localLibraryEnabled
        return _uiState.value.items.firstOrNull { item ->
            (allowLocalImports || !item.isLocalImport) &&
                item.videoId == normalizedVideoId &&
                item.hasPlayableLocalFile()
        }
    }

    fun findPlayableDownload(
        parentMetaId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
        videoId: String? = null,
    ): DownloadItem? {
        ensureLoaded()
        val state = _uiState.value
        val items = state.items
        val allowLocalImports = state.localLibraryEnabled
        val normalizedParentMetaId = parentMetaId.trim()

        findPlayableDownloadByVideoId(videoId)?.let { return it }

        return if (seasonNumber != null && episodeNumber != null) {
            items.firstOrNull { item ->
                (allowLocalImports || !item.isLocalImport) &&
                    item.parentMetaId == normalizedParentMetaId &&
                    item.seasonNumber == seasonNumber &&
                    item.episodeNumber == episodeNumber &&
                    item.hasPlayableLocalFile()
            }
        } else {
            items.firstOrNull { item ->
                (allowLocalImports || !item.isLocalImport) &&
                    item.parentMetaId == normalizedParentMetaId &&
                    item.seasonNumber == null &&
                    item.episodeNumber == null &&
                    item.hasPlayableLocalFile()
            }
        }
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

        val directUrl = stream.playableDirectUrl
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val torrentSource = if (directUrl == null) {
            val infoHash = stream.p2pInfoHash ?: return DownloadEnqueueResult.MissingUrl
            if (!P2pSettingsRepository.isVisible) {
                return DownloadEnqueueResult.UnsupportedFormat
            }
            P2pSettingsRepository.ensureLoaded()
            if (!P2pSettingsRepository.uiState.value.p2pEnabled) {
                return DownloadEnqueueResult.P2pDisabled
            }
            DownloadTorrentSource(
                infoHash = infoHash,
                fileIdx = stream.p2pFileIdx,
                filename = stream.behaviorHints.filename,
                trackers = stream.p2pTrackers,
            )
        } else {
            null
        }
        val sourceUrl = directUrl
            ?: torrentSource?.let { buildP2pMagnetUri(it.infoHash, it.trackers) }
            ?: return DownloadEnqueueResult.MissingUrl

        // A ClearKey file would be stored encrypted, with no keys to play it back.
        if ((torrentSource == null && !sourceUrl.isSupportedDownloadUrl()) || stream.behaviorHints.clearKeys != null) {
            return DownloadEnqueueResult.UnsupportedFormat
        }

        val now = DownloadsClock.nowEpochMs()
        val logicalKey = buildLogicalKey(
            parentMetaId = parentMetaId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )

        var replacedExisting = false
        val currentItems = _uiState.value.items.toMutableList()
        val existing = currentItems.firstOrNull { it.logicalContentKey == logicalKey }
        if (existing != null) {
            replacedExisting = true
            activeHandles.remove(existing.id)?.cancel()
            if (!existing.isLocalImport) {
                DownloadsPlatformDownloader.removeFile(playableLocalFileUri(existing) ?: existing.localFileUri)
                DownloadsPlatformDownloader.removePartialFile(existing.fileName)
            }
            currentItems.removeAll { it.id == existing.id }
        }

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
            torrentSource = torrentSource,
            subtitleRequests = addonSubtitleRequests(
                type = contentType,
                videoId = videoId,
                extras = SubtitleRequestExtras.from(stream.behaviorHints, sourceUrl),
            ),
            sourceSubtitles = stream.externalSubtitles,
            localFileUri = null,
            fileName = fileName,
            status = DownloadStatus.Downloading,
            downloadedBytes = 0L,
            totalBytes = null,
            errorMessage = null,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )

        currentItems.add(0, item)
        publish(currentItems)
        persist()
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

        activeHandles.remove(downloadId)?.cancel()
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
            .forEach(::resumeDownload)
    }

    fun resumeDownload(downloadId: String) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        if (item.status != DownloadStatus.Paused && item.status != DownloadStatus.Failed) return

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
        activeHandles.remove(downloadId)?.cancel()
        val restored = DownloadsPlatformDownloader.restoreItem(item)
        replaceItem(restored)
        persist()
        if (restored.status == DownloadStatus.Downloading) startDownload(restored)
    }

    fun importLocalItem(item: DownloadItem): Boolean {
        ensureLoaded()
        if (item.localFileUri.isNullOrBlank()) return false
        val completedItem = item.copy(
            status = DownloadStatus.Completed,
            isLocalImport = true,
        )
        val currentItems = _uiState.value.items.toMutableList()
        val existingIndex = currentItems.indexOfFirst { existing ->
            existing.id == completedItem.id ||
                (completedItem.localFileUri != null && existing.localFileUri == completedItem.localFileUri) ||
                existing.logicalContentKey == completedItem.logicalContentKey
        }
        val replaced = existingIndex >= 0
        if (replaced) {
            val existing = currentItems.removeAt(existingIndex)
            activeHandles.remove(existing.id)?.cancel()
            if (!existing.isLocalImport && existing.localFileUri != completedItem.localFileUri) {
                DownloadsPlatformDownloader.removeFile(playableLocalFileUri(existing) ?: existing.localFileUri)
                DownloadsPlatformDownloader.removePartialFile(existing.fileName)
            }
        }
        currentItems.add(0, completedItem)
        publish(currentItems)
        persist()
        return !replaced
    }

    fun hasImportedLocalUri(uri: String): Boolean {
        ensureLoaded()
        return _uiState.value.items.any { it.localFileUri == uri }
    }

    fun addWatchedFolder(uri: String, displayName: String): WatchedLocalFolder {
        ensureLoaded()
        val normalizedUri = uri.trim()
        val existing = _uiState.value.watchedFolders.firstOrNull { it.uri == normalizedUri }
        if (existing != null) return existing
        val folder = WatchedLocalFolder(
            uri = normalizedUri,
            displayName = displayName.trim().ifBlank { normalizedUri },
            addedAtEpochMs = DownloadsClock.nowEpochMs(),
        )
        _uiState.update { it.copy(watchedFolders = it.watchedFolders + folder) }
        persist()
        return folder
    }

    fun markFolderScanned(uri: String, fileCount: Int) {
        ensureLoaded()
        val normalizedUri = uri.trim()
        val now = DownloadsClock.nowEpochMs()
        _uiState.update { state ->
            state.copy(
                watchedFolders = state.watchedFolders.map { folder ->
                    if (folder.uri == normalizedUri) {
                        folder.copy(lastScannedAtEpochMs = now, fileCount = fileCount)
                    } else {
                        folder
                    }
                },
            )
        }
        persist()
    }

    fun removeWatchedFolder(folderUri: String) {
        ensureLoaded()
        val updated = _uiState.value.watchedFolders.filterNot { it.uri == folderUri }
        if (updated.size == _uiState.value.watchedFolders.size) return
        LocalMediaFolderScanner.releaseFolderPermission(folderUri)
        _uiState.update { it.copy(watchedFolders = updated) }
        persist()
    }

    fun setLocalLibraryEnabled(enabled: Boolean) {
        ensureLoaded()
        if (_uiState.value.localLibraryEnabled == enabled) return
        _uiState.update { it.copy(localLibraryEnabled = enabled) }
        notifyLiveStatusPlatform()
        persist()
    }

    fun revokeAllLocalLibraryAccess() {
        ensureLoaded()
        val folders = _uiState.value.watchedFolders
        folders.forEach { folder ->
            LocalMediaFolderScanner.releaseFolderPermission(folder.uri)
        }
        val remainingItems = _uiState.value.items.filterNot { it.isLocalImport }
        _uiState.update {
            it.copy(
                items = remainingItems,
                watchedFolders = emptyList(),
                localLibraryEnabled = false,
            )
        }
        notifyLiveStatusPlatform()
        persist()
    }

    fun setOfflinePlaybackPreference(preference: OfflinePlaybackPreference) {
        ensureLoaded()
        if (_uiState.value.offlinePlaybackPreference == preference) return
        _uiState.update { it.copy(offlinePlaybackPreference = preference) }
        persist()
    }

    fun updateLocalItemMetadata(updated: DownloadItem) {
        ensureLoaded()
        val current = _uiState.value.items
        if (current.none { it.id == updated.id }) return
        val next = current.map { if (it.id == updated.id) updated else it }
        publish(next)
        persist()
    }

    fun cancelDownloadsForSeason(parentMetaId: String, seasonNumber: Int): Int {
        ensureLoaded()
        val normalizedId = parentMetaId.trim()
        val toRemove = _uiState.value.items.filter { item ->
            item.parentMetaId.trim() == normalizedId && item.seasonNumber == seasonNumber
        }
        if (toRemove.isEmpty()) return 0
        val removeIds = toRemove.map { it.id }.toSet()
        toRemove.forEach { item ->
            activeHandles.remove(item.id)?.cancel()
            if (!item.isLocalImport) {
                DownloadsPlatformDownloader.removeFile(playableLocalFileUri(item) ?: item.localFileUri)
                DownloadsPlatformDownloader.removePartialFile(item.fileName)
            }
        }
        publish(_uiState.value.items.filterNot { it.id in removeIds })
        persist()
        return toRemove.size
    }

    suspend fun rescanWatchedFolders(minIntervalMs: Long = 0L): LocalFolderScanSummary? {
        ensureLoaded()
        if (!_uiState.value.localLibraryEnabled) return null
        val folders = _uiState.value.watchedFolders
        if (folders.isEmpty()) return null
        val now = DownloadsClock.nowEpochMs()
        val foldersToScan = if (minIntervalMs > 0L) {
            folders.filter { folder ->
                val last = folder.lastScannedAtEpochMs
                last == null || (now - last) >= minIntervalMs
            }
        } else {
            folders
        }
        if (foldersToScan.isEmpty()) return null
        if (_isScanningFolders.value) return null

        _isScanningFolders.value = true
        _scanProgress.value = null
        return try {
            val newSources = mutableListOf<LocalMediaImportSource>()
            val seenUris = mutableSetOf<String>()
            val scannedFileCountByFolder = mutableMapOf<String, Int>()
            val presentUrisByFolder = mutableMapOf<String, Set<String>>()
            val refreshedSubtitlesByUri = mutableMapOf<String, List<com.nuvio.app.features.streams.StreamSubtitle>>()

            foldersToScan.forEach { folder ->
                val scanned = LocalMediaFolderScanner.scanFolder(folder.uri)
                scannedFileCountByFolder[folder.uri] = scanned.size
                presentUrisByFolder[folder.uri] = scanned.map { it.localFileUri }.toSet()
                scanned.forEach { source ->
                    if (!hasImportedLocalUri(source.localFileUri) && seenUris.add(source.localFileUri)) {
                        newSources += source
                    } else if (source.sidecarSubtitles.isNotEmpty()) {
                        refreshedSubtitlesByUri[source.localFileUri] = source.sidecarSubtitles
                    }
                }
            }

            // Refresh sidecar subtitles for existing imported items & prune missing files from scanned folders.
            val currentItems = _uiState.value.items
            var removedCount = 0
            var itemsChanged = false
            val cleanedItems = currentItems.mapNotNull { item ->
                val folderUri = item.sourceFolderUri
                val presentInFolder = if (item.isLocalImport && folderUri != null) presentUrisByFolder[folderUri] else null
                if (presentInFolder != null && item.localFileUri !in presentInFolder) {
                    removedCount += 1
                    itemsChanged = true
                    null
                } else {
                    val refreshedSubs = item.localFileUri?.let(refreshedSubtitlesByUri::get)
                    if (refreshedSubs != null && refreshedSubs != item.sourceSubtitles) {
                        itemsChanged = true
                        item.copy(sourceSubtitles = refreshedSubs)
                    } else {
                        item
                    }
                }
            }
            if (itemsChanged) {
                publish(cleanedItems)
            }

            var importedCount = 0
            var matchedCount = 0
            if (newSources.isNotEmpty()) {
                _scanProgress.value = 0 to newSources.size
                newSources.forEachIndexed { index, source ->
                    _scanProgress.value = (index + 1) to newSources.size
                    val result = LocalMediaMetadataFetcher.resolveAndBuildItem(source)
                    if (result != null) {
                        importLocalItem(result.item)
                        importedCount += 1
                        if (result.matchedOnline) {
                            matchedCount += 1
                        }
                    }
                }
            }

            val scannedUris = foldersToScan.map { it.uri }.toSet()
            val finishedAt = DownloadsClock.nowEpochMs()
            _uiState.update { state ->
                state.copy(
                    watchedFolders = state.watchedFolders.map { folder ->
                        if (folder.uri in scannedUris) {
                            folder.copy(
                                lastScannedAtEpochMs = finishedAt,
                                fileCount = scannedFileCountByFolder[folder.uri] ?: folder.fileCount,
                            )
                        } else {
                            folder
                        }
                    },
                )
            }
            persist()

            LocalFolderScanSummary(
                foldersScanned = foldersToScan.size,
                newFilesFound = newSources.size,
                importedCount = importedCount,
                matchedOnlineCount = matchedCount,
                removedCount = removedCount,
            )
        } finally {
            _isScanningFolders.value = false
            _scanProgress.value = null
        }
    }

    fun cancelDownload(downloadId: String) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return

        activeHandles.remove(downloadId)?.cancel()
        if (!item.isLocalImport) {
            DownloadsPlatformDownloader.removeFile(playableLocalFileUri(item) ?: item.localFileUri)
            DownloadsPlatformDownloader.removePartialFile(item.fileName)
        }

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

        val decoded = DownloadsCodec.decodePayload(payload)
        var shouldPersistNormalized = false
        val normalized = decoded.items
            .map { item ->
                val statusNormalized = DownloadsPlatformDownloader.restoreItem(item)

                val localUriNormalized = normalizeCompletedLocalFileUri(statusNormalized)
                if (localUriNormalized != item) {
                    shouldPersistNormalized = true
                }
                localUriNormalized
            }

        _uiState.value = DownloadsUiState(
            items = normalized,
            watchedFolders = decoded.watchedFolders,
            localLibraryEnabled = decoded.localLibraryEnabled,
            offlinePlaybackPreference = decoded.offlinePlaybackPreference,
        )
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
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) {
                        current
                    } else {
                        current.copy(
                            downloadedBytes = downloadedBytes.coerceAtLeast(0L),
                            totalBytes = totalBytes?.takeIf { it > 0L },
                            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                            errorMessage = null,
                        )
                    }
                }
            },
            onSuccess = { localFileUri, totalBytes ->
                activeHandles.remove(item.id)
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
                activeHandles.remove(item.id)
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
                activeHandles.remove(item.id)
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) return@mutateItem current
                    current.copy(status = DownloadStatus.Paused, errorMessage = null)
                }
            },
        )

        activeHandles[item.id] = handle
    }

    private fun mutateItem(downloadId: String, transform: (DownloadItem) -> DownloadItem) {
        var changed = false
        val updated = _uiState.value.items.map { item ->
            if (item.id == downloadId) {
                changed = true
                transform(item)
            } else {
                item
            }
        }

        if (changed) {
            publish(updated)
            persist()
        }
    }

    private fun replaceItem(item: DownloadItem) {
        val updated = _uiState.value.items.map { existing ->
            if (existing.id == item.id) item else existing
        }
        publish(updated)
    }

    private fun publish(items: List<DownloadItem>) {
        val previousStatuses = _uiState.value.items.associate { it.id to it.status }
        if (items.any { it.status == DownloadStatus.Completed && previousStatuses[it.id].let { status -> status != null && status != DownloadStatus.Completed } }) {
            _hasUnseenCompleted.value = true
        }
        _uiState.update { it.copy(items = items) }
        notifyLiveStatusPlatform()
    }

    private fun notifyLiveStatusPlatform() {
        runCatching {
            DownloadsLiveStatusPlatform.onItemsChanged(_uiState.value.items)
        }
    }

    private fun persist() {
        val state = _uiState.value
        DownloadsStorage.savePayload(
            DownloadsCodec.encodePayload(
                items = state.items,
                watchedFolders = state.watchedFolders,
                localLibraryEnabled = state.localLibraryEnabled,
                offlinePlaybackPreference = state.offlinePlaybackPreference,
            ),
        )
    }

    private fun nextDownloadId(nowEpochMs: Long): String {
        nextDownloadOrdinal += 1L
        return buildString {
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
private data class StoredDownloadsPayload(
    val items: List<DownloadItem> = emptyList(),
    val watchedFolders: List<WatchedLocalFolder> = emptyList(),
    val localLibraryEnabled: Boolean = true,
    val offlinePlaybackPreference: OfflinePlaybackPreference = OfflinePlaybackPreference.AlwaysAsk,
)

private object DownloadsCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun decodePayload(payload: String): StoredDownloadsPayload =
        runCatching {
            json.decodeFromString<StoredDownloadsPayload>(payload)
        }.getOrDefault(StoredDownloadsPayload())

    fun encodePayload(
        items: Collection<DownloadItem>,
        watchedFolders: Collection<WatchedLocalFolder>,
        localLibraryEnabled: Boolean,
        offlinePlaybackPreference: OfflinePlaybackPreference,
    ): String =
        json.encodeToString(
            StoredDownloadsPayload(
                items = items.toList(),
                watchedFolders = watchedFolders.toList(),
                localLibraryEnabled = localLibraryEnabled,
                offlinePlaybackPreference = offlinePlaybackPreference,
            ),
        )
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
    trim().replace(Regex("[^A-Za-z0-9._ -]"), "_")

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
