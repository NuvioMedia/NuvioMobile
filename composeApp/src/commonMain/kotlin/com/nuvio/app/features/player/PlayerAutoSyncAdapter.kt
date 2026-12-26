package com.nuvio.app.features.player

import com.nuvio.app.features.autosync.AutoSyncOverride
import com.nuvio.app.features.autosync.AutoSyncPlayerController
import com.nuvio.app.features.autosync.AutoSyncSubtitleCandidate

internal fun PlayerEngineController.setAutoSyncContent(
    contentType: String?,
    videoId: String?,
    filename: String? = null,
    episode: SubtitleEpisode?,
) {
    (this as? AutoSyncPlayerController)?.setAutoSyncContent(contentType, videoId, filename, episode)
}

internal fun PlayerEngineController.setAutoSyncSubtitleCandidates(
    candidates: List<AutoSyncSubtitleCandidate>,
) {
    (this as? AutoSyncPlayerController)?.setAutoSyncSubtitleCandidates(candidates)
}

internal fun PlayerEngineController.setSubtitleUriWithAutoSync(url: String) {
    val autoSync = this as? AutoSyncPlayerController
    if (autoSync != null) {
        autoSync.setSubtitleUriWithAutoSync(url)
    } else {
        setSubtitleUri(url)
    }
}

internal fun PlayerEngineController.setSubtitleUriWithSelectedAutoSync(url: String) {
    val autoSync = this as? AutoSyncPlayerController
    if (autoSync != null) {
        autoSync.setSubtitleUriWithSelectedAutoSync(url)
    } else {
        setSubtitleUri(url)
    }
}

internal fun PlayerEngineController.setAutoSyncAppliedListener(
    listener: ((subtitleUrl: String, delayMs: Int) -> Unit)?,
) {
    (this as? AutoSyncPlayerController)?.setAutoSyncAppliedListener(listener)
}

internal fun PlayerEngineController.setAutoSyncOverrides(overrides: Map<String, AutoSyncOverride>) {
    (this as? AutoSyncPlayerController)?.setAutoSyncOverrides(overrides)
}
