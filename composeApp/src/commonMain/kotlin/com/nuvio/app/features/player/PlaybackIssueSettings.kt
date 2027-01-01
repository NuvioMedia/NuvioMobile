package com.nuvio.app.features.player

import com.nuvio.app.isIos

// The report service uses TV's historical engine names, including MVP_PLAYER for libmpv.
internal fun AndroidPlaybackEngine.reportName(): String = when {
    isIos || this == AndroidPlaybackEngine.Libmpv -> "MVP_PLAYER"
    this == AndroidPlaybackEngine.ExoPlayer -> "EXOPLAYER"
    else -> "AUTO"
}

private fun decoderName(priority: Int) = when (priority) {
    0 -> "DEVICE_ONLY"
    2 -> "PREFER_APP"
    else -> "PREFER_DEVICE"
}

internal fun PlayerScreenRuntime.reportSettings(
    engine: String,
    source: PlaybackIssueAnalyticsSource?,
    mpv: PlaybackIssueMpvStats?,
): PlaybackIssuePlaybackSettingsDto = with(playerSettingsUiState) {
    val exo = engine == "EXOPLAYER"
    val priority = source?.reportDecoderPriority ?: decoderPriority
    val local = activeSourceUrl.startsWith("file:") || activeSourceUrl.startsWith("content:") || activeSourceUrl.startsWith("/")
    val backBufferMs = when {
        !exo -> 0
        bufferEngineEnabled -> backBufferDurationMs
        local -> 0
        else -> PlaybackBufferSettings.DEFAULT_BACK_BUFFER_MS
    }
    PlaybackIssuePlaybackSettingsDto(
        playerPreference = if (externalPlayerEnabled) "EXTERNAL" else "INTERNAL",
        internalPlayerEngine = androidPlaybackEngine.reportName(),
        resolvedInternalPlayerEngine = engine,
        autoSwitchInternalPlayerOnError = !isIos && autoSwitchPlaybackEngineOnError,
        decoderPriority = decoderPriority,
        decoderPriorityName = decoderName(decoderPriority),
        effectiveDecoderPriority = priority,
        effectiveDecoderPriorityName = decoderName(priority),
        downmixEnabled = downmixEnabled,
        audioOutputChannels = audioOutputChannels.settingValue,
        maintainOriginalAudioOnDownmix = maintainOriginalAudioOnDownmix,
        tunnelingEnabled = tunnelingEnabled,
        tunnelingEffective = exo && source?.reportTunneling == true,
        forceOpticalPassthrough = false,
        skipSilence = false,
        audioAmplificationDb = this@reportSettings.audioAmplificationDb,
        centerMixLevelDb = this@reportSettings.centerMixLevelDb,
        persistAudioAmplification = persistAudioAmplification,
        rememberAudioDelayPerDevice = rememberAudioDelayPerDevice,
        preferredAudioLanguage = preferredAudioLanguage.reportText(80).orEmpty(),
        secondaryPreferredAudioLanguage = secondaryPreferredAudioLanguage.reportText(80),
        preferredSubtitleLanguage = preferredSubtitleLanguage.reportText(80).orEmpty(),
        secondaryPreferredSubtitleLanguage = secondaryPreferredSubtitleLanguage.reportText(80),
        useForcedSubtitles = subtitleStyle.useForcedSubtitles,
        showOnlyPreferredSubtitleLanguages = subtitleStyle.showOnlyPreferredLanguages,
        useLibass = useLibass,
        activePlayerUsesLibass = playerController?.rendersAssNatively == true,
        libassRenderType = libassRenderType.reportText(80).orEmpty(),
        externalPlayerForwardSubtitles = externalPlayerForwardSubtitles,
        subtitleOrganizationMode = "NONE",
        loadingOverlayEnabled = showLoadingOverlay,
        showPlayerLoadingStatus = showPlayerLoadingStatus,
        playbackIssueReportsEnabled = playbackIssueReportsEnabled,
        dv5ToDv81Enabled = false,
        dv7ToDv81PreserveMappingEnabled = false,
        dv7HandlingMode = if (mapDV7ToHevc) "HDR10_BASE_LAYER" else "OFF",
        dv7LibdoviModeOverride = -1,
        stripHdr10PlusSei = false,
        mpvHardwareDecodeMode = mpv?.hwdec ?: when {
            isIos -> iosHardwareDecoderMode.name
            androidLibmpvHardwareDecodingEnabled -> "AUTO"
            else -> "DISABLED"
        },
        frameRateMatchingMode = "OFF",
        resolutionMatchingEnabled = false,
        resizeMode = when (resizeMode) {
            PlayerResizeMode.Fit -> 0
            PlayerResizeMode.Fill -> 3
            PlayerResizeMode.Zoom -> 4
        },
        aspectMode = this@reportSettings.resizeMode.name.uppercase(),
        bufferEngineEnabled = bufferEngineEnabled,
        minBufferMs = minBufferMs,
        maxBufferMs = maxBufferMs,
        bufferForPlaybackMs = bufferForPlaybackMs,
        bufferForPlaybackAfterRebufferMs = bufferForPlaybackAfterRebufferMs,
        targetBufferSizeMb = targetBufferSizeMb,
        backBufferDurationMs = backBufferDurationMs,
        effectiveBackBufferDurationMs = backBufferMs,
        retainBackBufferFromKeyframe = backBufferMs > 0,
        parallelNetworkEnabled = false,
        bufferBudgetManaged = false,
        allowLargeTargetBuffer = exoNativeMemoryEnabled,
        vodCacheEnabled = vodCacheEnabled,
        vodCacheSizeMode = vodCacheSizeMode.name,
        vodCacheSizeMb = vodCacheSizeMb,
        useParallelConnections = false,
        parallelConnectionCount = 0,
        parallelChunkSizeKb = 0,
        enableHttp2 = exo,
        nuvioPerformanceModeEnabled = exoNativeMemoryEnabled,
        streamAutoPlayMode = streamAutoPlayMode.name,
        streamAutoPlaySource = streamAutoPlaySource.name,
        streamAutoPlayNextEpisodeEnabled = streamAutoPlayNextEpisodeEnabled,
        streamAutoPlayPreferBingeGroupForNextEpisode = streamAutoPlayPreferBingeGroup,
        streamAutoPlayReuseBingeGroup = streamAutoPlayReuseBingeGroup,
        streamAutoPlayTimeoutSeconds = streamAutoPlayTimeoutSeconds,
        stillWatchingEnabled = stillWatchingEnabled,
        stillWatchingEpisodeThreshold = stillWatchingEpisodeThreshold,
        nextEpisodeThresholdMode = nextEpisodeThresholdMode.name,
        nextEpisodeThresholdPercent = nextEpisodeThresholdPercent.takeIf(Float::isFinite)?.coerceIn(0f, 100f) ?: 0f,
        nextEpisodeThresholdMinutesBeforeEnd = nextEpisodeThresholdMinutesBeforeEnd.takeIf(Float::isFinite)?.coerceAtLeast(0f) ?: 0f,
        streamReuseLastLinkEnabled = streamReuseLastLinkEnabled,
        streamReuseLastLinkCacheHours = streamReuseLastLinkCacheHours,
    )
}
