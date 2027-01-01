package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.nuvio.app.features.p2p.P2pStreamingState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal const val LOADING_ISSUE_REPORT_DELAY_MS = 45_000L

internal enum class PlaybackIssueReportStatus { Idle, Sending, Sent, Failed }

internal data class PlaybackIssueReportAction(
    val status: PlaybackIssueReportStatus,
    val reportId: String?,
    val loadingSeconds: Int?,
    val onSubmit: () -> Unit,
    val reportError: String? = null,
)

internal class PlaybackIssueReportSession(
    private val scope: CoroutineScope,
    val diagnostics: PlaybackIssueDiagnostics = PlaybackIssueDiagnostics(),
) {
    var status by mutableStateOf(PlaybackIssueReportStatus.Idle)
        private set
    var reportId by mutableStateOf<String?>(null)
        private set
    var showPlaybackCode by mutableStateOf(false)
        private set
    var reportError by mutableStateOf<String?>(null)
        private set
    var loadingSeconds by mutableStateOf<Int?>(null)
        private set

    suspend fun awaitLongLoading() {
        delay((LOADING_ISSUE_REPORT_DELAY_MS - diagnostics.elapsedMs).coerceAtLeast(0L))
        if (!diagnostics.hasFirstFrame) {
            loadingSeconds = (diagnostics.elapsedMs.coerceAtLeast(LOADING_ISSUE_REPORT_DELAY_MS) / 1000L).toInt()
        }
    }

    fun submit(send: suspend () -> Result<String>) {
        if (!scope.isActive || status == PlaybackIssueReportStatus.Sending || status == PlaybackIssueReportStatus.Sent) return
        status = PlaybackIssueReportStatus.Sending
        reportError = null
        scope.launch {
            val result = try {
                send()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Engine exceptions can include the source URL. Use the localized fallback.
                Result.failure(IllegalStateException())
            }
            if (!isActive) return@launch
            reportId = result.getOrNull()
            reportError = result.exceptionOrNull()?.message.reportText(240)
            status = if (reportId != null) PlaybackIssueReportStatus.Sent else PlaybackIssueReportStatus.Failed
            if (status == PlaybackIssueReportStatus.Sent) {
                // The code belongs to this submission, even if the toolbar is recreated.
                showPlaybackCode = true
                delay(5_000L)
                showPlaybackCode = false
            }
        }
    }
}

/** Disposing this key cancels the timer and request. A late result cannot mark a different source sent. */
@Composable
internal fun PlayerScreenRuntime.rememberPlaybackIssueSession(
    engine: AndroidPlaybackEngine,
    message: String?,
    progress: Float?,
): PlaybackIssueReportSession? {
    if (!playerSettingsUiState.playbackIssueReportsEnabled) return null
    return key(
        profileId, args.launchId, activePlaybackKey, engine,
        activeSourceAudioUrl, activeSourceHeaders, activeSourceResponseHeaders,
    ) {
        val reportScope = rememberCoroutineScope()
        val session = remember {
            // In-place episode and engine changes start their own timing window.
            val launchDelay = args.launchId
                ?.takeIf { activeVideoId == videoId && activeSourceUrl == sourceUrl && playbackEngineOverride == null }
                ?.let(PlayerLaunchStore::launchAgeMs) ?: 0L
            PlaybackIssueReportSession(reportScope, PlaybackIssueDiagnostics(launchDelayMs = launchDelay))
        }
        val diagnostics = session.diagnostics
        val connecting = if (activeTorrentInfoHash != null) p2pStreamingState as? P2pStreamingState.Connecting else null
        val waiting = !initialLoadCompleted && errorMessage == null
        if (waiting && playerSettingsUiState.showLoadingOverlay) {
            LaunchedEffect(session) { session.awaitLongLoading() }
        }
        val phase = when {
            errorMessage != null -> "error"
            !waiting -> null
            connecting != null -> "torrent_${connecting.phase}"
            activeTorrentInfoHash != null && p2pResolvedSourceUrl == null -> "torrent_starting_engine"
            playerController == null -> "building_player"
            engine.reportName() == "MVP_PLAYER" -> if (playbackSnapshot.isOpening) "mpv_starting" else "mpv_buffering"
            playbackSnapshot.isOpening -> "starting_stream"
            else -> "buffering_before_first_frame"
        }
        if (phase != null) {
            SideEffect {
                diagnostics.stage(phase, errorMessage ?: message, progress, engine.reportName())
            }
        }
        session
    }
}

internal fun PlayerScreenRuntime.reportAction(
    session: PlaybackIssueReportSession,
    engine: AndroidPlaybackEngine,
): PlaybackIssueReportAction {
    val identity = activePlaybackKey
    return PlaybackIssueReportAction(
        status = session.status,
        reportId = session.reportId.takeIf {
            session.showPlaybackCode || !initialLoadCompleted || errorMessage != null
        },
        reportError = session.reportError,
        loadingSeconds = session.loadingSeconds.takeIf {
            !initialLoadCompleted && !session.diagnostics.hasFirstFrame && errorMessage == null
        },
        onSubmit = {
            if (playerSettingsUiState.playbackIssueReportsEnabled && activePlaybackKey == identity) {
                controlsActivityTick++
                session.submit {
                    submitPlaybackIssueReport(buildPlaybackIssueReport(session.diagnostics, engine))
                }
            }
        },
    )
}
