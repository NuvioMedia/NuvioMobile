package com.nuvio.app.features.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioActionLabel
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.NuvioSectionLabel
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.core.ui.nuvioTypeScale
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_delete
import nuvio.composeapp.generated.resources.action_delete_confirm_message
import nuvio.composeapp.generated.resources.compose_settings_root_downloads_title
import nuvio.composeapp.generated.resources.downloads_delete_local_message
import nuvio.composeapp.generated.resources.downloads_delete_message
import nuvio.composeapp.generated.resources.downloads_delete_title
import nuvio.composeapp.generated.resources.downloads_empty_message
import nuvio.composeapp.generated.resources.downloads_empty_title
import nuvio.composeapp.generated.resources.downloads_episodes
import nuvio.composeapp.generated.resources.downloads_folder_status_files
import nuvio.composeapp.generated.resources.downloads_folder_status_never
import nuvio.composeapp.generated.resources.downloads_import_action
import nuvio.composeapp.generated.resources.downloads_import_done
import nuvio.composeapp.generated.resources.downloads_import_files
import nuvio.composeapp.generated.resources.downloads_import_files_subtitle
import nuvio.composeapp.generated.resources.downloads_import_folder
import nuvio.composeapp.generated.resources.downloads_import_folder_subtitle
import nuvio.composeapp.generated.resources.downloads_import_none_found
import nuvio.composeapp.generated.resources.downloads_import_removed
import nuvio.composeapp.generated.resources.downloads_import_remove_folder
import nuvio.composeapp.generated.resources.downloads_import_rescan_all
import nuvio.composeapp.generated.resources.downloads_import_rescan_all_subtitle
import nuvio.composeapp.generated.resources.downloads_import_rescan_up_to_date
import nuvio.composeapp.generated.resources.downloads_import_saved_folders
import nuvio.composeapp.generated.resources.downloads_import_scanning
import nuvio.composeapp.generated.resources.downloads_import_sheet_title
import nuvio.composeapp.generated.resources.downloads_local_library_disabled_message
import nuvio.composeapp.generated.resources.downloads_local_library_manage_action
import nuvio.composeapp.generated.resources.downloads_local_library_revoke_action
import nuvio.composeapp.generated.resources.downloads_local_library_revoke_message
import nuvio.composeapp.generated.resources.downloads_local_library_revoke_subtitle
import nuvio.composeapp.generated.resources.downloads_local_library_revoke_title
import nuvio.composeapp.generated.resources.downloads_local_library_revoked_toast
import nuvio.composeapp.generated.resources.downloads_local_library_subtitle
import nuvio.composeapp.generated.resources.downloads_local_library_title
import nuvio.composeapp.generated.resources.downloads_playback_pref_ask
import nuvio.composeapp.generated.resources.downloads_playback_pref_offline
import nuvio.composeapp.generated.resources.downloads_playback_pref_streaming
import nuvio.composeapp.generated.resources.downloads_playback_preference_label
import nuvio.composeapp.generated.resources.downloads_open_directory
import nuvio.composeapp.generated.resources.downloads_open_directory_failed
import nuvio.composeapp.generated.resources.downloads_pause_all
import nuvio.composeapp.generated.resources.downloads_resume_all
import nuvio.composeapp.generated.resources.downloads_section_active
import nuvio.composeapp.generated.resources.downloads_section_downloaded
import nuvio.composeapp.generated.resources.downloads_show_downloads
import nuvio.composeapp.generated.resources.downloads_titles
import nuvio.composeapp.generated.resources.downloads_watched_count
import nuvio.composeapp.generated.resources.episodes_season
import nuvio.composeapp.generated.resources.episodes_specials
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun DownloadsScreen(
    onBack: () -> Unit,
    onOpenDownload: (DownloadItem) -> Unit,
    onOpenDetails: (DownloadItem) -> Unit,
    onStreamDownload: ((DownloadItem) -> Unit)? = null,
    initialShowId: String? = null,
    onNavigateToShow: ((showId: String, title: String) -> Unit)? = null,
    onBackFromShow: (() -> Unit)? = null,
) {
    val uiState by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsStateWithLifecycle()
    val watchProgressState by remember {
        WatchProgressRepository.ensureLoaded()
        WatchProgressRepository.uiState
    }.collectAsStateWithLifecycle()
    val watchedState by remember {
        WatchedRepository.ensureLoaded()
        WatchedRepository.uiState
    }.collectAsStateWithLifecycle()
    LaunchedEffect(uiState.completedItems.size) {
        DownloadsRepository.markCompletedSeen()
    }

    val isScanningFolders by DownloadsRepository.isScanningFolders.collectAsStateWithLifecycle()
    val scanProgress by DownloadsRepository.scanProgress.collectAsStateWithLifecycle()

    val visibleItems = remember(uiState.items, uiState.localLibraryEnabled) {
        if (uiState.localLibraryEnabled) uiState.items else uiState.items.filterNot { it.isLocalImport }
    }
    val hasLocalImports = remember(uiState.items) {
        uiState.items.any { it.isLocalImport }
    }

    LaunchedEffect(Unit) {
        if (uiState.localLibraryEnabled && uiState.watchedFolders.isNotEmpty()) {
            val summary = DownloadsRepository.rescanWatchedFolders(minIntervalMs = 30_000L)
            if (summary != null && summary.importedCount > 0) {
                NuvioToastController.show(
                    getString(Res.string.downloads_import_done, summary.importedCount, summary.matchedOnlineCount),
                )
            }
        }
    }

    val coroutineScope = rememberCoroutineScope()
    var selectedShowId by rememberSaveable(initialShowId) { mutableStateOf(initialShowId) }
    var actionsItemId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteItemId by rememberSaveable { mutableStateOf<String?>(null) }
    var fixMatchItemId by rememberSaveable { mutableStateOf<String?>(null) }
    var showImportSheet by rememberSaveable { mutableStateOf(false) }
    var showRevokeDialog by rememberSaveable { mutableStateOf(false) }
    var isImporting by remember { mutableStateOf(false) }
    var importCurrent by remember { mutableIntStateOf(0) }
    var importTotal by remember { mutableIntStateOf(0) }

    val activeBusy = isImporting || isScanningFolders
    val activeCurrent = if (isImporting) importCurrent else (scanProgress?.first ?: 0)
    val activeTotal = if (isImporting) importTotal else (scanProgress?.second ?: 0)

    val handleImportSources: (List<LocalMediaImportSource>) -> Unit = { sources ->
        if (sources.isEmpty()) {
            coroutineScope.launch {
                NuvioToastController.show(getString(Res.string.downloads_import_none_found))
            }
        } else if (!activeBusy) {
            isImporting = true
            importCurrent = 0
            importTotal = sources.size
            coroutineScope.launch {
                var importedCount = 0
                var matchedCount = 0
                try {
                    sources.forEachIndexed { index, source ->
                        importCurrent = index + 1
                        val result = LocalMediaMetadataFetcher.resolveAndBuildItem(source)
                        if (result != null) {
                            DownloadsRepository.importLocalItem(result.item)
                            importedCount += 1
                            if (result.matchedOnline) {
                                matchedCount += 1
                            }
                        }
                    }
                    NuvioToastController.show(
                        getString(Res.string.downloads_import_done, importedCount, matchedCount),
                    )
                } finally {
                    isImporting = false
                    importCurrent = 0
                    importTotal = 0
                }
            }
        }
    }

    val handleFolderSelected: (SelectedLocalFolder) -> Unit = { selected ->
        DownloadsRepository.addWatchedFolder(uri = selected.uri, displayName = selected.displayName)
        DownloadsRepository.markFolderScanned(uri = selected.uri, fileCount = selected.initialSources.size)
        val newSources = selected.initialSources.filterNot { DownloadsRepository.hasImportedLocalUri(it.localFileUri) }
        if (newSources.isEmpty()) {
            coroutineScope.launch {
                NuvioToastController.show(
                    getString(
                        if (selected.initialSources.isEmpty()) {
                            Res.string.downloads_import_none_found
                        } else {
                            Res.string.downloads_import_rescan_up_to_date
                        },
                    ),
                )
            }
        } else {
            handleImportSources(newSources)
        }
    }

    val handleRescanFolders: () -> Unit = {
        if (!activeBusy) {
            coroutineScope.launch {
                val summary = DownloadsRepository.rescanWatchedFolders(minIntervalMs = 0L)
                if (summary != null) {
                    val message = when {
                        summary.importedCount > 0 -> getString(
                            Res.string.downloads_import_done,
                            summary.importedCount,
                            summary.matchedOnlineCount,
                        )
                        summary.removedCount > 0 -> getString(
                            Res.string.downloads_import_removed,
                            summary.removedCount,
                        )
                        else -> getString(Res.string.downloads_import_rescan_up_to_date)
                    }
                    NuvioToastController.show(message)
                }
            }
        }
    }

    val launchFileImporter = rememberLocalMediaFileImporter(onResult = handleImportSources)
    val launchFolderImporter = rememberLocalMediaFolderImporter(onResult = handleFolderSelected)

    val speeds = rememberDownloadSpeeds(uiState.items)
    val watchStatusOf = remember(watchProgressState, watchedState) {
        { item: DownloadItem -> item.watchStatus(watchProgressState) }
    }
    val openDownloadsDirectoryFailedText = stringResource(Res.string.downloads_open_directory_failed)
    val selectedShowTitle = remember(selectedShowId, uiState.items) {
        selectedShowId?.let { showId ->
            uiState.items.firstOrNull { it.isEpisode && it.parentMetaId == showId }?.title
        }
    }
    val onOpenActions: (DownloadItem) -> Unit = { actionsItemId = it.id }

    PlatformBackHandler(enabled = selectedShowId != null && onBackFromShow == null) {
        selectedShowId = null
    }

    NuvioScreen {
        stickyHeader {
            NuvioScreenHeader(
                title = if (selectedShowId == null) {
                    stringResource(Res.string.compose_settings_root_downloads_title)
                } else {
                    selectedShowTitle ?: stringResource(Res.string.downloads_show_downloads)
                },
                titleStyle = MaterialTheme.typography.headlineMedium,
                onBack = {
                    if (selectedShowId != null) {
                        onBackFromShow?.invoke() ?: run { selectedShowId = null }
                    } else {
                        onBack()
                    }
                },
                actions = {
                    IconButton(
                        enabled = !activeBusy,
                        onClick = { showImportSheet = true },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CreateNewFolder,
                            contentDescription = stringResource(Res.string.downloads_import_action),
                            tint = if (!activeBusy) {
                                MaterialTheme.nuvio.colors.textPrimary
                            } else {
                                MaterialTheme.nuvio.colors.textMuted
                            },
                        )
                    }
                    IconButton(
                        onClick = {
                            if (!DownloadsPlatformDownloader.openDownloadsDirectory()) {
                                NuvioToastController.show(openDownloadsDirectoryFailedText)
                            }
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Folder,
                            contentDescription = stringResource(Res.string.downloads_open_directory),
                            tint = MaterialTheme.nuvio.colors.textPrimary,
                        )
                    }
                },
            )
        }

        if (activeBusy && activeTotal > 0) {
            item(key = "importing_progress") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = NuvioTokens.Space.s8),
                    verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s6),
                ) {
                    Text(
                        text = stringResource(Res.string.downloads_import_scanning, activeCurrent, activeTotal),
                        style = MaterialTheme.nuvioTypeScale.bodySm,
                        color = MaterialTheme.nuvio.colors.textSecondary,
                    )
                    LinearProgressIndicator(
                        progress = { (activeCurrent.toFloat() / activeTotal.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        val showId = selectedShowId
        if (showId == null) {
            downloadsRootContent(
                items = visibleItems,
                speeds = speeds,
                watchStatusOf = watchStatusOf,
                onPlay = onOpenDownload,
                onOpenShow = { item ->
                    onNavigateToShow?.invoke(item.parentMetaId, item.title) ?: run { selectedShowId = item.parentMetaId }
                },
                onOpenActions = onOpenActions,
                onOpenLocalLibrary = { showImportSheet = true },
            )
        } else {
            downloadsShowContent(
                episodes = visibleItems
                    .filter { it.isEpisode && it.parentMetaId == showId }
                    .sortedForSeriesDownloads(),
                speeds = speeds,
                watchStatusOf = watchStatusOf,
                onPlay = onOpenDownload,
                onOpenActions = onOpenActions,
            )
        }
    }

    if (showImportSheet) {
        ImportLocalMediaSheet(
            localLibraryEnabled = uiState.localLibraryEnabled,
            hasLocalImports = hasLocalImports,
            offlinePlaybackPreference = uiState.offlinePlaybackPreference,
            watchedFolders = uiState.watchedFolders,
            onDismiss = { showImportSheet = false },
            onToggleLocalLibrary = DownloadsRepository::setLocalLibraryEnabled,
            onPlaybackPreferenceChange = DownloadsRepository::setOfflinePlaybackPreference,
            onImportFiles = { launchFileImporter() },
            onImportFolder = { launchFolderImporter() },
            onRescanFolders = handleRescanFolders,
            onRemoveFolder = DownloadsRepository::removeWatchedFolder,
            onRevokeAllAccess = { showRevokeDialog = true },
        )
    }

    if (showRevokeDialog) {
        NuvioStatusModal(
            title = stringResource(Res.string.downloads_local_library_revoke_title),
            message = stringResource(Res.string.downloads_local_library_revoke_message),
            isVisible = true,
            destructive = true,
            confirmText = stringResource(Res.string.downloads_local_library_revoke_action),
            dismissText = stringResource(Res.string.action_cancel),
            onConfirm = {
                showRevokeDialog = false
                DownloadsRepository.revokeAllLocalLibraryAccess()
                coroutineScope.launch {
                    NuvioToastController.show(getString(Res.string.downloads_local_library_revoked_toast))
                }
            },
            onDismiss = { showRevokeDialog = false },
        )
    }

    val actionsItem = actionsItemId?.let { id -> uiState.items.firstOrNull { it.id == id } }
    DownloadActionSheet(
        item = actionsItem,
        watchStatus = actionsItem?.let(watchStatusOf) ?: DownloadWatchStatus(),
        onDismiss = { actionsItemId = null },
        onPlay = { actionsItem?.let(onOpenDownload) },
        onStreamOnline = onStreamDownload?.let { callback ->
            actionsItem?.let { target -> { callback(target) } }
        },
        onFixMatch = actionsItem?.takeIf { it.isLocalImport }?.let { target ->
            { fixMatchItemId = target.id }
        },
        onToggleTransfer = { actionsItem?.toggleTransfer() },
        onOpenDetails = { actionsItem?.let(onOpenDetails) },
        onDelete = { deleteItemId = actionsItem?.id },
    )

    val fixMatchItem = fixMatchItemId?.let { id -> uiState.items.firstOrNull { it.id == id } }
    FixMatchSheet(
        item = fixMatchItem,
        onDismiss = { fixMatchItemId = null },
    )

    val deleteItem = deleteItemId?.let { id -> uiState.items.firstOrNull { it.id == id } }
    if (deleteItem != null) {
        DeleteDownloadDialog(
            item = deleteItem,
            onConfirm = {
                DownloadsRepository.cancelDownload(deleteItem.id)
                deleteItemId = null
            },
            onDismiss = { deleteItemId = null },
        )
    }
}

private fun LazyListScope.downloadsRootContent(
    items: List<DownloadItem>,
    speeds: Map<String, Long>,
    watchStatusOf: (DownloadItem) -> DownloadWatchStatus,
    onPlay: (DownloadItem) -> Unit,
    onOpenShow: (DownloadItem) -> Unit,
    onOpenActions: (DownloadItem) -> Unit,
    onOpenLocalLibrary: () -> Unit,
) {
    if (items.isEmpty()) {
        item(key = "empty") {
            DownloadsEmptyState(
                title = stringResource(Res.string.downloads_empty_title),
                message = stringResource(Res.string.downloads_empty_message),
                onOpenLocalLibrary = onOpenLocalLibrary,
            )
        }
        return
    }

    val activeItems = items.filter { it.status != DownloadStatus.Completed }
    val entries = items.downloadedEntries()

    item(key = "summary") {
        val titleCount = items.distinctBy { it.parentMetaId }.size
        SummaryText(
            listOf(
                pluralStringResource(Res.plurals.downloads_titles, titleCount, titleCount),
                formatBytes(items.sumOf { it.sizeOnDiskBytes }),
            ),
        )
    }

    if (activeItems.isNotEmpty()) {
        item(key = "active_header") {
            val hasDownloading = activeItems.any { it.status == DownloadStatus.Downloading }
            val hasPaused = activeItems.any { it.status == DownloadStatus.Paused }
            SectionHeader(
                title = stringResource(Res.string.downloads_section_active),
                actionText = when {
                    activeItems.size < 2 -> null
                    hasDownloading -> stringResource(Res.string.downloads_pause_all)
                    hasPaused -> stringResource(Res.string.downloads_resume_all)
                    else -> null
                },
                onAction = {
                    if (hasDownloading) {
                        DownloadsRepository.pauseActiveDownloads()
                    } else {
                        DownloadsRepository.resumePausedDownloads()
                    }
                },
            )
        }
        items(items = activeItems, key = { it.id }) { item ->
            ActiveDownloadRow(
                item = item,
                speedBytesPerSecond = speeds[item.id],
                inShowPage = false,
                onToggle = item::toggleTransfer,
                onOpenActions = { onOpenActions(item) },
            )
        }
    }

    if (entries.isNotEmpty()) {
        item(key = "downloaded_header") {
            SectionHeader(title = stringResource(Res.string.downloads_section_downloaded))
        }
        items(items = entries, key = { it.key }) { entry ->
            when (entry) {
                is DownloadedEntry.Movie -> DownloadedMovieRow(
                    item = entry.item,
                    watchStatus = watchStatusOf(entry.item),
                    onPlay = { onPlay(entry.item) },
                    onOpenActions = { onOpenActions(entry.item) },
                )
                is DownloadedEntry.Show -> DownloadedShowRow(
                    cover = entry.episodes.first(),
                    episodeCount = entry.episodes.size,
                    sizeBytes = entry.episodes.sumOf { it.sizeOnDiskBytes },
                    downloadingCount = entry.downloadingCount,
                    onOpen = { onOpenShow(entry.episodes.first()) },
                )
            }
        }
    }
}

private fun LazyListScope.downloadsShowContent(
    episodes: List<DownloadItem>,
    speeds: Map<String, Long>,
    watchStatusOf: (DownloadItem) -> DownloadWatchStatus,
    onPlay: (DownloadItem) -> Unit,
    onOpenActions: (DownloadItem) -> Unit,
) {
    if (episodes.isEmpty()) {
        item(key = "empty") {
            DownloadsEmptyState(title = stringResource(Res.string.downloads_empty_title))
        }
        return
    }

    item(key = "summary") {
        val watchedCount = episodes.count { watchStatusOf(it).isWatched }
        SummaryText(
            listOfNotNull(
                pluralStringResource(Res.plurals.downloads_episodes, episodes.size, episodes.size),
                formatBytes(episodes.sumOf { it.sizeOnDiskBytes }),
                stringResource(Res.string.downloads_watched_count, watchedCount).takeIf { watchedCount > 0 },
            ),
        )
    }

    episodes
        .groupBy { it.seasonNumber ?: 0 }
        .toList()
        .sortedBy { (season, _) -> season }
        .forEach { (season, seasonEpisodes) ->
            item(key = "season_$season") {
                SectionHeader(
                    title = if (season == 0) {
                        stringResource(Res.string.episodes_specials)
                    } else {
                        stringResource(Res.string.episodes_season, season)
                    },
                    detail = listOf(
                        pluralStringResource(Res.plurals.downloads_episodes, seasonEpisodes.size, seasonEpisodes.size),
                        formatBytes(seasonEpisodes.sumOf { it.sizeOnDiskBytes }),
                    ).joinToString(DownloadTextSeparator),
                )
            }
            items(items = seasonEpisodes, key = { it.id }) { item ->
                if (item.status == DownloadStatus.Completed) {
                    DownloadedEpisodeRow(
                        item = item,
                        watchStatus = watchStatusOf(item),
                        onPlay = { onPlay(item) },
                        onOpenActions = { onOpenActions(item) },
                    )
                } else {
                    ActiveDownloadRow(
                        item = item,
                        speedBytesPerSecond = speeds[item.id],
                        inShowPage = true,
                        onToggle = item::toggleTransfer,
                        onOpenActions = { onOpenActions(item) },
                    )
                }
            }
        }
}

@Composable
private fun SummaryText(parts: List<String>) {
    Text(
        text = parts.joinToString(DownloadTextSeparator),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.nuvio.colors.textSecondary,
    )
}

@Composable
private fun SectionHeader(
    title: String,
    detail: String? = null,
    actionText: String? = null,
    onAction: () -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = NuvioTokens.Space.s8),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NuvioSectionLabel(text = title)
        when {
            actionText != null -> NuvioActionLabel(text = actionText, onClick = onAction)
            detail != null -> Text(
                text = detail,
                style = MaterialTheme.nuvioTypeScale.bodySm,
                color = MaterialTheme.nuvio.colors.textMuted,
            )
        }
    }
}

@Composable
private fun DownloadsEmptyState(
    title: String,
    message: String? = null,
    onOpenLocalLibrary: (() -> Unit)? = null,
) {
    val tokens = MaterialTheme.nuvio
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NuvioTokens.Space.s24, vertical = NuvioTokens.Space.s64),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
    ) {
        Box(
            modifier = Modifier
                .padding(bottom = NuvioTokens.Space.s8)
                .size(NuvioTokens.Space.s64)
                .clip(tokens.shapes.avatar)
                .background(tokens.colors.surfaceCard),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Download,
                contentDescription = null,
                tint = tokens.colors.textMuted,
                modifier = Modifier.size(NuvioTokens.Icon.xl),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = tokens.colors.textPrimary,
            textAlign = TextAlign.Center,
        )
        if (message != null) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textMuted,
                textAlign = TextAlign.Center,
            )
        }
        if (onOpenLocalLibrary != null) {
            OutlinedButton(
                onClick = onOpenLocalLibrary,
                modifier = Modifier.padding(top = NuvioTokens.Space.s8),
            ) {
                Icon(
                    imageVector = Icons.Rounded.CreateNewFolder,
                    contentDescription = null,
                    modifier = Modifier.padding(end = NuvioTokens.Space.s6),
                )
                Text(stringResource(Res.string.downloads_local_library_manage_action))
            }
        }
    }
}

@Composable
private fun DeleteDownloadDialog(
    item: DownloadItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val name = listOfNotNull(item.title, item.episodeCode()).joinToString(" ")
    val sizeBytes = item.sizeOnDiskBytes
    NuvioStatusModal(
        title = stringResource(Res.string.downloads_delete_title, name),
        message = when {
            item.isLocalImport -> stringResource(Res.string.downloads_delete_local_message)
            sizeBytes > 0L -> stringResource(Res.string.downloads_delete_message, formatBytes(sizeBytes))
            else -> stringResource(Res.string.action_delete_confirm_message)
        },
        isVisible = true,
        destructive = true,
        confirmText = stringResource(Res.string.action_delete),
        dismissText = stringResource(Res.string.action_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ImportLocalMediaSheet(
    localLibraryEnabled: Boolean,
    hasLocalImports: Boolean,
    offlinePlaybackPreference: OfflinePlaybackPreference,
    watchedFolders: List<WatchedLocalFolder>,
    onDismiss: () -> Unit,
    onToggleLocalLibrary: (Boolean) -> Unit,
    onPlaybackPreferenceChange: (OfflinePlaybackPreference) -> Unit,
    onImportFiles: () -> Unit,
    onImportFolder: () -> Unit,
    onRescanFolders: () -> Unit,
    onRemoveFolder: (String) -> Unit,
    onRevokeAllAccess: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()

    fun dismissAfter(action: () -> Unit) {
        action()
        coroutineScope.launch {
            dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
        }
    }

    NuvioModalBottomSheet(
        onDismissRequest = {
            coroutineScope.launch {
                dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
            }
        },
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = nuvioSafeBottomPadding(tokens.spacing.screenHorizontal)),
        ) {
            Text(
                text = stringResource(Res.string.downloads_import_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = tokens.colors.textPrimary,
                modifier = Modifier.padding(
                    horizontal = tokens.spacing.screenHorizontal,
                    vertical = NuvioTokens.Space.s12,
                ),
            )
            NuvioBottomSheetDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleLocalLibrary(!localLibraryEnabled) }
                    .padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s12),
                horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s14),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s2),
                ) {
                    Text(
                        text = stringResource(Res.string.downloads_local_library_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = tokens.colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(Res.string.downloads_local_library_subtitle),
                        style = MaterialTheme.nuvioTypeScale.bodySm,
                        color = tokens.colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Switch(
                    checked = localLibraryEnabled,
                    onCheckedChange = onToggleLocalLibrary,
                )
            }
            NuvioBottomSheetDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s8),
                verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s6),
            ) {
                NuvioSectionLabel(text = stringResource(Res.string.downloads_playback_preference_label))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
                    verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
                ) {
                    FilterChip(
                        selected = offlinePlaybackPreference == OfflinePlaybackPreference.AlwaysAsk,
                        onClick = { onPlaybackPreferenceChange(OfflinePlaybackPreference.AlwaysAsk) },
                        label = {
                            Text(
                                text = stringResource(Res.string.downloads_playback_pref_ask),
                                maxLines = 1,
                                softWrap = false,
                            )
                        },
                    )
                    FilterChip(
                        selected = offlinePlaybackPreference == OfflinePlaybackPreference.PreferOffline,
                        onClick = { onPlaybackPreferenceChange(OfflinePlaybackPreference.PreferOffline) },
                        label = {
                            Text(
                                text = stringResource(Res.string.downloads_playback_pref_offline),
                                maxLines = 1,
                                softWrap = false,
                            )
                        },
                    )
                    FilterChip(
                        selected = offlinePlaybackPreference == OfflinePlaybackPreference.PreferStreaming,
                        onClick = { onPlaybackPreferenceChange(OfflinePlaybackPreference.PreferStreaming) },
                        label = {
                            Text(
                                text = stringResource(Res.string.downloads_playback_pref_streaming),
                                maxLines = 1,
                                softWrap = false,
                            )
                        },
                    )
                }
            }
            NuvioBottomSheetDivider()
            if (localLibraryEnabled) {
                ImportOptionRow(
                    icon = Icons.Rounded.VideoFile,
                    title = stringResource(Res.string.downloads_import_files),
                    subtitle = stringResource(Res.string.downloads_import_files_subtitle),
                    onClick = { dismissAfter(onImportFiles) },
                )
                ImportOptionRow(
                    icon = Icons.Rounded.FolderOpen,
                    title = stringResource(Res.string.downloads_import_folder),
                    subtitle = stringResource(Res.string.downloads_import_folder_subtitle),
                    onClick = { dismissAfter(onImportFolder) },
                )
                if (watchedFolders.isNotEmpty()) {
                    ImportOptionRow(
                        icon = Icons.Rounded.Refresh,
                        title = stringResource(Res.string.downloads_import_rescan_all),
                        subtitle = stringResource(Res.string.downloads_import_rescan_all_subtitle),
                        onClick = { dismissAfter(onRescanFolders) },
                    )
                    NuvioBottomSheetDivider()
                    NuvioSectionLabel(
                        text = stringResource(Res.string.downloads_import_saved_folders),
                        modifier = Modifier.padding(
                            horizontal = tokens.spacing.screenHorizontal,
                            vertical = NuvioTokens.Space.s8,
                        ),
                    )
                    watchedFolders.forEach { folder ->
                        val statusText = listOfNotNull(
                            stringResource(Res.string.downloads_folder_status_files, folder.fileCount)
                                .takeIf { folder.fileCount > 0 },
                            formatLastScanned(folder.lastScannedAtEpochMs)
                                ?: stringResource(Res.string.downloads_folder_status_never),
                        ).joinToString(DownloadTextSeparator)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = tokens.spacing.screenHorizontal,
                                    end = NuvioTokens.Space.s8,
                                    top = NuvioTokens.Space.s4,
                                    bottom = NuvioTokens.Space.s4,
                                ),
                            horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Folder,
                                contentDescription = null,
                                tint = tokens.colors.textSecondary,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = folder.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = tokens.colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.nuvioTypeScale.bodySm,
                                    color = tokens.colors.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = { onRemoveFolder(folder.uri) }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(Res.string.downloads_import_remove_folder),
                                    tint = tokens.colors.textMuted,
                                )
                            }
                        }
                    }
                }
            } else {
                Text(
                    text = stringResource(Res.string.downloads_local_library_disabled_message),
                    style = MaterialTheme.nuvioTypeScale.bodySm,
                    color = tokens.colors.textMuted,
                    modifier = Modifier.padding(
                        horizontal = tokens.spacing.screenHorizontal,
                        vertical = NuvioTokens.Space.s12,
                    ),
                )
            }
            if (localLibraryEnabled || watchedFolders.isNotEmpty() || hasLocalImports) {
                NuvioBottomSheetDivider()
                ImportOptionRow(
                    icon = Icons.Rounded.Block,
                    title = stringResource(Res.string.downloads_local_library_revoke_action),
                    subtitle = stringResource(Res.string.downloads_local_library_revoke_subtitle),
                    tint = MaterialTheme.colorScheme.error,
                    onClick = { dismissAfter(onRevokeAllAccess) },
                )
            }
        }
    }
}

@Composable
private fun ImportOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val contentTint = tint ?: tokens.colors.textPrimary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s12),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s14),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentTint,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s2),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = contentTint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.nuvioTypeScale.bodySm,
                color = tokens.colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private sealed interface DownloadedEntry {
    val key: String
    val addedAtEpochMs: Long

    data class Movie(val item: DownloadItem) : DownloadedEntry {
        override val key: String get() = item.id
        override val addedAtEpochMs: Long get() = item.createdAtEpochMs
    }

    data class Show(
        val episodes: List<DownloadItem>,
        val downloadingCount: Int,
    ) : DownloadedEntry {
        override val key: String get() = "show:${episodes.first().parentMetaId}"
        override val addedAtEpochMs: Long get() = episodes.maxOf { it.createdAtEpochMs }
    }
}

private fun List<DownloadItem>.downloadedEntries(): List<DownloadedEntry> {
    val completed = filter { it.status == DownloadStatus.Completed }
    val downloadingByShow = filter { it.isEpisode && it.status != DownloadStatus.Completed }
        .groupingBy { it.parentMetaId }
        .eachCount()
    val movies = completed
        .filterNot { it.isEpisode }
        .map { DownloadedEntry.Movie(it) }
    val shows = completed
        .filter { it.isEpisode }
        .groupBy { it.parentMetaId }
        .map { (showId, episodes) ->
            DownloadedEntry.Show(
                episodes = episodes.sortedForSeriesDownloads(),
                downloadingCount = downloadingByShow[showId] ?: 0,
            )
        }
    return (movies + shows).sortedByDescending { it.addedAtEpochMs }
}

private fun DownloadItem.toggleTransfer() {
    when (status) {
        DownloadStatus.Downloading -> DownloadsRepository.pauseDownload(id)
        DownloadStatus.Paused -> DownloadsRepository.resumeDownload(id)
        DownloadStatus.Failed -> DownloadsRepository.retryDownload(id)
        DownloadStatus.Completed -> Unit
    }
}

private fun formatLastScanned(epochMs: Long?): String? {
    if (epochMs == null || epochMs <= 0L) return null
    val elapsedMs = (DownloadsClock.nowEpochMs() - epochMs).coerceAtLeast(0L)
    val minutes = elapsedMs / 60_000L
    val hours = minutes / 60L
    val days = hours / 24L
    return when {
        minutes < 1L -> "Just now"
        minutes < 60L -> "${minutes}m ago"
        hours < 24L -> "${hours}h ago"
        else -> "${days}d ago"
    }
}
