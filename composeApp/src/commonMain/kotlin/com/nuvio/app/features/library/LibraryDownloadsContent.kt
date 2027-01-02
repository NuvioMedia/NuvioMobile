package com.nuvio.app.features.library

import com.nuvio.app.features.downloads.DownloadWatchStatus
import com.nuvio.app.features.downloads.nextDownload
import com.nuvio.app.features.downloads.episodeCode
import com.nuvio.app.features.downloads.sortedForSeriesDownloads
import com.nuvio.app.core.ui.NuvioProgressBar
import com.nuvio.app.core.ui.NuvioAnimatedWatchedBadge
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tv
import nuvio.composeapp.generated.resources.tv_cast_action
import nuvio.composeapp.generated.resources.tv_cast_season_action
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.NuvioCardDepthSurface
import com.nuvio.app.core.ui.nuvioCardDepth
import com.nuvio.app.core.ui.posterCardClickable
import com.nuvio.app.core.ui.rememberPosterCardStyleUiState
import com.nuvio.app.features.downloads.ActiveDownloadRow
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadTextSeparator
import com.nuvio.app.features.downloads.SeasonDownloadQueue
import com.nuvio.app.features.downloads.SeasonQueueEntry
import com.nuvio.app.features.downloads.SeasonQueueHolds
import com.nuvio.app.features.downloads.formatBytes
import com.nuvio.app.features.downloads.seasonQueueContent
import com.nuvio.app.features.downloads.sizeOnDiskBytes
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** One poster in the library's Downloads tab: a movie, or a show with all of its episodes. */
internal data class LibraryDownloadEntry(
    val metaId: String,
    val metaType: String,
    val title: String,
    val poster: String?,
    val isSeries: Boolean,
    val completed: List<DownloadItem>,
    val active: List<DownloadItem>,
    val queuedCount: Int,
    val lastChangedEpochMs: Long,
) {
    /** Overall progress of the running transfers, or null when a size is unknown. */
    val activeProgress: Float?
        get() {
            val running = active.filter { it.status != DownloadStatus.Failed }
            if (running.isEmpty()) return null
            val total = running.sumOf { it.totalBytes?.takeIf { size -> size > 0L } ?: return null }
            return (running.sumOf { it.downloadedBytes }.toFloat() / total).coerceIn(0f, 1f)
        }

    /** Stable identity: the same id can belong to a movie and to a show of another add-on. */
    val key: String
        get() = "$metaType:$metaId"

    val failedCount: Int
        get() = active.count { it.status == DownloadStatus.Failed }

    /** The single finished copy to play, or null when there is none or several to choose from. */
    val playableMovie: DownloadItem?
        get() = completed.filter(DownloadItem::isPlayable).singleOrNull()?.takeIf { !isSeries }

    val activeState: DownloadStatus?
        get() = when {
            active.any { it.status == DownloadStatus.Downloading } -> DownloadStatus.Downloading
            active.any { it.status == DownloadStatus.Paused } -> DownloadStatus.Paused
            active.any { it.status == DownloadStatus.Failed } -> DownloadStatus.Failed
            else -> null
        }
}

/**
 * Groups downloads and season-queue entries by title, newest activity first. Episodes of a show
 * share its poster, so a season shows up once.
 */
internal fun buildLibraryDownloadEntries(
    items: List<DownloadItem>,
    queue: List<SeasonQueueEntry>,
): List<LibraryDownloadEntry> {
    // One pass each (not a filter per title), keyed by type and id.
    val downloadsByKey = items.groupBy { it.parentMetaType to it.parentMetaId }
    val queuedByKey = queue.groupBy { it.parentMetaType to it.parentMetaId }
    val keys = LinkedHashSet<Pair<String, String>>().apply {
        addAll(downloadsByKey.keys)
        addAll(queuedByKey.keys)
    }
    return keys.mapNotNull { key ->
        val (type, id) = key
        val downloads = downloadsByKey[key].orEmpty()
        val queued = queuedByKey[key].orEmpty()
        val newest = downloads.maxByOrNull { it.updatedAtEpochMs }
        val title = newest?.title ?: queued.firstOrNull()?.title ?: return@mapNotNull null
        LibraryDownloadEntry(
            metaId = id,
            metaType = type,
            title = title,
            poster = downloads.firstNotNullOfOrNull { it.poster?.takeIf(String::isNotBlank) }
                ?: queued.firstNotNullOfOrNull { it.poster?.takeIf(String::isNotBlank) },
            isSeries = queued.isNotEmpty() || downloads.any(DownloadItem::isEpisode),
            completed = downloads.filter { it.status == DownloadStatus.Completed },
            active = downloads.filter { it.status != DownloadStatus.Completed },
            queuedCount = queued.size,
            lastChangedEpochMs = maxOf(
                newest?.updatedAtEpochMs ?: 0L,
                downloads.maxOfOrNull { it.createdAtEpochMs } ?: 0L,
            ),
        )
    }.sortedWith(
        compareByDescending<LibraryDownloadEntry> { it.active.isNotEmpty() || it.queuedCount > 0 }
            .thenByDescending { it.lastChangedEpochMs },
    )
}

/**
 * The library's Downloads tab is the whole download manager: a summary row with pause all and the
 * download settings, the season queue, then every title as a poster (running ones with progress).
 * A movie poster opens its actions. Its play button is a direct shortcut.
 */
internal fun LazyListScope.libraryDownloadsContent(
    entries: List<LibraryDownloadEntry>,
    queue: List<SeasonQueueEntry>,
    holds: SeasonQueueHolds,
    columns: Int,
    onSettingsClick: () -> Unit,
    onEntryClick: (LibraryDownloadEntry) -> Unit,
    onEntryLongClick: (LibraryDownloadEntry) -> Unit,
    onCast: ((List<DownloadItem>) -> Unit)? = null,
    activeDownloads: List<DownloadItem> = emptyList(),
    speeds: Map<String, Long> = emptyMap(),
    onToggleTransfer: (DownloadItem) -> Unit = {},
    onItemActions: (DownloadItem) -> Unit = {},
    groupByMediaType: Boolean = false,
    statuses: Map<String, DownloadWatchStatus> = emptyMap(),
) {
    item(key = "library-downloads-summary") {
        LibraryDownloadsSummary(
            entries = entries,
            canPauseAll = entries.any { it.active.isNotEmpty() } || queue.isNotEmpty(),
            allPaused = holds.allPaused(com.nuvio.app.features.profiles.ProfileRepository.activeProfileId),
            onSettingsClick = onSettingsClick,
            modifier = libraryContentTransitionModifier().padding(horizontal = 16.dp),
        )
    }
    if (activeDownloads.isNotEmpty()) {
        item(key = "library-downloads-active-header") {
            LibraryDownloadsGroupHeader(
                label = stringResource(
                    Res.string.library_downloads_group_header,
                    stringResource(Res.string.downloads_section_active),
                    activeDownloads.size,
                ),
                modifier = libraryContentTransitionModifier().padding(horizontal = 16.dp),
            )
        }
        items(
            items = activeDownloads,
            key = { item -> "library-active:${item.id}" },
        ) { item ->
            Surface(
                modifier = libraryContentTransitionModifier()
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.nuvio.colors.surfaceCard,
            ) {
                Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    ActiveDownloadRow(
                        item = item,
                        speedBytesPerSecond = speeds[item.id],
                        inShowPage = false,
                        onToggle = { onToggleTransfer(item) },
                        onOpenActions = { onItemActions(item) },
                    )
                }
            }
        }
    }
    seasonQueueContent(entries = queue, holds = holds, showPauseAll = false)
    if (entries.isEmpty()) {
        item(key = "library-downloads-empty") {
            Column(
                modifier = libraryContentTransitionModifier()
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(Res.string.downloads_empty_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(Res.string.library_downloads_empty_message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
        return
    }
    val activeKeys = activeDownloads.mapTo(mutableSetOf()) { it.parentMetaType to it.parentMetaId }
    val gridEntries = entries.filter { it.completed.isNotEmpty() || (it.metaType to it.metaId) !in activeKeys }
    val movieEntries = if (groupByMediaType) gridEntries.filterNot { it.isSeries } else emptyList()
    val seriesEntries = if (groupByMediaType) gridEntries.filter { it.isSeries } else emptyList()
    if (groupByMediaType && movieEntries.isNotEmpty() && seriesEntries.isNotEmpty()) {
        libraryDownloadPosterGrid(
            statuses = statuses,
            sectionKey = "movies",
            sectionEntries = movieEntries,
            columns = columns,
            headerLabel = {
                stringResource(
                    Res.string.library_downloads_group_header,
                    stringResource(Res.string.library_media_movies),
                    movieEntries.size,
                )
            },
            onEntryClick = onEntryClick,
            onEntryLongClick = onEntryLongClick,
            onCast = onCast,
        )
        libraryDownloadPosterGrid(
            statuses = statuses,
            sectionKey = "series",
            sectionEntries = seriesEntries,
            columns = columns,
            headerLabel = {
                stringResource(
                    Res.string.library_downloads_group_header,
                    stringResource(Res.string.library_media_series),
                    seriesEntries.size,
                )
            },
            onEntryClick = onEntryClick,
            onEntryLongClick = onEntryLongClick,
            onCast = onCast,
        )
    } else if (gridEntries.isNotEmpty()) {
        libraryDownloadPosterGrid(
            statuses = statuses,
            sectionKey = "all",
            sectionEntries = gridEntries,
            columns = columns,
            headerLabel = null,
            onEntryClick = onEntryClick,
            onEntryLongClick = onEntryLongClick,
            onCast = onCast,
        )
    }
}

private fun LazyListScope.libraryDownloadPosterGrid(
    statuses: Map<String, DownloadWatchStatus>,
    sectionKey: String,
    sectionEntries: List<LibraryDownloadEntry>,
    columns: Int,
    headerLabel: (@Composable () -> String)?,
    onEntryClick: (LibraryDownloadEntry) -> Unit,
    onEntryLongClick: (LibraryDownloadEntry) -> Unit,
    onCast: ((List<DownloadItem>) -> Unit)? = null,
) {
    if (headerLabel != null) {
        item(key = "library-downloads-header-$sectionKey") {
            LibraryDownloadsGroupHeader(
                label = headerLabel(),
                modifier = libraryContentTransitionModifier().padding(horizontal = 16.dp),
            )
        }
    }
    items(
        items = sectionEntries.chunked(columns),
        key = { row -> "library-downloads:$sectionKey:${row.first().key}" },
    ) { row ->
        Row(
            modifier = libraryContentTransitionModifier()
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            row.forEach { entry ->
                DownloadPosterTile(
                    statuses = statuses,
                    onCast = onCast,
                    entry = entry,
                    modifier = Modifier.weight(1f),
                    onClick = { onEntryClick(entry) },
                    onLongClick = { onEntryLongClick(entry) },
                )
            }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun LibraryDownloadsGroupHeader(
    label: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = label,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp),
    )
}

@Composable
private fun LibraryDownloadsSummary(
    entries: List<LibraryDownloadEntry>,
    canPauseAll: Boolean,
    allPaused: Boolean,
    onSettingsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sizeBytes = entries.sumOf { entry ->
        entry.completed.sumOf { it.sizeOnDiskBytes } + entry.active.sumOf { it.sizeOnDiskBytes }
    }
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = listOfNotNull(
                pluralStringResource(Res.plurals.downloads_titles, entries.size, entries.size),
                formatBytes(sizeBytes).takeIf { sizeBytes > 0L },
            ).joinToString(DownloadTextSeparator),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (canPauseAll || allPaused) {
            TextButton(onClick = { if (allPaused) SeasonDownloadQueue.resumeAll() else SeasonDownloadQueue.pauseAll() }) {
                Text(stringResource(if (allPaused) Res.string.downloads_resume_all else Res.string.downloads_pause_all))
            }
        }

        IconButton(onClick = onSettingsClick) {
            Icon(
                imageVector = Icons.Rounded.Settings,
                contentDescription = stringResource(Res.string.downloads_settings_title),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DownloadPosterTile(
    statuses: Map<String, DownloadWatchStatus>,
    onCast: ((List<DownloadItem>) -> Unit)?,
    entry: LibraryDownloadEntry,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    @Suppress("NAME_SHADOWING") // Nuvio Plus: content languages
    val entry = com.nuvio.app.features.tmdb.rememberContentLanguageEntry(entry)
    val style = rememberPosterCardStyleUiState()
    val shape = RoundedCornerShape(style.cornerRadiusDp.dp)
    val state = entry.activeState
    val playable = entry.completed.filter { it.isPlayable }.sortedForSeriesDownloads()
    val upcoming = playable.nextDownload { statuses[it.id] ?: DownloadWatchStatus() }
    val finished = playable.isNotEmpty() && playable.all { statuses[it.id]?.isWatched == true }
    val watching = upcoming?.let { statuses[it.id]?.progress } ?: 0f
    val detail = listOfNotNull(
        downloadEntryDetail(entry),
        when {
            entry.isSeries && upcoming != null && watching > 0f -> upcoming.episodeCode()
            finished -> stringResource(Res.string.episodes_cd_watched)
            entry.isSeries && playable.any { statuses[it.id]?.isWatched == true } -> upcoming?.episodeCode()
            watching > 0f -> "${(watching * 100).toInt()}%"
            else -> null
        },
    ).joinToString(DownloadTextSeparator)
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.68f)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surface)
                .nuvioCardDepth(shape = shape, surface = NuvioCardDepthSurface.Posters)
                .posterCardClickable(
                    onClick = onClick,
                    onLongClick = onLongClick,
                    zoomImageUrl = entry.poster,
                    zoomCornerRadius = style.cornerRadiusDp.dp,
                )
                // The poster is what a screen reader focuses and activates: it reads the title and
                // the state, not only the badge's icon or colour.
                .semantics { contentDescription = "${entry.title}, $detail" },
        ) {
            com.nuvio.app.core.poster.CustomPosterUrlRepository.ensureLoaded()
            val posterPattern by com.nuvio.app.core.poster.CustomPosterUrlRepository.pattern.collectAsStateWithLifecycle()
            val posterScreens by com.nuvio.app.core.poster.CustomPosterUrlRepository.enabledScreens.collectAsStateWithLifecycle()
            val resolvedPoster = androidx.compose.runtime.remember(entry.metaId, entry.metaType, entry.poster, posterPattern, posterScreens) {
                val activePattern = if (com.nuvio.app.core.poster.CustomPosterScreen.LIBRARY in posterScreens) posterPattern else ""
                val custom = if (activePattern.isBlank()) null else {
                    com.nuvio.app.core.poster.CustomPosterUrlResolver.resolve(
                        pattern = activePattern,
                        ids = com.nuvio.app.core.poster.CustomPosterUrlResolver.extractIds(entry.metaId),
                        type = if (entry.metaType.equals("movie", ignoreCase = true)) "movie" else "series",
                    )
                }
                custom ?: entry.poster
            }
            if (resolvedPoster != null) {
                AsyncImage(
                    model = resolvedPoster,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else {
                // No poster (local or unknown title): a quiet placeholder instead of an empty card.
                Icon(
                    imageVector = if (entry.isSeries) Icons.Rounded.Tv else Icons.Rounded.Movie,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.align(Alignment.Center).size(40.dp),
                )
            }
            val badge = when {
                state == DownloadStatus.Downloading -> Icons.Rounded.Download
                state == DownloadStatus.Paused -> Icons.Rounded.Pause
                state == DownloadStatus.Failed -> Icons.Rounded.ErrorOutline
                entry.queuedCount > 0 -> Icons.Rounded.Schedule
                else -> null
            }
            if (badge != null) {
                PosterBadge(
                    icon = badge,
                    tint = if (state == DownloadStatus.Failed) MaterialTheme.colorScheme.error else Color.White,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                )
            }
            IconButton(
                onClick = onLongClick,
                modifier = Modifier.align(Alignment.TopEnd),
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .background(Color.Black.copy(alpha = 0.6f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(Res.string.details_actions_menu_label),
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            if (badge == null) NuvioAnimatedWatchedBadge(
                isVisible = finished, modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
            )
            if (watching > 0f && state == null) NuvioProgressBar(
                progress = watching, modifier = Modifier.align(Alignment.BottomCenter).padding(6.dp),
            )
            if (onCast != null && state == null && (entry.playableMovie != null || entry.isSeries && entry.completed.any { it.isPlayable })) {
                IconButton(
                    onClick = { onCast(entry.completed.filter { it.isPlayable }.sortedForSeriesDownloads()) },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = if (watching > 0f) 14.dp else 6.dp),
                ) {
                    Box(Modifier.size(36.dp).background(Color.Black.copy(alpha = 0.76f), CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Tv, stringResource(if (entry.isSeries) Res.string.tv_cast_season_action else Res.string.tv_cast_action),
                            tint = Color.White, modifier = Modifier.size(21.dp))
                    }
                }
            }
            if (state == DownloadStatus.Downloading || state == DownloadStatus.Paused) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))))
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                ) {
                    val progress = entry.activeProgress
                    if (progress != null) {
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = Color.White.copy(alpha = 0.25f),
                        )
                    } else if (state == DownloadStatus.Downloading) {
                        // Size not known yet: moving bar while it really downloads.
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = Color.White.copy(alpha = 0.25f),
                        )
                    } else {
                        // Paused with no known progress: a still, empty track (a moving bar said "working").
                        Box(
                            Modifier.fillMaxWidth().height(4.dp).clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.25f)),
                        )
                    }
                }
            }
        }
        if (!style.hideLabelsEnabled) {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = if (state == DownloadStatus.Failed) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PosterBadge(icon: ImageVector, tint: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(26.dp)
            .background(Color.Black.copy(alpha = 0.6f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun downloadEntryDetail(entry: LibraryDownloadEntry): String {
    val progress = entry.activeProgress?.let { "${(it * 100).toInt()}%" }
    // A failed episode stays visible while another one is downloading.
    val failed = entry.failedCount.takeIf { it > 0 && entry.activeState != DownloadStatus.Failed }
        ?.let { stringResource(Res.string.library_downloads_failed_count, it) }
    return when (entry.activeState) {
        // The percentage comes first: on a narrow card the line is cut at the end, and the reference
        // screenshot (English phone) showed "Downloading • …" with the percentage cut off.
        DownloadStatus.Downloading -> listOfNotNull(progress, stringResource(Res.string.downloads_queue_downloading), failed)
            .joinToString(" • ")
        DownloadStatus.Paused -> listOfNotNull(progress, stringResource(Res.string.library_downloads_paused), failed)
            .joinToString(" • ")
        DownloadStatus.Failed -> stringResource(Res.string.downloads_status_failed)
        else -> when {
            entry.queuedCount > 0 && entry.completed.isEmpty() -> stringResource(Res.string.downloads_queue_waiting)
            entry.isSeries -> pluralStringResource(Res.plurals.downloads_episodes, entry.completed.size, entry.completed.size)
            else -> stringResource(Res.string.library_downloads_movie)
        }
    }
}
