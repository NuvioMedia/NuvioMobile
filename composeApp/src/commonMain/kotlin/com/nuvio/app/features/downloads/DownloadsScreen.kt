package com.nuvio.app.features.downloads

import com.nuvio.app.core.ui.NuvioMediaDialog
import androidx.compose.material.icons.rounded.Tv
import nuvio.composeapp.generated.resources.tv_cast_action
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import nuvio.composeapp.generated.resources.action_play
import nuvio.composeapp.generated.resources.episodes_cd_watched
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioActionLabel
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.NuvioSectionLabel
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioTypeScale
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.heightIn
import nuvio.composeapp.generated.resources.action_delete_confirm_message
import nuvio.composeapp.generated.resources.compose_settings_root_downloads_title
import nuvio.composeapp.generated.resources.downloads_delete_message
import nuvio.composeapp.generated.resources.downloads_delete_title
import nuvio.composeapp.generated.resources.downloads_empty_message
import nuvio.composeapp.generated.resources.downloads_empty_title
import nuvio.composeapp.generated.resources.downloads_episodes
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
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun DownloadsScreen(
    onBack: () -> Unit,
    onOpenDownload: (DownloadItem) -> Unit,
    onOpenDetails: (DownloadItem) -> Unit,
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

    val queueEntries by SeasonDownloadQueue.entries.collectAsStateWithLifecycle()
    val queueHolds by SeasonDownloadQueue.holds.collectAsStateWithLifecycle()
    var selectedShowId by rememberSaveable(initialShowId) { mutableStateOf(initialShowId) }
    var actionsItemId by rememberSaveable { mutableStateOf<String?>(null) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var deleteItemId by rememberSaveable { mutableStateOf<String?>(null) }
    var showSheetMetaId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteShowMetaId by rememberSaveable { mutableStateOf<String?>(null) }
    val openSubtitleLibrary = com.nuvio.app.features.player.rememberSubtitleLibrary(null)
    val openTvCast = com.nuvio.app.features.player.rememberTvSeasonCastOpener()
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
    val profile = com.nuvio.app.features.profiles.ProfileRepository.activeProfileId
    var manage by remember(profile, selectedShowId) { mutableStateOf(false) }
    var selectedSeason by remember(profile, selectedShowId) { mutableStateOf<Int?>(null) }
    val showEpisodes = remember(uiState.items, selectedShowId) {
        uiState.items.filter { it.isEpisode && it.parentMetaId == selectedShowId }.sortedForSeriesDownloads()
    }
    if (manage && selectedShowId != null) {
        ManageEpisodes(showEpisodes, selectedSeason, selectedShowTitle.orEmpty(), watchStatusOf,
            queueEntries.filter { it.parentMetaId == selectedShowId && it.profileId == profile && it.downloadId == null },
            onClose = { manage = false })
    }
    val onOpenActions: (DownloadItem) -> Unit = { actionsItemId = it.id }

    PlatformBackHandler(enabled = selectedShowId != null && onBackFromShow == null) {
        selectedShowId = null
    }

    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val columns = if (width >= 1300.dp) 3 else if (width >= 860.dp) 2 else 1
    val watchById = remember(showEpisodes, watchStatusOf) { showEpisodes.associate { it.id to watchStatusOf(it) } }
    val next = remember(showEpisodes, watchById) { showEpisodes.nextDownload { watchById.getValue(it.id) } }
    val seasons = showEpisodes.mapNotNull { it.seasonNumber }.distinct()
    var chosenSeason by rememberSaveable(profile, selectedShowId) { mutableStateOf<Int?>(null) }
    val visibleSeason = chosenSeason?.takeIf { it in seasons } ?: next?.seasonNumber ?: seasons.firstOrNull()
    NuvioScreen {
        stickyHeader {
            NuvioScreenHeader(
                title = if (selectedShowId == null) {
                    stringResource(Res.string.compose_settings_root_downloads_title)
                } else {
                    selectedShowTitle ?: stringResource(Res.string.downloads_show_downloads)
                },
                onBack = {
                    if (selectedShowId != null) {
                        onBackFromShow?.invoke() ?: run { selectedShowId = null }
                    } else {
                        onBack()
                    }
                },
                actions = {
                    if (selectedShowId == null && openSubtitleLibrary != null) {
                        TextButton(onClick = openSubtitleLibrary) { Text(stringResource(Res.string.plus_library)) }
                    }
                    if (selectedShowId != null) {
                        TextButton(onClick = { selectedSeason = null; manage = true }) {
                            Text(stringResource(Res.string.plus_select))
                        }
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = stringResource(Res.string.downloads_settings_title),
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
                        )
                    }
                },
            )
        }

        val showId = selectedShowId
        if (showId == null) {
            seasonQueueContent(entries = queueEntries, holds = queueHolds, showPauseAll = uiState.activeItems.isEmpty())
            downloadsRootContent(
                cast = openTvCast,
                items = uiState.items,
                allPaused = queueHolds.allPaused(profile),
                speeds = speeds,
                watchStatusOf = watchStatusOf,
                onPlay = onOpenDownload,
                onOpenShow = { item ->
                    onNavigateToShow?.invoke(item.parentMetaId, item.title) ?: run { selectedShowId = item.parentMetaId }
                },
                onOpenShowActions = { item -> showSheetMetaId = item.parentMetaId },
                onOpenActions = onOpenActions,
            )
        } else {
            seasonQueueContent(
                entries = queueEntries.filter { it.parentMetaId == showId && it.profileId == profile },
                holds = queueHolds,
                showPauseAll = false,
            )
            downloadsShowContent(
                cast = openTvCast,
                episodes = showEpisodes,
                columns = columns,
                visibleSeason = visibleSeason,
                onSeason = { chosenSeason = it },
                seasons = seasons,
                manageSeason = { selectedSeason = it; manage = true },
                speeds = speeds,
                watchStatusOf = { watchById.getValue(it.id) },
                onPlay = onOpenDownload,
                onOpenActions = onOpenActions,
            )
        }
    }

    if (showSettings) {
        DownloadSettingsSheet(onDismiss = { showSettings = false }, showSubtitleLibraryAction = selectedShowId != null)
    }

    val actionsItem = actionsItemId?.let { id -> uiState.items.firstOrNull { it.id == id } }
    DownloadActionSheet(
        item = actionsItem,
        watchStatus = actionsItem?.let(watchStatusOf) ?: DownloadWatchStatus(),
        onDismiss = { actionsItemId = null },
        onPlay = { actionsItem?.let(onOpenDownload) },
        onCastToTv = openTvCast?.let { opener ->
            actionsItem?.takeIf { it.isPlayable }?.let { item ->
                if (item.isEpisode) {
                    val seriesEpisodes = uiState.items
                        .filter { it.isEpisode && it.parentMetaId == item.parentMetaId && it.isPlayable }
                        .sortedForSeriesDownloads()
                    val idx = seriesEpisodes.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
                    val action: () -> Unit = { opener(seriesEpisodes.ifEmpty { listOf(item) }, idx) }
                    action
                } else {
                    val action: () -> Unit = { opener(listOf(item), 0) }
                    action
                }
            }
        },
        onToggleTransfer = { actionsItem?.toggleTransfer() },
        onOpenDetails = { actionsItem?.let(onOpenDetails) },
        onDelete = { deleteItemId = actionsItem?.id },
    )

    val deleteItem = deleteItemId?.let { id -> uiState.items.firstOrNull { it.id == id } }
    if (deleteItem != null) {
        DeleteDownloadDialog(
            item = deleteItem,
            onConfirm = {
                DownloadsRepository.deleteSelected(listOf(deleteItem))
                deleteItemId = null
            },
            onDismiss = { deleteItemId = null },
        )
    }

    val showSheetEpisodes = showSheetMetaId?.let { metaId ->
        uiState.items.filter { it.isEpisode && it.parentMetaId == metaId }
    }?.takeIf { it.isNotEmpty() }
    if (showSheetEpisodes != null) {
        val cover = showSheetEpisodes.first()
        val playableEpisodes = showSheetEpisodes.filter { it.isPlayable }.sortedForSeriesDownloads()
        val startIndex = playableEpisodes.nextDownload(watchStatusOf)?.let { playableEpisodes.indexOf(it) } ?: 0
        DownloadedShowSheet(
            title = cover.title,
            onDismiss = { showSheetMetaId = null },
            onOpenEpisodes = {
                onNavigateToShow?.invoke(cover.parentMetaId, cover.title) ?: run { selectedShowId = cover.parentMetaId }
            },
            onCastToTv = openTvCast?.takeIf { playableEpisodes.isNotEmpty() }?.let { opener ->
                { opener(playableEpisodes, startIndex) }
            },
            onOpenDetails = { onOpenDetails(cover) },
            onDeleteAll = { deleteShowMetaId = cover.parentMetaId },
        )
    }

    val deleteShowEpisodes = deleteShowMetaId?.let { metaId ->
        uiState.items.filter { it.isEpisode && it.parentMetaId == metaId }
    }?.takeIf { it.isNotEmpty() }
    if (deleteShowEpisodes != null) {
        DeleteDownloadsDialog(
            name = deleteShowEpisodes.first().title,
            items = deleteShowEpisodes,
            onDismiss = { deleteShowMetaId = null },
        )
    }
}

private fun LazyListScope.downloadsRootContent(
    cast: ((List<DownloadItem>, Int) -> Unit)?,
    items: List<DownloadItem>,
    allPaused: Boolean,
    speeds: Map<String, Long>,
    watchStatusOf: (DownloadItem) -> DownloadWatchStatus,
    onPlay: (DownloadItem) -> Unit,
    onOpenShow: (DownloadItem) -> Unit,
    onOpenShowActions: (DownloadItem) -> Unit,
    onOpenActions: (DownloadItem) -> Unit,
) {
    if (items.isEmpty()) {
        item(key = "empty") {
            DownloadsEmptyState(
                title = stringResource(Res.string.downloads_empty_title),
                message = stringResource(Res.string.downloads_empty_message),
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
            // Pause all holds every download of this profile, season queue included, until resumed.
            SectionHeader(
                title = stringResource(Res.string.downloads_section_active),
                actionText = stringResource(if (allPaused) Res.string.downloads_resume_all else Res.string.downloads_pause_all),
                onAction = { if (allPaused) SeasonDownloadQueue.resumeAll() else SeasonDownloadQueue.pauseAll() },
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

    val movies = entries.filterIsInstance<DownloadedEntry.Movie>()
    val shows = entries.filterIsInstance<DownloadedEntry.Show>()
    if (movies.isNotEmpty() && shows.isNotEmpty()) {
        item(key = "downloaded_movies_header") {
            SectionHeader(
                title = stringResource(
                    Res.string.library_downloads_group_header,
                    stringResource(Res.string.library_media_movies),
                    movies.size,
                ),
            )
        }
        items(items = movies, key = { it.key }) { entry ->
            DownloadedMovieRow(
                cast = cast,
                item = entry.item,
                watchStatus = watchStatusOf(entry.item),
                onPlay = { onPlay(entry.item) },
                onOpenActions = { onOpenActions(entry.item) },
            )
        }
        item(key = "downloaded_series_header") {
            SectionHeader(
                title = stringResource(
                    Res.string.library_downloads_group_header,
                    stringResource(Res.string.library_media_series),
                    shows.size,
                ),
            )
        }
        items(items = shows, key = { it.key }) { entry ->
            DownloadedShowRow(
                cover = entry.episodes.first(),
                episodeCount = entry.episodes.size,
                sizeBytes = entry.episodes.sumOf { it.sizeOnDiskBytes },
                downloadingCount = entry.downloadingCount,
                onOpen = { onOpenShow(entry.episodes.first()) },
                onOpenActions = { onOpenShowActions(entry.episodes.first()) },
            )
        }
    } else if (entries.isNotEmpty()) {
        item(key = "downloaded_header") {
            SectionHeader(title = stringResource(Res.string.downloads_section_downloaded))
        }
        items(items = entries, key = { it.key }) { entry ->
            when (entry) {
                is DownloadedEntry.Movie -> DownloadedMovieRow(
                    cast = cast,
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
                    onOpenActions = { onOpenShowActions(entry.episodes.first()) },
                )
            }
        }
    }
}

internal fun LazyListScope.downloadsSettingsContent(
    preferences: DownloadPreferencesState,
    onChooseFolder: (() -> Unit)?,
) {
    item(key = "downloads-settings") {
        DownloadSettingsCard(preferences = preferences, onChooseFolder = onChooseFolder)
    }
}

/** Download location, Wi-Fi only and subtitle languages. */
@Composable
internal fun DownloadSettingsCard(
    preferences: DownloadPreferencesState,
    onChooseFolder: (() -> Unit)?,
    showSubtitleLibraryAction: Boolean = true,
    modifier: Modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.nuvio.colors.surfaceCard,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.size(12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(Res.string.downloads_settings_location),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.nuvio.colors.textPrimary,
                    )
                    Text(
                        text = preferences.folderLabel?.takeIf { preferences.folderUri != null }
                            ?: stringResource(Res.string.downloads_settings_location_internal),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.nuvio.colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (onChooseFolder != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onChooseFolder) {
                        Text(stringResource(Res.string.downloads_settings_location_change))
                    }
                    if (preferences.folderUri != null) {
                        TextButton(onClick = { DownloadPreferences.setFolder(null, null) }) {
                            Text(stringResource(Res.string.downloads_settings_location_reset))
                        }
                    }
                }
                Text(
                    text = stringResource(Res.string.downloads_settings_location_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                // The whole row is the switch: a bigger target, and screen readers read its title.
                modifier = Modifier.toggleable(
                    value = preferences.wifiOnly,
                    role = Role.Switch,
                    onValueChange = { DownloadPreferences.setWifiOnly(it) },
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(Res.string.downloads_settings_wifi_only),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.nuvio.colors.textPrimary,
                    )
                    Text(
                        text = stringResource(Res.string.downloads_settings_wifi_only_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.nuvio.colors.textSecondary,
                    )
                }
                Switch(
                    checked = preferences.wifiOnly,
                    onCheckedChange = null,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier.toggleable(
                    value = preferences.allSubtitleLanguages,
                    role = Role.Switch,
                    onValueChange = DownloadPreferences::setAllSubtitleLanguages,
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(Res.string.downloads_settings_subtitles_all),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.nuvio.colors.textPrimary,
                    )
                    Text(
                        text = stringResource(Res.string.downloads_settings_subtitles_all_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.nuvio.colors.textSecondary,
                    )
                }
                Switch(checked = preferences.allSubtitleLanguages, onCheckedChange = null)
            }
            com.nuvio.app.features.player.DownloadAutoSyncSettingRow()
            val openSubtitleLibrary = if (showSubtitleLibraryAction) {
                com.nuvio.app.features.player.rememberSubtitleLibrary(null)
            } else null
            if (openSubtitleLibrary != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = openSubtitleLibrary) {
                        Text(stringResource(Res.string.plus_library))
                    }
                }
            }
        }
    }
}

/** "Pause all" while something may run; "Resume all" while pause all holds the downloads. */
@Composable
private fun PauseAllButton(allPaused: Boolean) {
    TextButton(onClick = { if (allPaused) SeasonDownloadQueue.resumeAll() else SeasonDownloadQueue.pauseAll() }) {
        Text(stringResource(if (allPaused) Res.string.downloads_resume_all else Res.string.downloads_pause_all))
    }
}

internal fun LazyListScope.seasonQueueContent(
    entries: List<SeasonQueueEntry>,
    holds: SeasonQueueHolds,
    showPauseAll: Boolean,
) {
    // Episodes already downloading are listed with the other active downloads. A paused one stays
    // here too, with what paused it, and can be removed from the queue.
    val pending = entries.filter { it.state != SeasonQueueEntryState.Downloading }
    if (pending.isEmpty()) return
    item(key = "season-queue-title") {
        // On a narrow screen the buttons go under the title instead of squeezing it.
        val activeProfile = com.nuvio.app.features.profiles.ProfileRepository.activeProfileId
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            NuvioSectionLabel(text = stringResource(Res.string.downloads_section_queue))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (showPauseAll) PauseAllButton(holds.allPaused(activeProfile))
                TextButton(onClick = { SeasonDownloadQueue.clear() }) {
                    Text(stringResource(Res.string.downloads_queue_clear))
                }
            }
        }
    }
    // One group per season, in queue order, each with its own pause.
    pending.groupBy { it.seasonKey() }.forEach { (key, seasonEntries) ->
        val seasonPaused = key in holds.pausedSeasons
        item(key = "queue-season-${key.parentMetaId}-${key.seasonNumber}") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val seasonLabel = key.seasonNumber.toString().padStart(2, '0')
                // The show's title may be long or in another script: it is cut on its own, so the
                // season and its paused state always show.
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = seasonEntries.first().title,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(
                            if (seasonPaused) Res.string.downloads_queue_season_paused else Res.string.downloads_queue_season,
                            seasonLabel,
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (seasonPaused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                IconButton(
                    onClick = {
                        if (seasonPaused) SeasonDownloadQueue.resumeSeason(key.parentMetaId, key.seasonNumber)
                        else SeasonDownloadQueue.pauseSeason(key.parentMetaId, key.seasonNumber)
                    },
                ) {
                    Icon(
                        imageVector = if (seasonPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        contentDescription = stringResource(
                            if (seasonPaused) Res.string.downloads_queue_resume_season else Res.string.downloads_queue_pause_season,
                        ),
                    )
                }
            }
        }
        seasonQueueEntries(seasonEntries)
    }
}

private fun LazyListScope.seasonQueueEntries(pending: List<SeasonQueueEntry>) {
    items(items = pending, key = { "queue-${it.id}" }) { entry ->
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.nuvio.colors.surfaceCard,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val episodeLabel = stringResource(
                        Res.string.downloads_queue_episode,
                        entry.seasonNumber.toString().padStart(2, '0'),
                        entry.episodeNumber.toString().padStart(2, '0'),
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = entry.title,
                            modifier = Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = episodeLabel,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                        )
                    }
                    entry.episodeTitle?.takeIf { it.isNotBlank() }?.let { episodeTitle ->
                        Text(
                            text = episodeTitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = stringResource(
                            when (entry.state) {
                                SeasonQueueEntryState.Waiting -> Res.string.downloads_queue_waiting
                                SeasonQueueEntryState.Searching -> Res.string.downloads_queue_searching
                                SeasonQueueEntryState.Downloading -> Res.string.downloads_queue_downloading
                                SeasonQueueEntryState.NeedsChoice -> Res.string.downloads_queue_needs_choice
                                SeasonQueueEntryState.Paused -> when (entry.pausedBy) {
                                    SeasonPauseScope.Episode -> Res.string.downloads_queue_paused
                                    SeasonPauseScope.Season -> Res.string.downloads_queue_paused_season
                                    SeasonPauseScope.All -> Res.string.downloads_queue_paused_all
                                }
                                SeasonQueueEntryState.Resuming -> Res.string.downloads_queue_resuming
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (entry.state == SeasonQueueEntryState.NeedsChoice) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    if (entry.state == SeasonQueueEntryState.Searching) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 4.dp, end = 10.dp))
                    }
                }
                if (entry.state == SeasonQueueEntryState.NeedsChoice) {
                    IconButton(onClick = { SeasonDownloadQueue.retry(entry.id) }) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(Res.string.downloads_queue_retry),
                        )
                    }
                }
                // Also while searching: remove() stops that search, so the episode is never
                // downloaded and the rest of the queue goes on (queue harness r7).
                IconButton(onClick = { SeasonDownloadQueue.remove(entry.id) }) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = stringResource(Res.string.downloads_queue_remove),
                    )
                }
            }
        }
    }
}

private fun LazyListScope.downloadsShowContent(
    cast: ((List<DownloadItem>, Int) -> Unit)?,
    manageSeason: (Int) -> Unit,
    columns: Int,
    visibleSeason: Int?,
    seasons: List<Int>,
    onSeason: (Int) -> Unit,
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
    val playableEpisodes = episodes.filter { it.isPlayable }.sortedForSeriesDownloads()

    val seasonEpisodes = episodes.filter { it.seasonNumber == visibleSeason }
    val next = seasonEpisodes.nextDownload(watchStatusOf)
    val indices = playableEpisodes.mapIndexed { index, item -> item.id to index }.toMap()
    if (seasons.size > 1) item("season-picker") {
        val state = rememberLazyListState(initialFirstVisibleItemIndex = seasons.indexOfFirst { it == visibleSeason }.coerceAtLeast(0))
        LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(seasons, key = { it }) { number ->
                FilterChip(
                    selected = visibleSeason == number,
                    onClick = { onSeason(number) },
                    label = {
                        Text(if (number == 0) stringResource(Res.string.episodes_specials)
                            else stringResource(Res.string.episodes_season, number))
                    },
                )
            }
        }
    }
    val effectiveSeason = visibleSeason ?: seasons.firstOrNull() ?: 0
    item("season_$effectiveSeason") {
        val watched = seasonEpisodes.count { watchStatusOf(it).isWatched }
        SectionHeader(
            actionText = stringResource(Res.string.plus_manage),
            onAction = { manageSeason(effectiveSeason) },
            title = if (effectiveSeason == 0) stringResource(Res.string.episodes_specials)
                else stringResource(Res.string.episodes_season, effectiveSeason),
            detail = listOf(
                pluralStringResource(Res.plurals.downloads_episodes, seasonEpisodes.size, seasonEpisodes.size),
                stringResource(Res.string.downloads_watched_count, watched),
                formatBytes(seasonEpisodes.sumOf { it.sizeOnDiskBytes }),
            ).joinToString(DownloadTextSeparator),
        )
    }
    if (next != null) item("next_${next.id}") {
        val status = watchStatusOf(next)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onPlay(next) }) {
                Icon(Icons.Rounded.PlayArrow, null)
                Text(
                    listOfNotNull(
                        stringResource(if (status.progress > 0f) Res.string.action_resume else Res.string.action_play),
                        next.episodeCode(),
                    ).joinToString(" · "),
                )
            }
            if (cast != null) IconButton(onClick = { cast(playableEpisodes, indices.getValue(next.id)) }) {
                Icon(Icons.Rounded.Tv, stringResource(Res.string.tv_cast_action), tint = MaterialTheme.nuvio.colors.textPrimary)
            }
            watchStatusText(status)?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.nuvio.colors.textSecondary) }
        }
    }
    items(seasonEpisodes.chunked(columns), key = { "episode-row:${it.first().id}" }) { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            row.forEach { item ->
                androidx.compose.runtime.key(item.id) {
                    Box(Modifier.weight(1f)) {
                        if (item.status == DownloadStatus.Completed) {
                            DownloadedEpisodeRow(
                                cast = cast, item = item, watchStatus = watchStatusOf(item),
                                onPlay = { onPlay(item) }, onOpenActions = { onOpenActions(item) },
                                castPlaylist = playableEpisodes, castIndex = indices[item.id] ?: 0,
                                highlighted = item.id == next?.id,
                            )
                        } else {
                            ActiveDownloadRow(
                                item = item, speedBytesPerSecond = speeds[item.id], inShowPage = true,
                                onToggle = item::toggleTransfer, onOpenActions = { onOpenActions(item) },
                            )
                        }
                    }
                }
            }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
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
        Column(Modifier.weight(1f)) {
            NuvioSectionLabel(text = title)
            if (actionText != null && detail != null) Text(detail, style = MaterialTheme.nuvioTypeScale.bodySm, color = MaterialTheme.nuvio.colors.textSecondary)
        }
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
    }
}

@Composable
internal fun DeleteDownloadDialog(
    item: DownloadItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val name = listOfNotNull(item.title, item.episodeCode()).joinToString(" ")
    val sizeBytes = item.sizeOnDiskBytes
    NuvioStatusModal(
        title = stringResource(Res.string.downloads_delete_title, name),
        message = if (sizeBytes > 0L) {
            stringResource(Res.string.downloads_delete_message, formatBytes(sizeBytes))
        } else {
            stringResource(Res.string.action_delete_confirm_message)
        },
        isVisible = true,
        destructive = true,
        confirmText = stringResource(Res.string.action_delete),
        dismissText = stringResource(Res.string.action_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

private sealed interface DownloadedEntry {
    val key: String
    val addedAtEpochMs: Long

    data class Movie(val item: DownloadItem) : DownloadedEntry {
        override val key: String get() = item.id
        override val addedAtEpochMs: Long get() = maxOf(item.updatedAtEpochMs, item.createdAtEpochMs)
    }

    data class Show(
        val episodes: List<DownloadItem>,
        val downloadingCount: Int,
    ) : DownloadedEntry {
        override val key: String get() = "show:${episodes.first().parentMetaId}"
        override val addedAtEpochMs: Long get() = episodes.maxOf { maxOf(it.updatedAtEpochMs, it.createdAtEpochMs) }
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

internal fun DownloadItem.toggleTransfer() {
    when (status) {
        DownloadStatus.Downloading -> DownloadsRepository.pauseDownload(id)
        DownloadStatus.Paused -> DownloadsRepository.resumeDownload(id)
        DownloadStatus.Failed -> DownloadsRepository.retryDownload(id)
        DownloadStatus.Completed -> Unit
    }
}

@Composable
private fun ManageEpisodes(
    episodes: List<DownloadItem>,
    season: Int?,
    title: String,
    status: (DownloadItem) -> DownloadWatchStatus,
    pending: List<SeasonQueueEntry>,
    onClose: () -> Unit,
) {
    val visible = episodes.filter { season == null || it.seasonNumber == season }
    var ids by remember { mutableStateOf(emptySet<String>()) }
    val chosen = visible.filter { it.id in ids }
    val waiting = pending.filter { season != null && it.seasonNumber == season }
    var cancelWaiting by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<List<DownloadItem>?>(null) }
    var stopIds by remember { mutableStateOf(emptySet<String>()) }
    val frozen = confirm
    val seasonLabel = when (season) {
        null -> null
        0 -> stringResource(Res.string.episodes_specials)
        else -> stringResource(Res.string.episodes_season, season)
    }
    val heading = if (seasonLabel == null) title else "$title · $seasonLabel"
    if (frozen != null) {
        NuvioMediaDialog(
            onDismissRequest = { confirm = null },
            title = { Text(heading) },
            text = {
                Text(
                    if (frozen.isEmpty() && stopIds.isNotEmpty()) {
                        stringResource(Res.string.plus_stop_waiting, stopIds.size)
                    } else {
                        stringResource(
                            Res.string.plus_confirm,
                            frozen.size,
                            formatBytes(frozen.sumOf { it.sizeOnDiskBytes }),
                            stopIds.size,
                        )
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = { DownloadsRepository.deleteSelected(frozen, stopIds); onClose() }) {
                    Text(stringResource(Res.string.action_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirm = null }) { Text(stringResource(Res.string.action_cancel)) }
            },
        )
        return
    }
    val allSelected = visible.isNotEmpty() && chosen.size == visible.size
    val watchedSelected = visible.isNotEmpty() &&
        visible.filter { status(it).isWatched }.map { it.id }.toSet().let { it.isNotEmpty() && ids == it }
    NuvioMediaDialog(
        onDismissRequest = onClose,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(heading, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    text = "${chosen.size}/${visible.size} · ${formatBytes(chosen.sumOf { it.sizeOnDiskBytes })}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = allSelected,
                        onClick = {
                            ids = if (allSelected) emptySet() else visible.map { it.id }.toSet()
                        },
                        label = {
                            Text(stringResource(if (allSelected) Res.string.plus_none else Res.string.plus_all))
                        },
                    )
                    if (visible.any { status(it).isWatched }) {
                        FilterChip(
                            selected = watchedSelected,
                            onClick = {
                                ids = visible.filter { status(it).isWatched }.map { it.id }.toSet()
                                cancelWaiting = false
                            },
                            label = { Text(stringResource(Res.string.plus_watched)) },
                        )
                    }
                    if (chosen.any { it.status == DownloadStatus.Downloading }) {
                        FilterChip(
                            selected = false,
                            onClick = { chosen.forEach { DownloadsRepository.pauseDownload(it.id) } },
                            label = { Text(stringResource(Res.string.compose_action_pause)) },
                        )
                    }
                    if (chosen.any { it.status == DownloadStatus.Paused || it.status == DownloadStatus.Failed }) {
                        FilterChip(
                            selected = false,
                            onClick = { chosen.forEach { DownloadsRepository.resumeDownload(it.id) } },
                            label = { Text(stringResource(Res.string.action_resume)) },
                        )
                    }
                }
                if (waiting.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.nuvio.colors.surfaceCard,
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(cancelWaiting, role = Role.Checkbox) { cancelWaiting = it },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(cancelWaiting, null)
                            Text(
                                text = stringResource(Res.string.plus_stop_waiting, waiting.size),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                }
                LazyColumn(
                    modifier = Modifier.heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(visible, key = { it.id }) { episode ->
                        val checked = episode.id in ids
                        val episodeStatus = status(episode)
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (checked) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.13f)
                            } else {
                                MaterialTheme.nuvio.colors.surfaceCard
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .toggleable(checked, role = Role.Checkbox) {
                                    ids = if (it) ids + episode.id else ids - episode.id
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked, null)
                                Column(
                                    modifier = Modifier.weight(1f).padding(start = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = episode.episodeLabel() ?: episode.episodeDisplayTitle(),
                                        color = MaterialTheme.nuvio.colors.textPrimary,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val metaParts = listOfNotNull(
                                        formatBytes(episode.sizeOnDiskBytes).takeIf { episode.sizeOnDiskBytes > 0L },
                                        watchStatusText(episodeStatus),
                                    )
                                    if (metaParts.isNotEmpty()) {
                                        Text(
                                            text = metaParts.joinToString(DownloadTextSeparator),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = chosen.isNotEmpty() || (cancelWaiting && waiting.isNotEmpty()),
                onClick = {
                    stopIds = if (cancelWaiting) waiting.map { it.id }.toSet() else emptySet()
                    confirm = chosen
                },
            ) {
                Text(
                    text = if (chosen.isEmpty() && cancelWaiting && waiting.isNotEmpty()) {
                        stringResource(Res.string.plus_stop_waiting, waiting.size)
                    } else {
                        "${stringResource(Res.string.action_delete)} (${chosen.size}) · ${formatBytes(chosen.sumOf { it.sizeOnDiskBytes })}"
                    },
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(Res.string.action_cancel)) } },
    )
}
