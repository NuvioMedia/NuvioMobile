package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import com.nuvio.app.features.autosync.AutoSyncPlayerController
import com.nuvio.app.features.autosync.AutoSyncPreferencesRepository
import com.nuvio.app.features.autosync.AutoSyncSubtitleCandidate
import kotlinx.coroutines.flow.collect

/** The current matcher downloads remote text; local subtitle files must stay on their own path. */
internal fun isRemoteAutoSyncSubtitle(url: String): Boolean =
    url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)

internal fun List<AddonSubtitle>.toAutoSyncCandidates(
    headersByUrl: Map<String, Map<String, String>> = emptyMap(),
): List<AutoSyncSubtitleCandidate> =
    filter { isRemoteAutoSyncSubtitle(it.url) }.map { subtitle ->
        AutoSyncSubtitleCandidate(
            url = subtitle.url,
            language = subtitle.language,
            name = subtitle.addonName?.takeIf { it.isNotBlank() } ?: subtitle.display,
            headers = headersByUrl[subtitle.url].orEmpty(),
        )
    }

private fun PlayerScreenRuntime.externalSubtitleHeadersByUrl(): Map<String, Map<String, String>> =
    externalSubtitles.associate { it.url to it.headers.orEmpty() }

private fun PlayerScreenRuntime.currentAutoSyncCandidates(): List<AutoSyncSubtitleCandidate> =
    addonSubtitles.toAutoSyncCandidates(externalSubtitleHeadersByUrl())

internal fun PlayerScreenRuntime.configureAutoSyncController(
    controller: PlayerEngineController,
) {
    controller.setAutoSyncContent(
        contentType = activeAddonSubtitleType.takeIf { it.isNotBlank() },
        videoId = activeVideoId?.takeIf { it.isNotBlank() },
    )
    controller.setAutoSyncSubtitleCandidates(currentAutoSyncCandidates())
    val target = localSubtitleTarget
    val identity = activePlaybackIdentity
    controller.setAutoSyncAppliedListener { subtitleUrl, delayMs ->
        if (localSubtitleTarget != target || activePlaybackIdentity != identity || playerController !== controller ||
            com.nuvio.app.features.profiles.ProfileRepository.activeProfileId != target.profileId
        ) return@setAutoSyncAppliedListener
        // An in-flight network result must never replace a personal or manually loaded local track.
        if (selectedAddonSubtitle?.isDeviceSubtitle == true) return@setAutoSyncAppliedListener
        val appliedSubtitle = addonSubtitles.firstOrNull { it.url == subtitleUrl }
        selectedAddonSubtitleId = appliedSubtitle?.selectionKey ?: subtitleUrl
        selectedSubtitleIndex = -1
        useCustomSubtitles = true
        preferredSubtitleSelectionApplied = true
        if (appliedSubtitle != null && isUserExplicitSubtitleSelection) {
            persistAddonSubtitlePreference(appliedSubtitle)
        }

        val appliedDelayMs = delayMs.coerceIn(
            SUBTITLE_DELAY_MIN_MS,
            SUBTITLE_DELAY_MAX_MS,
        )
        subtitleDelayMs = appliedDelayMs
        lastSubtitleDelayController = controller
        lastSubtitleDelayTarget = target
        lastAppliedSubtitleDelayMs = appliedDelayMs
        PlayerTrackPreferenceStorage.saveSubtitleDelayMs(
            localSubtitleTarget.preferenceKey,
            appliedDelayMs,
        )
    }
}

@Composable
internal fun PlayerScreenRuntime.BindAutoSyncRuntimeEffects() {
    val activeController = playerController
    DisposableEffect(activeController, localSubtitleTarget, activePlaybackIdentity) {
        // Runs once playerController is set, which Nuvio only does for the live playback key.
        activeController?.let { configureAutoSyncController(it) }
        onDispose {
            activeController?.setAutoSyncAppliedListener(null)
            (activeController as? AutoSyncPlayerController)?.cancelForManualSubtitleDelay()
        }
    }
    LaunchedEffect(playerController, playbackSnapshot.isLoading, isLoadingAddonSubtitles, addonSubtitles) {
        // Add-ons can finish after Nuvio has completed its first track scan with no subtitle.
        // Retry that automatic pick only for AutoSync, while the user still has no selection.
        if (playerController !is AutoSyncPlayerController || playbackSnapshot.isLoading) return@LaunchedEffect
        if (!AutoSyncPreferencesRepository.preferredSubtitleAutoSyncOnStart.value) return@LaunchedEffect
        if (isLoadingAddonSubtitles || addonSubtitles.isEmpty()) return@LaunchedEffect
        if (!preferredSubtitleSelectionApplied || isUserExplicitSubtitleSelection) return@LaunchedEffect
        if (selectedSubtitleIndex >= 0 || selectedAddonSubtitleId != null) return@LaunchedEffect
        preferredSubtitleSelectionApplied = false
        refreshTracks()
    }
    LaunchedEffect(playerController, activeAddonSubtitleType, activeVideoId) {
        playerController?.setAutoSyncContent(
            contentType = activeAddonSubtitleType.takeIf { it.isNotBlank() },
            videoId = activeVideoId?.takeIf { it.isNotBlank() },
        )
    }
    LaunchedEffect(playerController, externalSubtitles) {
        val controller = playerController ?: return@LaunchedEffect
        val headersByUrl = externalSubtitleHeadersByUrl()
        SubtitleRepository.addonSubtitles.collect { repositorySubtitles ->
            controller.setAutoSyncSubtitleCandidates(
                mergeStreamAndAddonSubtitles(
                    repositorySubtitles,
                    externalSubtitles,
                ).toAutoSyncCandidates(headersByUrl),
            )
        }
    }
}

/** The user picked an addon subtitle: let AutoSync check it without replacing their choice. */
internal fun PlayerScreenRuntime.attachSelectedAddonSubtitleWithAutoSync(url: String) {
    subtitleAutoSyncState = SubtitleAutoSyncUiState()
    if (isRemoteAutoSyncSubtitle(url)) playerController?.setSubtitleUriWithSelectedAutoSync(url)
    else playerController?.setSubtitleUri(url)
}

/**
 * The user's own pick for this content: try it first and keep it if it fits; only when it does
 * not, look for another same-language subtitle that does.
 */
internal fun PlayerScreenRuntime.maybeAutoSyncRestoredSubtitleAtStart(url: String): Boolean {
    if (!isRemoteAutoSyncSubtitle(url)) return false
    val controller = playerController ?: return false
    if (controller !is AutoSyncPlayerController) return false
    if (!AutoSyncPreferencesRepository.claimStartupRun(hashCode(), activePlaybackIdentity)) {
        return false
    }
    controller.setSubtitleUriWithRestoredAutoSync(url)
    return true
}

internal fun PlayerScreenRuntime.maybeAutoSyncPreferredSubtitleAtStart(
    subtitle: AddonSubtitle,
): Boolean {
    if (isUserExplicitSubtitleSelection || !isRemoteAutoSyncSubtitle(subtitle.url)) return false
    val preferredLanguage =
        normalizeLanguageCode(playerSettingsUiState.preferredSubtitleLanguage) ?: return false
    if (
        preferredLanguage.isBlank() ||
        preferredLanguage == SubtitleLanguageOption.NONE ||
        preferredLanguage == SubtitleLanguageOption.FORCED
    ) {
        return false
    }

    val controller = playerController ?: return false
    if (controller !is AutoSyncPlayerController) return false
    if (!AutoSyncPreferencesRepository.claimStartupRun(hashCode(), activePlaybackIdentity)) {
        return false
    }
    controller.setSubtitleUriWithAutoSync(subtitle.url)
    return true
}
