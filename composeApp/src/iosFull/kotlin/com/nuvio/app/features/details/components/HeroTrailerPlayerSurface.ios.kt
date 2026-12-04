package com.nuvio.app.features.details.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.interop.UIKitViewController
import com.nuvio.app.features.player.NuvioPlayerBridgeFactory
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.delay
import platform.UIKit.UIView

private const val RESIZE_MODE_FILL = 1
private const val POLL_INTERVAL_MS = 250L
private const val FADE_IN_SECONDS = 0.3

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun HeroTrailerPlayerSurface(
    sourceUrl: String,
    sourceAudioUrl: String?,
    playWhenReady: Boolean,
    muted: Boolean,
    modifier: Modifier,
    onReady: () -> Unit,
    onEnded: () -> Unit,
    onError: () -> Unit,
) {
    val latestOnReady = rememberUpdatedState(onReady)
    val latestOnEnded = rememberUpdatedState(onEnded)
    val latestOnError = rememberUpdatedState(onError)
    val bridge = remember(sourceUrl, sourceAudioUrl) { NuvioPlayerBridgeFactory.create() }
    if (bridge == null) {
        LaunchedEffect(Unit) { latestOnError.value() }
        return
    }
    // Loading the view starts mpv, so play/mute below are not dropped.
    val viewController = remember(bridge) {
        bridge.createInlinePreviewViewController().also { it.view.alpha = 0.0 }
    }
    DisposableEffect(bridge) {
        onDispose { bridge.destroy() }
    }

    LaunchedEffect(bridge) {
        bridge.setMuted(muted)
        bridge.setResizeMode(RESIZE_MODE_FILL)
        bridge.loadFileWithAudio(
            videoUrl = sourceUrl,
            audioUrl = sourceAudioUrl?.takeIf { it.isNotBlank() },
            headersJson = null,
        )
        var readyReported = false
        while (true) {
            delay(POLL_INTERVAL_MS)
            if (bridge.getErrorMessage().isNotBlank()) {
                latestOnError.value()
                return@LaunchedEffect
            }
            if (!readyReported && !bridge.getIsLoading() && bridge.getPositionMs() > 0L) {
                readyReported = true
                UIView.animateWithDuration(FADE_IN_SECONDS) { viewController.view.alpha = 1.0 }
                latestOnReady.value()
            }
            // The page removes this surface once it hears about the end or an error.
            if (bridge.getIsEnded()) {
                latestOnEnded.value()
                return@LaunchedEffect
            }
        }
    }

    LaunchedEffect(bridge, playWhenReady) {
        if (playWhenReady) bridge.play() else bridge.pause()
    }

    LaunchedEffect(bridge, muted) {
        bridge.setMuted(muted)
    }

    UIKitViewController(
        factory = { viewController },
        modifier = modifier.clipToBounds(),
        onResize = { controller, rect ->
            controller.view.setFrame(rect)
            rect.useContents {
                bridge.syncVideoSurfaceLayout(width = size.width, height = size.height)
            }
        },
        interactive = false,
    )
}
