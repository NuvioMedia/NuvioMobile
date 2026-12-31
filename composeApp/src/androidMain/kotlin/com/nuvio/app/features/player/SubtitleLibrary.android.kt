package com.nuvio.app.features.player

import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.downloads.DownloadItem
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.downloads.DocumentDownloads
import com.nuvio.app.features.downloads.DownloadSubtitles
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import java.io.File
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

internal data class LibraryVideo(
    val target: LocalSubtitleTarget,
    val name: String,
    val season: Int?,
    val episode: Int?,
) {
    val label get() = if (season == null || episode == null) name else "$name · S$season E$episode"
}

// History and catalog entries identify possible import destinations, not evidence of a saved file.
// Read each season manifest once, including episodes whose video has since been removed.
internal fun savedSubtitleVideos(
    profile: Int,
    catalog: List<LibraryVideo>,
    downloads: List<DownloadItem>,
    device: DeviceSubtitleStore,
    personal: PersonalSubtitleStore,
): List<LibraryVideo> {
    val local = downloads.filter { it.isPlayable }.groupBy { LocalSubtitleTarget(profile, it.parentMetaId, it.videoId) }
    val candidates = catalog.filter { it.target.profileId == profile }.distinctBy { it.target }
    val saved = candidates.filter { video ->
        device.copies(video.target).isNotEmpty() || local[video.target].orEmpty().any { item ->
            item.localFileUri?.let { DownloadSubtitles.localSubtitles(it).isNotEmpty() } == true
        }
    }.toMutableList()
    candidates.filter { it.season != null && it.episode != null }
        .groupBy { it.target.parentMetaId to requireNotNull(it.season) }.forEach { (id, videos) ->
            val episodes = videos.associateBy { it.episode }
            val season = PersonalSubtitleSeason(profile, id.first, id.second, videos.mapNotNull { it.episode }.toSet())
            personal.seasonRecords(season).forEach { (number, record) ->
                if (runCatching { File(URI(record.url)).isFile }.getOrDefault(false)) {
                    saved += episodes[number] ?: LibraryVideo(
                        season.key(number).fileTarget, videos.first().name, id.second, number,
                    )
                }
            }
        }
    return saved.distinctBy { it.target }
}

private data class LibraryRow(
    val url: String,
    val name: String,
    val episode: Int? = null,
    val download: String? = null,
)

@Composable
internal actual fun rememberSubtitleLibrary(player: PlayerScreenRuntime?): (() -> Unit)? {
    val profile = player?.profileId ?: ProfileRepository.activeProfileId
    val current = player?.let { LibraryVideo(it.localSubtitleTarget, it.title, it.activeSeasonNumber, it.activeEpisodeNumber) }
    if (player != null && current != null) {
        val improved = stringResource(Res.string.subtitle_improve)
        LaunchedEffect(player, current) {
            editorApplied.collect { (key, copy) ->
                if (key == player.localSubtitleTarget && key.profileId == ProfileRepository.activeProfileId)
                    player.attachDeviceSubtitle(copy.toAddonSubtitle(improved))
            }
        }
    }
    var open by remember(profile, current) { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val device = remember(context) {
        DeviceSubtitleStorage.initialize(context)
        DeviceSubtitleStorage.requireStore()
    }
    if (player != null) RestoreSmart(player)
    val generation = remember(profile, current) { device.generation(profile) }
    if (player != null && current != null && player.deviceSubtitleRestoreTarget == current.target &&
        player.deviceSubtitles.isNotEmpty()) {
        val tracks = player.deviceSubtitles
        LaunchedEffect(current, tracks) {
            withContext(Dispatchers.IO) {
                device.recordVideo(current, generation)
                tracks.filterNot { it.isPersonalSubtitle }.forEach {
                    device.labelCopy(current.target, PickedLocalSubtitle(it.url, it.display), generation)
                }
            }
        }
    }
    if (open && ProfileRepository.activeProfileId == profile) {
        var selected by remember { mutableStateOf(current) }
        val downloads = DownloadsRepository.uiState.collectAsState().value.items
        val history = WatchProgressRepository.uiState.collectAsState().value.entries
        val videos = remember(downloads, history, profile) {
            downloads.map { LibraryVideo(LocalSubtitleTarget(profile, it.parentMetaId, it.videoId),
                it.title, it.seasonNumber, it.episodeNumber) } +
                history.map {
                    LibraryVideo(LocalSubtitleTarget(profile, it.parentMetaId, it.videoId),
                        it.title, it.seasonNumber, it.episodeNumber)
                }
        }
        var recorded by remember(profile) { mutableStateOf<List<LibraryVideo>>(emptyList()) }
        var saved by remember(profile) { mutableStateOf<List<LibraryVideo>>(emptyList()) }
        var scanning by remember(profile) { mutableStateOf(true) }
        var scanFailed by remember(profile) { mutableStateOf(false) }
        var adding by remember(profile) { mutableStateOf(false) }
        var work by remember(profile) { mutableStateOf<String?>(null) }
        var seasonFilter by remember(profile) { mutableStateOf<Int?>(null) }
        var query by remember(profile) { mutableStateOf("") }
        var mediaFilter by remember(profile) { mutableIntStateOf(0) }
        val ready = downloads.filter { it.isPlayable }
        LaunchedEffect(selected, videos, ready, profile) {
            if (selected != null) return@LaunchedEffect
            scanning = true
            scanFailed = false
            try {
                recorded = withContext(Dispatchers.IO) { device.recordedVideos(profile) }
                val candidates = videos + recorded
                saved = withContext(Dispatchers.IO) {
                    savedSubtitleVideos(profile, candidates, ready, device, PersonalSubtitleStorage.requireStore())
                }
                if (!adding && saved.none { it.target.parentMetaId == work && it.season == seasonFilter }) seasonFilter = null
                if (!adding && saved.none { it.target.parentMetaId == work }) work = null
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { scanFailed = true }
            finally { scanning = false }
        }
        val catalog = (videos + recorded + saved).distinctBy { it.target }
        val video = selected
        if (video == null) {
            val trimmed = query.trim()
            val available = if (adding) videos.distinctBy { it.target } else saved
            val filtered = available.filter { item ->
                val movie = item.season == null || item.episode == null
                (mediaFilter == 0 || (mediaFilter == 1) == movie) &&
                    (trimmed.isEmpty() || item.label.contains(trimmed, ignoreCase = true))
            }
            val nested = filtered.filter { it.target.parentMetaId == work && it.episode != null && it.season != null }
            val seasons = nested.mapNotNull { it.season }.distinct().sorted()
            val shownSeason = seasonFilter?.takeIf { it in seasons } ?: seasons.firstOrNull()
            val roots = filtered.distinctBy {
                if (it.episode == null || it.season == null) "film:${it.target.videoId}:${it.target.parentMetaId}"
                else "series:${it.target.parentMetaId}"
            }
            val visible = if (work == null) roots else nested.filter { it.season == shownSeason }.sortedBy { it.episode }
            fun back() {
                if (work != null) { work = null; seasonFilter = null }
                else if (adding) { adding = false; query = ""; mediaFilter = 0 }
                else open = false
            }
            AlertDialog(
                onDismissRequest = { back() },
                containerColor = MaterialTheme.nuvio.colors.surfaceCard,
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Subtitles,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(nested.firstOrNull()?.name ?: stringResource(if (adding) Res.string.plus_add_track else Res.string.plus_library), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (work == null) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            leadingIcon = {
                                Icon(imageVector = Icons.Rounded.Search, contentDescription = null)
                            },
                            label = { Text(stringResource(if (adding) Res.string.plus_find else Res.string.plus_search_saved)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (catalog.any { it.season == null } && catalog.any { it.season != null }) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = mediaFilter == 0,
                                    onClick = { mediaFilter = 0 },
                                    label = { Text(stringResource(Res.string.library_media_all)) },
                                )
                                FilterChip(
                                    selected = mediaFilter == 1,
                                    onClick = { mediaFilter = 1 },
                                    label = { Text(stringResource(Res.string.library_media_movies)) },
                                )
                                FilterChip(
                                    selected = mediaFilter == 2,
                                    onClick = { mediaFilter = 2 },
                                    label = { Text(stringResource(Res.string.library_media_series)) },
                                )
                            }
                        }
                        } else {
                            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(seasons) { number ->
                                    FilterChip(
                                        selected = number == shownSeason,
                                        onClick = { seasonFilter = number },
                                        label = { Text(if (number == 0) stringResource(Res.string.episodes_specials)
                                            else stringResource(Res.string.episodes_season, number)) },
                                    )
                                }
                            }
                        }
                        if (scanFailed) Text(stringResource(Res.string.subtitle_load_from_device_failed))
                        if (scanning && !adding) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else if (visible.isEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = stringResource(
                                        if (adding) Res.string.plus_empty else Res.string.subtitle_library_empty_hint,
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.heightIn(max = 380.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(visible, key = { "${it.target.profileId}:${it.target.parentMetaId}:${it.target.videoId}" }) { row ->
                                    val isEpisode = row.season != null && row.episode != null
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable {
                                                if (work == null && isEpisode) work = row.target.parentMetaId
                                                else selected = row
                                            },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Icon(
                                                imageVector = if (isEpisode) Icons.Rounded.Tv else Icons.Rounded.Movie,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(20.dp),
                                            )
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                            ) {
                                                Text(
                                                    text = if (work == null) row.name else row.label.substringAfterLast(" · "),
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                if (isEpisode && work == null) {
                                                    val count = filtered.count { it.target.parentMetaId == row.target.parentMetaId && it.episode != null }
                                                    Text(
                                                        text = org.jetbrains.compose.resources.pluralStringResource(Res.plurals.downloads_episodes, count, count),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { back() }) {
                        Text(stringResource(if (work != null || adding) Res.string.action_back else Res.string.action_close))
                    }
                },
                dismissButton = {
                    if (work == null && !adding) TextButton(onClick = { adding = true; query = ""; mediaFilter = 0 }) {
                        Text(stringResource(Res.string.plus_add_track))
                    }
                },
            )
        } else key(video) {
            val season = player?.personalSubtitleSeason ?: video.season?.let { number ->
                PersonalSubtitleSeason(profile, video.target.parentMetaId, number, catalog.filter {
                    it.target.parentMetaId == video.target.parentMetaId && it.season == number
                }.mapNotNull { it.episode }.toSet())
            }
            val uri = downloads.firstOrNull { it.isPlayable && it.parentMetaId == video.target.parentMetaId &&
                it.videoId == video.target.videoId }?.localFileUri
            LibraryDetails(video, season, uri, player, generation) {
                if (player == null) selected = null else open = false
            }
        }
    }
    return { open = true }
}

@Composable
private fun LibraryDetails(
    video: LibraryVideo,
    season: PersonalSubtitleSeason?,
    uri: String?,
    player: PlayerScreenRuntime?,
    generation: Long,
    close: () -> Unit,
) {
    val target = video.target
    val context = LocalContext.current
    val openTvCast = rememberTvCastOpener()
    val downloadsSnapshot = DownloadsRepository.uiState.collectAsState().value.items
    val matchingDownload = remember(downloadsSnapshot, target) {
        downloadsSnapshot.firstOrNull {
            it.isPlayable && it.parentMetaId == target.parentMetaId && it.videoId == target.videoId
        }
    }
    val device = DeviceSubtitleStorage.requireStore()
    val personal = PersonalSubtitleStorage.requireStore()
    val revision = remember { personal.generation(target.profileId) }
    val scope = rememberCoroutineScope()
    val label = stringResource(Res.string.subtitle_device_source)
    val personalLabel = stringResource(Res.string.personal_subtitle_source)
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf<List<LibraryRow>>(emptyList()) }
    var confirm by remember { mutableStateOf<LibraryRow?>(null) }
    var exportTarget by remember { mutableStateOf<LibraryRow?>(null) }
    fun current() = ProfileRepository.activeProfileId == target.profileId &&
        generation == device.generation(target.profileId) && (player == null || player.localSubtitleTarget == target)
    fun rememberVideo() {
        scope.launch(Dispatchers.IO) { device.recordVideo(video, generation) }
    }
    fun use(copy: PickedLocalSubtitle) {
        if (!current()) return
        val track = copy.toAddonSubtitle(label)
        if (player != null) player.attachDeviceSubtitle(track)
        else PlayerTrackPreferenceStorage.saveDeviceSubtitle(target.preferenceKey, PersistedPlayerTrackPreference(
            subtitleType = PersistedSubtitleSelectionType.DEVICE, subtitleName = copy.fileName,
            subtitleLanguage = track.language, addonSubtitleUrl = copy.url))
        rememberVideo()
        scope.launch {
            withContext(Dispatchers.IO) { device.labelCopy(target, copy, generation) }
            refresh++
        }
    }
    val pickFile = rememberLocalSubtitlePicker(target) { result ->
        result.onSuccess { use(it) }.onFailure { error = true }
    }
    val addSeason = rememberSeasonSubtitlePicker(season, onImported = {
        if (current()) {
            player?.onPersonalSeasonImported(it, personalLabel)
            rememberVideo()
            refresh++
        }
    }, onSeasonDeleted = {
        if (current()) { player?.onPersonalSeasonDeleted(); refresh++ }
    })
    val copies = downloadsSnapshot.filter { it.isPlayable && it.parentMetaId == target.parentMetaId &&
        it.videoId == target.videoId }.mapNotNull { it.localFileUri }.distinct()
    LaunchedEffect(refresh, uri, copies) {
        try {
            rows = withContext(Dispatchers.IO) {
                buildList {
                    device.copies(target).forEach { add(LibraryRow(it.url, it.fileName)) }
                    copies.forEach { source ->
                        DownloadSubtitles.localSubtitles(source).forEach {
                            add(LibraryRow(it.url, it.language + " · " + it.url.substringAfterLast('/'), download = source))
                        }
                    }
                    if (season != null) personal.seasonRecords(season).forEach { (episode, file) ->
                        if (episode == video.episode) add(LibraryRow(file.url, file.fileName, episode))
                    }
                }
            }
        } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { error = true }
    }
    fun remove(row: LibraryRow) {
        if (busy || !current()) return
        busy = true
        error = false
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    check(ProfileRepository.activeProfileId == target.profileId && device.generation(target.profileId) == generation)
                    when {
                        row.episode != null -> personal.deleteEpisode(requireNotNull(season), row.episode, row.url, revision)
                        row.download != null -> {
                            check(DownloadsRepository.uiState.value.items.any { it.isPlayable && it.localFileUri == row.download &&
                                it.parentMetaId == target.parentMetaId && it.videoId == target.videoId })
                            DownloadSubtitles.removeLocalTrack(row.download, row.url)
                        }
                        else -> device.deleteCopy(target, row.url, generation)
                    }
                }
                if (current()) {
                    if (row.episode != null) {
                        if (row.episode == video.episode) player?.onPersonalSeasonDeleted()
                    } else {
                        if (target.devicePreference()?.addonSubtitleUrl == row.url) {
                            PlayerTrackPreferenceStorage.saveDeviceSubtitle(target.preferenceKey, null)
                            target.clearLegacyDevicePreference()
                            PlayerTrackPreferenceStorage.saveSubtitleDelayMs(target.preferenceKey, 0)
                        }
                        PlayerTrackPreferenceStorage.saveSubtitleDelayMs(tvTrackDelayKey(target, row.url), 0)
                        player?.unbindLibraryCopy(row.url)
                    }
                    refresh++
                }
            } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    var editing by remember(video) { mutableStateOf(false) }
    if (editing) EditorDialog(video, player, uri) { editing = false; refresh++ }

    fun shareRow(row: LibraryRow, asAss: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val shareUri = withContext(Dispatchers.IO) {
                    val rawText = File(URI(row.url)).takeIf { it.isFile }?.readText() ?: return@withContext null
                    val safeBase = row.name.substringAfterLast(" · ").substringBeforeLast('.')
                        .replace(Regex("[\\\\/:*?\"<>|\\s]+"), " ").trim().ifBlank { video.name }
                    val outText = if (asAss) {
                        val style = PlayerSettingsRepository.uiState.value.subtitleStyle
                        val fontOverride = if (style.appearance.fontId.startsWith("custom-")) {
                            SubtitleFonts.installed().firstOrNull { it.id == style.appearance.fontId }?.name
                        } else null
                        exportStyledAssFromText(rawText, row.name, style, video.label, fontOverride)
                            ?: return@withContext null
                    } else {
                        rawText
                    }
                    val dir = File(context.cacheDir, "subtitles/export").apply { mkdirs() }
                    dir.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(4).forEach { it.delete() }
                    val ext = if (asAss) "ass" else "srt"
                    val outFile = File(dir, "$safeBase.$ext")
                    outFile.writeText(outText)
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
                }
                if (shareUri != null) {
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = if (asAss) "text/x-ssa" else "text/plain"
                        putExtra(Intent.EXTRA_STREAM, shareUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(sendIntent, null))
                } else {
                    error = true
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = true
            } finally {
                busy = false
            }
        }
    }

    fun saveRowBesideVideo(row: LibraryRow) {
        val downloadItem = matchingDownload
        if (downloadItem?.targetFolderUri == null) {
            scope.launch { NuvioToastController.show(getString(Res.string.subtitle_export_no_folder)) }
            return
        }
        if (busy) return
        busy = true
        scope.launch {
            try {
                val ok = withContext(Dispatchers.IO) {
                    val rawText = File(URI(row.url)).takeIf { it.isFile }?.readText() ?: return@withContext false
                    val srtUri = DocumentDownloads.exportSubtitleBesideVideo(context, downloadItem, ".ar.srt", rawText)
                    val style = PlayerSettingsRepository.uiState.value.subtitleStyle
                    val fontOverride = if (style.appearance.fontId.startsWith("custom-")) {
                        SubtitleFonts.installed().firstOrNull { it.id == style.appearance.fontId }?.name
                    } else null
                    val assText = exportStyledAssFromText(rawText, row.name, style, downloadItem.title, fontOverride)
                    if (assText != null) {
                        DocumentDownloads.exportSubtitleBesideVideo(context, downloadItem, ".ar.ass", assText)
                    }
                    srtUri != null
                }
                if (ok) NuvioToastController.show(getString(Res.string.subtitle_export_saved_beside))
                else NuvioToastController.show(getString(Res.string.subtitle_export_no_folder))
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = true
            } finally {
                busy = false
            }
        }
    }

    val pending = confirm
    val exporting = exportTarget
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(pending.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = { Text(stringResource(Res.string.plus_remove_copy)) },
            confirmButton = {
                TextButton(onClick = { confirm = null; remove(pending) }) {
                    Text(stringResource(Res.string.action_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirm = null }) { Text(stringResource(Res.string.action_cancel)) }
            },
        )
    } else if (exporting != null) {
        AlertDialog(
            onDismissRequest = { exportTarget = null },
            title = { Text(stringResource(Res.string.subtitle_export_action)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(exporting.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    FilledTonalButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { exportTarget = null; shareRow(exporting, asAss = true) },
                    ) {
                        Text(stringResource(Res.string.subtitle_export_ass))
                    }
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { exportTarget = null; shareRow(exporting, asAss = false) },
                    ) {
                        Text(stringResource(Res.string.subtitle_export_srt))
                    }
                    if (matchingDownload != null) {
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { exportTarget = null; saveRowBesideVideo(exporting) },
                        ) {
                            Text(stringResource(Res.string.subtitle_export_save_beside))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { exportTarget = null }) { Text(stringResource(Res.string.action_cancel)) }
            },
        )
    } else AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(video.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (video.season != null && video.episode != null) {
                    Text(
                        text = "S${video.season} · E${video.episode}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (error) {
                    Text(
                        text = stringResource(Res.string.subtitle_load_from_device_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                SmartPanel(player, video, matchingDownload, downloadsSnapshot)
                if (uri != null || season != null || pickFile != null || addSeason != null || matchingDownload != null) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (matchingDownload != null && openTvCast != null) {
                            FilledTonalButton(
                                enabled = !busy,
                                onClick = {
                                    val hadActiveTvSession = TvSession.current != null
                                    openTvCast(listOf(matchingDownload))
                                    if (hadActiveTvSession) close()
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Rounded.Tv, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(Res.string.tv_cast_action))
                            }
                        }
                        if (uri != null || season != null) {
                            FilledTonalButton(
                                enabled = !busy,
                                onClick = { editing = true },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(Res.string.subtitle_improve))
                            }
                        }
                        if (pickFile != null) {
                            OutlinedButton(
                                enabled = !busy,
                                onClick = pickFile,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(Res.string.subtitle_load_from_device))
                            }
                        }
                        if (addSeason != null) {
                            OutlinedButton(
                                enabled = !busy,
                                onClick = addSeason,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Rounded.FolderZip, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(Res.string.personal_subtitle_import))
                            }
                        }
                    }
                }
                Text(
                    text = "${stringResource(Res.string.subtitle_library_saved_tracks)} · ${rows.size}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (rows.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(Res.string.plus_no_copies),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(rows, key = { "${it.url}:${it.episode ?: -1}:${it.download.orEmpty()}" }) { row ->
                            val selected = (player?.selectedAddonSubtitle?.url ?: target.devicePreference()?.addonSubtitleUrl) == row.url
                            val source = when {
                                row.episode != null -> "$personalLabel · E${row.episode}"
                                row.download != null -> stringResource(Res.string.compose_settings_root_downloads_title)
                                else -> label
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = source,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                            if (selected) {
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                                ) {
                                                    Text(
                                                        text = stringResource(Res.string.subtitle_library_active),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }
                                        }
                                        Text(
                                            text = row.name,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (row.episode == null && row.download == null) {
                                        if (selected) {
                                            Icon(
                                                imageVector = Icons.Rounded.CheckCircle,
                                                contentDescription = stringResource(Res.string.subtitle_library_active),
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.padding(horizontal = 6.dp).size(20.dp),
                                            )
                                        } else {
                                            FilledTonalButton(
                                                enabled = !busy,
                                                onClick = {
                                                    scope.launch {
                                                        if (DeviceSubtitleStorage.validate(target, row.url)) {
                                                            use(PickedLocalSubtitle(row.url, row.name))
                                                        } else {
                                                            error = true
                                                        }
                                                    }
                                                },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            ) {
                                                Text(stringResource(Res.string.plus_use))
                                            }
                                        }
                                    }
                                    IconButton(enabled = !busy, onClick = { exportTarget = row }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Share,
                                            contentDescription = stringResource(Res.string.subtitle_export_action),
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    TextButton(enabled = !busy, onClick = { confirm = row }) {
                                        Text(stringResource(Res.string.action_delete), color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = close) { Text(stringResource(Res.string.action_close)) } },
    )
}

private fun PlayerScreenRuntime.unbindLibraryCopy(url: String) {
    val selected = selectedAddonSubtitle?.url == url
    deviceSubtitles = deviceSubtitles.filterNot { it.url == url }
    if (restoredDeviceSubtitle?.url == url) restoredDeviceSubtitle = null
    externalSubtitles = externalSubtitles.filterNot { it.url == url }
    if (selected) {
        playerController?.clearExternalSubtitleAndSelect(-1)
        selectedAddonSubtitleId = null
        selectedSubtitleIndex = -1
        useCustomSubtitles = false
        isUserExplicitSubtitleSelection = false
        preferredSubtitleSelectionApplied = false
        trackPreferenceRestoreApplied = false
        setSubtitleDelay(0)
    }
}
