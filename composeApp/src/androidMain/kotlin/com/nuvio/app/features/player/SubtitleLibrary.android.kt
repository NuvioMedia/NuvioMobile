package com.nuvio.app.features.player

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.downloads.DownloadSubtitles
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

internal data class LibraryVideo(
    val target: LocalSubtitleTarget,
    val name: String,
    val season: Int?,
    val episode: Int?,
) {
    val label get() = if (season == null || episode == null) name else "$name · S$season E$episode"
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
        var saved by remember { mutableStateOf<List<LibraryVideo>>(emptyList()) }
        LaunchedEffect(selected) { saved = withContext(Dispatchers.IO) { device.recordedVideos(profile) } }
        val catalog = remember(saved, videos) { (saved + videos).distinctBy { it.target } }
        val video = selected
        if (video == null) {
            var query by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { open = false },
                title = { Text(stringResource(Res.string.plus_library)) },
                text = {
                    Column {
                        OutlinedTextField(query, { query = it }, singleLine = true,
                            label = { Text(stringResource(Res.string.plus_find)) })
                        if (catalog.isEmpty()) Text(stringResource(Res.string.plus_empty))
                        LazyColumn(Modifier.heightIn(max = 400.dp)) {
                            items(catalog.filter { it.label.contains(query.trim(), true) }) { row ->
                                TextButton(onClick = { selected = row }) { Text(row.label) }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(Res.string.action_close)) } },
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
    LaunchedEffect(refresh, uri) {
        try {
            rows = withContext(Dispatchers.IO) {
                buildList {
                    device.copies(target).forEach { add(LibraryRow(it.url, it.fileName)) }
                    if (uri != null) DownloadSubtitles.localSubtitles(uri).forEach {
                        add(LibraryRow(it.url, it.language + " · " + it.url.substringAfterLast('/'), download = uri))
                    }
                    if (season != null) personal.seasonRecords(season).forEach { (episode, file) ->
                        add(LibraryRow(file.url, file.fileName, episode))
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
    val pending = confirm
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(pending.name) },
            text = { Text(stringResource(Res.string.plus_remove_copy)) },
            confirmButton = { TextButton(onClick = { confirm = null; remove(pending) }) { Text(stringResource(Res.string.action_delete)) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(Res.string.action_cancel)) } },
        )
    } else AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(video.label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                if (error) Text(stringResource(Res.string.subtitle_load_from_device_failed), color = MaterialTheme.colorScheme.error)
                if (busy) LinearProgressIndicator()
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    item {
                        if (uri != null || season != null) TextButton(enabled = !busy, onClick = { editing = true }) {
                            Text(stringResource(Res.string.subtitle_improve))
                        }
                        if (pickFile != null) TextButton(enabled = !busy, onClick = pickFile) { Text(stringResource(Res.string.subtitle_load_from_device)) }
                        if (addSeason != null) TextButton(enabled = !busy, onClick = addSeason) { Text(stringResource(Res.string.personal_subtitle_import)) }
                        if (rows.isEmpty()) Text(stringResource(Res.string.plus_no_copies))
                    }
                    items(rows) { row ->
                        val selected = (player?.selectedAddonSubtitle?.url ?: target.devicePreference()?.addonSubtitleUrl) == row.url
                        val source = when {
                            row.episode != null -> "$personalLabel · E${row.episode}"
                            row.download != null -> stringResource(Res.string.compose_settings_root_downloads_title)
                            else -> label
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(source, style = MaterialTheme.typography.labelSmall)
                                Text(row.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            if (row.episode == null && row.download == null) {
                                TextButton(enabled = !busy && !selected, onClick = {
                                    scope.launch {
                                        if (DeviceSubtitleStorage.validate(target, row.url)) use(PickedLocalSubtitle(row.url, row.name))
                                        else error = true
                                    }
                                }) { Text(if (selected) "✓" else stringResource(Res.string.plus_use)) }
                            }
                            TextButton(enabled = !busy, onClick = { confirm = row }) {
                                Text(stringResource(Res.string.action_delete), color = MaterialTheme.colorScheme.error)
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
