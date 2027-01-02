package com.nuvio.app.features.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.util.Log
import android.util.TypedValue
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.nuvio.app.features.streams.redactedForLogs
import com.nuvio.app.features.usenet.UsenetPlayback
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.CaptionStyleCompat
import com.nuvio.app.features.audiosync.AudioSyncFallback
import com.nuvio.app.features.audiosync.AudioSyncSettings
import com.nuvio.app.features.audiosync.AudioSyncTaps
import com.nuvio.app.features.audiosync.MpvAudioSyncHost
import com.nuvio.app.features.autosync.AutoSyncExtractorsFactory
import com.nuvio.app.features.autosync.AutoSyncPreferencesRepository
import com.nuvio.app.features.autosync.LIBMPV_AUTOSYNC_FILE_PREFIX
import com.nuvio.app.features.autosync.rememberAutoSyncCoordinator
import com.nuvio.app.features.autosync.rememberLibmpvAutoSyncCoordinator
import com.nuvio.app.R
import com.nuvio.app.features.streams.normalizeStreamType
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPVNode
import `is`.xyz.mpv.Utils
import com.nuvio.tv.libass.media.widget.AssSubtitleSurfaceView
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

private const val TAG = "NuvioPlayer"
private const val PLAYER_DIAGNOSTIC_TAG = "NuvioPlayerDiag"

private class PlaybackDiagnostics {
    var prepareStartedAtMs: Long = 0L
    var attempt: Int = 0
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
actual fun PlatformPlayerSurface(
    sourceUrl: String,
    sourceAudioUrl: String?,
    sourceHeaders: Map<String, String>,
    sourceResponseHeaders: Map<String, String>,
    clearKeys: String?,
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
    streamType: String?,
    useYoutubeChunkedPlayback: Boolean,
    modifier: Modifier,
    playWhenReady: Boolean,
    initialPositionMs: Long?,
    initialPositionRequestKey: String?,
    resizeMode: PlayerResizeMode,
    playbackEngine: AndroidPlaybackEngine?,
    useNativeController: Boolean,
    onInitialPositionHandled: (key: String, handled: Boolean) -> Unit,
    onControllerReady: (PlayerEngineController) -> Unit,
    onSnapshot: (PlayerPlaybackSnapshot) -> Unit,
    onError: (String?) -> Unit,
) {
    val playerSettings = remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState.value
    }
    val playerSourceKey = listOf(
        sourceUrl,
        sourceAudioUrl.orEmpty(),
        sanitizePlaybackHeaders(sourceHeaders),
        sanitizePlaybackResponseHeaders(sourceResponseHeaders),
        normalizeStreamType(streamType).orEmpty(),
        useYoutubeChunkedPlayback,
        initialPositionRequestKey.orEmpty(),
        clearKeys.orEmpty(),
    )
    // libmpv decrypts ClearKey DASH and MP4 through FFmpeg, but FFmpeg's HLS demuxer rejects
    // SAMPLE-AES-CTR key tags, so an encrypted HLS stream stays on ExoPlayer.
    val clearKeysNeedExoPlayer = clearKeys != null && remember(sourceUrl, sourceResponseHeaders, streamType) {
        playbackMediaItemFromUrl(sourceUrl, sanitizePlaybackResponseHeaders(sourceResponseHeaders), normalizeStreamType(streamType))
            .localConfiguration?.mimeType == MimeTypes.APPLICATION_M3U8
    }
    val requestedEngine = if (clearKeysNeedExoPlayer) {
        AndroidPlaybackEngine.ExoPlayer
    } else {
        playbackEngine ?: playerSettings.androidPlaybackEngine
    }
    val activeEngine by remember(playerSourceKey, requestedEngine) {
        mutableStateOf(requestedEngine.initialAndroidEngine())
    }

    when (activeEngine) {
        ResolvedAndroidPlaybackEngine.ExoPlayer -> ExoPlayerSurface(
            sourceUrl = sourceUrl,
            sourceAudioUrl = sourceAudioUrl,
            sourceHeaders = sourceHeaders,
            sourceResponseHeaders = sourceResponseHeaders,
            clearKeys = clearKeys,
            externalSubtitles = externalSubtitles,
            streamType = streamType,
            useYoutubeChunkedPlayback = useYoutubeChunkedPlayback,
            modifier = modifier,
            playWhenReady = playWhenReady,
            initialPositionMs = initialPositionMs,
            initialPositionRequestKey = initialPositionRequestKey,
            resizeMode = resizeMode,
            useNativeController = useNativeController,
            onInitialPositionHandled = onInitialPositionHandled,
            onControllerReady = onControllerReady,
            onSnapshot = onSnapshot,
            onError = onError,
        )
        ResolvedAndroidPlaybackEngine.Libmpv -> {
            LaunchedEffect(initialPositionRequestKey) {
                initialPositionRequestKey?.let { key ->
                    onInitialPositionHandled(key, false)
                }
            }
            LibmpvPlayerSurface(
                sourceUrl = sourceUrl,
                sourceAudioUrl = sourceAudioUrl,
                sourceHeaders = sourceHeaders,
                clearKeys = clearKeys,
                externalSubtitles = externalSubtitles,
                modifier = modifier,
                playWhenReady = playWhenReady,
                resizeMode = resizeMode,
                videoOutput = playerSettings.androidLibmpvVideoOutput,
                hardwareDecodingEnabled = playerSettings.androidLibmpvHardwareDecodingEnabled,
                yuv420pEnabled = playerSettings.androidLibmpvYuv420pEnabled,
                preferredSubtitleLanguage = playerSettings.preferredSubtitleLanguage,
                onControllerReady = onControllerReady,
                onSnapshot = onSnapshot,
                onError = onError,
            )
        }
    }
}

private enum class ResolvedAndroidPlaybackEngine {
    ExoPlayer,
    Libmpv,
}

private fun AndroidPlaybackEngine.initialAndroidEngine(): ResolvedAndroidPlaybackEngine =
    when (this) {
        AndroidPlaybackEngine.Auto,
        AndroidPlaybackEngine.ExoPlayer -> ResolvedAndroidPlaybackEngine.ExoPlayer
        AndroidPlaybackEngine.Libmpv -> ResolvedAndroidPlaybackEngine.Libmpv
    }

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun ExoPlayerSurface(
    sourceUrl: String,
    sourceAudioUrl: String?,
    sourceHeaders: Map<String, String>,
    sourceResponseHeaders: Map<String, String>,
    clearKeys: String?,
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
    streamType: String?,
    useYoutubeChunkedPlayback: Boolean,
    modifier: Modifier,
    playWhenReady: Boolean,
    initialPositionMs: Long?,
    initialPositionRequestKey: String?,
    resizeMode: PlayerResizeMode,
    useNativeController: Boolean,
    onInitialPositionHandled: (key: String, handled: Boolean) -> Unit,
    onControllerReady: (PlayerEngineController) -> Unit,
    onSnapshot: (PlayerPlaybackSnapshot) -> Unit,
    onError: (String?) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnSnapshot = rememberUpdatedState(onSnapshot)
    val latestOnError = rememberUpdatedState(onError)
    val latestOnInitialPositionHandled = rememberUpdatedState(onInitialPositionHandled)
    val latestPlayWhenReady = rememberUpdatedState(playWhenReady)
    val coroutineScope = rememberCoroutineScope()

    val playerSettings = remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState.value
    }

    val sanitizedSourceHeaders = remember(sourceHeaders) {
        sanitizePlaybackHeaders(sourceHeaders)
    }
    val sanitizedSourceResponseHeaders = remember(sourceResponseHeaders) {
        sanitizePlaybackResponseHeaders(sourceResponseHeaders)
    }
    val normalizedStreamType = remember(streamType) {
        normalizeStreamType(streamType)
    }
    val useLibass = playerSettings.useLibass
    val libassRenderMode = playerSettings.libassRenderMode
    val playerSourceKey = listOf(
        sourceUrl,
        sourceAudioUrl.orEmpty(),
        sanitizedSourceHeaders,
        sanitizedSourceResponseHeaders,
        normalizedStreamType.orEmpty(),
        useYoutubeChunkedPlayback,
        initialPositionRequestKey.orEmpty(),
        clearKeys.orEmpty(),
    )
    // ClearKey DRM answered locally from the stream's keys; null for clear streams.
    val drmSessionManagerProvider = remember(clearKeys) {
        clearKeys?.let { keys ->
            Log.i(TAG, "DRM: ClearKey with ${keys.count { it == ',' } + 1} key(s)")
            DrmSessionManagerProvider { ClearKeyDrmSessionManager(keys) }
        }
    }
    // Tracks whether an ASS track was actively selected and video effects need activation.
    // When this flips to true, the player remember key changes and player rebuilds with effects.
    var videoEffectsNeeded by remember(playerSourceKey) { mutableStateOf(false) }
    // Once a source has unsafe/unknown video formats while effects are active, keep its overlay
    // for the rest of the source to avoid repeated player rebuilds on adaptive track changes.
    var forceColorSafeAssOverlay by remember(playerSourceKey) { mutableStateOf(false) }
    val playbackDiagnostics = remember(playerSourceKey) { PlaybackDiagnostics() }
    var subtitleDelayMs by remember(playerSourceKey) { mutableStateOf(0) }
    var selectedExternalSubtitleMimeType by remember(playerSourceKey) { mutableStateOf<String?>(null) }
    // Addon subtitle attached by media reload. A player rebuild (libass VIDEO_EFFECT) prepares
    // resolvedMediaItem again, so it must carry this subtitle or the selection is lost.
    var attachedAddonSubtitleConfig by remember(playerSourceKey) {
        mutableStateOf<MediaItem.SubtitleConfiguration?>(null)
    }
    val latestSourceUrl = rememberUpdatedState(sourceUrl)
    val latestSubtitleDelayMs = rememberUpdatedState(subtitleDelayMs)
    // Read by the loading and playback threads; outlives player rebuilds of the same surface.
    val audioDelayUs = remember { AtomicLong(0L) }
    // Read by the playback thread's audio sink; every rebuilt player picks up the current gain.
    val audioAmplificationDb = remember { AtomicInteger(AUDIO_AMPLIFICATION_MIN_DB) }
    val centerMixLevelDb = remember { AtomicInteger(0) }
    // Starts at the saved level so the first audio of the session already has it.
    val nightMode = remember { AtomicReference(playerSettings.nightMode) }
    // The current player's FFmpeg audio renderer, for center mix changes during playback.
    val ffmpegAudioRenderer = remember { AtomicReference<FfmpegAudioRenderer?>(null) }
    val latestExternalSubtitleMimeType = rememberUpdatedState(selectedExternalSubtitleMimeType)
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    var videoAspectRatio by remember(playerSourceKey) { mutableStateOf(0f) }
    val latestVideoAspectRatio = rememberUpdatedState(videoAspectRatio)
    var currentSubtitleStyle by remember { mutableStateOf(SubtitleStyleState.DEFAULT) }
    val subtitlePresenter = remember(playerSourceKey) { SubtitleCuePresenter { currentSubtitleStyle } }
    var sidecarControllerRef by remember { mutableStateOf<SidecarSubtitleController?>(null) }
    val subtitleStyleGuard = remember { SubtitleStyleGuard() }
    var decoderPriorityOverride by remember(playerSourceKey) { mutableStateOf<Int?>(null) }
    var mapDV7ToHevcOverride by remember(playerSourceKey) { mutableStateOf<Boolean?>(null) }
    var forceDolbyVisionToHevcFallback by remember(playerSourceKey) { mutableStateOf(false) }
    var hasRenderedFirstFrame by remember(playerSourceKey) { mutableStateOf(false) }
    var fallbackStartPositionMs by remember(playerSourceKey) { mutableStateOf<Long?>(null) }
    var playbackResumeGeneration by remember(playerSourceKey) { mutableStateOf(0) }
    val stallSession = remember(playerSourceKey) { PlaybackReopenSession(initialPositionMs) }
    val effectiveDecoderPriority = decoderPriorityOverride ?: playerSettings.decoderPriority
    val effectiveMapDV7ToHevc = mapDV7ToHevcOverride ?: playerSettings.mapDV7ToHevc

    var resolvedMediaItem by remember(playerSourceKey, externalSubtitles) {
        mutableStateOf(
            playbackMediaItemFromUrl(
                url = sourceUrl,
                responseHeaders = sanitizedSourceResponseHeaders,
                streamType = normalizedStreamType,
            ).buildUpon()
                .setMediaId(sourceUrl)
                .apply {
                    val subtitleConfigs = startupSubtitleConfigurations(externalSubtitles)
                    if (subtitleConfigs.isNotEmpty()) {
                        setSubtitleConfigurations(subtitleConfigs)
                    }
                }
                .build(),
        )
    }
    val isLocalFileSource = remember(resolvedMediaItem) {
        resolvedMediaItem.isLocalFileSource()
    }

    val extractorsFactory = remember(sourceUrl) {
        DefaultExtractorsFactory()
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS)
            .setTsExtractorTimestampSearchBytes(1500 * TsExtractor.TS_PACKET_SIZE)
            .let { factory -> // AutoSync hook: no observation while disabled.
                AutoSyncPreferencesRepository.ensureLoaded()
                if (AutoSyncPreferencesRepository.preferredSubtitleAutoSyncOnStart.value) {
                    AudioSyncFallback.initialize(context)
                    val audioDelegate = if (AudioSyncSettings.fallbackEnabled.value) {
                        AudioSyncTaps.wrapExtractors(factory, sourceUrl)
                    } else {
                        factory
                    }
                    AutoSyncExtractorsFactory(audioDelegate, sourceUrl)
                } else factory
            }
    }
    val dataSourceFactory = remember(
        context,
        sourceUrl,
        sanitizedSourceHeaders,
        sanitizedSourceResponseHeaders,
        useYoutubeChunkedPlayback,
        externalSubtitles,
        normalizedStreamType,
        playerSettings.vodCacheEnabled,
        playerSettings.vodCacheSizeMode,
        playerSettings.vodCacheSizeMb,
    ) {
        val loopbackSource = isLoopbackPlaybackSource(sourceUrl)
        val upstream = PlatformPlaybackDataSourceFactory.create(
            context = context,
            defaultRequestHeaders = sanitizedSourceHeaders,
            defaultResponseHeaders = sanitizedSourceResponseHeaders,
            useYoutubeChunkedPlayback = useYoutubeChunkedPlayback,
            useLongReadTimeout = loopbackSource,
            externalSubtitles = externalSubtitles,
        )
        val mimeType = playbackMediaItemFromUrl(
            url = sourceUrl,
            responseHeaders = sanitizedSourceResponseHeaders,
            streamType = normalizedStreamType,
        ).localConfiguration?.mimeType
        val adaptive = mimeType == MimeTypes.APPLICATION_M3U8 ||
            mimeType == MimeTypes.APPLICATION_MPD ||
            mimeType == MimeTypes.APPLICATION_SS
        // A torrent response that closes early would be stored as the whole file.
        // The next open past that length then fails before the stream can resume.
        if (loopbackSource && playerSettings.vodCacheEnabled && !useYoutubeChunkedPlayback && !adaptive) {
            Log.i(TAG, "Skipping VOD cache for loopback playback")
        }
        val media = if (
            !useVodCacheForSource(
                vodCacheEnabled = playerSettings.vodCacheEnabled,
                youtubeChunked = useYoutubeChunkedPlayback,
                adaptive = adaptive,
                loopback = loopbackSource,
            )
        ) {
            // upstream ends in a DefaultDataSource, which opens the data: init segment this may add.
            if (mimeType == MimeTypes.APPLICATION_M3U8) HlsParameterSetInitDataSource.Factory(upstream) else upstream
        } else {
            VodCache.wrap(
                context = context,
                upstream = upstream,
                url = sourceUrl,
                enabled = true,
                sizeMode = playerSettings.vodCacheSizeMode,
                sizeMb = playerSettings.vodCacheSizeMb,
            )
        }
        SubtitleRoutingDataSourceFactory(
            media = media,
            subtitles = subtitleDataSourceFactory(context, externalSubtitles),
        )
    }

    fun ExoPlayer.setPlaybackMediaItem(videoMediaItem: MediaItem, startPositionMs: Long? = null) {
        if (!sourceAudioUrl.isNullOrBlank()) {
            // Keep libass parsing for addon ASS subtitles, like sources the player builds itself.
            val mediaSourceFactory = getAssMediaSourceFactoryCompat()
                ?: DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory).apply {
                    drmSessionManagerProvider?.let(::setDrmSessionManagerProvider)
                }
            val videoSource = mediaSourceFactory.createMediaSource(videoMediaItem)
            val audioSource = mediaSourceFactory.createMediaSource(playbackMediaItemFromUrl(sourceAudioUrl))
            val mergedSource = AudioDelayMediaSource(MergingMediaSource(videoSource, audioSource), audioDelayUs::get)
            if (startPositionMs != null) {
                setMediaSource(mergedSource, startPositionMs.coerceAtLeast(0L))
            } else {
                setMediaSource(mergedSource)
            }
        } else if (startPositionMs != null) {
            setMediaItem(videoMediaItem, startPositionMs.coerceAtLeast(0L))
        } else {
            setMediaItem(videoMediaItem)
        }
    }

    val exoPlayer = remember(
        sourceUrl,
        sourceAudioUrl,
        sanitizedSourceHeaders,
        sanitizedSourceResponseHeaders,
        drmSessionManagerProvider,
        normalizedStreamType,
        useYoutubeChunkedPlayback,
        effectiveDecoderPriority,
        effectiveMapDV7ToHevc,
        forceDolbyVisionToHevcFallback,
        initialPositionRequestKey,
        playerSettings.exoNativeMemoryEnabled,
        playerSettings.bufferEngineEnabled,
        playerSettings.minBufferMs,
        playerSettings.maxBufferMs,
        playerSettings.bufferForPlaybackMs,
        playerSettings.bufferForPlaybackAfterRebufferMs,
        playerSettings.backBufferDurationMs,
        playerSettings.targetBufferSizeMb,
        videoEffectsNeeded,
    ) {
        applyExoPlayerNativeMemory(playerSettings.exoNativeMemoryEnabled)
        // Bluetooth headphones and speakers are stereo: decode audio with FFmpeg and mix surround
        // down to a clean 2.0, so dialogue keeps its level against music and effects.
        val bluetoothOutput = context.isMediaOutputBluetooth()
        val audioDownmix = when {
            bluetoothOutput -> FfmpegAudioDownmix(
                channels = AudioOutputChannels.CHANNELS_2_0,
                normalize = !playerSettings.maintainOriginalAudioOnDownmix,
            )
            playerSettings.effectiveDownmixEnabled -> FfmpegAudioDownmix(
                channels = playerSettings.audioOutputChannels,
                normalize = !playerSettings.maintainOriginalAudioOnDownmix,
            )
            else -> null
        }
        Log.i(TAG, "Audio downmix: ${audioDownmix?.channels?.settingValue ?: "off"} (bluetooth=$bluetoothOutput)")
        val renderersFactory = SubtitleOffsetRenderersFactory(
            context = context,
            subtitleDelayUsProvider = { latestSubtitleDelayMs.value.toLong() * 1_000L },
            audioDelayUsProvider = audioDelayUs::get,
            audioAmplificationDbProvider = audioAmplificationDb::get,
            nightModeProvider = nightMode::get,
            audioDownmix = audioDownmix,
            preferAppAudioDecoder = bluetoothOutput,
            centerMixLevelDbProvider = centerMixLevelDb::get,
            onFfmpegAudioRenderer = ffmpegAudioRenderer::set,
            shouldNormalizeCuePositionProvider = {
                latestExternalSubtitleMimeType.value == MimeTypes.TEXT_VTT
            },
            shouldStripSdhProvider = { currentSubtitleStyle.stripSdh },
            presentCues = { cues ->
                val format = playerViewRef?.player?.currentTracks?.groups
                    ?.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
                    ?.getTrackFormat(0)
                if (sidecarControllerRef?.isSidecarActive() == true) emptyList()
                else subtitlePresenter.present(cues, format?.sampleMimeType != MimeTypes.TEXT_SSA && format?.codecs != MimeTypes.TEXT_SSA)
            },
            videoBoundsFractionProvider = {
                playerViewRef?.videoBoundsFraction(latestVideoAspectRatio.value)
            },
            dropDolbyVisionVideoDecoders = forceDolbyVisionToHevcFallback,
            activeSourceUrlProvider = { latestSourceUrl.value },
        )
            .setExtensionRendererMode(effectiveDecoderPriority)
            .setEnableDecoderFallback(true)
            .setMapDV7ToHevc(effectiveMapDV7ToHevc)

        val trackSelector = DefaultTrackSelector(context).apply {
            var parameters = buildUponParameters()
                .setAllowInvalidateSelectionsOnRendererCapabilitiesChange(true)
            if (playerSettings.tunnelingEnabled) {
                parameters = parameters.setTunnelingEnabled(true)
            }
            val captioningManager = context.getSystemService(Context.CAPTIONING_SERVICE)
                as? android.view.accessibility.CaptioningManager
            if (captioningManager != null) {
                if (!runCatching { captioningManager.isEnabled }.getOrDefault(false)) {
                    parameters = parameters.setIgnoredTextSelectionFlags(
                        parameters.build().ignoredTextSelectionFlags or C.SELECTION_FLAG_DEFAULT
                    )
                }
                runCatching { captioningManager.locale }.getOrNull()?.let { locale ->
                    parameters = parameters.setPreferredTextLanguage(locale.isO3Language)
                }
            }
            if (playerSettings.subtitleStyle.useForcedSubtitles) {
                parameters = parameters.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            } else {
                parameters = parameters.setIgnoredTextSelectionFlags(
                    parameters.build().ignoredTextSelectionFlags or C.SELECTION_FLAG_FORCED
                )
            }
            setParameters(parameters)
        }

        val loadControl = NuvioExoPlayerPerformanceHelper.buildLoadControl(
            context,
            PlaybackBufferSettings(
                enabled = playerSettings.bufferEngineEnabled,
                minBufferMs = playerSettings.minBufferMs,
                maxBufferMs = playerSettings.maxBufferMs,
                bufferForPlaybackMs = playerSettings.bufferForPlaybackMs,
                bufferForPlaybackAfterRebufferMs = playerSettings.bufferForPlaybackAfterRebufferMs,
                backBufferDurationMs = playerSettings.backBufferDurationMs,
                targetBufferSizeMb = playerSettings.targetBufferSizeMb,
            ),
            localFileSource = isLocalFileSource,
        )

        // Audio focus is handled by PlayerAudioFocus, so a denied request (e.g. during a call)
        // doesn't stop playback.
        val playerBuilder = ExoPlayer.Builder(context)
            .setAudioAttributes(playbackAudioAttributes, false)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)

        val player = if (useLibass) {
            // Set render scale before building the player
            val scaleValue = when (playerSettings.libassRenderScale) {
                "THREE_QUARTER" -> 0.75f
                "HALF" -> 0.5f
                "THIRD" -> 0.33f
                "QUARTER" -> 0.25f
                else -> 1.0f
            }
            com.nuvio.tv.libass.media.AssHandler.setRenderScale(scaleValue)
            playerBuilder.buildWithAssSupportCompat(
                context = context,
                dataSourceFactory = dataSourceFactory,
                extractorsFactory = extractorsFactory,
                renderersFactory = renderersFactory,
                audioDelayUsProvider = audioDelayUs::get,
                drmSessionManagerProvider = drmSessionManagerProvider,
            ).also { builtPlayer ->
                builtPlayer.getAssHandlerCompat()?.applyAssFontScaleCompat(
                    playerSettings.assSubtitleStyle.assScale.toFloat(),
                )
                // Apply video effects only when ASS track was detected as selected.
                // On first init videoEffectsNeeded is false. When onTracksChanged
                // detects a selected ASS track, it flips to true which triggers a
                // player rebuild via the remember key.
                if (videoEffectsNeeded) {
                    val effectiveMode = if (playerSettings.tunnelingEnabled || forceColorSafeAssOverlay) "OVERLAY" else playerSettings.libassRenderMode
                    if (effectiveMode != "OVERLAY") {
                        builtPlayer.getAssHandlerCompat()?.let { handler ->
                            builtPlayer.setVideoEffects(
                                listOf(com.nuvio.tv.libass.media.effect.AssVideoEffectAsync(handler))
                            )
                        }
                    }
                }
            }
        } else {
            val mediaSourceFactory = DefaultMediaSourceFactory(
                dataSourceFactory,
                extractorsFactory,
            ).apply { drmSessionManagerProvider?.let(::setDrmSessionManagerProvider) }

            playerBuilder
                .setRenderersFactory(renderersFactory)
                .setMediaSourceFactory(AudioDelayMediaSourceFactory(mediaSourceFactory, audioDelayUs::get))
                .build()
        }

        player.applySubtitleTrackPreferences(
            preferredLanguage = playerSettings.preferredSubtitleLanguage,
            useForcedSubtitles = playerSettings.subtitleStyle.useForcedSubtitles,
            autoSelectionApplied = false,
            hasActiveSubtitle = false,
            useCustomSubtitles = false,
        )
        player
    }

    val nowPlayingController = remember(context, exoPlayer) {
        AndroidPlayerNowPlayingController(
            context = context,
            controls = AndroidPlayerNowPlayingController.PlaybackControls(
                play = {
                    exoPlayer.playWhenReady = true
                    exoPlayer.play()
                },
                pause = exoPlayer::pause,
                seekTo = { positionMs -> exoPlayer.seekTo(positionMs.coerceAtLeast(0L)) },
                seekBy = { offsetMs ->
                    exoPlayer.seekTo((exoPlayer.currentPosition + offsetMs).coerceAtLeast(0L))
                },
            ),
        )
    }

    fun dispatchExoPlayerSnapshot() {
        val snapshot = exoPlayer.snapshot()
        latestOnSnapshot.value(snapshot)
        nowPlayingController.syncPlayback(snapshot)
    }

    DisposableEffect(nowPlayingController) {
        onDispose { nowPlayingController.release() }
    }

    val audioFocus = remember(context, exoPlayer) {
        PlayerAudioFocus(
            context = context,
            playWhenReady = { exoPlayer.playWhenReady },
            pause = exoPlayer::pause,
            resume = exoPlayer::play,
        )
    }

    DisposableEffect(audioFocus) {
        onDispose { audioFocus.abandon() }
    }

    LaunchedEffect(exoPlayer, resolvedMediaItem, initialPositionRequestKey, playbackResumeGeneration) {
        hasRenderedFirstFrame = false
        val mediaItem = attachedAddonSubtitleConfig?.let { config ->
            resolvedMediaItem.withPickerSubtitle(config)
        } ?: resolvedMediaItem
        val requestedStartPositionMs = stallSession.prepareStartPositionMs(fallbackStartPositionMs)
        playbackDiagnostics.attempt += 1
        playbackDiagnostics.prepareStartedAtMs = SystemClock.elapsedRealtime()
        Log.i(
            PLAYER_DIAGNOSTIC_TAG,
            "prepare begin attempt=${playbackDiagnostics.attempt} " +
                "source=${diagnosticPlaybackSource(sourceUrl)} audioSource=${!sourceAudioUrl.isNullOrBlank()} " +
                "mime=${mediaItem.localConfiguration?.mimeType ?: "auto"} " +
                "startPositionMs=${requestedStartPositionMs ?: 0L}",
        )
        // A Usenet engine link's startup is timed from here to its first frame.
        UsenetPlayback.markStartup(sourceUrl, "prepare")
        exoPlayer.setPlaybackMediaItem(mediaItem, requestedStartPositionMs)
        if (!stallSession.isReopening(fallbackStartPositionMs)) {
            initialPositionRequestKey?.let { key ->
                latestOnInitialPositionHandled.value(
                    key,
                    requestedStartPositionMs != null,
                )
            }
        }
        exoPlayer.prepare()
    }

    val pendingSubtitleTrackIndex = remember(playerSourceKey) { mutableListOf<Int>() }
    val pendingAudioTrackSelection = remember { mutableListOf<TrackSelectionSnapshot>() }
    var subtitleSelectionJob by remember { mutableStateOf<Job?>(null) }
    val isInPip = rememberIsInPictureInPicture()
    // Player size outside PiP, so PiP subtitles keep the full-screen size relative to the video.
    var playerSizeOutsidePip by remember { mutableStateOf(IntSize.Zero) }
    val pipVideoHeightPx by rememberUpdatedState(
        if (isInPip) displayedVideoHeightPx(playerSizeOutsidePip, exoPlayer.videoSize) ?: 0f else null,
    )

    val sidecarController = remember(exoPlayer, coroutineScope) {
        SidecarSubtitleController(
            scope = coroutineScope,
            getPlayer = { exoPlayer },
            getSubtitleDelayMs = { latestSubtitleDelayMs.value },
            getAudioDelayUs = audioDelayUs::get,
            presentCues = { cues -> subtitlePresenter.present(cues, sidecarControllerRef?.subtitleMimeType != MimeTypes.TEXT_SSA) },
        ).also { sidecarControllerRef = it }
    }

    val autoSyncCoordinator = rememberAutoSyncCoordinator( // AutoSync hook
        scope = coroutineScope,
        player = exoPlayer,
        sidecar = sidecarController,
        playerSourceKey = playerSourceKey,
        sourceUrl = sourceUrl,
        sourceHeaders = sanitizedSourceHeaders,
        externalSubtitles = externalSubtitles,
        useLibass = useLibass,
        preferredSubtitleLanguage = playerSettings.preferredSubtitleLanguage,
        onMimeTypeSelected = { selectedExternalSubtitleMimeType = it },
        onSubtitleDelayChanged = { subtitleDelayMs = it },
    )

    fun syncPlayerViewKeepScreenOn() {
        playerViewRef?.keepScreenOn = exoPlayer.shouldKeepPlayerScreenOn()
    }

    fun preserveAudioSelectionForReload(reason: String) {
        pendingAudioTrackSelection.clear()
        val selection = exoPlayer.captureSelectedTrack(C.TRACK_TYPE_AUDIO) ?: return
        pendingAudioTrackSelection.add(selection)
        Log.d(TAG, "$reason: preserving audio track index=${selection.index} id=${selection.id}")
    }

    fun tryStayOnExoPlayerWithHevcFallback(reason: String): Boolean {
        if (forceDolbyVisionToHevcFallback) return false
        if (!exoPlayer.currentTracks.hasFallbackCompatibleDolbyVisionVideoTrack()) return false
        Log.w(TAG, "$reason: retrying Dolby Vision stream with HEVC base-layer fallback on ExoPlayer")
        preserveAudioSelectionForReload(reason)
        exoPlayer.currentPosition.takeIf { it > 0L }?.let { positionMs ->
            fallbackStartPositionMs = positionMs
        }
        mapDV7ToHevcOverride = true
        forceDolbyVisionToHevcFallback = true
        latestOnError.value(null)
        return true
    }

    DisposableEffect(exoPlayer) {
        PlayerPictureInPictureManager.registerPausePlaybackCallback {
            exoPlayer.pause()
        }
        PlayerPictureInPictureManager.registerTogglePlaybackCallback {
            if (exoPlayer.isPlaying) {
                exoPlayer.pause()
            } else {
                if (exoPlayer.playbackState == androidx.media3.common.Player.STATE_ENDED) {
                    exoPlayer.seekTo(0L)
                }
                exoPlayer.play()
            }
        }

        fun reportPlayerError(error: PlaybackException) {
            if (error.isDecoderFailure() && tryStayOnExoPlayerWithHevcFallback("dv decoder failure (${error.errorCodeName})")) {
                return
            }
            if (
                playerSettings.decoderPriority == DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON &&
                effectiveDecoderPriority != DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER &&
                error.isDecoderFailure()
            ) {
                Log.w(
                    TAG,
                    "Decoder failure (${error.errorCodeName}); retrying with app decoders",
                    error,
                )
                fallbackStartPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                decoderPriorityOverride = DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                latestOnError.value(null)
                return
            }
            latestOnError.value(runBlocking { error.toDisplayMessage() })
        }

        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                syncPlayerViewKeepScreenOn()
                Log.e(
                    PLAYER_DIAGNOSTIC_TAG,
                    "error attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "code=${error.errorCodeName} cause=${error.cause?.javaClass?.simpleName ?: "none"} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)} " +
                        "bufferedMs=${exoPlayer.bufferedPosition.coerceAtLeast(0L)} " +
                        "durationMs=${exoPlayer.duration.coerceAtLeast(0L)} " +
                        "message=${diagnosticPlayerMessage(error.message)} " +
                        "causeChain=${diagnosticThrowableChain(error)}",
                    error,
                )

                val positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                val durationMs = exoPlayer.duration.coerceAtLeast(0L)
                if (
                    stallSession.onFailure(
                        failure = error.toPlaybackSourceFailure(),
                        positionMs = positionMs,
                        durationMs = durationMs,
                    )
                ) {
                    val resumeMs = stallSession.prepareStartPositionMs()
                    Log.w(TAG, "Playback stalled at ${resumeMs}ms. Reopening at that position.")
                    Log.i(
                        PLAYER_DIAGNOSTIC_TAG,
                        "stall resume positionMs=$resumeMs durationMs=$durationMs",
                    )
                    preserveAudioSelectionForReload("stall resume")
                    playbackResumeGeneration = stallSession.resumeGeneration
                    latestOnError.value(null)
                    return
                }

                val isSourceError = error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ||
                        error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
                        error.cause?.toString()?.contains("UnrecognizedInputFormatException") == true

                if (isSourceError && !stallSession.probeAttempted) {
                    stallSession.markMimeProbe()
                    coroutineScope.launch {
                        val probedMime = withContext(Dispatchers.IO) {
                            probeMimeType(sourceUrl, sanitizedSourceHeaders)
                        }
                        if (probedMime != null) {
                            Log.d(TAG, "Playback failed with source error. Probed MIME type: $probedMime. Retrying...")
                            resolvedMediaItem = resolvedMediaItem.buildUpon()
                                .setMimeType(probedMime)
                                .build()
                            latestOnError.value(null)
                            return@launch
                        }
                        reportPlayerError(error)
                    }
                    return
                }

                reportPlayerError(error)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val stateName = when (playbackState) {
                    Player.STATE_IDLE -> "IDLE"
                    Player.STATE_BUFFERING -> "BUFFERING"
                    Player.STATE_READY -> "READY"
                    Player.STATE_ENDED -> "ENDED"
                    else -> "UNKNOWN($playbackState)"
                }
                Log.d(TAG, "onPlaybackStateChanged: $stateName")
                if (playbackState == Player.STATE_READY) UsenetPlayback.markStartup(sourceUrl, "player_ready")
                Log.i(
                    PLAYER_DIAGNOSTIC_TAG,
                    "state=$stateName attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)} " +
                        "bufferedMs=${exoPlayer.bufferedPosition.coerceAtLeast(0L)} " +
                        "durationMs=${exoPlayer.duration.coerceAtLeast(0L)} " +
                        "playWhenReady=${exoPlayer.playWhenReady} " +
                        "terminalError=${exoPlayer.playerError?.errorCodeName ?: "none"}",
                )
                if (playbackState == Player.STATE_READY) {
                    fallbackStartPositionMs = null
                    stallSession.onReady()
                    latestOnError.value(null)
                    exoPlayer.logCurrentTracks("STATE_READY")
                }
                syncPlayerViewKeepScreenOn()
                dispatchExoPlayerSnapshot()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playWhenReady) audioFocus.request()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                Log.i(
                    PLAYER_DIAGNOSTIC_TAG,
                    "isPlaying=$isPlaying attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)}",
                )
                syncPlayerViewKeepScreenOn()
                dispatchExoPlayerSnapshot()
            }

            override fun onRenderedFirstFrame() {
                hasRenderedFirstFrame = true
                logHdrDisplayCapabilities(playerViewRef?.videoSurfaceView, "exo")
                Log.i(
                    PLAYER_DIAGNOSTIC_TAG,
                    "firstFrame attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)}",
                )
                // The frame is on screen: a Usenet release's startup ends here, before it reports playing.
                UsenetPlayback.onFirstFrame(sourceUrl)
            }

            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                dispatchExoPlayerSnapshot()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                latestOnSnapshot.value(exoPlayer.snapshot())
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoAspectRatio = videoSize.width.toFloat() / videoSize.height.toFloat()
                }
                playerViewRef?.post {
                    playerViewRef?.syncLibassOverlayGeometry()
                }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                Log.d(TAG, "onTracksChanged: ${tracks.groups.size} groups total")
                if (!tracks.isEmpty) UsenetPlayback.markStartup(sourceUrl, "tracks_known")
                exoPlayer.logCurrentTracks("onTracksChanged")
                val hasVideoTracks = tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO }
                val hasSupportedSelectedVideo = tracks.groups.any {
                    it.type == C.TRACK_TYPE_VIDEO && it.isSupported && it.isSelected
                }
                if (hasVideoTracks && !hasSupportedSelectedVideo &&
                    tryStayOnExoPlayerWithHevcFallback("dv video track unsupported")
                ) {
                    return
                }
                pendingAudioTrackSelection.firstOrNull()?.let { selection ->
                    if (tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }) {
                        pendingAudioTrackSelection.clear()
                        val restored = exoPlayer.restoreTrackSelection(selection)
                        Log.d(TAG, "onTracksChanged: restored pending audio selection=$restored")
                    }
                }
                // Like the audio selection above, a subtitle choice waits for the subtitle tracks: the
                // first track change after a reload can carry only video and audio (independent review
                // GEM-PLY-01), and taking the choice then lost it.
                // A language preference can otherwise beat the user's explicit choice on reload.
                val pickerId = attachedAddonSubtitleConfig?.id
                if (pickerId != null && C.TRACK_TYPE_TEXT !in exoPlayer.trackSelectionParameters.disabledTrackTypes) {
                    val picked = tracks.groups.firstOrNull { group ->
                        if (group.type != C.TRACK_TYPE_TEXT) return@firstOrNull false
                        val id = group.getTrackFormat(0).id
                        id == pickerId || id?.substringAfter(':') == pickerId
                    }
                    if (picked != null && picked.isSupported && !picked.isSelected &&
                        picked.mediaTrackGroup !in exoPlayer.trackSelectionParameters.overrides) {
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                            .setOverrideForType(TrackSelectionOverride(picked.mediaTrackGroup, listOf(0)))
                            .build()
                    }
                }
                val pendingSubtitle = pendingSubtitleTrackIndex.firstOrNull()
                if (pendingSubtitle != null &&
                    ((pendingSubtitle < 0 && tracks.groups.isNotEmpty()) ||
                        (pendingSubtitle >= 0 && tracks.groups.count { it.type == C.TRACK_TYPE_TEXT } > pendingSubtitle))
                ) {
                    val idx = pendingSubtitleTrackIndex.removeAt(0)
                    Log.d(TAG, "onTracksChanged: applying pending subtitle selection index=$idx")
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, idx < 0)
                        .build()
                    if (idx >= 0) {
                        exoPlayer.selectTrackByIndex(C.TRACK_TYPE_TEXT, idx)
                    }
                }
                // Never insert a libass video effect into an HDR/DV or unclassified
                // color pipeline. Use a separate subtitle surface until SDR is confirmed.
                if (useLibass && libassRenderMode != "OVERLAY" && !playerSettings.tunnelingEnabled) {
                    val selectedVideoFormats = tracks.groups
                        .filter { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                        .flatMap { group ->
                            (0 until group.length).filter(group::isTrackSelected).map(group::getTrackFormat)
                        }
                    val allSelectedVideoFormatsAreSdr = selectedVideoFormats.isNotEmpty() &&
                        selectedVideoFormats.all { it.canUseAssVideoEffects() }
                    val hasSelectedAss = tracks.groups.any { group ->
                        group.isSelected && group.type == C.TRACK_TYPE_TEXT &&
                            (0 until group.length).any { i ->
                                group.isTrackSelected(i) && group.getTrackFormat(i).isAssSubtitleFormat()
                            }
                    }
                    val mustDisableEffects = videoEffectsNeeded && selectedVideoFormats.isNotEmpty() &&
                        !allSelectedVideoFormatsAreSdr
                    val mayEnableEffects = !videoEffectsNeeded && !forceColorSafeAssOverlay &&
                        hasSelectedAss && allSelectedVideoFormatsAreSdr
                    if (mustDisableEffects || mayEnableEffects) {
                        if (mustDisableEffects) {
                            forceColorSafeAssOverlay = true
                        }
                        preserveAudioSelectionForReload("ASS color-safe rendering change")
                        var selectedSubIdx = -1
                        var textIdx = 0
                        for (group in tracks.groups) {
                            if (group.type != C.TRACK_TYPE_TEXT) continue
                            for (i in 0 until group.length) {
                                if (group.isTrackSelected(i)) selectedSubIdx = textIdx
                                textIdx++
                            }
                        }
                        if (textIdx > 0) {
                            pendingSubtitleTrackIndex.clear()
                            pendingSubtitleTrackIndex.add(selectedSubIdx)
                        }
                        fallbackStartPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                        videoEffectsNeeded = mayEnableEffects
                    }
                }
                dispatchExoPlayerSnapshot()
            }

        }
        exoPlayer.addListener(listener)
        val usenetStartupListener = object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                UsenetPlayback.markStartup(sourceUrl, "decoder_ready")
                UsenetPlayback.markStartupValue(sourceUrl, "decoder_init_duration", initializationDurationMs)
            }
        }
        exoPlayer.addAnalyticsListener(usenetStartupListener)
        onDispose {
            PlayerPictureInPictureManager.registerPausePlaybackCallback(null)
            PlayerPictureInPictureManager.registerTogglePlaybackCallback(null)
            exoPlayer.removeListener(listener)
            exoPlayer.removeAnalyticsListener(usenetStartupListener)
            playerViewRef?.keepScreenOn = false
            subtitleSelectionJob?.cancel()
            sidecarController.stopSidecarAddonSubtitle(clearView = true)
        }
    }

    DisposableEffect(exoPlayer, lifecycleOwner) {
        val activity = context.findActivity()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> exoPlayer.playWhenReady = latestPlayWhenReady.value
                Lifecycle.Event.ON_STOP -> {
                    val isInPictureInPicture =
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && activity?.isInPictureInPictureMode == true
                    val isFinishing = activity?.isFinishing == true
                    val hasActiveNowPlayingSession = nowPlayingController.isActive
                    if ((!isInPictureInPicture && !hasActiveNowPlayingSession) || isFinishing) {
                        exoPlayer.pause()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            playerViewRef?.releaseLibassOverlay()
            exoPlayer.releaseWithAssSupportCompat()
            if (VodCache.playheadBytesProvider != null) {
                VodCache.playheadBytesProvider = null
            }
            VodCache.evictCachedSession()
        }
    }

    DisposableEffect(exoPlayer, playerSettings.vodCacheEnabled) {
        if (!playerSettings.vodCacheEnabled) {
            return@DisposableEffect onDispose { }
        }
        val provider = {
            val duration = exoPlayer.duration
            val position = exoPlayer.currentPosition
            val bitrate = exoPlayer.videoFormat?.bitrate ?: 0
            if (duration > 0L && position > 0L && bitrate > 0) {
                position * bitrate.toLong() / 8_000L
            } else {
                0L
            }
        }
        VodCache.playheadBytesProvider = provider
        onDispose {
            if (VodCache.playheadBytesProvider === provider) {
                VodCache.playheadBytesProvider = null
            }
        }
    }

    LaunchedEffect(exoPlayer, playWhenReady) {
        exoPlayer.playWhenReady = latestPlayWhenReady.value
        syncPlayerViewKeepScreenOn()
        dispatchExoPlayerSnapshot()
    }

    val latestChapterSourceUrl = rememberUpdatedState(sourceUrl)
    val latestChapterSourceHeaders = rememberUpdatedState(sanitizedSourceHeaders)
    LaunchedEffect(exoPlayer) {
        onControllerReady(
            autoSyncCoordinator.wrap(object : PlayerEngineController { // AutoSync hook
                override val playbackEngine = AndroidPlaybackEngine.ExoPlayer

                private val audioTrackCache = AudioTrackCache()

                override fun play() {
                    exoPlayer.playWhenReady = true
                    exoPlayer.play()
                }

                // Media3's Matroska extractor skips chapters, so they are read from the file, as in
                // NuvioTV: when the chapter UI or skip intro needs them, and only for Matroska/WebM,
                // which spares MP4 and HLS the extra request.
                override suspend fun getChapters(): List<PlayerChapter> {
                    val settings = PlayerSettingsRepository.uiState.value
                    val read = shouldReadExoChapters(
                        chaptersEnabled = settings.androidExoChaptersEnabled,
                        skipIntroEnabled = settings.skipIntroEnabled,
                        containerMimeType = exoPlayer.videoFormat?.containerMimeType,
                    )
                    if (!read) return emptyList()
                    return MatroskaChapterLoader.load(latestChapterSourceUrl.value, latestChapterSourceHeaders.value)
                }

                override fun pause() {
                    exoPlayer.pause()
                }

                override fun seekTo(positionMs: Long) {
                    exoPlayer.seekTo(positionMs.coerceAtLeast(0L))
                }

                override fun seekBy(offsetMs: Long) {
                    exoPlayer.seekTo((exoPlayer.currentPosition + offsetMs).coerceAtLeast(0L))
                }

                override fun retry() {
                    exoPlayer.prepare()
                    exoPlayer.playWhenReady = true
                }

                override fun setPlaybackSpeed(speed: Float) {
                    exoPlayer.setPlaybackSpeed(speed)
                }

                override fun updateNowPlayingMetadata(info: PlayerNowPlayingInfo) {
                    nowPlayingController.updateMetadata(info)
                }

                override fun clearNowPlayingInfo() {
                    nowPlayingController.clear()
                }

                override fun getAudioTracks(): List<AudioTrack> =
                    audioTrackCache.tracks(exoPlayer, context)

                override suspend fun getMediaInfo(): PlayerMediaInfo {
                    val video = exoPlayer.videoFormat
                    val audio = exoPlayer.audioFormat
                    return PlayerMediaInfo(
                        videoCodec = exoVideoCodec(video),
                        videoWidth = video?.width?.takeIf { it > 0 },
                        videoHeight = video?.height?.takeIf { it > 0 },
                        videoFrameRate = video?.frameRate?.takeIf { it > 0f },
                        videoBitrate = video?.bitrate?.takeIf { it > 0 },
                        audioCodec = CustomDefaultTrackNameProvider.formatNameFromMime(audio?.sampleMimeType),
                        audioChannels = audio?.channelCount?.takeIf { it > 0 },
                        audioSampleRate = audio?.sampleRate?.takeIf { it > 0 },
                        audioProfiles = exoAudioProfiles(audio),
                        hdr = video?.hdrFormats().orEmpty(),
                        bitDepth = video?.exoBitDepth(),
                    )
                }

                override fun getSubtitleTracks(): List<SubtitleTrack> {
                    // Sideloaded tracks already have an entry in the external subtitle picker.
                    // Keep engine indices for the remaining tracks.
                    val tracks = exoPlayer.extractSubtitleTracks(context).filterNot { isSideloadedAddonSubtitleTrack(it.id) }
                    Log.d(TAG, "getSubtitleTracks: found ${tracks.size} tracks")
                    tracks.forEach { t ->
                        Log.d(TAG, "  track idx=${t.index} id=${t.id} label='${t.label}' lang=${t.language} selected=${t.isSelected}")
                    }
                    return tracks
                }

                override fun selectAudioTrack(index: Int) {
                    exoPlayer.selectTrackByIndex(C.TRACK_TYPE_AUDIO, index)
                }

                override fun applyAudioLanguagePreferences(languages: List<String>) {
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                        .buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .setPreferredAudioLanguages(*languages.toTypedArray())
                        .build()
                }

                override fun selectSubtitleTrack(index: Int) {
                    Log.d(TAG, "selectSubtitleTrack: index=$index")
                    if (attachedAddonSubtitleConfig != null) {
                        clearExternalSubtitleAndSelect(index)
                        return
                    }
                    sidecarController.stopSidecarAddonSubtitle(clearView = true)
                    if (index < 0) {
                        Log.d(TAG, "selectSubtitleTrack: disabling text tracks")
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                            .build()
                        return
                    }
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .build()
                    exoPlayer.selectTrackByIndex(C.TRACK_TYPE_TEXT, index)
                    Log.d(TAG, "selectSubtitleTrack: after selection, textDisabled=${exoPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)}")
                    exoPlayer.logCurrentTracks("after selectSubtitleTrack")
                }

                override fun setSubtitleUri(url: String) {
                    Log.d(TAG, "setSubtitleUri: url=${url.redactedForLogs()}")
                    subtitleSelectionJob?.cancel()
                    pendingSubtitleTrackIndex.clear()
                    if (sidecarController.canAttachAddonSubtitleViaSidecar(url, useLibass)) {
                        Log.d(TAG, "setSubtitleUri: using buffer-preserving sidecar for url=${url.redactedForLogs()}")
                        val headers = externalSubtitles.firstOrNull { it.url == url }?.headers.orEmpty()
                        val attached = sidecarController.startSidecarAddonSubtitle(
                            url = url,
                            headers = headers,
                            useLibass = useLibass,
                        )
                        if (attached) {
                            attachedAddonSubtitleConfig = null
                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                .build()
                            return
                        }
                    }
                    sidecarController.stopSidecarAddonSubtitle(clearView = true)
                    subtitleSelectionJob = coroutineScope.launch {
                        val currentPosition = exoPlayer.currentPosition
                        // isPlaying is false while buffering or right after a seek; playWhenReady is the user's intent
                        // (independent review GEM-PLY-02: attaching a subtitle while buffering paused the video).
                        val wasPlaying = exoPlayer.playWhenReady
                        val currentMediaItem = exoPlayer.currentMediaItem ?: run {
                            Log.e(TAG, "setSubtitleUri: currentMediaItem is null, aborting")
                            return@launch
                        }
                        preserveAudioSelectionForReload("setSubtitleUri")
                        val resolvedMime = PlayerSubtitleUtils.mimeTypeFromUrl(url)
                        selectedExternalSubtitleMimeType = resolvedMime
                        Log.d(TAG, "setSubtitleUri: currentPosition=$currentPosition, wasPlaying=$wasPlaying")
                        val subtitleConfig = MediaItem.SubtitleConfiguration.Builder(markedSubtitleUri(url))
                            .setId(addonSubtitleTrackId(url))
                            .setMimeType(resolvedMime)
                            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                            .setRoleFlags(C.ROLE_FLAG_SUBTITLE)
                            .build()
                        Log.d(
                            TAG,
                            "setSubtitleUri: subtitleConfig built, uri=${url.redactedForLogs()}, mime=${subtitleConfig.mimeType}, selectionFlags=${subtitleConfig.selectionFlags}"
                        )
                        attachedAddonSubtitleConfig = subtitleConfig
                        val newMediaItem = currentMediaItem.withPickerSubtitle(subtitleConfig)
                        Log.d(TAG, "setSubtitleUri: newMediaItem subtitleConfigs count=${newMediaItem.localConfiguration?.subtitleConfigurations?.size}")
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                            .setPreferredTextRoleFlags(C.ROLE_FLAG_SUBTITLE)
                            .build()
                        Log.d(TAG, "setSubtitleUri: track params set before prepare, textDisabled=${exoPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)}")
                        exoPlayer.setPlaybackMediaItem(newMediaItem, currentPosition)
                        exoPlayer.prepare()
                        exoPlayer.playWhenReady = wasPlaying
                        Log.d(TAG, "setSubtitleUri: prepare() called, waiting for STATE_READY")
                    }
                }

                override fun clearExternalSubtitle() = clearExternalSubtitleAndSelect(-1)

                override fun clearExternalSubtitleAndSelect(trackIndex: Int) {
                    subtitleSelectionJob?.cancel()
                    pendingSubtitleTrackIndex.clear()
                    sidecarController.stopSidecarAddonSubtitle(clearView = true)
                    selectedExternalSubtitleMimeType = null
                    attachedAddonSubtitleConfig = null
                    val currentPosition = exoPlayer.currentPosition
                    // isPlaying is false while buffering or right after a seek; playWhenReady is the user's intent
                    // (independent review GEM-PLY-02: attaching a subtitle while buffering paused the video).
                    val wasPlaying = exoPlayer.playWhenReady
                    val currentMediaItem = exoPlayer.currentMediaItem ?: return
                    val newMediaItem = currentMediaItem.withPickerSubtitle(null)
                    if (newMediaItem !== currentMediaItem) {
                        val builtInIndex = exoPlayer.extractSubtitleTracks(context)
                            .filterNot { isSideloadedAddonSubtitleTrack(it.id) }
                            .indexOfFirst { it.index == trackIndex }
                        pendingSubtitleTrackIndex.add(builtInIndex)
                        preserveAudioSelectionForReload("clearExternalSubtitleAndSelect")
                        exoPlayer.setPlaybackMediaItem(newMediaItem, currentPosition)
                        exoPlayer.prepare()
                        exoPlayer.playWhenReady = wasPlaying
                    } else {
                        selectSubtitleTrack(trackIndex)
                    }
                    Log.d(TAG, "clearExternalSubtitleAndSelect: done, pending=$trackIndex position=$currentPosition")
                }

                override fun applySubtitleStyle(style: SubtitleStyleState) {
                    currentSubtitleStyle = style
                    exoPlayer.getAssHandlerCompat()?.applyAssFontScaleCompat(style.assScale.toFloat())
                    playerViewRef?.subtitleView?.setCues(subtitlePresenter.refresh())
                    playerViewRef?.applySubtitleStyle(style, pipVideoHeightPx)
                }

                override fun applySubtitlePreferences(
                    preferredLanguage: String,
                    secondaryPreferredLanguage: String?,
                    useForcedSubtitles: Boolean,
                    autoSelectionApplied: Boolean,
                    hasActiveSubtitle: Boolean,
                    useCustomSubtitles: Boolean,
                ) {
                    exoPlayer.applySubtitleTrackPreferences(
                        preferredLanguage = preferredLanguage,
                        useForcedSubtitles = useForcedSubtitles,
                        autoSelectionApplied = autoSelectionApplied,
                        hasActiveSubtitle = hasActiveSubtitle,
                        useCustomSubtitles = useCustomSubtitles,
                    )
                }

                override fun videoZoomScale() = playerViewRef?.videoSurfaceView?.scaleX ?: 1f

                override fun setVideoZoomScale(scale: Float) {
                    playerViewRef?.videoSurfaceView?.apply {
                        scaleX = scale
                        scaleY = scale
                    }
                }

                override fun setSubtitleDelayMs(delayMs: Int) {
                    subtitleDelayMs = delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS)
                    exoPlayer.getAssHandlerCompat()?.let {
                        it.subtitleDelayUs = subtitleDelayMs.toLong() * 1000L
                    }
                }

                override val rendersAssNatively: Boolean
                    get() = exoPlayer.getAssHandlerCompat() != null

                override val supportsAudioDelay = true

                override fun setAudioDelayMs(delayMs: Int) {
                    val delayUs = delayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS).toLong() * 1000L
                    audioDelayUs.set(delayUs)
                    exoPlayer.getAssHandlerCompat()?.audioDelayUs = delayUs
                }

                override val supportsAudioAmplification = true

                override fun setAudioAmplificationDb(db: Int) {
                    audioAmplificationDb.set(db.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB))
                }

                override fun isCenterMixActive(): Boolean =
                    ffmpegAudioRenderer.get()?.isCenterMixActive() == true

                override fun setCenterMixLevelDb(db: Int) {
                    val clamped = db.coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
                    centerMixLevelDb.set(clamped)
                    ffmpegAudioRenderer.get()?.setCenterMixLevelDb(clamped)
                }

                override val supportsNightMode = true

                override fun setNightMode(mode: NightMode) {
                    nightMode.set(mode)
                }
            }),
        )
    }

    LaunchedEffect(exoPlayer) {
        // ExoPlayer must only be touched on its application thread; a recomposer can resume
        // this effect elsewhere (seen under the Android 16 test dispatcher), so pin the loop.
        withContext(Dispatchers.Main.immediate) {
            var blackScreenElapsedMs = 0L
            while (isActive) {
                dispatchExoPlayerSnapshot()
                if (
                    exoPlayer.playbackState == Player.STATE_READY &&
                    exoPlayer.isPlaying &&
                    !hasRenderedFirstFrame &&
                    exoPlayer.currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO }
                ) {
                    blackScreenElapsedMs += 250L
                    if (blackScreenElapsedMs >= 2_500L &&
                        tryStayOnExoPlayerWithHevcFallback("dv first frame timeout")
                    ) {
                        break
                    }
                } else {
                    blackScreenElapsedMs = 0L
                }
                delay(250L)
            }
        }
    }

    Box(modifier = modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    useController = useNativeController
                    layoutParams = android.view.ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                    player = exoPlayer
                    keepScreenOn = exoPlayer.shouldKeepPlayerScreenOn()
                    this.resizeMode = resizeMode.toExoResizeMode()
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    playerViewRef = this
                    sidecarController.bindSubtitleView(this.subtitleView)
                    subtitleView?.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                            context.findActivity()?.isInPictureInPictureMode == true
                        val size = IntSize(
                            view.width - view.paddingLeft - view.paddingRight,
                            view.height - view.paddingTop - view.paddingBottom,
                        )
                        if (!inPip && size.width > 0 && size.height > 0) playerSizeOutsidePip = size
                    }
                    syncLibassOverlay(
                        player = exoPlayer,
                        enabled = useLibass,
                        renderMode = if (videoEffectsNeeded && !forceColorSafeAssOverlay) libassRenderMode else "OVERLAY",
                        tunnelingEnabled = playerSettings.tunnelingEnabled,
                    )
                    if (subtitleStyleGuard.shouldApply(this, currentSubtitleStyle, pipVideoHeightPx)) {
                        applySubtitleStyle(currentSubtitleStyle, pipVideoHeightPx)
                    }
                }
            },
            update = { playerView ->
                playerView.player = exoPlayer
                playerView.useController = useNativeController
                playerView.resizeMode = resizeMode.toExoResizeMode()
                playerViewRef = playerView
                sidecarController.bindSubtitleView(playerView.subtitleView)
                syncPlayerViewKeepScreenOn()
                playerView.syncLibassOverlay(
                    player = exoPlayer,
                    enabled = useLibass,
                    renderMode = if (videoEffectsNeeded && !forceColorSafeAssOverlay) libassRenderMode else "OVERLAY",
                    tunnelingEnabled = playerSettings.tunnelingEnabled,
                )
                if (subtitleStyleGuard.shouldApply(playerView, currentSubtitleStyle, pipVideoHeightPx)) {
                    playerView.applySubtitleStyle(currentSubtitleStyle, pipVideoHeightPx)
                }
            },
        )
        StyledSubtitleOverlay(subtitlePresenter.cues, currentSubtitleStyle)
    }
}

@Composable
private fun LibmpvPlayerSurface(
    sourceUrl: String,
    sourceAudioUrl: String?,
    sourceHeaders: Map<String, String>,
    clearKeys: String?,
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
    modifier: Modifier,
    playWhenReady: Boolean,
    resizeMode: PlayerResizeMode,
    videoOutput: AndroidLibmpvVideoOutput,
    hardwareDecodingEnabled: Boolean,
    yuv420pEnabled: Boolean,
    preferredSubtitleLanguage: String?,
    onControllerReady: (PlayerEngineController) -> Unit,
    onSnapshot: (PlayerPlaybackSnapshot) -> Unit,
    onError: (String?) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnSnapshot = rememberUpdatedState(onSnapshot)
    val latestOnError = rememberUpdatedState(onError)
    val latestPlayWhenReady = rememberUpdatedState(playWhenReady)
    val coroutineScope = rememberCoroutineScope()
    val playbackDiagnostics = remember { PlaybackDiagnostics() }
    val sanitizedSourceHeaders = remember(sourceHeaders) {
        sanitizePlaybackHeaders(sourceHeaders)
    }
    var playerViewRef by remember { mutableStateOf<NuvioLibmpvView?>(null) }
    val autoSyncCoordinator = rememberLibmpvAutoSyncCoordinator( // AutoSync hook
        scope = coroutineScope,
        sourceUrl = sourceUrl,
        sourceHeaders = sanitizedSourceHeaders,
        externalSubtitles = externalSubtitles,
        preferredSubtitleLanguage = preferredSubtitleLanguage,
        getMpvHost = { playerViewRef },
        onSubtitleDelayChanged = { delayMs -> playerViewRef?.setSubtitleDelayMs(delayMs) },
    )
    val nowPlayingController = remember(context, playerViewRef) {
        playerViewRef?.let { view ->
            AndroidPlayerNowPlayingController(
                context = context,
                controls = AndroidPlayerNowPlayingController.PlaybackControls(
                    play = { view.setPaused(false) },
                    pause = { view.setPaused(true) },
                    seekTo = { positionMs -> view.seekToMs(positionMs) },
                    seekBy = { offsetMs -> view.seekByMs(offsetMs) },
                ),
            )
        }
    }

    DisposableEffect(nowPlayingController) {
        onDispose { nowPlayingController?.release() }
    }

    val mpvPaused = remember { AtomicBoolean(true) }
    val isForeground = remember { AtomicBoolean(true) }
    val latestSourceUrl = rememberUpdatedState(sourceUrl)
    val errorLog = remember(playerViewRef) { MpvErrorLog() }
    val startupErrorReported = remember(playerViewRef) { AtomicBoolean(false) }
    val audioFocus = remember(context) {
        PlayerAudioFocus(
            context = context,
            playWhenReady = { !mpvPaused.get() },
            pause = { playerViewRef?.setPaused(true) },
            resume = { playerViewRef?.setPaused(false) },
        )
    }

    DisposableEffect(audioFocus) {
        onDispose { audioFocus.abandon() }
    }

    DisposableEffect(lifecycleOwner, nowPlayingController) {
        val activity = context.findActivity()
        val observer = LifecycleEventObserver { _, event ->
            val view = playerViewRef ?: return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_START -> {
                    isForeground.set(true)
                    view.setPaused(!latestPlayWhenReady.value)
                }
                Lifecycle.Event.ON_STOP -> {
                    isForeground.set(false)
                    val isInPictureInPicture =
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && activity?.isInPictureInPictureMode == true
                    val isFinishing = activity?.isFinishing == true
                    val hasActiveNowPlayingSession = nowPlayingController?.isActive == true
                    if ((!isInPictureInPicture && !hasActiveNowPlayingSession) || isFinishing) {
                        view.setPaused(true)
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(playerViewRef, nowPlayingController) {
        val view = playerViewRef ?: return@DisposableEffect onDispose {}
        fun dispatchSnapshot(updateKeepScreenOn: Boolean = false) {
            coroutineScope.launch(Dispatchers.Main.immediate) {
                val snapshot = view.snapshot()
                latestOnSnapshot.value(snapshot)
                nowPlayingController?.syncPlayback(snapshot)
                if (updateKeepScreenOn) {
                    view.keepScreenOn = snapshot.isPlaying || snapshot.isLoading
                }
            }
        }
        val observer = object : MPV.EventObserver {
            override fun eventProperty(property: String) {
                if (property == "video-params/gamma" || property == "video-dec-params/gamma") view.onPictureTransferChanged()
                if (property == "sub-text" || property == "secondary-sub-text" || property == "sid" || property == "secondary-sid") view.updateStyledSubtitle()
            }
            override fun eventProperty(property: String, value: Long) {
                if (property == "sid" || property == "secondary-sid") view.updateStyledSubtitle()
                if (property == "cache-buffering-state") {
                    dispatchSnapshot(updateKeepScreenOn = true)
                }
            }
            override fun eventProperty(property: String, value: Boolean) {
                if (property == "eof-reached" && value) {
                    Log.w(
                        PLAYER_DIAGNOSTIC_TAG,
                        "mpv_property=eof-reached value=true attempt=${playbackDiagnostics.attempt} " +
                            "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)}",
                    )
                }
                if (property == "pause") {
                    mpvPaused.set(value)
                    if (!value) coroutineScope.launch(Dispatchers.Main.immediate) { audioFocus.request() }
                }
                if (property == "eof-reached" || property == "pause" || property == "paused-for-cache" || property == "seeking") {
                    dispatchSnapshot(updateKeepScreenOn = true)
                }
                // mpv reports sub-text only when it changes in its own view. A subtitle or delay set
                // while paused can leave the styled overlay on a caption mpv never reports as gone,
                // so it stayed until the next cue (DeviceSubtitleStatesTest, Android 14, twice). Read
                // it again after a seek and on pause / play.
                if (property == "pause" || (property == "seeking" && !value)) view.updateStyledSubtitle()
            }
            override fun eventProperty(property: String, value: String) {
                if (property == "video-params/gamma" || property == "video-dec-params/gamma") view.onPictureTransferChanged()
                if (property == "sub-text" || property == "secondary-sub-text" || property == "sid" || property == "secondary-sid") view.updateStyledSubtitle()
            }
            override fun eventProperty(property: String, value: Double) {
                if (property == "duration" || property == "time-pos" || property == "speed") {
                    dispatchSnapshot()
                }
            }
            override fun eventProperty(property: String, value: MPVNode) {
                if (property == "track-list") {
                    view.refreshTracks(context)
                    view.updateStyledSubtitle()
                    dispatchSnapshot()
                }
            }
            override fun event(eventId: Int, data: MPVNode) {
                when (eventId) {
                    MPV.mpvEvent.MPV_EVENT_START_FILE -> {
                        view.onFileStarted()
                        errorLog.clear()
                        startupErrorReported.set(false)
                        Log.i(
                            PLAYER_DIAGNOSTIC_TAG,
                            "mpv_event=START_FILE attempt=${playbackDiagnostics.attempt} " +
                                "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)}",
                        )
                        coroutineScope.launch(Dispatchers.Main.immediate) {
                            latestOnError.value(null)
                            val snapshot = PlayerPlaybackSnapshot()
                            latestOnSnapshot.value(snapshot)
                            nowPlayingController?.syncPlayback(snapshot)
                        }
                    }
                    MPV.mpvEvent.MPV_EVENT_FILE_LOADED,
                    MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                        if (eventId == MPV.mpvEvent.MPV_EVENT_FILE_LOADED) {
                            view.onFileLoaded()
                            view.attachStartupSubtitles()
                        }
                        coroutineScope.launch(Dispatchers.Main.immediate) {
                            latestOnError.value(null)
                            val snapshot = view.snapshot()
                            Log.i(
                                PLAYER_DIAGNOSTIC_TAG,
                                "mpv_event=${if (eventId == MPV.mpvEvent.MPV_EVENT_FILE_LOADED) "FILE_LOADED" else "PLAYBACK_RESTART"} " +
                                    "attempt=${playbackDiagnostics.attempt} " +
                                    "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                                    "positionMs=${snapshot.positionMs} bufferedMs=${snapshot.bufferedPositionMs} " +
                                    "durationMs=${snapshot.durationMs}",
                            )
                            latestOnSnapshot.value(snapshot)
                            nowPlayingController?.syncPlayback(snapshot)
                        }
                    }
                    MPV.mpvEvent.MPV_EVENT_END_FILE -> {
                        val endReason = data.nodeString("reason")
                        val fileError = data.nodeString("file_error")
                        val endFileJson = data.toJson()
                        val capturedLogLine = errorLog.logLine()
                        coroutineScope.launch(Dispatchers.Main.immediate) {
                            val snapshot = view.snapshot()
                            Log.w(
                                PLAYER_DIAGNOSTIC_TAG,
                                "mpv_event=END_FILE attempt=${playbackDiagnostics.attempt} " +
                                    "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                                    "positionMs=${snapshot.positionMs} bufferedMs=${snapshot.bufferedPositionMs} " +
                                    "durationMs=${snapshot.durationMs} eof=${snapshot.isEnded} " +
                                    "data=${diagnosticPlayerMessage(endFileJson)}",
                            )
                            if (endReason.equals("error", ignoreCase = true)) {
                                val logLine = capturedLogLine ?: errorLog.logLine()
                                val httpCode = mpvHttpStatusCode(logLine)
                                if (view.tryRetryWithFallbackUserAgent(
                                        httpStatus = httpCode,
                                        playWhenReady = latestPlayWhenReady.value,
                                        resumePositionMs = snapshot.positionMs,
                                    )
                                ) {
                                    startupErrorReported.set(false)
                                    return@launch
                                }
                                if (!startupErrorReported.compareAndSet(false, true)) {
                                    return@launch
                                }
                                latestOnSnapshot.value(snapshot)
                                nowPlayingController?.syncPlayback(snapshot)
                                view.keepScreenOn = snapshot.isPlaying || snapshot.isLoading
                                Log.e(
                                    PLAYER_DIAGNOSTIC_TAG,
                                    "mpv_error attempt=${playbackDiagnostics.attempt} " +
                                        "fileError=${diagnosticPlayerMessage(fileError)}",
                                )
                                val codecContext = if (httpCode == null) {
                                    runCatching { mpvCodecContextLine(view.mpv, logLine.orEmpty()) }.getOrNull()
                                } else {
                                    null
                                }
                                latestOnError.value(
                                    mpvErrorMessage(
                                        fileError = fileError,
                                        logLine = logLine,
                                        codecContext = codecContext,
                                        fallback = getString(Res.string.player_unable_to_play_stream),
                                        httpExplanation = httpCode?.let { httpStatusExplanationText(it) }.orEmpty(),
                                        statusExplanation = if (httpCode == null) {
                                            mpvNonHttpExplanationText(fileError, logLine)
                                        } else {
                                            ""
                                        },
                                    ),
                                )
                            } else {
                                latestOnSnapshot.value(snapshot)
                                nowPlayingController?.syncPlayback(snapshot)
                                view.keepScreenOn = snapshot.isPlaying || snapshot.isLoading
                            }
                        }
                    }
                }
            }
        }
        val logObserver = object : MPV.LogObserver {
            override fun logMessage(prefix: String, level: Int, text: String) {
                Log.w(
                    PLAYER_DIAGNOSTIC_TAG,
                    "mpv_log level=$level prefix=${diagnosticPlayerMessage(prefix)} " +
                        "message=${diagnosticPlayerMessage(text)}",
                )
                errorLog.onLog(prefix, level, text)
            }
        }
        view.mpv.addObserver(observer)
        view.mpv.addLogObserver(logObserver)
        onDispose {
            view.mpv.removeObserver(observer)
            view.mpv.removeLogObserver(logObserver)
        }
    }

    DisposableEffect(playerViewRef) {
        val view = playerViewRef ?: return@DisposableEffect onDispose {}
        PlayerPictureInPictureManager.registerPausePlaybackCallback {
            view.setPaused(true)
        }
        PlayerPictureInPictureManager.registerTogglePlaybackCallback {
            coroutineScope.launch {
                val snapshot = view.snapshot()
                if (snapshot.isPlaying) {
                    view.setPaused(true)
                } else {
                    if (snapshot.isEnded) {
                        view.seekToMs(0L)
                    }
                    view.setPaused(false)
                }
            }
        }
        onDispose {
            PlayerPictureInPictureManager.registerPausePlaybackCallback(null)
            PlayerPictureInPictureManager.registerTogglePlaybackCallback(null)
            view.keepScreenOn = false
        }
    }

    LaunchedEffect(playerViewRef, sourceUrl, sourceAudioUrl, sanitizedSourceHeaders, clearKeys, externalSubtitles) {
        val view = playerViewRef ?: return@LaunchedEffect
        startupErrorReported.set(false)
        playbackDiagnostics.attempt += 1
        playbackDiagnostics.prepareStartedAtMs = SystemClock.elapsedRealtime()
        Log.i(
            PLAYER_DIAGNOSTIC_TAG,
            "mpv_prepare_begin attempt=${playbackDiagnostics.attempt} " +
                "source=${diagnosticPlaybackSource(sourceUrl)} audioSource=${!sourceAudioUrl.isNullOrBlank()}",
        )
        val snapshot = PlayerPlaybackSnapshot()
        latestOnSnapshot.value(snapshot)
        nowPlayingController?.syncPlayback(snapshot)
        view.loadSource(
            sourceUrl = sourceUrl,
            sourceAudioUrl = sourceAudioUrl,
            requestHeaders = sanitizedSourceHeaders,
            clearKeys = clearKeys,
            externalSubtitles = externalSubtitles,
            playWhenReady = latestPlayWhenReady.value,
        )
    }

    LaunchedEffect(playerViewRef, playWhenReady) {
        val view = playerViewRef ?: return@LaunchedEffect
        view.setPaused(!latestPlayWhenReady.value)
        val snapshot = view.snapshot()
        // snapshot() runs on the mpv thread; under a dispatcher that does not dispatch back (the
        // Compose test rule's), the code after it would touch the view from that thread.
        withContext(Dispatchers.Main.immediate) {
            view.keepScreenOn = snapshot.isPlaying || snapshot.isLoading
            latestOnSnapshot.value(snapshot)
            nowPlayingController?.syncPlayback(snapshot)
        }
    }

    LaunchedEffect(playerViewRef, resizeMode) {
        playerViewRef?.applyResizeMode(resizeMode)
    }

    LaunchedEffect(playerViewRef, sourceUrl, sourceAudioUrl, sanitizedSourceHeaders, externalSubtitles) {
        val view = playerViewRef ?: return@LaunchedEffect
        onControllerReady(
            autoSyncCoordinator.wrap( // AutoSync hook
                view.controller(context, nowPlayingController) {
                    startupErrorReported.set(false)
                },
                view::replaceExternalSubtitle,
            ),
        )
    }

    LaunchedEffect(playerViewRef) {
        val view = playerViewRef ?: return@LaunchedEffect
        while (isActive) {
            val snapshot = view.snapshot()
            // Back on the main thread before touching the view (see the effect above).
            withContext(Dispatchers.Main.immediate) {
                latestOnSnapshot.value(snapshot)
                nowPlayingController?.syncPlayback(snapshot)
                view.keepScreenOn = snapshot.isPlaying || snapshot.isLoading
            }
            delay(250L)
        }
    }

    LaunchedEffect(playerViewRef) {
        val view = playerViewRef ?: return@LaunchedEffect
        var trackedAttemptId = view.currentStartupAttemptId()
        var counters = MpvStartupWatchdogPolicy.Counters()
        var lastCacheSec = 0.0
        while (isActive) {
            delay(MpvStartupWatchdogPolicy.POLL_INTERVAL_MS)
            val attemptId = view.currentStartupAttemptId()
            if (attemptId != trackedAttemptId) {
                trackedAttemptId = attemptId
                counters = MpvStartupWatchdogPolicy.Counters()
                lastCacheSec = 0.0
            }
            val currentUrl = latestSourceUrl.value
            val enabled = !view.isFileLoaded() &&
                !startupErrorReported.get() &&
                latestPlayWhenReady.value &&
                isForeground.get() &&
                currentUrl.isNotBlank()
            val waitingForSurface = !view.isSurfaceReady()
            var idleActive = false
            var cacheProgressing = false
            if (enabled && !waitingForSurface) {
                idleActive = view.isIdleActiveNow()
                if (!idleActive) {
                    val cacheSec = view.demuxerCacheDurationSecNow()
                    cacheProgressing = MpvStartupWatchdogPolicy.cacheIsProgressing(lastCacheSec, cacheSec)
                    if (cacheSec > lastCacheSec) {
                        lastCacheSec = cacheSec
                    }
                }
            }
            val limits = MpvStartupWatchdogPolicy.limitsFor(
                url = currentUrl,
                usenetSession = isLoopbackPlaybackSource(currentUrl),
            )
            val step = MpvStartupWatchdogPolicy.step(
                MpvStartupWatchdogPolicy.Input(
                    enabled = enabled,
                    waitingForSurface = waitingForSurface,
                    idleActive = idleActive,
                    cacheProgressing = cacheProgressing,
                    counters = counters,
                    limits = limits,
                ),
            )
            counters = step.counters
            if (step.action != MpvStartupWatchdogPolicy.Action.Continue &&
                startupErrorReported.compareAndSet(false, true)
            ) {
                Log.e(
                    PLAYER_DIAGNOSTIC_TAG,
                    "mpv_startup_watchdog action=${step.action} attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)}",
                )
                view.abortStartupLoad()
                val logLine = errorLog.logLine()
                val httpCode = mpvHttpStatusCode(logLine)
                val message = when (step.action) {
                    MpvStartupWatchdogPolicy.Action.SurfaceTimeout ->
                        getString(Res.string.player_error_mpv_unavailable)
                    MpvStartupWatchdogPolicy.Action.IdleError -> mpvErrorMessage(
                        fileError = "loading failed",
                        logLine = logLine,
                        codecContext = null,
                        fallback = getString(Res.string.player_unable_to_play_stream),
                        httpExplanation = httpCode?.let { httpStatusExplanationText(it) }.orEmpty(),
                        statusExplanation = if (httpCode == null) {
                            mpvNonHttpExplanationText("loading failed", logLine)
                        } else {
                            ""
                        },
                    )
                    MpvStartupWatchdogPolicy.Action.StallTimeout,
                    MpvStartupWatchdogPolicy.Action.AbsoluteTimeout,
                    -> {
                        val timeoutTicks = if (step.action == MpvStartupWatchdogPolicy.Action.StallTimeout) {
                            limits.stallTicks
                        } else {
                            limits.absoluteTicks
                        }
                        val timeoutSec = ((timeoutTicks * MpvStartupWatchdogPolicy.POLL_INTERVAL_MS) / 1000L)
                            .toInt()
                            .coerceAtLeast(1)
                        val timeoutText = getString(Res.string.player_error_source_startup_timeout, timeoutSec)
                        if (logLine.isNullOrBlank()) {
                            timeoutText
                        } else {
                            mpvErrorMessage(
                                fileError = "loading failed",
                                logLine = logLine,
                                codecContext = null,
                                fallback = timeoutText,
                                httpExplanation = httpCode?.let { httpStatusExplanationText(it) }.orEmpty(),
                                statusExplanation = if (httpCode == null) timeoutText else "",
                            )
                        }
                    }
                    MpvStartupWatchdogPolicy.Action.Continue -> ""
                }
                if (message.isNotBlank()) {
                    latestOnError.value(message)
                }
            }
        }
    }

    Box(modifier = modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { viewContext ->
                NuvioLibmpvView(
                    context = viewContext,
                    videoOutput = videoOutput,
                    hardwareDecodingEnabled = hardwareDecodingEnabled,
                    yuv420pEnabled = yuv420pEnabled,
                ).apply {
                    layoutParams = android.view.ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                    keepScreenOn = false
                    runCatching {
                        Utils.copyAssets(viewContext)
                        initialize(viewContext.filesDir.path, viewContext.cacheDir.path)
                    }.onFailure { error ->
                        Log.e(TAG, "Failed to initialize libmpv", error)
                        latestOnError.value(error.localizedMessage ?: "libmpv unavailable")
                    }
                    playerViewRef = this
                }
            },
            update = { view ->
                playerViewRef = view
                view.applyResizeMode(resizeMode)
            },
            onRelease = { view ->
                if (playerViewRef === view) playerViewRef = null
                view.releaseMpv()
            },
        )
        playerViewRef?.let { view ->
            val secondaryVisible = view.secondaryText.isNotBlank()
            val primaryStyle = if (secondaryVisible) view.subtitleStyle.copy(
                bottomOffset = view.subtitleStyle.bottomOffset.coerceAtMost(480),
            ) else view.subtitleStyle
            StyledSubtitleOverlay(view.subtitleCues, primaryStyle)
            if (secondaryVisible) {
                androidx.compose.runtime.CompositionLocalProvider(LocalSubtitleTouchBounds provides null) {
                    StyledSubtitleOverlay(view.secondaryText, view.subtitleStyle.copy(bottomOffset = 1000))
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

private class NuvioLibmpvView(
    context: Context,
    videoOutput: AndroidLibmpvVideoOutput,
    private val hardwareDecodingEnabled: Boolean,
    private val yuv420pEnabled: Boolean,
) : MpvSurfaceView(context, videoOutput.mpvValue), MpvAudioSyncHost {
    private var currentSourceUrl: String? = null
    private var currentSourceAudioUrl: String? = null
    private var originalRequestHeaders: Map<String, String> = emptyMap()
    private var currentRequestHeaders: Map<String, String> = emptyMap()
    private var fallbackUserAgentRetried: Boolean = false
    private var startedWithCachedFallbackUa: Boolean = false
    private var currentClearKeys: String? = null
    private val startupKeysBySource = mutableMapOf<String, String>()
    private var currentExternalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle> = emptyList()
    @Volatile
    private var latestSnapshot = PlayerPlaybackSnapshot()
    /** mpv has opened the current file and read its tracks. */
    @Volatile
    private var fileLoaded = false
    private val startupAttemptId = AtomicInteger(0)
    @Volatile
    private var latestAudioTracks: List<LibmpvTrack> = emptyList()
    private var secondaryTrackId by mutableStateOf<String?>(null)
    // The open picker observes asynchronous track-list updates, even when paused.
    private var latestSubtitleTracks by mutableStateOf<List<LibmpvTrack>>(emptyList())

    var subtitleCues by mutableStateOf(StyledSubtitleCues())
        private set
    var subtitleStyle by mutableStateOf(SubtitleStyleState.DEFAULT)
        private set
    private var appliedSubtitleStyle = SubtitleStyleState.DEFAULT
    var secondaryText by mutableStateOf("")
        private set
    private var secondaryStyled = false
    private var styledSubtitleVisible = false
    private var appliedAssOverride: String? = null
    private var appliedAssScale = 1.0
    private var appliedAssBold: Boolean? = null
    private var appliedSubPos: Int? = null

    fun updateStyledSubtitle() {
        executeMpv {
            val codec = mpv.getPropertyString("current-tracks/sub/codec").orEmpty()
            val style = appliedSubtitleStyle
            val assOverride = SubtitleRendering.assOverride(codec, style.appearance.customizeAss, style.assScale)
            if (appliedAssOverride != assOverride) {
                mpv.setPropertyString("sub-ass-override", assOverride)
                appliedAssOverride = assOverride
            }
            val scale = if (assOverride == "scale") style.assScale else 1.0
            if (appliedAssScale != scale) {
                mpv.setPropertyDouble("sub-scale", scale)
                appliedAssScale = scale
            }
            val subPos = if (assOverride == "scale") 100 else (100 - style.bottomOffset / 10).coerceIn(0, 100)
            if (appliedSubPos != subPos) {
                mpv.setPropertyInt("sub-pos", subPos)
                appliedSubPos = subPos
            }
            val assBold = style.bold.takeIf { assOverride == "force" }
            if (appliedAssBold != assBold) {
                if (assBold == null) {
                    mpv.command("change-list", "sub-ass-style-overrides", "clr", "")
                } else {
                    mpv.command("change-list", "sub-ass-style-overrides", "set", if (assBold) "Bold=1" else "Bold=0")
                }
                appliedAssBold = assBold
            }
            // Nuvio Plus draws every text subtitle itself (brightness, touch to move/resize), not only
            // a styled one; ASS keeps going through libass with Nuvio's override rules above.
            val styled = SubtitleRendering.supportsTextOverlay(codec)
            if (styled != styledSubtitleVisible) {
                mpv.setPropertyBoolean("sub-visibility", !styled)
                styledSubtitleVisible = styled
            }
            val upperStyled = SubtitleRendering.supportsTextOverlay(
                mpv.getPropertyString("current-tracks/sub2/codec").orEmpty(),
            )
            if (upperStyled != secondaryStyled) {
                mpv.setPropertyBoolean("secondary-sub-visibility", !upperStyled)
                secondaryStyled = upperStyled
            }
            val upperText = if (upperStyled) mpv.getPropertyString("secondary-sub-text").orEmpty() else ""
            // Nuvio 1.1.0: the ASS form keeps the cue's position and colours for the overlay.
            val text = if (styled) {
                mpv.getPropertyString("sub-text/ass") ?: mpv.getPropertyString("sub-text").orEmpty()
            } else {
                ""
            }
            val cues = parseMpvSubtitleText(text)
            post {
                if (!released.get()) {
                    subtitleCues = cues
                    secondaryText = upperText
                    subtitleStyle = style
                }
            }
        }
    }

    override fun initOptions() {
        mpv.command("apply-profile", "fast")
        mpv.setOptionString("sub-use-margins", "yes")
        mpv.setOptionString("hwdec", if (hardwareDecodingEnabled) "auto" else "no")
        if (yuv420pEnabled) {
            mpv.setOptionString("vf", "format=yuv420p")
        }
        mpv.setOptionString("msg-level", "all=warn")
        mpv.setOptionString("user-agent", PlayerPlaybackNetworking.DEFAULT_USER_AGENT)
        // Android has no youtube-dl, so mpv's fallback to it can only fail and bury the real error.
        mpv.setOptionString("ytdl", "no").logIfMpvError("ytdl")
        mpv.setOptionString("tls-verify", "yes")
        mpv.setOptionString("tls-ca-file", "${context.filesDir.path}/cacert.pem")
        mpv.setOptionString("demuxer-max-bytes", "${libmpvCacheBytes()}").logIfMpvError("demuxer-max-bytes")
        mpv.setOptionString("demuxer-max-back-bytes", "${libmpvCacheBytes()}").logIfMpvError("demuxer-max-back-bytes")
        // Room above 100% for the player's amplification (+10 dB is about 316%).
        mpv.setOptionString("volume-max", "$LIBMPV_MAX_VOLUME_PERCENT").logIfMpvError("volume-max")
        mpv.setOptionString("vd-lavc-film-grain", "cpu")
        mpv.setOptionString("sub-ass-override", "no")
        mpv.setPropertyBoolean("keep-open", true)
        mpv.setPropertyBoolean("input-default-bindings", true)
        mpv.setPropertyBoolean("audio-fallback-to-null", true)
    }

    override fun observeProperties() {
        val props = mapOf(
            "pause" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "paused-for-cache" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "core-idle" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "eof-reached" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "seeking" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "cache-buffering-state" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "duration" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "time-pos" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "demuxer-cache-time" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "speed" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "track-list" to MPV.mpvFormat.MPV_FORMAT_NODE,
            "sid" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "sub-text" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "secondary-sid" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "secondary-sub-text" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "video-params/gamma" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "video-dec-params/gamma" to MPV.mpvFormat.MPV_FORMAT_STRING,
        )
        props.forEach { (name, format) -> mpv.observeProperty(name, format) }
    }

    suspend fun loadSource(
        sourceUrl: String,
        sourceAudioUrl: String?,
        requestHeaders: Map<String, String>,
        clearKeys: String?,
        externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
        playWhenReady: Boolean,
    ) {
        surfaceReady.await()
        withContext(mpvDispatcher) {
            if (!released.get()) {
                val sameSource =
                    currentSourceUrl == sourceUrl &&
                        currentSourceAudioUrl == sourceAudioUrl &&
                        originalRequestHeaders == requestHeaders &&
                        currentClearKeys == clearKeys &&
                        currentExternalSubtitles == externalSubtitles
                currentSourceUrl = sourceUrl
                currentSourceAudioUrl = sourceAudioUrl
                originalRequestHeaders = requestHeaders
                currentClearKeys = clearKeys
                currentExternalSubtitles = externalSubtitles
                if (!sameSource) {
                    val effectiveHeaders = PlayerPlaybackNetworking.resolvePlaybackHeadersForUrl(sourceUrl, requestHeaders)
                    currentRequestHeaders = effectiveHeaders
                    startedWithCachedFallbackUa = effectiveHeaders != requestHeaders
                    fallbackUserAgentRetried = false
                    loadCurrentSourceNow(playWhenReady = playWhenReady)
                } else {
                    applyRequestHeadersNow(currentRequestHeaders)
                    setPausedNow(!playWhenReady)
                }
            }
        }
    }

    suspend fun tryRetryWithFallbackUserAgent(
        httpStatus: Int?,
        playWhenReady: Boolean,
        resumePositionMs: Long = 0L,
    ): Boolean {
        if (released.get()) return false
        return withContext(mpvDispatcher) {
            if (released.get()) return@withContext false
            val sourceUrl = currentSourceUrl ?: return@withContext false
            if (startedWithCachedFallbackUa && httpStatus in PlayerPlaybackNetworking.UA_REJECTION_CODES) {
                PlayerPlaybackNetworking.forgetFallbackUserAgentHost(sourceUrl)
                startedWithCachedFallbackUa = false
                fallbackUserAgentRetried = true
                currentRequestHeaders = originalRequestHeaders
                Log.w(PLAYER_DIAGNOSTIC_TAG, "mpv_ua_cache_evict httpStatus=$httpStatus")
                loadCurrentSourceNow(playWhenReady = playWhenReady, resumePositionMs = resumePositionMs)
                return@withContext true
            }
            if (!PlayerPlaybackNetworking.shouldRetryWithFallbackUserAgent(
                    httpStatus = httpStatus,
                    headers = currentRequestHeaders,
                    alreadyRetried = fallbackUserAgentRetried,
                )
            ) {
                return@withContext false
            }
            fallbackUserAgentRetried = true
            currentRequestHeaders = PlayerPlaybackNetworking.withFallbackUserAgent(currentRequestHeaders)
            Log.w(PLAYER_DIAGNOSTIC_TAG, "mpv_ua_fallback_retry httpStatus=$httpStatus")
            loadCurrentSourceNow(playWhenReady = playWhenReady, resumePositionMs = resumePositionMs)
            true
        }
    }

    private fun loadCurrentSourceNow(playWhenReady: Boolean, resumePositionMs: Long = 0L) {
        val sourceUrl = currentSourceUrl ?: return
        startupAttemptId.incrementAndGet()
        pictureGeneration++
        restorePictureTuningNow()
        applyRequestHeadersNow(currentRequestHeaders)
        // Global like the headers, so it is set again (or cleared) before every file.
        mpv.setPropertyString("demuxer-lavf-o", currentClearKeys?.let(::clearKeyLavfOptions).orEmpty())
        setPausedNow(!playWhenReady)
        mpv.setPropertyString("aid", "auto")
        mpv.setPropertyString("secondary-sid", "no")
        post { secondaryTrackId = null }
        latestSubtitleTracks = emptyList()
        startupKeysBySource.clear()
        fileLoaded = false
        if (resumePositionMs > 0L) {
            val startOption = String.format(Locale.US, "start=+%.3f", resumePositionMs / 1000.0)
            mpv.command("loadfile", sourceUrl.toMpvSource(), "replace", "-1", startOption)
        } else {
            mpv.command("loadfile", sourceUrl.toMpvSource(), "replace")
        }
        currentSourceAudioUrl?.takeIf { it.isNotBlank() }?.let { sourceAudioUrl ->
            mpv.command("audio-add", sourceAudioUrl.toMpvSource(), "auto")
        }
        setPausedNow(!playWhenReady)
    }

    fun currentStartupAttemptId(): Int = startupAttemptId.get()

    fun isSurfaceReady(): Boolean = surfaceReady.isCompleted

    fun isFileLoaded(): Boolean = fileLoaded

    fun isIdleActiveNow(): Boolean =
        if (released.get()) false else runCatching { mpv.getPropertyBoolean("idle-active") }.getOrNull() == true

    fun demuxerCacheDurationSecNow(): Double =
        if (released.get()) 0.0 else runCatching { mpv.getPropertyDouble("demuxer-cache-duration") ?: 0.0 }.getOrDefault(0.0)

    fun abortStartupLoad() {
        executeMpv { mpv.command("stop") }
    }

    @Volatile private var pictureGeneration = 0L
    private val pictureTuningSession = MpvPictureTuningSession(::readPictureTuningNow, ::writePictureTuningNow)

    private fun isSdrPictureTuningEligible() = supportsMpvManualSdrTuning(
        mpv.getPropertyString("video-dec-params/gamma"),
        mpv.getPropertyString("video-params/gamma"),
    )

    private fun readPictureTuningNow(): MpvPictureTuning? {
        val brightness = mpv.getPropertyInt("brightness") ?: return null
        val contrast = mpv.getPropertyInt("contrast") ?: return null
        val gamma = mpv.getPropertyInt("gamma") ?: return null
        return MpvPictureTuning(brightness, contrast, gamma)
    }

    private fun writePictureTuningNow(tuning: MpvPictureTuning): Boolean {
        mpv.setPropertyInt("brightness", tuning.brightness)
        mpv.setPropertyInt("contrast", tuning.contrast)
        mpv.setPropertyInt("gamma", tuning.gamma)
        return readPictureTuningNow() == tuning
    }

    private fun restorePictureTuningNow() {
        if (!pictureTuningSession.restore()) Log.w(TAG, "libmpv could not restore picture tuning; further tuning blocked")
    }

    fun onPictureTransferChanged() {
        executeMpv {
            if (!isSdrPictureTuningEligible()) {
                restorePictureTuningNow()
            }
        }
    }

    suspend fun readPictureState(): MpvPictureState? {
        if (released.get()) return null
        return withContext(mpvDispatcher) {
            if (released.get() || !fileLoaded ||
                !isSdrPictureTuningEligible()
            ) return@withContext null
            pictureTuningSession.current()?.let { MpvPictureState(pictureGeneration, it) }
        }
    }

    suspend fun applyPictureTuning(generation: Long, requested: MpvPictureTuning): MpvPictureState? {
        if (released.get()) return null
        return withContext(mpvDispatcher) {
            if (released.get() || !fileLoaded || generation != pictureGeneration ||
                !isSdrPictureTuningEligible()
            ) return@withContext null
            pictureTuningSession.apply(requested)?.let { MpvPictureState(generation, it) }
        }
    }

    fun onFileStarted() {
        fileLoaded = false
        startupAttemptId.incrementAndGet()
    }

    fun onFileLoaded() {
        fileLoaded = true
        executeMpv {
            val sourceUrl = currentSourceUrl
            if (sourceUrl != null &&
                fallbackUserAgentRetried &&
                !PlayerPlaybackNetworking.isBrowserUserAgent(
                    PlayerPlaybackNetworking.effectiveUserAgent(currentRequestHeaders),
                )
            ) {
                PlayerPlaybackNetworking.rememberFallbackUserAgentHost(sourceUrl)
            }
        }
        post { if (!released.get()) logHdrDisplayCapabilities(this, "mpv") }
    }

    fun attachStartupSubtitles() {
        executeMpv {
            currentExternalSubtitles.forEachIndexed { index, subtitle ->
                val flag = if (index == 0) "auto" else "cached"
                // Keep the exact source handed to MPV, including the one-shot SAF descriptor.
                val source = subtitle.url.toMpvSource()
                if (subtitle.url.isLocalSubtitleUri()) {
                    val key = startupFileKey(subtitle.url)
                    val previous = startupKeysBySource[source]
                    // A provider can reuse a closed descriptor. Never resolve an ambiguous source.
                    startupKeysBySource[source] = if (previous == null || previous == key) key else ""
                }
                mpv.command("sub-add", source, flag, subtitle.name ?: subtitle.language, subtitle.language)
            }
        }
    }

    private fun String.toMpvSource(): String =
        when {
            startsWith("file:", ignoreCase = true) ->
                runCatching { File(URI(this)).absolutePath }.getOrDefault(this)
            // Downloads saved in a picked folder: mpv cannot open content:// itself, so hand it
            // a file descriptor it closes when done.
            startsWith("content:", ignoreCase = true) ->
                runCatching {
                    val descriptor = context.contentResolver.openFileDescriptor(android.net.Uri.parse(this), "r")
                    descriptor?.let { "fdclose://${it.detachFd()}" }
                }.getOrNull() ?: this
            else -> this
        }

    fun setPaused(paused: Boolean) {
        executeMpv { setPausedNow(paused) }
    }

    fun seekToMs(positionMs: Long) {
        executeMpv {
            mpv.command("seek", (positionMs.coerceAtLeast(0L) / 1000.0).toString(), "absolute")
        }
    }

    /** mpv lists the chapters of the loaded file itself. */
    suspend fun readChapters(): List<PlayerChapter> {
        if (released.get()) return emptyList()
        return runCatching {
            withContext(mpvDispatcher) {
                if (released.get()) return@withContext emptyList()
                val count = mpv.getPropertyInt("chapter-list/count") ?: 0
                (0 until count).mapNotNull { i ->
                    val seconds = mpv.getPropertyDouble("chapter-list/$i/time") ?: return@mapNotNull null
                    PlayerChapter(
                        startMs = (seconds * 1000.0).toLong(),
                        title = mpv.getPropertyString("chapter-list/$i/title")?.trim()?.takeIf { it.isNotBlank() },
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun snapshot(): PlayerPlaybackSnapshot {
        if (released.get()) return latestSnapshot
        return withContext(mpvDispatcher) {
            if (released.get()) {
                latestSnapshot
            } else {
                runCatching { readSnapshotNow() }
                    .onSuccess { latestSnapshot = it }
                    .getOrDefault(latestSnapshot)
            }
        }
    }

    suspend fun mediaInfo(): PlayerMediaInfo {
        if (released.get()) return PlayerMediaInfo()
        return withContext(mpvDispatcher) {
            if (released.get()) {
                PlayerMediaInfo()
            } else {
                runCatching { mpvMediaInfo(mpv::getPropertyString) }.getOrDefault(PlayerMediaInfo())
            }
        }
    }

    private fun readSnapshotNow(): PlayerPlaybackSnapshot {
        val paused = mpv.getPropertyBoolean("pause") ?: true
        val pausedForCache = mpv.getPropertyBoolean("paused-for-cache") ?: false
        val idle = mpv.getPropertyBoolean("core-idle") ?: false
        val ended = mpv.getPropertyBoolean("eof-reached") ?: false
        val seeking = mpv.getPropertyBoolean("seeking") ?: false
        val cacheBufferingState = mpv.getPropertyInt("cache-buffering-state")
        val durationMs = mpv.getPropertyDouble("duration").toMillis()
        val positionMs = mpv.getPropertyDouble("time-pos")
            ?.let { timePos ->
                mpvPlaybackPositionSec(
                    timePosSec = timePos,
                    audioPtsSec = mpv.getPropertyDouble("audio-pts"),
                    seeking = seeking,
                    audioDelaySec = mpv.getPropertyDouble("audio-delay") ?: 0.0,
                )
            }
            .toMillis()
        val cachePositionMs = mpv.getPropertyDouble("demuxer-cache-time").toMillis()
        val isCacheBuffering = cacheBufferingState != null && cacheBufferingState in 0 until 100
        val isLoading = pausedForCache ||
            (!paused && !ended && (seeking || isCacheBuffering || (idle && durationMs <= 0L)))
        val videoWidth = mpv.getPropertyInt("video-out-params/dw")
            ?: mpv.getPropertyInt("video-params/dw")
            ?: 0
        val videoHeight = mpv.getPropertyInt("video-out-params/dh")
            ?: mpv.getPropertyInt("video-params/dh")
            ?: 0
        return PlayerPlaybackSnapshot(
            isLoading = isLoading,
            isOpening = !fileLoaded,
            isPlaying = !paused && !isLoading && !idle && !ended,
            isEnded = ended,
            durationMs = durationMs,
            positionMs = positionMs,
            bufferedPositionMs = maxOf(positionMs, cachePositionMs),
            playbackSpeed = (mpv.getPropertyDouble("speed") ?: 1.0).toFloat(),
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            // Frames the decoder skipped plus frames the video output dropped as late.
            droppedVideoFrames = ((mpv.getPropertyInt("decoder-frame-drop-count") ?: 0) +
                (mpv.getPropertyInt("frame-drop-count") ?: 0)).toLong(),
        )
    }

    fun applyResizeMode(resizeMode: PlayerResizeMode) {
        executeMpv {
            when (resizeMode) {
                PlayerResizeMode.Fit -> {
                    mpv.setPropertyDouble("panscan", 0.0)
                    mpv.setPropertyString("video-aspect-override", "no")
                }
                PlayerResizeMode.Fill -> {
                    mpv.setPropertyDouble("panscan", 1.0)
                    mpv.setPropertyString("video-aspect-override", "no")
                }
                PlayerResizeMode.Zoom -> {
                    mpv.setPropertyDouble("panscan", 0.5)
                    mpv.setPropertyString("video-aspect-override", "no")
                }
            }
        }
    }

    fun seekByMs(offsetMs: Long) {
        executeMpv {
            mpv.command("seek", (offsetMs / 1000.0).toString(), "relative")
        }
    }

    fun controller(
        context: Context,
        nowPlayingController: AndroidPlayerNowPlayingController?,
        onRetry: () -> Unit = {},
    ): PlayerEngineController =
        object : PlayerEngineController {
            override val playbackEngine = AndroidPlaybackEngine.Libmpv

            override suspend fun readMpvPictureState() = readPictureState()

            override suspend fun applyMpvPictureTuning(generation: Long, requested: MpvPictureTuning) =
                applyPictureTuning(generation, requested)

            override fun play() = setPaused(false)

            override fun pause() = setPaused(true)

            override fun seekTo(positionMs: Long) = this@NuvioLibmpvView.seekToMs(positionMs)

            override fun seekBy(offsetMs: Long) = this@NuvioLibmpvView.seekByMs(offsetMs)

            override suspend fun getChapters(): List<PlayerChapter> = this@NuvioLibmpvView.readChapters()

            override fun retry() {
                onRetry()
                executeMpv {
                    val sourceUrl = currentSourceUrl
                    if (sourceUrl != null) {
                        val resolved = PlayerPlaybackNetworking.resolvePlaybackHeadersForUrl(
                            sourceUrl,
                            originalRequestHeaders,
                        )
                        currentRequestHeaders = resolved
                        startedWithCachedFallbackUa = resolved != originalRequestHeaders
                        fallbackUserAgentRetried = false
                    }
                    loadCurrentSourceNow(playWhenReady = true)
                }
            }

            override suspend fun getMediaInfo(): PlayerMediaInfo = mediaInfo()

            override fun setPlaybackSpeed(speed: Float) {
                executeMpv {
                    mpv.setPropertyDouble("speed", speed.coerceIn(0.25f, 4f).toDouble())
                }
            }

            override fun updateNowPlayingMetadata(info: PlayerNowPlayingInfo) {
                nowPlayingController?.updateMetadata(info)
            }

            override fun clearNowPlayingInfo() {
                nowPlayingController?.clear()
            }

            override fun setMuted(muted: Boolean) {
                executeMpv { mpv.setPropertyBoolean("mute", muted) }
            }

            override fun getAudioTracks(): List<AudioTrack> =
                latestAudioTracks.mapIndexed { index, track ->
                    AudioTrack(
                        index = index,
                        id = track.id.toString(),
                        label = track.label,
                        language = track.language,
                        isSelected = track.isSelected,
                    )
                }

            override fun getSubtitleTracks(): List<SubtitleTrack> =
                latestSubtitleTracks.mapIndexed { index, track ->
                    SubtitleTrack(
                        index = index,
                        id = track.id.toString(),
                        label = track.label,
                        language = track.language,
                        isSelected = track.isSelected,
                        isForced = track.isForced,
                        formatBadge = track.formatBadge,
                        localFileKey = track.localFileKey,
                    )
                }

            override fun selectAudioTrack(index: Int) {
                if (index < 0) {
                    executeMpv { mpv.setPropertyString("aid", "no") }
                } else {
                    latestAudioTracks.getOrNull(index)?.let { track ->
                        executeMpv { mpv.setPropertyInt("aid", track.id) }
                    }
                }
            }

            override fun applyAudioLanguagePreferences(languages: List<String>) {
                executeMpv {
                    mpv.setPropertyString("alang", languages.joinToString(","))
                    val currentId = mpv.getPropertyString("aid")?.takeIf { it.toIntOrNull() != null }
                    if (currentId == null) {
                        mpv.setPropertyString("aid", "auto")
                    }
                }
            }

            override fun secondarySubtitleId() = secondaryTrackId

            override fun selectSecondarySubtitle(id: String?) {
                executeMpv {
                    val available = latestSubtitleTracks.any { it.id.toString() == id }
                    val distinct = id != mpv.getPropertyString("sid")
                    mpv.setPropertyString("secondary-sid", if (available && distinct) id ?: "no" else "no")
                    mpv.setPropertyDouble("secondary-sub-pos", 0.0)
                    updateStyledSubtitle()
                    val selected = mpv.getPropertyInt("secondary-sid")?.takeIf { it > 0 }?.toString()
                    post { secondaryTrackId = selected }
                }
            }

            private fun removeSmartSyncedExternalSubtitles(keepPath: String? = null) {
                mpv.getPropertyNode("track-list")?.asArray()?.toList().orEmpty()
                    .filter { node ->
                        node.nodeString("type") == "sub" && node.nodeBoolean("external") == true
                    }
                    .forEach { node ->
                        val filename = node.nodeString("external-filename") ?: return@forEach
                        if (isSmartSyncedCachePath(filename) && filename != keepPath) {
                            node.nodeInt("id")?.let { id -> runCatching { mpv.command("sub-remove", id.toString()) } }
                        }
                    }
            }

            override fun selectSubtitleTrack(index: Int) {
                if (index < 0) {
                    executeMpv {
                        mpv.setPropertyString("sid", "no")
                        removeSmartSyncedExternalSubtitles()
                    }
                } else {
                    latestSubtitleTracks.getOrNull(index)?.let { track ->
                        executeMpv {
                            if (mpv.getPropertyString("secondary-sid") == track.id.toString()) {
                                mpv.setPropertyString("secondary-sid", "no")
                                post { secondaryTrackId = null }
                            }
                            mpv.setPropertyInt("sid", track.id)
                            removeSmartSyncedExternalSubtitles()
                        }
                    }
                }
            }

            override fun setSubtitleUri(url: String) {
                // Files picked from the device live in the app cache; give mpv the plain path.
                val target = if (url.startsWith("file:", ignoreCase = true)) {
                    android.net.Uri.parse(url).path ?: url
                } else {
                    url
                }
                executeMpv {
                    if (isSmartSyncedCachePath(target)) {
                        removeSmartSyncedExternalSubtitles(keepPath = target)
                    }
                    // Re-select an already loaded device file instead of piling up copies.
                    val existing = if (url.startsWith("file:", true)) {
                        mpv.getPropertyNode("track-list")?.asArray()?.toList()?.firstOrNull {
                            it.nodeString("type") == "sub" && it.nodeBoolean("external") == true &&
                                it.nodeString("external-filename") == target
                        }?.nodeInt("id")
                    } else null
                    if (existing == null) mpv.command("sub-add", target, "select")
                    else {
                        if (mpv.getPropertyString("secondary-sid") == existing.toString()) {
                            mpv.setPropertyString("secondary-sid", "no")
                            post { secondaryTrackId = null }
                        }
                        mpv.setPropertyInt("sid", existing)
                    }
                    updateStyledSubtitle()
                }
            }

            override fun clearExternalSubtitle() {
                executeMpv {
                    mpv.setPropertyString("sid", "no")
                    removeSmartSyncedExternalSubtitles()
                }
            }

            override fun clearExternalSubtitleAndSelect(trackIndex: Int) {
                selectSubtitleTrack(trackIndex)
            }

            override fun applySubtitlePreferences(
                preferredLanguage: String,
                secondaryPreferredLanguage: String?,
                useForcedSubtitles: Boolean,
                autoSelectionApplied: Boolean,
                hasActiveSubtitle: Boolean,
                useCustomSubtitles: Boolean,
            ) {
                if ((hasActiveSubtitle || useCustomSubtitles) && autoSelectionApplied) {
                    return
                }
                val languages = listOfNotNull(
                    preferredLanguage.takeIf { language ->
                        language.isNotBlank() &&
                            !language.equals(SubtitleLanguageOption.NONE, ignoreCase = true) &&
                            !language.equals(SubtitleLanguageOption.FORCED, ignoreCase = true)
                    },
                    secondaryPreferredLanguage?.takeIf { language ->
                        language.isNotBlank() &&
                            !language.equals(SubtitleLanguageOption.NONE, ignoreCase = true) &&
                            !language.equals(SubtitleLanguageOption.FORCED, ignoreCase = true)
                    },
                )
                val forcedOnly = preferredLanguage.equals(SubtitleLanguageOption.FORCED, ignoreCase = true)
                executeMpv {
                    runCatching {
                        mpv.setPropertyString("subs-with-matching-audio", if (useForcedSubtitles) "forced" else "no")
                    }
                    when {
                        forcedOnly && useForcedSubtitles -> mpv.setPropertyString("sid", "auto")
                        languages.isEmpty() -> mpv.setPropertyString("sid", "no")
                        else -> mpv.setPropertyString("slang", languages.joinToString(","))
                    }
                }
            }

            override fun applySubtitleStyle(style: SubtitleStyleState) {
                executeMpv {
                    appliedSubtitleStyle = style
                    mpv.setPropertyString("sub-color", style.textColor.dimmedBy(style.brightnessFactor).toMpvColor())
                    mpv.setPropertyString("sub-back-color", style.backgroundColor.dimmedBy(style.brightnessFactor).toMpvColor())
                    mpv.setPropertyString("sub-outline-color", style.outlineColor.dimmedBy(style.brightnessFactor).toMpvColor())
                    mpv.setPropertyString("sub-border-color", style.outlineColor.dimmedBy(style.brightnessFactor).toMpvColor())
                    mpv.setPropertyString("sub-border-style", style.toMpvSubtitleBorderStyle())
                    mpv.setPropertyString("sub-bold", if (style.bold) "yes" else "no")
                    mpv.setPropertyInt("sub-font-size", style.toMpvSubtitleFontSize())
                    mpv.setPropertyInt("sub-outline-size", style.toMpvSubtitleOutlineSize())
                    mpv.setPropertyInt("sub-border-size", style.toMpvSubtitleOutlineSize())
                    if (style.appearance.shadowEnabled) {
                        mpv.setPropertyInt("sub-shadow-offset", style.appearance.shadowSize.coerceIn(1, 8))
                        mpv.setPropertyString(
                            "sub-shadow-color",
                            androidx.compose.ui.graphics.Color.Black.copy(alpha = (style.appearance.shadowOpacity / 100f * style.textColor.alpha).coerceIn(0f, 1f)).toMpvColor(),
                        )
                    } else {
                        mpv.setPropertyInt("sub-shadow-offset", 0)
                    }
                    mpv.setPropertyBoolean("sub-filter-sdh", style.stripSdh)
                    mpv.setPropertyBoolean("sub-filter-sdh-harder", style.stripSdh)
                    updateStyledSubtitle()
                }
            }

            private var zoomScale = 1f
            override fun videoZoomScale() = zoomScale
            override fun setVideoZoomScale(scale: Float) {
                zoomScale = scale
                executeMpv { mpv.setPropertyDouble("video-zoom", kotlin.math.log2(scale.toDouble())) }
            }

            override fun setSubtitleDelayMs(delayMs: Int) {
                executeMpv {
                    mpv.setPropertyDouble(
                        "sub-delay",
                        delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS) / 1000.0,
                    )
                }
                // Read sub-text again: while paused mpv may not report a sub-text change for a new
                // delay, and the styled overlay kept the old caption (B15-PLY-01, Android 9).
                updateStyledSubtitle()
            }

            override val supportsAssStyleCustomization = true

            override val rendersAssNatively = true

            override val supportsAudioDelay = true

            override fun setAudioDelayMs(delayMs: Int) {
                executeMpv {
                    mpv.setPropertyDouble(
                        "audio-delay",
                        delayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS) / 1000.0,
                    )
                }
            }

            override val supportsAudioAmplification = true

            override fun setAudioAmplificationDb(db: Int) {
                executeMpv {
                    mpv.setPropertyDouble("volume", 100.0 * audioAmplificationGain(db))
                }
            }
        }

    /**
     * Loads the local subtitle file at [path] in place of the external track loaded from
     * [replacedUrl], under that track's label and language. Earlier AutoSync copies are dropped too.
     */
    fun replaceExternalSubtitle(replacedUrl: String, path: String) {
        executeMpv {
            fun externalSubtitleTracks() = mpv.getPropertyNode("track-list")?.asArray()?.toList().orEmpty()
                .filter { node -> node.nodeString("type") == "sub" && node.nodeBoolean("external") == true }

            val replacedSource = replacedUrl.toMpvSource()
            val earlierCopyPrefix = "${path.substringBeforeLast('/')}/$LIBMPV_AUTOSYNC_FILE_PREFIX"
            val replaced = externalSubtitleTracks()
                .lastOrNull { node -> node.nodeString("external-filename") == replacedSource }
            val title = replaced?.let { node ->
                node.nodeString("title") ?: node.nodeString("external-filename")?.substringAfterLast('/')
            }
            val language = replaced?.nodeString("lang")
            val addMode = if (replaced?.nodeBoolean("selected") != false) "select" else "cached"
            when {
                title != null && language != null -> mpv.command("sub-add", path, addMode, title, language)
                title != null -> mpv.command("sub-add", path, addMode, title)
                else -> mpv.command("sub-add", path, addMode)
            }
            externalSubtitleTracks()
                .filter { node ->
                    val filename = node.nodeString("external-filename") ?: return@filter false
                    filename != path &&
                        (filename == replacedSource || filename.startsWith(earlierCopyPrefix))
                }
                .mapNotNull { node -> node.nodeInt("id") }
                .forEach { id -> mpv.command("sub-remove", id.toString()) }
        }
    }

    override fun currentPlaybackSnapshot(): PlayerPlaybackSnapshot = latestSnapshot

    override fun selectedAudioLanguage(): String? =
        latestAudioTracks.firstOrNull { it.isSelected }?.language

    fun setSubtitleDelayMs(delayMs: Int) {
        executeMpv {
            mpv.setPropertyDouble(
                "sub-delay",
                delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS) / 1000.0,
            )
        }
        updateStyledSubtitle()
    }

    /**
     * Adds [path] (a retimed copy of a subtitle) as a new external track and selects it, then
     * removes [replaceTrackId], an earlier copy, so repeated retiming doesn't pile up tracks.
     * Returns the new track's id, or null when it could not be added.
     */
    override suspend fun replaceAudioSyncSubtitle(
        replacedUrl: String?,
        path: String,
        title: String?,
        language: String?,
        replaceTrackId: Int?,
    ): Int? {
        if (released.get() || path.isBlank()) return null
        return withContext(mpvDispatcher) {
            if (released.get()) return@withContext null
            runCatching {
                fun externalSubtitleTracks() = mpv.getPropertyNode("track-list")?.asArray()?.toList().orEmpty()
                    .filter { node -> node.nodeString("type") == "sub" && node.nodeBoolean("external") == true }

                val wasPaused = mpv.getPropertyBoolean("pause") ?: false
                val replacedSource = replacedUrl?.toMpvSource()
                val replaced = replacedSource?.let { source ->
                    externalSubtitleTracks()
                        .lastOrNull { node -> node.nodeString("external-filename") == source }
                }
                val safeTitle = title?.takeIf { it.isNotBlank() }
                    ?: replaced?.let { node ->
                        node.nodeString("title") ?: node.nodeString("external-filename")?.substringAfterLast('/')
                    }
                val safeLanguage = language?.takeIf { it.isNotBlank() } ?: replaced?.nodeString("lang")
                when {
                    safeTitle != null && safeLanguage != null ->
                        mpv.command("sub-add", path, "select", safeTitle, safeLanguage)
                    safeTitle != null -> mpv.command("sub-add", path, "select", safeTitle)
                    else -> mpv.command("sub-add", path, "select")
                }
                mpv.setPropertyBoolean("sub-visibility", !styledSubtitleVisible)
                val added = mpv.getPropertyString("sid")?.toIntOrNull()
                if (replaceTrackId != null && replaceTrackId != added) {
                    runCatching { mpv.command("sub-remove", replaceTrackId.toString()) }
                }
                // Drop the original URL track so libmpv's track-list doesn't show a duplicate entry.
                if (replacedSource != null) {
                    externalSubtitleTracks()
                        .filter { node ->
                            val id = node.nodeInt("id") ?: return@filter false
                            val filename = node.nodeString("external-filename") ?: return@filter false
                            id != added && filename == replacedSource
                        }
                        .mapNotNull { node -> node.nodeInt("id") }
                        .forEach { id -> runCatching { mpv.command("sub-remove", id.toString()) } }
                }
                if (!wasPaused) mpv.setPropertyBoolean("pause", false)
                latestAudioTracks = extractLibmpvTracks(context, type = "audio")
                latestSubtitleTracks = extractLibmpvTracks(context, type = "sub")
                updateStyledSubtitle()
                added
            }.getOrElse {
                Log.w(TAG, "Failed to replace audio-synced external subtitle: ${it.message}")
                null
            }
        }
    }

    override suspend fun restoreOriginalAudioSyncSubtitle(
        trackId: Int,
        originalUrl: String?,
        title: String?,
        language: String?,
    ) {
        if (released.get()) return
        withContext(mpvDispatcher) {
            if (released.get()) return@withContext
            runCatching {
                if (originalUrl != null && mpv.getPropertyString("sid")?.toIntOrNull() == trackId) {
                    val safeTitle = title?.takeIf { it.isNotBlank() }
                    val safeLanguage = language?.takeIf { it.isNotBlank() }
                    val source = originalUrl.toMpvSource()
                    when {
                        safeTitle != null && safeLanguage != null ->
                            mpv.command("sub-add", source, "select", safeTitle, safeLanguage)
                        safeTitle != null -> mpv.command("sub-add", source, "select", safeTitle)
                        else -> mpv.command("sub-add", source, "select")
                    }
                    mpv.setPropertyBoolean("sub-visibility", !styledSubtitleVisible)
                }
                mpv.command("sub-remove", trackId.toString())
                latestAudioTracks = extractLibmpvTracks(context, type = "audio")
                latestSubtitleTracks = extractLibmpvTracks(context, type = "sub")
                updateStyledSubtitle()
            }.onFailure {
                Log.w(TAG, "Failed to restore original external subtitle: ${it.message}")
            }
        }
    }

    fun refreshTracks(context: Context) {
        executeMpv {
            latestAudioTracks = extractLibmpvTracks(context, type = "audio")
            latestSubtitleTracks = extractLibmpvTracks(context, type = "sub")
        }
    }

    private fun setPausedNow(paused: Boolean) {
        runCatching { mpv.setPropertyBoolean("pause", paused) }
    }

    private fun applyRequestHeadersNow(headers: Map<String, String>) {
        val (userAgent, otherHeaders) = extractMpvUserAgentAndHeaders(headers)
        mpv.setPropertyString("user-agent", userAgent)
        val serialized = otherHeaders.entries
            .sortedWith(compareBy({ it.key.lowercase(Locale.ROOT) }, { it.value }))
            .joinToString(",") { (key, value) ->
                "$key: $value"
                    .replace("\\", "\\\\")
                    .replace(",", "\\,")
            }
        mpv.setPropertyString("http-header-fields", serialized)
    }

    private fun extractLibmpvTracks(context: Context, type: String): List<LibmpvTrack> {
        val nodes = mpv.getPropertyNode("track-list")?.asArray()?.toList().orEmpty()
        val primaryId = if (type == "sub") mpv.getPropertyInt("sid") else null
        return nodes
            .filter { node ->
                node.nodeString("type") == type &&
                    !(type == "sub" && node.nodeBoolean("external") == true &&
                        node.nodeString("external-filename")?.let(::isSmartSyncedCachePath) == true)
            }
            .mapIndexedNotNull { index, node ->
                val id = node.nodeInt("id") ?: return@mapIndexedNotNull null
                val codec = node.nodeString("codec")
                val isSubtitle = type == "sub"
                val rawLabel = node.nodeString("title")
                    ?: node.nodeString("external-filename")?.substringAfterLast('/')
                    ?: codec.takeUnless { isSubtitle }
                val language = node.nodeString("lang") ?: normalizeLanguageCode(rawLabel)
                val languageLabel = language.takeIf { isSubtitle }?.let(::languageLabelResForCode)
                val label = rawLabel?.takeIf { it.isNotBlank() }
                    ?: languageLabel?.let { runBlocking { getString(it) } }
                    ?: runBlocking { getString(Res.string.compose_player_track_number, index + 1) }
                LibmpvTrack(
                    id = id,
                    label = label,
                    language = language,
                    isSelected = if (type == "sub") id == primaryId else node.nodeBoolean("selected") ?: false,
                    isForced = inferForcedSubtitleTrack(
                        label = label,
                        language = language,
                        trackId = id.toString(),
                        hasForcedSelectionFlag = node.nodeBoolean("forced") ?: false,
                    ),
                    formatBadge = if (isSubtitle) subtitleFormatBadgeForCodec(codec) else null,
                    localFileKey = if (isSubtitle && node.nodeBoolean("external") == true) {
                        node.nodeString("external-filename")?.let { startupKeysBySource[it] }
                    } else "",
                )
            }
    }
}

internal fun isSmartSyncedCachePath(path: String): Boolean =
    path.contains("/local-subtitles/") && path.contains("/timing/")

private data class LibmpvTrack(
    val id: Int,
    val label: String,
    val language: String?,
    val isSelected: Boolean,
    val isForced: Boolean,
    val formatBadge: SubtitleFormatBadge?,
    val localFileKey: String?,
)

/**
 * Splits `User-Agent` out of [headers] so libmpv receives it via its dedicated `user-agent`
 * property (defaulting to [PlayerPlaybackNetworking.DEFAULT_USER_AGENT]) and never duplicates it
 * inside `http-header-fields`.
 */
internal fun extractMpvUserAgentAndHeaders(
    headers: Map<String, String>,
): Pair<String, Map<String, String>> {
    var userAgent: String? = null
    val otherHeaders = LinkedHashMap<String, String>(headers.size)
    headers.forEach { (rawKey, rawValue) ->
        val key = rawKey.trim()
        val value = rawValue.trim()
        if (key.isEmpty() || value.isEmpty()) return@forEach
        if (key.equals("User-Agent", ignoreCase = true)) {
            userAgent = value
        } else {
            otherHeaders[key] = value
        }
    }
    return (userAgent ?: PlayerPlaybackNetworking.DEFAULT_USER_AGENT) to otherHeaders
}

private const val LIBMPV_MAX_VOLUME_PERCENT = 400

private fun libmpvCacheBytes(): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) 64 * 1024 * 1024 else 32 * 1024 * 1024

private fun Int.logIfMpvError(option: String) {
    if (this < 0) Log.w(TAG, "libmpv option failed: $option status=$this")
}

private fun Double?.toMillis(): Long =
    this?.takeIf { it.isFinite() && it > 0.0 }?.let { (it * 1000.0).toLong() } ?: 0L

private fun MPVNode.nodeString(key: String): String? =
    runCatching { this[key]?.asString() }.getOrNull()?.takeIf { it.isNotBlank() }

private fun MPVNode.nodeInt(key: String): Int? =
    runCatching { this[key]?.asInt()?.toInt() }.getOrNull()

private fun MPVNode.nodeBoolean(key: String): Boolean? =
    runCatching { this[key]?.asBoolean() }.getOrNull()

private fun androidx.compose.ui.graphics.Color.toMpvColor(): String {
    val argb = toArgb()
    val alpha = (argb ushr 24) and 0xff
    val red = (argb shr 16) and 0xff
    val green = (argb shr 8) and 0xff
    val blue = argb and 0xff
    return "#%02X%02X%02X%02X".format(alpha, red, green, blue)
}

private fun androidx.compose.ui.graphics.Color.alphaByte(): Int =
    (toArgb() ushr 24) and 0xff

private fun SubtitleStyleState.toMpvSubtitleFontSize(): Int =
    (fontSizeSp * MPV_SUBTITLE_FONT_SIZE_SCALE).toInt().coerceIn(
        MPV_SUBTITLE_FONT_SIZE_MIN,
        MPV_SUBTITLE_FONT_SIZE_MAX,
    )

private fun SubtitleStyleState.toMpvSubtitleOutlineSize(): Int =
    if (!outlineEnabled) 0 else (normalizeSubtitleOutlineWidth(outlineWidth) * MPV_SUBTITLE_OUTLINE_SIZE_SCALE).roundToInt().coerceAtLeast(1)

private fun SubtitleStyleState.toMpvSubtitleBorderStyle(): String =
    if (outlineEnabled) {
        "outline-and-shadow"
    } else if (backgroundColor.alphaByte() > 0) {
        "opaque-box"
    } else {
        "outline-and-shadow"
    }

private const val MPV_SUBTITLE_FONT_SIZE_SCALE = 55.0 / 18.0
private const val MPV_SUBTITLE_FONT_SIZE_MIN = 36
private const val MPV_SUBTITLE_FONT_SIZE_MAX = 183
private const val MPV_SUBTITLE_OUTLINE_SIZE_SCALE = 1.5

private fun ExoPlayer.snapshot(): PlayerPlaybackSnapshot {
    val (videoWidth, videoHeight) = videoDimensions()
    val isLoading = playbackState == Player.STATE_IDLE || playbackState == Player.STATE_BUFFERING
    return PlayerPlaybackSnapshot(
        isLoading = isLoading,
        // Tracks are known once the source is opened and its container read.
        isOpening = isLoading && currentTracks.isEmpty,
        isPlaying = isPlaying,
        isEnded = playbackState == Player.STATE_ENDED,
        durationMs = duration.coerceAtLeast(0L),
        positionMs = currentPosition.coerceAtLeast(0L),
        bufferedPositionMs = bufferedPosition.coerceAtLeast(0L),
        playbackSpeed = playbackParameters.speed,
        videoWidth = videoWidth,
        videoHeight = videoHeight,
        droppedVideoFrames = videoDecoderCounters?.droppedBufferCount?.toLong() ?: 0L,
    )
}

private fun ExoPlayer.videoDimensions(): Pair<Int, Int> {
    val format = videoFormat ?: return videoSize.width to videoSize.height
    val hasCrop = format.decodedWidth != Format.NO_VALUE &&
        format.decodedHeight != Format.NO_VALUE &&
        (format.decodedWidth > format.width || format.decodedHeight > format.height)
    val baseWidth = if (hasCrop) format.width else (format.width.takeIf { it > 0 } ?: videoSize.width)
    val baseHeight = if (hasCrop) format.height else (format.height.takeIf { it > 0 } ?: videoSize.height)
    val ratio = format.pixelWidthHeightRatio
    return if (ratio != 1f) (baseWidth * ratio).roundToInt() to baseHeight else baseWidth to baseHeight
}

private fun ExoPlayer.shouldKeepPlayerScreenOn(): Boolean =
    playerError == null &&
        playWhenReady &&
        playbackState in setOf(Player.STATE_BUFFERING, Player.STATE_READY)

private data class TrackSelectionSnapshot(
    val trackType: Int,
    val index: Int,
    val id: String?,
    val language: String?,
    val label: String?,
    val sampleMimeType: String?,
    val codecs: String?,
    val channelCount: Int,
    val roleFlags: Int,
)

private fun ExoPlayer.captureSelectedTrack(trackType: Int): TrackSelectionSnapshot? {
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != trackType) continue
        if (group.isSelected) {
            val format = group.mediaTrackGroup.getFormat(0)
            return TrackSelectionSnapshot(
                trackType = trackType,
                index = idx,
                id = format.id,
                language = format.language,
                label = format.label,
                sampleMimeType = format.sampleMimeType,
                codecs = format.codecs,
                channelCount = format.channelCount,
                roleFlags = format.roleFlags,
            )
        }
        idx++
    }
    return null
}

private fun ExoPlayer.restoreTrackSelection(selection: TrackSelectionSnapshot): Boolean {
    selection.id?.takeIf { it.isNotBlank() }?.let { id ->
        val restored = selectTrackByPredicate(selection.trackType, "id=$id") { _, format ->
            format.id == id
        }
        if (restored) {
            return true
        }
    }

    selection.label?.takeIf { it.isNotBlank() }?.let { label ->
        val restored = selectTrackByPredicate(selection.trackType, "label=$label") { _, format ->
            format.label.equals(label, ignoreCase = true) &&
                (selection.language.isNullOrBlank() ||
                    format.language.equals(selection.language, ignoreCase = true))
        }
        if (restored) {
            return true
        }
    }

    val technicalMatchIndexes = mutableListOf<Int>()
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != selection.trackType) continue
        val format = group.mediaTrackGroup.getFormat(0)
        if (
            !selection.language.isNullOrBlank() &&
            format.language.equals(selection.language, ignoreCase = true) &&
            format.sampleMimeType == selection.sampleMimeType &&
            format.codecs == selection.codecs &&
            format.channelCount == selection.channelCount &&
            format.roleFlags == selection.roleFlags
        ) {
            technicalMatchIndexes.add(idx)
        }
        idx++
    }
    if (technicalMatchIndexes.size == 1) {
        return selectTrackByIndex(selection.trackType, technicalMatchIndexes.first())
    }

    return selectTrackByIndex(selection.trackType, selection.index)
}

private fun PlaybackException.isDecoderFailure(): Boolean =
    errorCode in setOf(
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
    )

private fun PlayerResizeMode.toExoResizeMode(): Int =
    when (this) {
        PlayerResizeMode.Fit -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        PlayerResizeMode.Fill -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        PlayerResizeMode.Zoom -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    }

private fun PlayerView.syncLibassOverlay(
    player: ExoPlayer,
    enabled: Boolean,
    renderMode: String = "VIDEO_EFFECT",
    tunnelingEnabled: Boolean = false,
) {
    // Atlas pipeline always draws through AssSubtitleSurfaceView in the top-level overlay container.
    val containerId = R.id.libass_overlay_container_gl
    val overlayContainer = findViewById<android.widget.FrameLayout>(containerId) ?: return
    // Overlay is needed only in OVERLAY render mode or tunneled playback.
    // VIDEO_EFFECT draws subtitles directly onto each video frame - no overlay needed.
    val needsOverlay = enabled && (renderMode == "OVERLAY" || tunnelingEnabled)
    val boundPlayer = getTag(R.id.libass_overlay_bound_player) as? ExoPlayer
    val hasOverlayChild = overlayContainer.hasAssOverlayChild()

    if (!needsOverlay) {
        if (hasOverlayChild) {
            overlayContainer.removeAssOverlayChildren()
        }
        if (boundPlayer != null) {
            boundPlayer.getAssHandlerCompat()?.videoFrameCallback = null
            setTag(R.id.libass_overlay_bound_player, null)
        }
        return
    }

    val assHandler = player.getAssHandlerCompat() ?: return
    if (boundPlayer === player && hasOverlayChild) {
        return
    }

    overlayContainer.removeAssOverlayChildren()
    val assSubtitleView = AssSubtitleSurfaceView(overlayContainer.context, assHandler)
    // Wire video frame callback to drive subtitle rendering.
    // The primary path (VideoFrameMetadataListener) provides vsync-pinned timing.
    // When it doesn't fire (tunneled playback), AssPositionRenderer in the
    // RenderersFactory provides position-based fallback on every render loop.
    assHandler.videoFrameCallback = { presentationTimeUs, releaseTimeNs ->
        assSubtitleView.requestRender(presentationTimeUs, releaseTimeNs)
    }
    overlayContainer.addView(
        assSubtitleView,
        android.widget.FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
    )
    setTag(R.id.libass_overlay_bound_player, player)
    post { syncLibassOverlayGeometry() }
}
private fun android.widget.FrameLayout.hasAssOverlayChild(): Boolean {
    for (index in 0 until childCount) {
        if (getChildAt(index) is AssSubtitleSurfaceView) {
            return true
        }
    }
    return false
}

private fun android.widget.FrameLayout.removeAssOverlayChildren() {
    for (index in childCount - 1 downTo 0) {
        if (getChildAt(index) is AssSubtitleSurfaceView) {
            removeViewAt(index)
        }
    }
}

private fun PlayerView.releaseLibassOverlay() {
    findViewById<android.widget.FrameLayout>(R.id.libass_overlay_container_gl)
        ?.removeAssOverlayChildren()
    setTag(R.id.libass_overlay_bound_player, null)
}

private const val PIP_FALLBACK_SUBTITLE_SCALE = 0.4f

/** Height of a fitted video inside [viewSize], or null if either size is unknown. */
private fun displayedVideoHeightPx(viewSize: IntSize, videoSize: VideoSize): Float? {
    if (viewSize.width <= 0 || viewSize.height <= 0 || videoSize.width <= 0 || videoSize.height <= 0) return null
    val videoAspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
    return minOf(viewSize.height.toFloat(), viewSize.width / videoAspect)
}

/**
 * Remembers the last subtitle style applied to a [PlayerView] so the style is not set again on
 * every snapshot.
 */
private class SubtitleStyleGuard {
    private var view: PlayerView? = null
    private var style: SubtitleStyleState? = null
    private var pipVideoHeightPx: Float? = null

    fun shouldApply(view: PlayerView, style: SubtitleStyleState, pipVideoHeightPx: Float?): Boolean {
        if (this.view === view && this.style == style && this.pipVideoHeightPx == pipVideoHeightPx) {
            return false
        }
        this.view = view
        this.style = style
        this.pipVideoHeightPx = pipVideoHeightPx
        return true
    }
}

/**
 * [pipVideoHeightPx] is null outside PiP. In PiP it is the video height outside PiP (0 if unknown),
 * so subtitles shrink and grow with the video exactly as it is shown full screen.
 */

private fun transformedChildBoundsInParent(child: View): android.graphics.RectF? {
    if (child.width <= 0 || child.height <= 0) return null
    return android.graphics.RectF(0f, 0f, child.width.toFloat(), child.height.toFloat()).also { bounds ->
        child.matrix.mapRect(bounds)
        bounds.offset(child.left.toFloat(), child.top.toFloat())
    }
}

private data class LibassOverlayMargins(
    val top: Int,
    val bottom: Int,
    val left: Int,
    val right: Int
)

private fun libassOverlayMargins(
    overlayWidth: Int,
    overlayHeight: Int,
    videoBounds: android.graphics.RectF
): LibassOverlayMargins? {
    if (
        overlayWidth <= 0 || overlayHeight <= 0 ||
        !videoBounds.left.isFinite() || !videoBounds.top.isFinite() ||
        !videoBounds.right.isFinite() || !videoBounds.bottom.isFinite() ||
        videoBounds.width() <= 0f || videoBounds.height() <= 0f
    ) {
        return null
    }
    return LibassOverlayMargins(
        top = videoBounds.top.roundToInt(),
        bottom = (overlayHeight - videoBounds.bottom).roundToInt(),
        left = videoBounds.left.roundToInt(),
        right = (overlayWidth - videoBounds.right).roundToInt()
    )
}

/**
 * Computes the distance from the libass overlay frame to the visible video rectangle
 * using the actual transformed bounds of exo_content_frame, then applies them to
 * AssHandler. Only runs when the overlay SurfaceView exists (OVERLAY render mode).
 */
private fun PlayerView.syncLibassOverlayGeometry() {
    val overlay = findViewById<android.widget.FrameLayout>(R.id.libass_overlay_container_gl)
    val assOverlayView = overlay?.findAssOverlayChild()
    val contentFrame = findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
    val exoPlayer = player as? ExoPlayer
    val assHandler = exoPlayer?.getAssHandlerCompat()

    if (assOverlayView == null || assHandler == null || contentFrame == null) return

    val overlayWidth = overlay?.width ?: 0
    val overlayHeight = overlay?.height ?: 0
    val videoBounds = transformedChildBoundsInParent(contentFrame) ?: return
    val margins = libassOverlayMargins(overlayWidth, overlayHeight, videoBounds) ?: return

    assHandler.setMargins(margins.top, margins.bottom, margins.left, margins.right)
    assHandler.setUseMargins(false)
    assOverlayView.invalidateSubtitles()
}

private fun android.widget.FrameLayout.findAssOverlayChild(): AssSubtitleSurfaceView? {
    for (index in 0 until childCount) {
        val child = getChildAt(index)
        if (child is AssSubtitleSurfaceView) {
            return child
        }
    }
    return null
}

/**
 * [pipVideoHeightPx] is null outside PiP. In PiP it is the video height outside PiP (0 if unknown),
 * so subtitles shrink and grow with the video exactly as it is shown full screen.
 */
private fun PlayerView.applySubtitleStyle(style: SubtitleStyleState, pipVideoHeightPx: Float? = null) {
    (player as? ExoPlayer)?.getAssHandlerCompat()?.applyAssFontScaleCompat(style.assScale.toFloat())
    findViewById<android.widget.FrameLayout>(R.id.libass_overlay_container_gl)
        ?.findAssOverlayChild()
        ?.invalidateSubtitles()
    subtitleView?.apply {
        val baseBottomPaddingFraction = SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION * 2f / 3f
        val offsetFraction = (style.bottomOffset / 1000f).coerceIn(0f, SUBTITLE_BOTTOM_OFFSET_MAX / 1000f)
        val bottomPaddingFraction = (baseBottomPaddingFraction + offsetFraction).coerceIn(0f, 1f)
        applySubtitleBrightnessLayer(style.brightnessFactor)

        setApplyEmbeddedStyles(false)
        setApplyEmbeddedFontSizes(false)
        setBottomPaddingFraction(bottomPaddingFraction)
        setStyle(
            CaptionStyleCompat(
                style.textColor.toArgb(),
                style.backgroundColor.toArgb(),
                android.graphics.Color.TRANSPARENT,
                when {
                    style.outlineEnabled -> CaptionStyleCompat.EDGE_TYPE_OUTLINE
                    style.appearance.shadowEnabled -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
                    else -> CaptionStyleCompat.EDGE_TYPE_NONE
                },
                if (style.outlineEnabled) {
                    style.outlineColor.toArgb()
                } else if (style.appearance.shadowEnabled) {
                    android.graphics.Color.argb((style.appearance.shadowOpacity * 255 / 100).coerceIn(0, 255), 0, 0, 0)
                } else {
                    style.outlineColor.toArgb()
                },
                SubtitleFontStorage.typeface(style.appearance.fontId, style.bold),
            )
        )
        val fontSizeSp = style.fontSizeSp.toFloat()
        when {
            pipVideoHeightPx == null -> setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp)
            // The PiP window matches the video, so a fraction of its height follows window resizes.
            pipVideoHeightPx > 0f -> setFractionalTextSize(
                TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, fontSizeSp, resources.displayMetrics) /
                    pipVideoHeightPx,
            )
            // Full-screen size unknown: fall back to a fixed PiP scale.
            else -> setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp * PIP_FALLBACK_SUBTITLE_SCALE)
        }
    }
}

/**
 * Dims everything the SubtitleView draws (text and bitmap subtitles such as PGS) by drawing it
 * through a hardware layer with a color-scaling filter. Alpha is kept, so dimmed text stays opaque.
 */
private fun View.applySubtitleBrightnessLayer(factor: Float) {
    if (factor >= 1f) {
        if (layerType != View.LAYER_TYPE_NONE) setLayerType(View.LAYER_TYPE_NONE, null)
        return
    }
    val matrix = android.graphics.ColorMatrix().apply { setScale(factor, factor, factor, 1f) }
    val paint = android.graphics.Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(matrix) }
    setLayerType(View.LAYER_TYPE_HARDWARE, paint)
}

/**
 * A downloaded file is read from disk, so it needs a much smaller buffer than a stream.
 * `content:` URIs that do not come from a download provider point at local files too.
 */
private fun MediaItem.isLocalFileSource(): Boolean {
    val uri = localConfiguration?.uri ?: return false
    return when (uri.scheme?.lowercase()) {
        "file" -> true
        "content" -> !uri.authority.orEmpty().contains("downloads", ignoreCase = true)
        else -> false
    }
}

/**
 * Cheap fingerprint of the player's audio groups and their selection. The full track list is
 * only rebuilt when this signature changes, so the runtime tick does not allocate a new list.
 */
private fun ExoPlayer.audioTrackSignature(): String {
    val signature = StringBuilder()
    for (group in currentTracks.groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        signature.append(group.length).append(':')
            .append(group.isSelected).append(':')
        val trackCount = group.mediaTrackGroup.length
        if (trackCount > 0) {
            val format = group.mediaTrackGroup.getFormat(0)
            signature.append(format.id).append(':').append(format.language)
        }
        signature.append(';')
    }
    return signature.toString()
}

/** Caches the audio track list and rebuilds it only when the track signature changes. */
private class AudioTrackCache {
    private var signature: String? = null
    private var tracks: List<AudioTrack> = emptyList()

    fun tracks(player: ExoPlayer, context: Context): List<AudioTrack> {
        val currentSignature = player.audioTrackSignature()
        if (currentSignature != signature) {
            signature = currentSignature
            tracks = player.extractAudioTracks(context)
        }
        return tracks
    }
}

private fun ExoPlayer.extractAudioTracks(context: Context): List<AudioTrack> {
    val tracks = mutableListOf<AudioTrack>()
    val trackNameProvider = CustomDefaultTrackNameProvider(context.resources)
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        val format = group.mediaTrackGroup.getFormat(0)
        val label = trackNameProvider.getTrackName(format).takeIf { it.isNotBlank() }
            ?: runBlocking { getString(Res.string.compose_player_track_number, idx + 1) }
        tracks.add(
            AudioTrack(
                index = idx,
                id = format.id ?: idx.toString(),
                label = label,
                language = format.language,
                isSelected = group.isSelected,
            )
        )
        idx++
    }
    return tracks
}

private fun ExoPlayer.applySubtitleTrackPreferences(
    preferredLanguage: String,
    useForcedSubtitles: Boolean,
    autoSelectionApplied: Boolean,
    hasActiveSubtitle: Boolean,
    useCustomSubtitles: Boolean,
) {
    if ((hasActiveSubtitle || useCustomSubtitles) && autoSelectionApplied) {
        return
    }

    val builder = trackSelectionParameters.buildUpon()
    val resolvedPreferred = exoPreferredTextLanguage(preferredLanguage)

    if (resolvedPreferred == null) {
        builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        builder.setPreferredTextLanguage(null)
    } else {
        val userDisabledSubtitles = autoSelectionApplied && !hasActiveSubtitle
        val shouldSuppressExoAutoSelect = useForcedSubtitles && !autoSelectionApplied
        if (!userDisabledSubtitles && !shouldSuppressExoAutoSelect) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        }
        if (!shouldSuppressExoAutoSelect) {
            builder.setPreferredTextLanguage(resolvedPreferred)
        }
    }

    val currentFlags = trackSelectionParameters.ignoredTextSelectionFlags
    val newFlags = if (!useForcedSubtitles) {
        currentFlags or C.SELECTION_FLAG_FORCED
    } else {
        currentFlags and C.SELECTION_FLAG_FORCED.inv()
    }
    builder.setIgnoredTextSelectionFlags(newFlags)
    trackSelectionParameters = builder.build()
}

private fun exoPreferredTextLanguage(preferredLanguage: String): String? {
    val normalized = normalizeLanguageCode(preferredLanguage) ?: return null
    return when (normalized) {
        SubtitleLanguageOption.NONE,
        SubtitleLanguageOption.FORCED,
        -> null
        SubtitleLanguageOption.DEVICE ->
            DeviceLanguagePreferences.preferredLanguageCodes().firstOrNull()
        else -> normalized
    }
}

private fun ExoPlayer.extractSubtitleTracks(context: Context): List<SubtitleTrack> {
    val tracks = mutableListOf<SubtitleTrack>()
    val trackNameProvider = CustomDefaultTrackNameProvider(context.resources)
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != C.TRACK_TYPE_TEXT) continue
        val format = group.mediaTrackGroup.getFormat(0)
        val hasForcedSelectionFlag = (format.selectionFlags and C.SELECTION_FLAG_FORCED) != 0
        tracks.add(
            SubtitleTrack(
                index = idx,
                id = format.id ?: idx.toString(),
                label = trackNameProvider.getSubtitleTrackName(format),
                language = format.language,
                isSelected = group.isSelected,
                isForced = inferForcedSubtitleTrack(
                    label = format.label,
                    language = format.language,
                    trackId = format.id,
                    hasForcedSelectionFlag = hasForcedSelectionFlag,
                ),
                formatBadge = format.subtitleFormatBadge(),
                localFileKey = format.id?.substringAfterLast(':')?.takeIf { it.startsWith("nuvio_local_") }.orEmpty(),
            )
        )
        idx++
    }
    return tracks
}

private fun Format.subtitleFormatBadge(): SubtitleFormatBadge? {
    if (isAssSubtitleFormat()) return SubtitleFormatBadge.ASS
    val mimeTypes = listOfNotNull(sampleMimeType) +
        codecs?.split(',')?.map { it.trim().lowercase() }.orEmpty()
    return when {
        MimeTypes.APPLICATION_PGS in mimeTypes -> SubtitleFormatBadge.PGS
        MimeTypes.APPLICATION_VOBSUB in mimeTypes -> SubtitleFormatBadge.VOBSUB
        MimeTypes.APPLICATION_DVBSUBS in mimeTypes -> SubtitleFormatBadge.DVB
        else -> null
    }
}

private fun ExoPlayer.selectTrackByIndex(trackType: Int, targetIndex: Int): Boolean {
    return selectTrackByPredicate(trackType, "index=$targetIndex") { idx, _ ->
        idx == targetIndex
    }
}

private fun ExoPlayer.selectTrackByPredicate(
    trackType: Int,
    targetDescription: String,
    predicate: (index: Int, format: Format) -> Boolean,
): Boolean {
    val typeName = if (trackType == C.TRACK_TYPE_AUDIO) "AUDIO" else "TEXT"
    Log.d(TAG, "selectTrack: type=$typeName target=$targetDescription")
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != trackType) continue
        val format = group.mediaTrackGroup.getFormat(0)
        if (!predicate(idx, format)) {
            idx++
            continue
        }
        Log.d(TAG, "selectTrack: found group at idx=$idx, format.id=${format.id}, lang=${format.language}, label=${format.label}")
        trackSelectionParameters = trackSelectionParameters
            .buildUpon()
            .setOverrideForType(
                TrackSelectionOverride(group.mediaTrackGroup, listOf(0))
            )
            .build()
        Log.d(TAG, "selectTrack: override applied")
        return true
    }
    Log.w(TAG, "selectTrack: no group found for type=$typeName target=$targetDescription (total groups scanned=$idx)")
    return false
}

private fun ExoPlayer.logCurrentTracks(context: String) {
    Log.d(TAG, "--- logCurrentTracks ($context) ---")
    Log.d(TAG, "  textDisabled=${trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)}")
    for (group in currentTracks.groups) {
        val typeName = when (group.type) {
            C.TRACK_TYPE_AUDIO -> "AUDIO"
            C.TRACK_TYPE_TEXT -> "TEXT"
            C.TRACK_TYPE_VIDEO -> "VIDEO"
            else -> "OTHER(${group.type})"
        }
        if (group.type != C.TRACK_TYPE_TEXT && group.type != C.TRACK_TYPE_AUDIO) continue
        val format = group.mediaTrackGroup.getFormat(0)
        Log.d(TAG, "  group type=$typeName id=${format.id} lang=${format.language} label=${format.label} selected=${group.isSelected} supported=${group.isSupported}")
    }
    Log.d(TAG, "--- end logCurrentTracks ---")
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun PlayerView.videoBoundsFraction(aspectRatio: Float): RectF? {
    val subtitleView = this.subtitleView ?: return null
    val viewWidth = subtitleView.width.toFloat()
    val viewHeight = subtitleView.height.toFloat()
    if (viewWidth <= 0f || viewHeight <= 0f) return null

    if (aspectRatio > 0f) {
        val parentRatio = viewWidth / viewHeight
        return if (parentRatio > aspectRatio) {
            val fitW = viewHeight * aspectRatio
            val leftPx = (viewWidth - fitW) / 2f
            RectF(leftPx / viewWidth, 0f, (leftPx + fitW) / viewWidth, 1f)
        } else {
            val fitH = viewWidth / aspectRatio
            val topPx = (viewHeight - fitH) / 2f
            RectF(0f, topPx / viewHeight, 1f, (topPx + fitH) / viewHeight)
        }
    }

    val contentFrame = getTag(androidx.media3.ui.R.id.exo_content_frame) as? AspectRatioFrameLayout
        ?: findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
            ?.also { setTag(androidx.media3.ui.R.id.exo_content_frame, it) }
        ?: return null
    val frameWidth = contentFrame.width.toFloat()
    val frameHeight = contentFrame.height.toFloat()
    if (frameWidth <= 0f || frameHeight <= 0f) return null
    if (frameWidth > viewWidth || frameHeight > viewHeight) return null
    val left = contentFrame.x / viewWidth
    val top = contentFrame.y / viewHeight
    return RectF(
        left,
        top,
        left + frameWidth / viewWidth,
        top + frameHeight / viewHeight,
    )
}

/**
 * Layout the app's FFmpeg audio decoder mixes surround audio down to. [normalize] lowers the mix
 * so it cannot clip, at the cost of overall volume.
 */
private data class FfmpegAudioDownmix(
    val channels: AudioOutputChannels,
    val normalize: Boolean,
)

@androidx.annotation.OptIn(UnstableApi::class)
private class SubtitleOffsetRenderersFactory(
    context: Context,
    private val subtitleDelayUsProvider: () -> Long,
    private val audioDelayUsProvider: () -> Long,
    private val audioAmplificationDbProvider: () -> Int,
    private val nightModeProvider: () -> NightMode,
    private val audioDownmix: FfmpegAudioDownmix?,
    private val preferAppAudioDecoder: Boolean,
    private val centerMixLevelDbProvider: () -> Int,
    private val onFfmpegAudioRenderer: (FfmpegAudioRenderer?) -> Unit,
    private val shouldNormalizeCuePositionProvider: () -> Boolean,
    private val shouldStripSdhProvider: () -> Boolean,
    private val presentCues: (List<Cue>) -> List<Cue>,
    private val videoBoundsFractionProvider: () -> RectF?,
    private val dropDolbyVisionVideoDecoders: Boolean = false,
    private val activeSourceUrlProvider: () -> String = { "" },
) : DefaultRenderersFactory(context) {
    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        super.buildVideoRenderers(
            context,
            extensionRendererMode,
            DolbyVisionHevcFallbackMediaCodecSelector(mediaCodecSelector, dropDolbyVisionVideoDecoders),
            enableDecoderFallback,
            eventHandler,
            eventListener,
            allowedVideoJoiningTimeMs,
            out,
        )
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink {
        val baseAudioSink = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioProcessors(
                arrayOf(
                    GainAudioProcessor(audioAmplificationDbProvider),
                    NightModeAudioProcessor(nightModeProvider),
                ),
            )
            .build()
        return AudioSyncTaps.wrapAudioSink(baseAudioSink, activeSourceUrlProvider)
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        val startIndex = out.size
        super.buildAudioRenderers(
            context,
            if (preferAppAudioDecoder) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER else extensionRendererMode,
            DolbyFreeMediaCodecSelector(mediaCodecSelector),
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out,
        )
        val ffmpegRenderer = out.subList(startIndex, out.size).filterIsInstance<FfmpegAudioRenderer>().firstOrNull()
        ffmpegRenderer?.run {
            if (audioDownmix != null) {
                setAudioOutputChannels(audioDownmix.channels.ffmpegLayoutName, audioDownmix.channels.channelCount)
                setDownmixNormalizationEnabled(audioDownmix.normalize)
            } else {
                setAudioOutputChannels(null, 0)
                setDownmixNormalizationEnabled(false)
            }
            setCenterMixLevelDb(centerMixLevelDbProvider())
        }
        onFfmpegAudioRenderer(ffmpegRenderer)
    }

    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: android.os.Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        val normalizingOutput = CueNormalizingTextOutput(
            delegate = output,
            shouldNormalizeCuePositionProvider = shouldNormalizeCuePositionProvider,
            shouldStripSdhProvider = shouldStripSdhProvider,
            presentCues = presentCues,
            videoBoundsFractionProvider = videoBoundsFractionProvider,
        )
        val startIndex = out.size
        super.buildTextRenderers(context, normalizingOutput, outputLooper, extensionRendererMode, out)
        for (index in startIndex until out.size) {
            out[index] = SubtitleOffsetRenderer(
                baseRenderer = out[index],
                subtitleDelayUsProvider = subtitleDelayUsProvider,
                audioDelayUsProvider = audioDelayUsProvider,
            )
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal class DolbyVisionHevcFallbackMediaCodecSelector(
    private val delegate: MediaCodecSelector,
    private val dropDolbyVisionDecoders: Boolean,
) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): List<MediaCodecInfo> {
        if (dropDolbyVisionDecoders && mimeType == MimeTypes.VIDEO_DOLBY_VISION) {
            return emptyList()
        }
        return delegate.getDecoderInfos(
            mimeType,
            requiresSecureDecoder,
            requiresTunnelingDecoder,
        )
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun Format.isFallbackCompatibleDolbyVisionFormat(): Boolean {
    val codec = codecs.orEmpty().lowercase(Locale.US)
    val isDolbyVision = sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION ||
        listOf("dvhe", "dvh1", "dvav", "dva1").any(codec::contains)
    if (!isDolbyVision) return false
    // Profile 5 has no backward-compatible SDR/HDR10 HEVC base layer.
    return !codec.contains("dvhe.05") && !codec.contains("dvh1.05")
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun androidx.media3.common.Tracks.hasFallbackCompatibleDolbyVisionVideoTrack(): Boolean =
    groups.any { group ->
        group.type == C.TRACK_TYPE_VIDEO && (0 until group.length).any { index ->
            group.getTrackFormat(index).isFallbackCompatibleDolbyVisionFormat()
        }
    }

/**
 * Hides the crashing platform Dolby decoders (e.g. `c2.dolby.eac3.decoder.eac3`) from the
 * MediaCodec audio renderer so the bundled ffmpeg extension renderer handles AC-3/E-AC-3
 * (including E-AC-3 JOC) from the very first prepare attempt instead of failing once and retrying.
 */
@androidx.annotation.OptIn(UnstableApi::class)
private class DolbyFreeMediaCodecSelector(
    private val delegate: MediaCodecSelector,
) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): List<MediaCodecInfo> {
        val decoderInfos = delegate.getDecoderInfos(
            mimeType,
            requiresSecureDecoder,
            requiresTunnelingDecoder,
        )
        if (mimeType != MimeTypes.AUDIO_AC3 &&
            mimeType != MimeTypes.AUDIO_E_AC3 &&
            mimeType != MimeTypes.AUDIO_E_AC3_JOC
        ) {
            return decoderInfos
        }
        return decoderInfos.filterNot { it.name.contains("dolby", ignoreCase = true) }
    }
}

private class CueNormalizingTextOutput(
    private val delegate: TextOutput,
    private val shouldNormalizeCuePositionProvider: () -> Boolean,
    private val shouldStripSdhProvider: () -> Boolean,
    private val presentCues: (List<Cue>) -> List<Cue>,
    private val videoBoundsFractionProvider: () -> RectF?,
) : TextOutput {
    override fun onCues(cueGroup: CueGroup) {
        val processed = cueGroup.cues.mapNotNull(::processCue)
        delegate.onCues(CueGroup(presentCues(processed), cueGroup.presentationTimeUs))
    }

    @Deprecated("Uses the deprecated Media3 callback for text outputs.")
    override fun onCues(cues: List<Cue>) {
        delegate.onCues(presentCues(cues.mapNotNull(::processCue)))
    }

    private fun processCue(cue: Cue): Cue? {
        var processed = fixRtlCueText(cue)
        if (shouldStripSdhProvider()) {
            val text = processed.text?.toString() ?: return processed
            val filtered = SubtitleSdhFilter.filter(text) ?: return null
            if (filtered != text) {
                processed = processed.buildUpon().setText(filtered).build()
            }
        }
        if (shouldNormalizeCuePositionProvider()) {
            processed = normalizeCuePosition(processed)
        }
        if (processed.bitmap != null) {
            val bounds = videoBoundsFractionProvider()
            if (bounds != null && bounds.width() > 0f && bounds.height() > 0f) {
                val isIdentity = bounds.left == 0f && bounds.top == 0f
                    && bounds.width() == 1f && bounds.height() == 1f
                if (!isIdentity) {
                    processed = remapBitmapCueToVideoBounds(processed, bounds)
                }
            }
        }
        return processed
    }

    private fun remapBitmapCueToVideoBounds(cue: Cue, bounds: RectF): Cue {
        val builder = cue.buildUpon()
        if (cue.position != Cue.DIMEN_UNSET) {
            builder.setPosition(bounds.left + cue.position * bounds.width())
        }
        if (cue.size != Cue.DIMEN_UNSET) {
            builder.setSize(cue.size * bounds.width())
        }
        if (cue.lineType == Cue.LINE_TYPE_FRACTION && cue.line != Cue.DIMEN_UNSET) {
            builder.setLine(bounds.top + cue.line * bounds.height(), Cue.LINE_TYPE_FRACTION)
        }
        if (cue.bitmapHeight != Cue.DIMEN_UNSET) {
            builder.setBitmapHeight(cue.bitmapHeight * bounds.height())
        }
        return builder.build()
    }

    private fun normalizeCuePosition(cue: Cue): Cue {
        if (cue.bitmap != null || cue.verticalType != Cue.TYPE_UNSET || cue.line == Cue.DIMEN_UNSET) {
            return cue
        }
        return cue.buildUpon()
            .setLine(Cue.DIMEN_UNSET, Cue.TYPE_UNSET)
            .setLineAnchor(Cue.TYPE_UNSET)
            .build()
    }

    private fun fixRtlCueText(cue: Cue): Cue =
        PlayerSubtitleRtlFix.fixCueText(cue, isBuiltInSubtitle = true)
}

@androidx.annotation.OptIn(UnstableApi::class)
private class SubtitleOffsetRenderer(
    baseRenderer: Renderer,
    private val subtitleDelayUsProvider: () -> Long,
    private val audioDelayUsProvider: () -> Long,
) : ForwardingRenderer(baseRenderer) {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        // The audio delay moves video ahead of the audio clock; subtitles follow the video.
        val adjustedPositionUs = (positionUs + audioDelayUsProvider() - subtitleDelayUsProvider()).coerceAtLeast(0L)
        super.render(adjustedPositionUs, elapsedRealtimeUs)
    }
}

private fun diagnosticElapsedSince(startedAtMs: Long): Long =
    if (startedAtMs <= 0L) -1L else (SystemClock.elapsedRealtime() - startedAtMs).coerceAtLeast(0L)

private fun diagnosticPlaybackSource(value: String): String = runCatching {
    val uri = Uri.parse(value)
    val host = uri.host.orEmpty()
    val isLoopback = host == "127.0.0.1" || host == "localhost" || host == "::1"
    "scheme=${uri.scheme ?: "none"},host=${host.ifBlank { "none" }},port=${uri.port},loopback=$isLoopback"
}.getOrDefault("unparseable")

private fun isLoopbackPlaybackSource(value: String): Boolean = runCatching {
    when (Uri.parse(value).host.orEmpty().lowercase()) {
        "127.0.0.1", "localhost", "::1" -> true
        else -> false
    }
}.getOrDefault(false)

private fun diagnosticPlayerMessage(value: String?): String =
    value?.replace('\n', ' ')?.replace('\r', ' ')?.take(160) ?: "none"

private fun diagnosticThrowableChain(value: Throwable): String =
    generateSequence(value) { it.cause }
        .take(6)
        .joinToString(" -> ") { error ->
            "${error.javaClass.simpleName}:${diagnosticPlayerMessage(error.message)}"
        }
        .let(::diagnosticPlayerMessage)

internal class SubtitleRequestHeaderDataSourceFactory(
    private val upstreamFactory: DataSource.Factory,
    private val externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
) : DataSource.Factory {
    override fun createDataSource(): DataSource =
        SubtitleRequestHeaderDataSource(
            upstream = upstreamFactory.createDataSource(),
            externalSubtitles = externalSubtitles,
        )
}

internal class SubtitleRequestHeaderDataSource(
    private val upstream: DataSource,
    private val externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
) : DataSource {
    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val url = dataSpec.uri.toString()
        val subtitle = externalSubtitles.find { it.url == url }
        val headers = subtitle?.headers
        
        return if (headers.isNullOrEmpty()) {
            upstream.open(dataSpec)
        } else {
            val mergedHeaders = dataSpec.httpRequestHeaders.toMutableMap()
            headers.forEach { (key, value) ->
                mergedHeaders[key] = value
            }
            upstream.open(dataSpec.buildUpon().setHttpRequestHeaders(mergedHeaders).build())
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        upstream.read(buffer, offset, length)

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        upstream.close()
    }
}

private fun exoVideoCodec(video: Format?): String? {
    if (video == null) return null
    val mime = video.sampleMimeType
    // For Dolby Vision the mime is always video/dolby-vision regardless of the base codec.
    // Resolve the actual base codec from the codecs string prefix.
    if (mime == MimeTypes.VIDEO_DOLBY_VISION) {
        val c = video.codecs.orEmpty().lowercase()
        return when {
            c.startsWith("dvhe") || c.startsWith("dvh1") -> "HEVC"
            c.startsWith("dvav") || c.startsWith("dva1") -> "AVC"
            c.startsWith("dav1") -> "AV1"
            else -> "HEVC" // safe default for unknown DV profiles
        }
    }
    return CustomDefaultTrackNameProvider.resolveCodecName(mime, video.codecs)
}

private fun Format.hdrFormats(): List<String> = buildList {
    val lowerCodecs = codecs.orEmpty().lowercase()
    if (sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
        || lowerCodecs.contains("dvhe") || lowerCodecs.contains("dvh1")
        || lowerCodecs.contains("dvav")
        || lowerCodecs.contains("dav1") || lowerCodecs.contains("dva1")
    ) {
        add("DV")
    }
    when (colorInfo?.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> add("HDR10")
        C.COLOR_TRANSFER_HLG -> add("HLG")
    }
}

private val DTS_HD_MA_LABEL = Regex("""\b(ma|master audio)\b""")

private fun exoAudioProfiles(audio: Format?): List<String> {
    if (audio == null) return emptyList()
    val mime = audio.sampleMimeType.orEmpty().lowercase()
    val codecs = audio.codecs.orEmpty().lowercase()
    val label = audio.label.orEmpty().lowercase()
    val combined = "$codecs $label"
    return buildList {
        if (combined.contains("atmos")) add("Atmos")
        if (combined.contains("dts:x") || combined.contains("dtsx")
            || mime == MimeTypes.AUDIO_DTS_X) add("DTS:X")
        val isDtsHd = combined.contains("dts-hd") || combined.contains("dtshd")
            || codecs.startsWith("dtsh") || codecs.startsWith("dtsl")
        if (codecs.startsWith("dtsl") || (isDtsHd && DTS_HD_MA_LABEL.containsMatchIn(combined))) add("DTS-HD MA")
        else if (isDtsHd) add("DTS-HD")
    }
}

private fun Format.exoBitDepth(): Int? {
    colorInfo?.lumaBitdepth?.takeIf { it > 0 }?.let { return it }
    val c = codecs.orEmpty().lowercase()
    return when {
        c.startsWith("hev1.2.") || c.startsWith("hvc1.2.") -> 10
        c.contains("dvhe") || c.contains("dvh1") -> 10 // DV profile 5/7/8: 10-bit HEVC
        c.startsWith("dav1") -> 10 // DV profile 10: 10-bit AV1
        // dvav/dva1 (DV profile 9) is 8-bit AVC — no fallback needed
        else -> null
    }
}
