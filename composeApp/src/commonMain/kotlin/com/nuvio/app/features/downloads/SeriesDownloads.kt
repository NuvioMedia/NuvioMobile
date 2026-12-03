package com.nuvio.app.features.downloads

import com.nuvio.app.core.ui.NuvioToastController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_series_batch_none
import nuvio.composeapp.generated.resources.downloads_series_batch_result
import org.jetbrains.compose.resources.getString

internal data class SeriesDownloadEpisode(
    val videoId: String,
    val seasonNumber: Int,
    val episodeNumber: Int,
    val title: String?,
    val thumbnail: String?,
)

internal data class SeriesDownloadRequest(
    val contentType: String,
    val parentMetaId: String,
    val parentMetaType: String,
    val title: String,
    val logo: String?,
    val poster: String?,
    val background: String?,
    val episodes: List<SeriesDownloadEpisode>,
)

/**
 * Queues a whole season one episode at a time. Stream resolution stays lazy: each
 * episode searches the installed sources only when its turn comes, and episodes
 * without a plain downloadable link are skipped instead of failing the batch.
 */
internal object SeriesDownloads {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var running = false

    fun start(request: SeriesDownloadRequest) {
        if (running || request.episodes.isEmpty()) return
        running = true
        scope.launch {
            try {
                DownloadsSettingsRepository.ensureLoaded()
                val engine = DownloadsSettingsRepository.uiState.value.engine
                var queued = 0
                request.episodes.forEach { episode ->
                    val stream = runCatching {
                        SeriesDownloadResolver.resolveDownloadableStream(
                            type = request.contentType,
                            videoId = episode.videoId,
                            parentMetaId = request.parentMetaId,
                            season = episode.seasonNumber,
                            episode = episode.episodeNumber,
                        )
                    }.getOrNull() ?: return@forEach

                    val result = DownloadsRepository.enqueueFromStream(
                        contentType = request.contentType,
                        videoId = episode.videoId,
                        parentMetaId = request.parentMetaId,
                        parentMetaType = request.parentMetaType,
                        title = request.title,
                        logo = request.logo,
                        poster = request.poster,
                        background = request.background,
                        seasonNumber = episode.seasonNumber,
                        episodeNumber = episode.episodeNumber,
                        episodeTitle = episode.title,
                        episodeThumbnail = episode.thumbnail,
                        stream = stream,
                        preferredEngine = engine,
                    )
                    if (result.isQueued()) queued++
                }
                val message = if (queued == 0) {
                    getString(Res.string.downloads_series_batch_none)
                } else {
                    getString(Res.string.downloads_series_batch_result, queued, request.episodes.size)
                }
                NuvioToastController.show(message)
            } finally {
                running = false
            }
        }
    }
}

private fun DownloadEnqueueResult.isQueued(): Boolean = when (this) {
    DownloadEnqueueResult.Started,
    DownloadEnqueueResult.Replaced,
    DownloadEnqueueResult.StartedExternally -> true

    else -> false
}
