package com.nuvio.app.features.player

import com.nuvio.app.core.i18n.localizedNoSubtitleLinesFound
import com.nuvio.app.core.i18n.localizedSubtitleLinesLoadError
import com.nuvio.app.features.addons.httpGetTextWithHeaders
import com.nuvio.app.features.autosync.AutoSyncPlayerController
import com.nuvio.app.features.autosync.AutoSyncSubtitleHttp
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.streams.StreamLinkCacheRepository
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

internal fun PlayerScreenRuntime.fetchAddonSubtitlesForActiveItem() {
    if ((activeSourceUrl.startsWith("file:") || activeSourceUrl.startsWith("content:")) && externalSubtitles.isNotEmpty()) {
        SubtitleRepository.clear()
        return
    }
    // Without a network the addon lookup can only hang; keep the local state untouched.
    if (isNetworkOffline()) return
    val type = activeAddonSubtitleType.takeIf { it.isNotBlank() } ?: return
    val videoId = activeVideoId?.takeIf { it.isNotBlank() } ?: return
    val extras = activeSubtitleExtras
    // For P2P streams activeSourceUrl is a torrent:// sentinel — the real HTTP URL
    // comes from the local engine once the stream is resolved, mirroring NuvioTV where
    // currentStreamUrl is set to the local engine URL for torrents.
    val hashableUrl = p2pResolvedSourceUrl ?: activeSourceUrl
    if (extras?.videoHash == null && hashableUrl.isNotBlank() &&
        (hashableUrl.startsWith("http://", true) || hashableUrl.startsWith("https://", true))
    ) {
        // Compute hash lazily — same pattern as NuvioTV.
        val target = localSubtitleTarget
        val identity = activePlaybackIdentity
        SubtitleRepository.fetchAddonSubtitlesWithHashComputation(
            type = type,
            videoId = videoId,
            extras = extras,
            sourceUrl = hashableUrl,
            sourceHeaders = if (p2pResolvedSourceUrl != null) emptyMap() else activeSourceHeaders,
            onExtrasUpdated = { enriched ->
                if (localSubtitleTarget == target && activePlaybackIdentity == identity &&
                    ProfileRepository.activeProfileId == target.profileId) {
                    activeSubtitleExtras = enriched
                    persistComputedVideoHash(enriched)
                }
            },
        )
    } else {
        SubtitleRepository.fetchAddonSubtitles(type, videoId, extras)
    }
}

/**
 * After lazy hash computation succeeds, patch the *existing* cached stream link
 * entry with the newly computed hash. Uses a read-modify-write so that we never
 * create a new entry (respecting server-stream exclusions and saveForReuse=false)
 * and never reset cachedAtMs.
 */
private fun PlayerScreenRuntime.persistComputedVideoHash(enriched: SubtitleRequestExtras) {
    if (!playerSettingsUiState.streamReuseLastLinkEnabled) return
    val vid = activeVideoId ?: return
    val cacheKey = StreamLinkCacheRepository.contentKey(
        type = contentType ?: parentMetaType,
        videoId = vid,
        parentMetaId = parentMetaId,
        season = activeSeasonNumber,
        episode = activeEpisodeNumber,
    )
    StreamLinkCacheRepository.updateVideoHash(cacheKey, enriched.videoHash, enriched.videoSize)
}

internal fun PlayerScreenRuntime.setSubtitleDelay(delayMs: Int) {
    if (ProfileRepository.activeProfileId != profileId) return
    (playerController as? AutoSyncPlayerController)?.cancelForManualSubtitleDelay() // AutoSync hook
    val clamped = delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS)
    subtitleDelayMs = clamped
    PlayerTrackPreferenceStorage.saveSubtitleDelayMs(personalSubtitleDelayKey ?: localSubtitleTarget.preferenceKey, clamped)
    applySubtitleDelayToController()
}

/** Single idempotent dispatcher for manual changes and controller recreation. */
internal fun PlayerScreenRuntime.applySubtitleDelayToController(force: Boolean = false) {
    val controller = playerController ?: return
    val target = localSubtitleTarget
    if (ProfileRepository.activeProfileId != target.profileId) return
    if (!force && lastSubtitleDelayController === controller && lastSubtitleDelayTarget == target &&
        lastAppliedSubtitleDelayMs == subtitleDelayMs) return
    controller.setSubtitleDelayMs(subtitleDelayMs)
    lastSubtitleDelayController = controller
    lastSubtitleDelayTarget = target
    lastAppliedSubtitleDelayMs = subtitleDelayMs
}

internal fun PlayerScreenRuntime.resolveActiveLocalOrAddonSubtitle(): AddonSubtitle? {
    selectedAddonSubtitle?.let { return it }
    if (selectedSubtitleIndex < 0) return null
    val activeBuiltIn = subtitleTracks.firstOrNull { it.index == selectedSubtitleIndex } ?: return null
    return activeBuiltIn.localSyncFile(externalSubtitles)?.toAddonSubtitle()
}

internal fun PlayerScreenRuntime.loadSubtitleAutoSyncCues(force: Boolean = false) {
    val subtitle = resolveActiveLocalOrAddonSubtitle() ?: return
    if (!force && (subtitleAutoSyncState.cues.isNotEmpty() || subtitleAutoSyncState.isLoading)) return
    // Offline: the cue download would only hang, so skip it and leave the state as is. A subtitle
    // picked from the device or downloaded locally loads without the network.
    if (subtitleCuesNeedNetwork(subtitle.url) && isNetworkOffline()) return
    val request = ++subtitleCueRequestGeneration
    val target = localSubtitleTarget
    val identity = activePlaybackIdentity
    subtitleAutoSyncState = subtitleAutoSyncState.copy(isLoading = true, errorMessage = null)
    scope.launch {
        val result = runCatching {
            val body = if (subtitleCuesNeedNetwork(subtitle.url)) {
                val response = AutoSyncSubtitleHttp.get(
                    url = subtitle.url,
                    headers = emptyMap(),
                    maxResponseBodyBytes = 4 * 1024 * 1024,
                    languageHint = subtitle.language.takeIf { it.isNotBlank() },
                )
                if (response.status !in 200..299) error("HTTP ${response.status}")
                response.body
            } else {
                httpGetTextWithHeaders(
                    url = subtitle.url,
                    headers = emptyMap(),
                )
            }
            PlayerSubtitleCueParser.parse(body, subtitle.url)
        }
        result.exceptionOrNull()?.let { if (it is CancellationException) throw it }
        if (request != subtitleCueRequestGeneration || localSubtitleTarget != target ||
            activePlaybackIdentity != identity || ProfileRepository.activeProfileId != target.profileId ||
            resolveActiveLocalOrAddonSubtitle()?.url != subtitle.url) return@launch
        result.fold(
            onSuccess = { cues ->
                subtitleAutoSyncState = subtitleAutoSyncState.copy(
                    cues = cues,
                    isLoading = false,
                    errorMessage = if (cues.isEmpty()) localizedNoSubtitleLinesFound() else null,
                )
            },
            onFailure = { error ->
                subtitleAutoSyncState = subtitleAutoSyncState.copy(
                    isLoading = false,
                    errorMessage = error.message ?: localizedSubtitleLinesLoadError(),
                )
            },
        )
    }
}

internal fun PlayerScreenRuntime.captureSubtitleAutoSyncTime() {
    subtitleAutoSyncState = subtitleAutoSyncState.copy(
        capturedPositionMs = playbackSnapshot.positionMs.coerceAtLeast(0L),
        errorMessage = null,
    )
    loadSubtitleAutoSyncCues()
}

internal fun PlayerScreenRuntime.applySubtitleAutoSyncCue(cue: SubtitleSyncCue) {
    val capturedPositionMs = subtitleAutoSyncState.capturedPositionMs ?: return
    val newDelayMs = (capturedPositionMs - cue.startTimeMs - SUBTITLE_AUTO_SYNC_REACTION_COMPENSATION_MS)
        .toInt()
        .coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS)
    setSubtitleDelay(newDelayMs)
}

/** Subtitle cues come over the network unless the subtitle is local (file://, content://, or app path). */
internal fun subtitleCuesNeedNetwork(url: String): Boolean = !url.isLocalSubtitleUri()

internal val AddonSubtitle.isDeviceSubtitle: Boolean
    get() = id.startsWith("device:")

internal val PlayerScreenRuntime.localSubtitleTarget: LocalSubtitleTarget
    get() = LocalSubtitleTarget(profileId, parentMetaId, playbackSession.videoId)

internal val PlayerScreenRuntime.personalSubtitleTarget: PersonalSubtitleKey?
    get() {
        if (!PersonalSubtitleStorage.supported || parentMetaId.isBlank()) return null
        val season = activeSeasonNumber ?: return null
        val episode = activeEpisodeNumber ?: return null
        return PersonalSubtitleKey(profileId, parentMetaId, season, episode)
    }

internal val PlayerScreenRuntime.personalSubtitleSeason: PersonalSubtitleSeason?
    get() {
        val target = personalSubtitleTarget ?: return null
        val known = playerMetaVideos.filter { it.season == target.season }.mapNotNull { it.episode }.toMutableSet()
        if (ProfileRepository.activeProfileId == target.profileId) {
            known += com.nuvio.app.features.downloads.DownloadsRepository.uiState.value.items
                .filter { it.parentMetaId == target.workId && it.seasonNumber == target.season }
                .mapNotNull { it.episodeNumber }
        }
        known += target.episode
        return PersonalSubtitleSeason(target.profileId, target.workId, target.season, known)
    }

/** Import never overwrites a manual per-video selection or an explicit opt-out. */
internal fun PlayerScreenRuntime.onPersonalSeasonImported(records: Map<Int, PersonalSubtitleRecord>, label: String) {
    val key = personalSubtitleTarget ?: return
    if (ProfileRepository.activeProfileId != key.profileId) return
    val personal = records[key.episode]?.toAddonSubtitle(label) ?: return
    personalSubtitleRevision++
    val previous = deviceSubtitles.takeIf { deviceSubtitleRestoreTarget == localSubtitleTarget }.orEmpty()
    deviceSubtitles = previous.filterNot { it.isPersonalSubtitle } + personal
    deviceSubtitleRestoreTarget = localSubtitleTarget
    if (localSubtitleTarget.devicePreference() == null && !PersonalSubtitleStorage.isSuppressed(key)) {
        restoredDeviceSubtitle = personal
        selectDeviceSubtitle(personal, persist = false)
    }
}

/** Removing a season falls back to ordinary tracks without persisting an Off choice. */
internal fun PlayerScreenRuntime.onPersonalSeasonDeleted() {
    if (ProfileRepository.activeProfileId != profileId) return
    personalSubtitleRevision++
    val wasPersonal = selectedAddonSubtitle?.isPersonalSubtitle == true
    deviceSubtitles = deviceSubtitles.filterNot { it.isPersonalSubtitle }
    if (restoredDeviceSubtitle?.isPersonalSubtitle == true) restoredDeviceSubtitle = null
    if (wasPersonal) {
        restoreNonPersonalSubtitleDelay()
        playerController?.clearExternalSubtitleAndSelect(-1)
        selectedAddonSubtitleId = null
        selectedSubtitleIndex = -1
        useCustomSubtitles = false
        isUserExplicitSubtitleSelection = false
        preferredSubtitleSelectionApplied = false
        trackPreferenceRestoreApplied = false
        // The next recomposition supplies the filtered addon list to ordinary track restoration.
    }
}

internal fun PlayerScreenRuntime.clearDeviceSubtitlePreference() {
    if (ProfileRepository.activeProfileId != profileId) return
    // Only record an opt-out when a library track exists; choices made before import must not disable future imports.
    if (deviceSubtitleRestoreTarget == localSubtitleTarget && deviceSubtitles.any { it.isPersonalSubtitle }) {
        personalSubtitleTarget?.let { PersonalSubtitleStorage.setSuppressed(it, true) }
    }
    restoreNonPersonalSubtitleDelay()
    pendingEngineSwitchTrackPreference = pendingEngineSwitchTrackPreference?.copy(subtitleApplied = true)
    PlayerTrackPreferenceStorage.saveDeviceSubtitle(localSubtitleTarget.preferenceKey, null)
    localSubtitleTarget.clearLegacyDevicePreference()
    restoredDeviceSubtitle = null
    deviceSubtitleRestoreTarget = localSubtitleTarget
}

/** Adds a subtitle file picked from the device to the list and switches to it. */
internal fun PlayerScreenRuntime.attachDeviceSubtitle(subtitle: AddonSubtitle) {
    val previous = deviceSubtitles.takeIf { deviceSubtitleRestoreTarget == localSubtitleTarget }.orEmpty()
    deviceSubtitles = listOf(subtitle) + previous.filterNot { it.url == subtitle.url }.take(6)
    selectDeviceSubtitle(subtitle)
}

private fun PlayerScreenRuntime.restoreNonPersonalSubtitleDelay() {
    if (personalSubtitleDelayKey == null) return
    personalSubtitleDelayKey = null
    subtitleDelayMs = PlayerTrackPreferenceStorage.loadSubtitleDelayMs(localSubtitleTarget.preferenceKey) ?: 0
    applySubtitleDelayToController(force = true)
}

/** Device files are restored per video, personal files per stable episode. HTTP AutoSync is skipped. */
internal fun PlayerScreenRuntime.selectDeviceSubtitle(subtitle: AddonSubtitle, persist: Boolean = true) {
    if (persist && ProfileRepository.activeProfileId == profileId) {
        pendingEngineSwitchTrackPreference = pendingEngineSwitchTrackPreference?.copy(subtitleApplied = true)
        if (subtitle.isPersonalSubtitle) {
            personalSubtitleTarget?.let { PersonalSubtitleStorage.setSuppressed(it, false) }
            PlayerTrackPreferenceStorage.saveDeviceSubtitle(localSubtitleTarget.preferenceKey, null)
            localSubtitleTarget.clearLegacyDevicePreference()
        } else PlayerTrackPreferenceStorage.saveDeviceSubtitle(
            localSubtitleTarget.preferenceKey,
            PersistedPlayerTrackPreference(
                subtitleType = PersistedSubtitleSelectionType.DEVICE,
                subtitleLanguage = subtitle.language,
                subtitleName = subtitle.display,
                addonSubtitleUrl = subtitle.url,
            ),
        )
        restoredDeviceSubtitle = subtitle
        deviceSubtitleRestoreTarget = localSubtitleTarget
    }
    if (subtitle.isPersonalSubtitle) {
        val delayKey = "personal/" + localSubtitleTarget.preferenceKey + "/" + subtitle.url.substringAfterLast('/')
        if (personalSubtitleDelayKey != delayKey) {
            personalSubtitleDelayKey = delayKey
            subtitleDelayMs = PlayerTrackPreferenceStorage.loadSubtitleDelayMs(delayKey) ?: 0
        }
    } else restoreNonPersonalSubtitleDelay()
    isUserExplicitSubtitleSelection = true
    selectedAddonSubtitleId = subtitle.selectionKey
    selectedSubtitleIndex = -1
    useCustomSubtitles = true
    preferredSubtitleSelectionApplied = true
    subtitleAutoSyncState = SubtitleAutoSyncUiState()
    (playerController as? AutoSyncPlayerController)?.cancelForManualSubtitleDelay()
    playerController?.setSubtitleUri(subtitle.url)
    applySubtitleDelayToController(force = true)
    if (hasBurnedInServerSubtitle) clearServerSubtitleTrack()
}
