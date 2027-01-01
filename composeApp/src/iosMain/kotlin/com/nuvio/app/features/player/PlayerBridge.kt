package com.nuvio.app.features.player

import platform.UIKit.UIViewController

/**
 * Bridge interface for the MPV player.
 * Swift side implements this and registers a factory at app startup.
 */
interface NuvioPlayerBridge {
    fun createPlayerViewController(): UIViewController
    fun loadFile(url: String)
    fun loadFileWithAudio(
        videoUrl: String,
        audioUrl: String?,
        headersJson: String?,
        subtitlesJson: String? = null,
        // libmpv `demuxer-lavf-o` value (ClearKey keys), empty to clear it.
        lavfOptions: String? = null
    )
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun seekBy(offsetMs: Long)
    fun setSystemControlHandler(handler: PlayerSystemControlHandler?)
    fun getKeepsPlaybackInBackground(): Boolean
    fun isExternalDisplayActive(): Boolean
    fun isExternalDisplayVolumeOverrideEnabled(): Boolean
    fun getExternalDisplayVolumePercent(): Int
    fun setExternalDisplayVolumeOverride(enabled: Boolean, volumePercent: Int)
    fun retry()
    fun updateNowPlayingMetadata(
        title: String,
        subtitle: String?,
        artworkUrl: String?,
    )
    fun clearNowPlayingInfo()
    fun configureVideoOutput(
        hardwareDecoder: String,
        targetColorspaceHint: Boolean,
        toneMapping: String,
        hdrComputePeak: Boolean,
        targetPrimaries: String,
        targetTransfer: String,
        extendedDynamicRange: Boolean,
        deband: Boolean,
        interpolation: Boolean,
        brightness: Int,
        contrast: Int,
        saturation: Int,
        gamma: Int,
    )
    fun configureAudioOutput(audioOutput: String)
    fun setPlaybackSpeed(speed: Float)
    fun setMuted(muted: Boolean)
    fun setResizeMode(mode: Int) // 0=Fit, 1=Fill, 2=Zoom
    fun syncVideoSurfaceLayout(width: Double, height: Double)
    fun getAudioTrackCount(): Int
    fun getAudioTrackIndex(at: Int): Int
    fun getAudioTrackId(at: Int): String
    fun getAudioTrackLabel(at: Int): String
    fun getAudioTrackLang(at: Int): String
    fun isAudioTrackSelected(at: Int): Boolean
    fun getSubtitleTrackCount(): Int
    fun getSubtitleTrackIndex(at: Int): Int
    fun getSubtitleTrackId(at: Int): String
    fun getSubtitleTrackLabel(at: Int): String
    fun getSubtitleTrackLang(at: Int): String
    fun isSubtitleTrackSelected(at: Int): Boolean
    fun getSubtitleTrackCodec(at: Int): String
    fun selectAudioTrack(trackId: Int)
    fun applyAudioLanguagePreferences(languages: List<String>)
    fun selectSubtitleTrack(trackId: Int)
    fun setSubtitleUrl(url: String)
    /**
     * Loads the local subtitle file at [path] in place of the external track loaded from
     * [replacedUrl], keeping that track's title and language. Earlier AutoSync copies are dropped.
     */
    fun replaceExternalSubtitle(replacedUrl: String, path: String)
    fun clearExternalSubtitle()
    fun clearExternalSubtitleAndSelect(trackId: Int)
    fun setSubtitleDelayMs(delayMs: Int)
    fun setSubtitleTextHandler(handler: SubtitleTextHandler?)
    fun applySubtitleStyle(
        textColor: String,
        backgroundColor: String,
        outlineColor: String,
        outlineSize: Float,
        bold: Boolean,
        fontSize: Float,
        subPos: Int,
        stripSdh: Boolean,
        styledOverlay: Boolean,
        customizeAss: Boolean,
        assScale: Double,
    )
    fun getIsLoading(): Boolean
    /** mpv has not loaded the current file yet. */
    fun getIsOpening(): Boolean
    fun getIsPlaying(): Boolean
    fun getIsEnded(): Boolean
    fun getDurationMs(): Long
    fun getPositionMs(): Long
    fun getBufferedMs(): Long
    fun getPlaybackSpeed(): Float
    fun getErrorMessage(): String
    fun getProperty(name: String): String
    fun destroy()
}

fun interface SubtitleTextHandler {
    fun onTextChanged(text: String)
}

/**
 * Registry for the player bridge factory.
 * Swift calls [registerFactory] during app startup before Compose is initialized.
 */
object NuvioPlayerBridgeFactory {
    private var factoryRef: NuvioPlayerBridgeCreator? = null

    fun registerFactory(creator: NuvioPlayerBridgeCreator) {
        this.factoryRef = creator
    }

    fun create(): NuvioPlayerBridge? = factoryRef?.createBridge()

    val isRegistered: Boolean get() = factoryRef != null
}

/**
 * Interface for creating bridge instances.
 * Swift implements this to provide the factory.
 */
interface NuvioPlayerBridgeCreator {
    fun createBridge(): NuvioPlayerBridge
}
