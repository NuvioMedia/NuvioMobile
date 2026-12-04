package com.nuvio.app.features.details

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.touchlab.kermit.Logger
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.details.components.ratingReference
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.simkl.SimklMutationRepository
import com.nuvio.app.features.simkl.SimklSyncRepository
import com.nuvio.app.features.simkl.rewatchedCatalogueEpisodesOf
import com.nuvio.app.features.simkl.simklHistoryRewatchWasRecorded
import com.nuvio.app.features.tracking.TrackingHistoryItem
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.detail_episode_marked_not_rewatched
import nuvio.composeapp.generated.resources.detail_episode_marked_rewatched
import nuvio.composeapp.generated.resources.detail_rewatch_not_recorded
import nuvio.composeapp.generated.resources.detail_rewatch_too_soon
import nuvio.composeapp.generated.resources.detail_rewatch_update_failed
import org.jetbrains.compose.resources.getString

/**
 * The episodes the running rewatch of the item has covered, in the catalogue's numbering. Empty
 * without a run, so the episode list and its menus look exactly as they did before rewatches.
 */
@Composable
internal fun rememberRewatchedEpisodes(metaId: String): Set<Pair<Int, Int>> {
    val snapshot = SimklSyncRepository.state.collectAsStateWithLifecycle().value.snapshot
    return remember(metaId, snapshot.rewatchRuns, snapshot.rewatchSessions) {
        snapshot.rewatchRuns
            .firstOrNull { run -> run.matches(metaId) }
            ?.let { run -> snapshot.rewatchSessions.rewatchedCatalogueEpisodesOf(run.contentId) }
            .orEmpty()
    }
}

internal fun Set<Pair<Int, Int>>.isRewatched(episode: MetaVideo): Boolean {
    val season = episode.season ?: return false
    val number = episode.episode ?: return false
    return (season to number) in this
}

internal object EpisodeRewatchActions {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("EpisodeRewatch")

    private val _pendingVideoIds = MutableStateFlow<Set<String>>(emptySet())
    val pendingVideoIds: StateFlow<Set<String>> = _pendingVideoIds.asStateFlow()

    /**
     * Writes an episode the account already watched into the open rewatch run.
     *
     * Only Simkl hears about this one: a rewatch is its concept, and the shared mark path would also
     * write the viewing to Trakt or MDBList. The user picked the rewatch action, so the write says
     * so; the writer still owns the mode and plan gate and pins the open run only where it can take
     * one. The local watched state does not change, so the episode stays watched after the mark.
     */
    fun markRewatched(meta: MetaDetails, episode: MetaVideo) {
        if (!begin(episode.id)) return
        scope.launch {
            try {
                val result = SimklMutationRepository.addToHistory(
                    profileId = ProfileRepository.activeProfileId,
                    items = listOf(TrackingHistoryItem(media = meta.ratingReference(episode), isRewatch = true)),
                )
                check(result.notFoundCount == 0) { "Simkl did not match the episode" }
                val rewatchStatus = result.resolutions
                    .firstOrNull { resolution -> resolution.rewatchStatus != null }
                    ?.rewatchStatus
                    ?.trim()
                    ?.lowercase()
                val message = when {
                    simklHistoryRewatchWasRecorded(rewatchStatus, result.addedCount) ->
                        Res.string.detail_episode_marked_rewatched
                    rewatchStatus == "too_soon" -> Res.string.detail_rewatch_too_soon
                    // A history write inside the 2-day gap can still echo the active session, so
                    // the missing added episode, not the status alone, says it did not book it.
                    else -> Res.string.detail_rewatch_not_recorded
                }
                NuvioToastController.show(getString(message))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                log.w(error) { "Failed to mark the episode rewatched" }
                NuvioToastController.show(getString(Res.string.detail_rewatch_update_failed))
            } finally {
                end(episode.id)
            }
        }
    }

    /**
     * Drops the visible rewatch of an episode without touching its original watch.
     *
     * The removal names the rewatch session the episode belongs to, so Simkl deletes only that
     * viewing. When the writer cannot name one, no request is sent.
     */
    fun unmarkRewatched(meta: MetaDetails, episode: MetaVideo) {
        if (!begin(episode.id)) return
        scope.launch {
            try {
                val result = SimklMutationRepository.removeRewatchFromHistory(
                    profileId = ProfileRepository.activeProfileId,
                    items = listOf(meta.ratingReference(episode)),
                )
                check(result != null && result.notFoundCount == 0) { "Simkl did not find the rewatch to remove" }
                NuvioToastController.show(getString(Res.string.detail_episode_marked_not_rewatched))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                log.w(error) { "Failed to remove the episode rewatch" }
                NuvioToastController.show(getString(Res.string.detail_rewatch_update_failed))
            }
            // The removed viewing is not gone from the account read until Simkl publishes it.
            delay(REMOVAL_REFRESH_DELAY_MS)
            SimklSyncRepository.refreshAsync(TrackingRefreshIntent.USER_INITIATED)
            end(episode.id)
        }
    }

    private const val REMOVAL_REFRESH_DELAY_MS = 1_500L

    private fun begin(videoId: String): Boolean {
        var started = false
        _pendingVideoIds.update { pending ->
            if (videoId in pending) {
                started = false
                pending
            } else {
                started = true
                pending + videoId
            }
        }
        return started
    }

    private fun end(videoId: String) {
        _pendingVideoIds.update { pending -> pending - videoId }
    }
}
