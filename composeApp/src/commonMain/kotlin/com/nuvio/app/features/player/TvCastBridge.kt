package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

internal data class TvCastStreamRequest(
    val title: String,
    val sourceUrl: String,
    val sourceHeaders: Map<String, String> = emptyMap(),
    val initialPositionMs: Long = 0L,
    val contentType: String? = null,
    val parentMetaId: String = "",
    val parentMetaType: String = "",
    val videoId: String = "",
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
    val logo: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val externalSubtitles: List<StreamSubtitle> = emptyList(),
    val streamTitle: String? = null,
    val providerName: String = "",
    val streamType: String? = null,
    val sourceFilename: String? = null,
)

internal data class TvResumeOnTabletRequest(
    val downloadItem: DownloadItem? = null,
    val streamRequest: TvCastStreamRequest? = null,
    val positionMs: Long = 0L,
)

internal object TvResumeBridge {
    private val _requests = MutableSharedFlow<TvResumeOnTabletRequest>(extraBufferCapacity = 4)
    val requests = _requests.asSharedFlow()

    fun requestResume(request: TvResumeOnTabletRequest) {
        _requests.tryEmit(request)
    }
}

@Composable
internal expect fun rememberTvCastOpener(): ((List<DownloadItem>) -> Unit)?

@Composable
internal expect fun rememberTvSeasonCastOpener(): ((List<DownloadItem>, initialEpisode: Int) -> Unit)?

@Composable
internal expect fun rememberTvCastStreamOpener(): ((TvCastStreamRequest) -> Unit)?

@Composable
internal expect fun rememberTvReceiverLauncher(): (() -> Unit)?
