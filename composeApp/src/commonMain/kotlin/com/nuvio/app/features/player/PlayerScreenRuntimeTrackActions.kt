package com.nuvio.app.features.player

internal val PlayerScreenRuntime.subtitleStyle: SubtitleStyleState
    get() = subtitleGesturePreviewStyle ?: playerSettingsUiState.subtitleStyle.let { style ->
        if (layoutSize.height > layoutSize.width) style.copy(
            bottomOffset = style.appearance.portraitBottomOffset ?: style.bottomOffset,
        ) else style
    }

internal fun PlayerScreenRuntime.savePlayerSubtitleStyle(style: SubtitleStyleState, portrait: Boolean) {
    val stored = PlayerSettingsRepository.uiState.value.subtitleStyle
    val portraitOffset = if (portrait) style.bottomOffset else stored.appearance.portraitBottomOffset ?: stored.bottomOffset
    PlayerSettingsRepository.setSubtitleStyle(style.copy(
        bottomOffset = if (portrait) stored.bottomOffset else style.bottomOffset,
        appearance = style.appearance.copy(portraitBottomOffset = portraitOffset),
    ))
}

internal val PlayerScreenRuntime.isAssSubtitleStyleActive: Boolean
    get() {
        if (playerController?.rendersAssNatively != true) return false
        if (useCustomSubtitles) return selectedAddonSubtitle?.formatBadge == SubtitleFormatBadge.ASS
        return subtitleTracks.firstOrNull { it.index == selectedSubtitleIndex }?.formatBadge == SubtitleFormatBadge.ASS
    }

internal val PlayerScreenRuntime.activeSubtitleStyle: SubtitleStyleState
    get() = if (isAssSubtitleStyleActive) playerSettingsUiState.assSubtitleStyle else subtitleStyle

internal val PlayerScreenRuntime.activeAddonSubtitleType: String
    get() = contentType ?: parentMetaType

internal val PlayerScreenRuntime.addonSubtitleFetchKey: String?
    get() = buildAddonSubtitleFetchKey(
        addons = addonsUiState.addons,
        type = activeAddonSubtitleType,
        videoId = activeVideoId,
    )

internal val PlayerScreenRuntime.visibleAddonSubtitles: List<AddonSubtitle>
    get() {
        val filtered = filterAddonSubtitlesForSettings(
            subtitles = addonSubtitles,
            settings = playerSettingsUiState,
        )
        val withPersonal = filtered + addonSubtitles.filter { it.isPersonalSubtitle && it !in filtered }
        val selectedId = selectedAddonSubtitleId ?: return withPersonal
        if (withPersonal.any { it.matchesSelection(selectedId) }) return withPersonal
        val selectedSub = addonSubtitles.findSelectedAddon(selectedId) ?: return withPersonal
        return listOf(selectedSub) + withPersonal
    }

internal val PlayerScreenRuntime.selectedAddonSubtitle: AddonSubtitle?
    get() {
        val selectedId = selectedAddonSubtitleId ?: return null
        return deviceSubtitles.takeIf { deviceSubtitleRestoreTarget == localSubtitleTarget }?.findSelectedAddon(selectedId)
            ?: addonSubtitles.findSelectedAddon(selectedId)
            ?: visibleAddonSubtitles.findSelectedAddon(selectedId)
    }

internal fun PlayerScreenRuntime.updateTrackPreference(
    update: (PersistedPlayerTrackPreference) -> PersistedPlayerTrackPreference,
) {
    if (parentMetaId.isBlank() || com.nuvio.app.features.profiles.ProfileRepository.activeProfileId != profileId) return
    val current = PlayerTrackPreferenceStorage.load(parentMetaId) ?: PersistedPlayerTrackPreference()
    PlayerTrackPreferenceStorage.save(parentMetaId, update(current))
}

internal fun PlayerScreenRuntime.persistAudioPreference(track: AudioTrack?) {
    isUserExplicitAudioSelection = true
    preferredAudioSelectionApplied = true
    updateTrackPreference { current ->
        current.copy(
            audioLanguage = track?.language,
            audioName = track?.label,
            audioTrackId = track?.id,
        )
    }
}

internal fun PlayerScreenRuntime.persistInternalSubtitlePreference(track: SubtitleTrack?) {
    clearDeviceSubtitlePreference()
    updateTrackPreference { current ->
        current.copy(
            subtitleType = if (track == null) {
                PersistedSubtitleSelectionType.DISABLED
            } else {
                PersistedSubtitleSelectionType.INTERNAL
            },
            subtitleLanguage = track?.language,
            subtitleName = track?.label,
            subtitleTrackId = track?.id,
            subtitleIsForced = track?.isForced,
            addonSubtitleId = null,
            addonSubtitleUrl = null,
            addonSubtitleAddonName = null,
        )
    }
}

internal fun PlayerScreenRuntime.persistAddonSubtitlePreference(subtitle: AddonSubtitle) {
    clearDeviceSubtitlePreference()
    updateTrackPreference { current ->
        current.copy(
            subtitleType = PersistedSubtitleSelectionType.ADDON,
            subtitleLanguage = subtitle.language,
            subtitleName = subtitle.display,
            subtitleTrackId = null,
            addonSubtitleId = subtitle.id,
            addonSubtitleUrl = subtitle.url,
            addonSubtitleAddonName = subtitle.addonName,
            subtitleIsForced = null,
        )
    }
}

internal fun PlayerScreenRuntime.restorePersistedTrackPreferenceIfNeeded(): Boolean {
    if (trackPreferenceRestoreApplied) return true
    // A pending carry-over describes the selection playing right now; it wins over the stored
    // preference (same ordering as NuvioTV).
    if (pendingEngineSwitchTrackPreference?.sourceIdentity == activePlaybackIdentity) return false
    // Existing track restoration must not wait for a device lookup unless a saved device track exists.
    if (deviceSubtitleRestoreTarget != localSubtitleTarget &&
        (localSubtitleTarget.devicePreference() != null || personalSubtitleTarget?.let(PersonalSubtitleStorage::hasSeason) == true)) return false
    val preference = PlayerTrackPreferenceStorage.load(parentMetaId)
    val device = restoredDeviceSubtitle.takeIf { deviceSubtitleRestoreTarget == localSubtitleTarget }
        ?.takeUnless { it.isPersonalSubtitle && personalSubtitleTarget?.let(PersonalSubtitleStorage::isSuppressed) == true }
    if (device != null && !isUserExplicitSubtitleSelection) {
        if (preference != null && !isUserExplicitAudioSelection) restorePersistedAudioPreference(preference)
        selectDeviceSubtitle(device, persist = false)
        trackPreferenceRestoreApplied = preference == null || audioTracks.isNotEmpty() ||
            (preference.audioTrackId.isNullOrBlank() && preference.audioLanguage.isNullOrBlank() && preference.audioName.isNullOrBlank())
        return true
    }
    if (preference == null) {
        trackPreferenceRestoreApplied = true
        return true
    }

    if (!isUserExplicitAudioSelection) restorePersistedAudioPreference(preference)

    // A late audio-track scan must not reapply stored subtitles over a newer selection.
    if (!isUserExplicitSubtitleSelection) when (preference.subtitleType) {
        PersistedSubtitleSelectionType.DISABLED -> {
            playerController?.selectSubtitleTrack(-1)
            selectedSubtitleIndex = -1
            selectedAddonSubtitleId = null
            useCustomSubtitles = false
            preferredSubtitleSelectionApplied = true
            isUserExplicitSubtitleSelection = true
        }
        PersistedSubtitleSelectionType.INTERNAL -> {
            if (subtitleTracks.isNotEmpty()) {
                val restoredSubtitleIndex = findPersistedSubtitleTrackIndex(subtitleTracks, preference)
                if (restoredSubtitleIndex >= 0) {
                    if (useCustomSubtitles) {
                        playerController?.clearExternalSubtitleAndSelect(restoredSubtitleIndex)
                    } else {
                        playerController?.selectSubtitleTrack(restoredSubtitleIndex)
                    }
                    selectedSubtitleIndex = restoredSubtitleIndex
                    selectedAddonSubtitleId = null
                    useCustomSubtitles = false
                    preferredSubtitleSelectionApplied = true
                    isUserExplicitSubtitleSelection = true
                }
            }
        }
        PersistedSubtitleSelectionType.ADDON -> {
            if (!isUserExplicitSubtitleSelection) {
                val fetchKey = addonSubtitleFetchKey.takeUnless {
                    (activeSourceUrl.startsWith("file:") || activeSourceUrl.startsWith("content:")) && externalSubtitles.isNotEmpty()
                }
                if (fetchKey != null && autoFetchedAddonSubtitlesForKey != fetchKey) return false

                val subtitle = findPersistedAddonSubtitle(addonSubtitles.filterNot { it.isPersonalSubtitle }, preference)
                val canRestoreWhileLoading = subtitle != null && (
                    subtitle.url == preference.addonSubtitleUrl ||
                        preference.addonSubtitleAddonName.isNullOrBlank() ||
                        subtitle.addonName.equals(preference.addonSubtitleAddonName, ignoreCase = true)
                    )
                if (isLoadingAddonSubtitles && !canRestoreWhileLoading) return false
                if (subtitle != null) {
                    selectedAddonSubtitleId = subtitle.selectionKey
                    selectedSubtitleIndex = -1
                    useCustomSubtitles = true
                    if (!maybeAutoSyncRestoredSubtitleAtStart(subtitle.url)) { // AutoSync hook
                        playerController?.setSubtitleUri(subtitle.url)
                    }
                    preferredSubtitleSelectionApplied = true
                    isUserExplicitSubtitleSelection = true
                }
            }
        }
    }

    trackPreferenceRestoreApplied = audioTracks.isNotEmpty() ||
        (preference.audioTrackId.isNullOrBlank() && preference.audioLanguage.isNullOrBlank() &&
            preference.audioName.isNullOrBlank())
    return true
}

internal fun PlayerScreenRuntime.refreshTracks() {
    val ctrl = playerController ?: return
    val previousAudioIndex = selectedAudioIndex
    audioTracks = ctrl.getAudioTracks()
    subtitleTracks = ctrl.getSubtitleTracks()
    val selectedAudio = audioTracks.firstOrNull { it.isSelected }
    if (selectedAudio != null) selectedAudioIndex = selectedAudio.index
    val selectedSub = subtitleTracks.firstOrNull { it.isSelected }
    if (selectedSub != null && !useCustomSubtitles) selectedSubtitleIndex = selectedSub.index
    if (!playbackSnapshot.isLoading) {
        hasScannedTextTracksOnce = true
    }

    if (selectedAudioIndex != previousAudioIndex && !isUserExplicitSubtitleSelection) {
        preferredSubtitleSelectionApplied = false
    }

    if (pendingEngineSwitchTrackPreference?.sourceIdentity != null &&
        pendingEngineSwitchTrackPreference?.sourceIdentity != activePlaybackIdentity) clearPendingEngineSwitchTrackPreference()
    // Resolve the active carry-over first. Do not apply a competing default or stored
    // preference while a new engine is still exposing the captured tracks.
    if (pendingEngineSwitchTrackPreference?.sourceIdentity == activePlaybackIdentity) {
        applyPendingEngineSwitchTrackPreference()
        if (pendingEngineSwitchTrackPreference != null) return
    }
    val subtitlePreferenceReady = restorePersistedTrackPreferenceIfNeeded()
    val preferredAudioTargets = preferredAudioLanguageTargets
    applyPreferredAudioTrack(preferredAudioTargets)
    if (subtitlePreferenceReady && (preferredAudioSelectionApplied || audioTracks.isEmpty())) {
        tryAutoSelectPreferredSubtitleFromAvailableTracks(preferredAudioTargets)
    }
}

private fun PlayerScreenRuntime.tryAutoSelectPreferredSubtitleFromAvailableTracks(
    preferredAudioTargets: List<String>,
) {
    if (isUserExplicitSubtitleSelection) return
    val automaticAddonSubtitles = addonSubtitles.filterNot { it.isPersonalSubtitle }

    val preferredSubtitleLanguage = normalizeLanguageCode(
        playerSettingsUiState.preferredSubtitleLanguage,
    )
    val preferredSubtitleTargets = if (
        preferredSubtitleLanguage == SubtitleLanguageOption.NONE ||
        preferredSubtitleLanguage == SubtitleLanguageOption.FORCED
    ) {
        emptyList()
    } else {
        resolvePreferredSubtitleLanguageTargets(
            preferredSubtitleLanguage = playerSettingsUiState.preferredSubtitleLanguage,
            secondaryPreferredSubtitleLanguage = playerSettingsUiState.secondaryPreferredSubtitleLanguage,
            deviceLanguages = DeviceLanguagePreferences.preferredLanguageCodes(),
        )
    }
    if (preferredSubtitleSelectionApplied) {
        // Addon subtitles can arrive after the first pass settled on a lower-ranked language or on none;
        // run the selection again when one ranks higher than the current choice.
        fun targetRank(language: String?): Int {
            if (language == null) return Int.MAX_VALUE
            val rank = preferredSubtitleTargets.indexOfFirst { target ->
                SubtitleLanguageMatching.matchesLanguageCode(language, target)
            }
            return if (rank >= 0) rank else Int.MAX_VALUE
        }
        val currentSelectedLang = when {
            selectedAddonSubtitle != null -> selectedAddonSubtitle?.language
            selectedSubtitleIndex >= 0 -> subtitleTracks.firstOrNull { it.index == selectedSubtitleIndex }?.language
            else -> null
        }
        val currentRank = targetRank(currentSelectedLang)
        val bestAddonRank = automaticAddonSubtitles
            .filter { !subtitleStyle.useForcedSubtitles || !addonSubtitleIsForced(it) }
            .minOfOrNull { targetRank(it.language) } ?: Int.MAX_VALUE
        if (bestAddonRank >= currentRank) return
        // Wait for the full addon list unless it already holds a primary-language subtitle.
        if (isLoadingAddonSubtitles && bestAddonRank > 0) return
    }

    val selectedAudioTrack = audioTracks.firstOrNull { track -> track.index == selectedAudioIndex }
        ?: audioTracks.firstOrNull { it.isSelected }
    val selectionPlan = resolveSubtitleAutoSelectionPlan(
        selectedAudioTrack = selectedAudioTrack,
        preferredAudioTargets = preferredAudioTargets,
        preferredSubtitleTargets = preferredSubtitleTargets,
        useForcedSubtitles = subtitleStyle.useForcedSubtitles,
    )
    if (selectionPlan == null) {
        disableAutomaticSubtitleSelection()
        return
    }
    if (selectionPlan.targets.isEmpty()) {
        disableAutomaticSubtitleSelection()
        preferredSubtitleSelectionApplied = true
        return
    }

    val internalIndex = findPreferredSubtitleTrackIndex(
        tracks = subtitleTracks,
        targets = selectionPlan.targets,
        mode = selectionPlan.mode,
        selectedAudioTrack = selectedAudioTrack,
    )
    if (internalIndex >= 0 && hasScannedTextTracksOnce) {
        val matchedTrack = subtitleTracks[internalIndex]
        val trackVariant = SubtitleLanguageMatching.detectTrackLanguageVariant(
            language = matchedTrack.language,
            name = matchedTrack.label,
            trackId = matchedTrack.id,
        )
        val matchedTargetPosition = selectionPlan.targets.indexOfFirst { target ->
            val normalizedTarget = SubtitleLanguageMatching.normalizeLanguageCode(target)
            trackVariant == normalizedTarget ||
                SubtitleLanguageMatching.matchesLanguageCode(trackVariant, target)
        }
        if (matchedTargetPosition > 0 && isLoadingAddonSubtitles) {
            return
        }
        if (matchedTargetPosition > 0 && !isLoadingAddonSubtitles) {
            val primaryAddonMatch = automaticAddonSubtitles.firstOrNull { subtitle ->
                SubtitleLanguageMatching.matchesLanguageCode(subtitle.language, selectionPlan.targets.first())
            }
            if (primaryAddonMatch != null) {
                preferredSubtitleSelectionApplied = true
                selectedAddonSubtitleId = primaryAddonMatch.selectionKey
                selectedSubtitleIndex = -1
                useCustomSubtitles = true
                if (!maybeAutoSyncPreferredSubtitleAtStart(primaryAddonMatch)) { // AutoSync hook
                    playerController?.setSubtitleUri(primaryAddonMatch.url)
                }
                return
            }
        }
        preferredSubtitleSelectionApplied = true
        if (selectedSubtitleIndex != internalIndex || selectedAddonSubtitleId != null) {
            if (useCustomSubtitles) {
                playerController?.clearExternalSubtitleAndSelect(internalIndex)
            } else {
                playerController?.selectSubtitleTrack(internalIndex)
            }
            selectedSubtitleIndex = internalIndex
            selectedAddonSubtitleId = null
            useCustomSubtitles = false
        }
        return
    }

    if (selectionPlan.mode == SubtitleAutoSelectionMode.FORCED_ONLY) {
        val requiredForcedTarget = selectionPlan.targets.firstOrNull() ?: return
        if (!hasScannedTextTracksOnce) return
        if (isLoadingAddonSubtitles) {
            val currentTrack = subtitleTracks.firstOrNull { it.index == selectedSubtitleIndex }
            if (currentTrack != null && !currentTrack.isForced) {
                disableAutomaticSubtitleSelection()
            }
            return
        }
        val forcedAddonMatch = if (selectedAudioTrack != null) {
            automaticAddonSubtitles.firstOrNull { subtitle ->
                addonSubtitleIsForced(subtitle) &&
                    addonSubtitleMatchesLanguage(subtitle, requiredForcedTarget) &&
                    addonSubtitleMatchesSelectedAudioLanguage(subtitle, selectedAudioTrack)
            }
        } else {
            null
        }
        preferredSubtitleSelectionApplied = true
        if (forcedAddonMatch != null) {
            selectedAddonSubtitleId = forcedAddonMatch.selectionKey
            selectedSubtitleIndex = -1
            useCustomSubtitles = true
            playerController?.setSubtitleUri(forcedAddonMatch.url)
        } else {
            disableAutomaticSubtitleSelection()
        }
        return
    }

    val selectedAddon = selectedAddonSubtitle
    val selectedAddonMatchesTarget = selectedAddon != null &&
        (!subtitleStyle.useForcedSubtitles || !addonSubtitleIsForced(selectedAddon)) &&
        selectionPlan.targets.any { target ->
            SubtitleLanguageMatching.matchesLanguageCode(selectedAddon.language, target)
        }
    if (selectedAddonMatchesTarget && selectedAddon != null) {
        val selectedMatchesPrimary = SubtitleLanguageMatching.matchesLanguageCode(
            selectedAddon.language,
            selectionPlan.targets.first(),
        )
        if (selectedMatchesPrimary) {
            preferredSubtitleSelectionApplied = true
            maybeAutoSyncPreferredSubtitleAtStart(selectedAddon) // AutoSync hook
            return
        }
    }

    if (!hasScannedTextTracksOnce) return
    if (playbackSnapshot.isLoading) return

    val addonMatch = if (isLoadingAddonSubtitles) null else selectionPlan.targets.firstNotNullOfOrNull { target ->
        automaticAddonSubtitles.firstOrNull { subtitle ->
            (!subtitleStyle.useForcedSubtitles || !addonSubtitleIsForced(subtitle)) &&
                SubtitleLanguageMatching.matchesLanguageCode(subtitle.language, target)
        }
    }
    if (addonMatch != null) {
        preferredSubtitleSelectionApplied = true
        if (addonMatch.selectionKey == selectedAddonSubtitleId) return
        selectedAddonSubtitleId = addonMatch.selectionKey
        selectedSubtitleIndex = -1
        useCustomSubtitles = true
        if (!maybeAutoSyncPreferredSubtitleAtStart(addonMatch)) { // AutoSync hook
            playerController?.setSubtitleUri(addonMatch.url)
        }
    } else if (!preferredSubtitleSelectionApplied) {
        disableAutomaticSubtitleSelection()
        // Slower add-ons may still return a match, so only finish once loading is done.
        preferredSubtitleSelectionApplied = !isLoadingAddonSubtitles
    }
}

private fun PlayerScreenRuntime.disableAutomaticSubtitleSelection() {
    if (selectedSubtitleIndex != -1 || subtitleTracks.any { it.isSelected }) {
        playerController?.selectSubtitleTrack(-1)
    }
    selectedSubtitleIndex = -1
    selectedAddonSubtitleId = null
    useCustomSubtitles = false
}
