package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_disc_title_failed

/**
 * Another title of the disc than its feature, an extra, plays: it is not the item, so it saves no
 * progress, sends no scrobbles or player events, and its end is not the item's.
 */
internal val PlayerScreenRuntime.isPlayingDiscExtra: Boolean
    get() = playerController?.discState?.value?.isPlayingExtra == true

internal fun PlayerScreenRuntime.openDiscTitlesPanel() {
    if (playerController?.discState?.value?.offersTitles != true) return
    showDiscTitlesPanel = true
    showSourcesPanel = false
    showEpisodesPanel = false
    showChaptersPanel = false
    controlsVisible = false
    playerController?.loadDiscTitleLanguages()
}

/** Plays another title of the disc from its start, or the feature from where it was left. */
internal fun PlayerScreenRuntime.selectDiscTitle(name: String) {
    showDiscTitlesPanel = false
    val controller = playerController ?: return
    val disc = controller.discState?.value ?: return
    if (name == disc.currentTitle) return
    // The feature's progress is saved, and its scrobble paused, before an extra takes its place.
    if (!disc.isPlayingExtra) flushWatchProgress(TrackingScrobbleAction.PAUSE)
    controller.selectDiscTitle(name)
    controlsVisible = true
}

/** The disc of the clip that plays, as the controls and the titles panel show it. */
@Composable
internal fun PlayerScreenRuntime.collectDiscState(): PlayerDiscState {
    val flow = playerController?.discState ?: return PlayerDiscState()
    return flow.collectAsStateWithLifecycle().value
}

/** An extra that failed gave way to the feature: says so. */
@Composable
internal fun PlayerScreenRuntime.DiscTitleFailureFeedback(disc: PlayerDiscState) {
    LaunchedEffect(disc.failedTitles) {
        if (disc.failedTitles == 0) return@LaunchedEffect
        showGestureFeedback(
            GestureFeedbackState(
                messageRes = Res.string.player_disc_title_failed,
                icon = GestureFeedbackIcon.Disc,
                isDanger = true,
            ),
        )
    }
}
