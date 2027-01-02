package com.nuvio.app.features.player

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sign

internal fun Modifier.playerSurfaceTapGestures(
    layoutSize: IntSize,
    playbackGesturesEnabled: Boolean,
    playerControlsLockedState: State<Boolean>,
    onSurfaceTap: State<(Offset) -> Unit>,
    onSurfaceDoubleTap: State<(Offset) -> Unit>,
    activateHoldToSpeedState: State<() -> Unit>,
    deactivateHoldToSpeedState: State<() -> Unit>,
    revealLockedOverlayState: State<() -> Unit>,
): Modifier =
    pointerInput(layoutSize, playbackGesturesEnabled) {
        detectTapGestures(
            onPress = {
                try {
                    tryAwaitRelease()
                } finally {
                    deactivateHoldToSpeedState.value()
                }
            },
            onTap = { offset -> onSurfaceTap.value(offset) },
            onDoubleTap = if (playbackGesturesEnabled) {
                { offset -> onSurfaceDoubleTap.value(offset) }
            } else null,
            onLongPress = if (playbackGesturesEnabled) {
                {
                    if (playerControlsLockedState.value) {
                        revealLockedOverlayState.value()
                    } else {
                        activateHoldToSpeedState.value()
                    }
                }
            } else null,
        )
    }

/**
 * Subtitle gestures: a vertical swipe starting on a visible caption or a two-finger drag moves the
 * subtitles, a pinch resizes them. [update] receives the totals since [begin]: the pinch zoom
 * factor and the upward movement as a fraction of the player height.
 */
internal class PlayerSubtitleGestureCallbacks(
    val enabled: State<Boolean>,
    val begin: State<() -> Unit>,
    val update: State<(zoom: Float, upwardFraction: Float) -> Unit>,
    val end: State<() -> Unit>,
)

internal fun Modifier.playerSurfaceDragGestures(
    gestureController: PlayerGestureController?,
    layoutSize: IntSize,
    playbackGesturesEnabled: Boolean,
    sideGestureSystemEdgeExclusionPx: Float,
    horizontalSeekSystemEdgeExclusionPx: Float = 0f,
    systemTopPx: Float = 0f,
    systemBottomPx: Float = 0f,
    playerControlsLockedState: State<Boolean>,
    touchGesturesEnabledState: State<Boolean>,
    isHoldToSpeedGestureActiveState: State<Boolean>,
    currentPositionMsState: State<Long>,
    currentDurationMsState: State<Long>,
    deactivateHoldToSpeedState: State<() -> Unit>,
    showHorizontalSeekPreviewState: State<(Long, Long) -> Unit>,
    showBrightnessFeedbackState: State<(Float) -> Unit>,
    showVolumeFeedbackState: State<(PlayerAudioLevel) -> Unit>,
    clearLiveGestureFeedbackState: State<() -> Unit>,
    revealLockedOverlayState: State<() -> Unit>,
    commitHorizontalSeekState: State<(Long) -> Unit>,
    subtitleGestures: PlayerSubtitleGestureCallbacks? = null,
    subtitleBounds: SubtitleTouchBounds? = null,
    videoController: PlayerEngineController? = null,
    gestureOptions: Int = PlayerGestureOption.defaults,
): Modifier =
    pointerInput(
        gestureController,
        layoutSize,
        sideGestureSystemEdgeExclusionPx,
        horizontalSeekSystemEdgeExclusionPx,
        systemTopPx,
        systemBottomPx,
        playbackGesturesEnabled,
        subtitleGestures,
        videoController,
        gestureOptions,
    ) {
        if (!playbackGesturesEnabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown()
            if (playerControlsLockedState.value) {
                return@awaitEachGesture
            }
            if (!touchGesturesEnabledState.value) {
                return@awaitEachGesture
            }
            val controller = gestureController
            val width = size.width.toFloat().takeIf { it > 0f } ?: return@awaitEachGesture
            val height = size.height.toFloat().takeIf { it > 0f } ?: return@awaitEachGesture
            val sideGestureEdgeExclusionPx = sideGestureSystemEdgeExclusionPx
                .coerceAtMost(height * 0.25f)
            val isInSideGestureSystemEdge =
                down.position.y <= sideGestureEdgeExclusionPx ||
                    down.position.y >= height - sideGestureEdgeExclusionPx
            // A swipe that starts inside the system back gesture zone belongs to the OS.
            // Starting a seek there would fight the back gesture and, when the system
            // cancels the touch stream, the seek would still be committed on "release".
            val backGestureEdgePx = horizontalSeekSystemEdgeExclusionPx.coerceAtMost(width * 0.25f)
            val isInBackGestureEdge = backGestureEdgePx > 0f &&
                (down.position.x <= backGestureEdgePx || down.position.x >= width - backGestureEdgePx)
            val region = when {
                isInSideGestureSystemEdge -> null
                down.position.x < width / 2f -> PlayerSideGesture.Brightness
                else -> PlayerSideGesture.Volume
            }
            val startsOnCaption = subtitleBounds?.contains(down.position, SubtitleTouchMargin.toPx()) == true
            val captionGesturesEnabled = subtitleGestures?.enabled?.value == true
            var canMoveCaption = startsOnCaption && captionGesturesEnabled && PlayerGestureOption.MoveCaption.enabled(gestureOptions)
            var canResizeCaption = startsOnCaption && captionGesturesEnabled && PlayerGestureOption.ResizeCaption.enabled(gestureOptions)
            var subtitleGesturesActive = canMoveCaption || canResizeCaption
            // Only an enabled caption gesture may claim the low-caption inset.
            val systemEdge = isInBackGestureEdge || down.position.y < systemTopPx ||
                down.position.y >= height - systemBottomPx || (isInSideGestureSystemEdge && !subtitleGesturesActive)
            // Real system zones (back gesture, status and navigation bars). A pinch may start in the
            // broad side-control exclusion: that is where the subtitles sit.
            val inSystemGestureZone = isInBackGestureEdge || down.position.y < systemTopPx ||
                down.position.y >= height - systemBottomPx
            val initialVideoScale = videoController?.videoZoomScale() ?: 1f

            val initialBrightness = if (region == PlayerSideGesture.Brightness) {
                controller?.currentBrightness()
            } else {
                null
            }
            val initialVolume = if (region == PlayerSideGesture.Volume) {
                controller?.currentVolume()
            } else {
                null
            }

            var lastBrightness: Float? = null
            var totalDx = 0f
            var totalDy = 0f
            var gestureMode: PlayerGestureMode? = null
            var verticalGestureActivationDy = 0f
            var horizontalSeekActivationDx = 0f
            val horizontalSeekBaselineMs = currentPositionMsState.value
            var horizontalSeekPreviewMs = horizontalSeekBaselineMs
            var secondPointer: androidx.compose.ui.input.pointer.PointerId? = null
            var subtitlePinchStartSpread = 0f
            var subtitlePinchStartCentroidY = 0f
            var subtitleZoom = 1f
            var subtitleUpwardFraction = 0f
            var subtitleZoomActive = false
            var subtitlePanActive = false
            // Set when a finger lifts during a pinch: a finger put back must not resize or move
            // against the old start (that jumped); the gesture ends with the last finger.
            var subtitleTransformEnded = false
            var gestureCompletedNormally = false

            try {
            while (true) {
                val event = awaitPointerEvent()
                if (playerControlsLockedState.value || !touchGesturesEnabledState.value) {
                    deactivateHoldToSpeedState.value()
                    return@awaitEachGesture
                }
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    gestureCompletedNormally = event.type == androidx.compose.ui.input.pointer.PointerEventType.Release && !change.isConsumed
                    break
                }

                val delta = change.position - change.previousPosition
                totalDx += delta.x
                totalDy += delta.y

                val pressedPointers = event.changes.filter { it.pressed }
                if (secondPointer != null && (pressedPointers.size != 2 || pressedPointers.none { it.id == secondPointer })) {
                    subtitleTransformEnded = true
                }
                if (gestureMode == null && !inSystemGestureZone && pressedPointers.size >= 2) {
                    // A second finger turns the gesture into a subtitle pinch/drag.
                    deactivateHoldToSpeedState.value()
                    if (pressedPointers.size != 2) return@awaitEachGesture
                    secondPointer = pressedPointers.first { it.id != down.id }.id
                    subtitlePinchStartSpread = pointerSpread(pressedPointers)
                    subtitlePinchStartCentroidY = pointerCentroidY(pressedPointers)
                    // Either finger, or the point between them, near the caption makes it a
                    // subtitle pinch. Before, only the first finger counted, so a pinch around
                    // the caption often zoomed the video instead.
                    val pinchMargin = SubtitlePinchTouchMargin.toPx()
                    val pinchOnCaption = startsOnCaption || subtitleBounds != null && (
                        pressedPointers.any { subtitleBounds.contains(it.position, pinchMargin) } ||
                            subtitleBounds.contains(pointerCentroid(pressedPointers), pinchMargin)
                        )
                    if (pinchOnCaption && captionGesturesEnabled) {
                        canMoveCaption = PlayerGestureOption.MoveCaption.enabled(gestureOptions)
                        canResizeCaption = PlayerGestureOption.ResizeCaption.enabled(gestureOptions)
                        subtitleGesturesActive = canMoveCaption || canResizeCaption
                    }
                    if (!subtitleGesturesActive && (systemEdge || !PlayerGestureOption.ZoomVideo.enabled(gestureOptions))) return@awaitEachGesture
                    gestureMode = if (subtitleGesturesActive) {
                        subtitleGestures?.begin?.value?.invoke()
                        PlayerGestureMode.SubtitleTransform
                    } else PlayerGestureMode.VideoZoom
                    event.changes.forEach { it.consume() }
                    continue
                }

                if (gestureMode == null) {
                    val holdToSpeedActive = isHoldToSpeedGestureActiveState.value
                    val verticalGestureActivationSlop = maxOf(
                        viewConfiguration.touchSlop * PlayerVerticalGestureTouchSlopMultiplier,
                        height * PlayerVerticalGestureMinHeightFraction,
                    )
                    val horizontalDominant =
                        !holdToSpeedActive &&
                            !systemEdge &&
                            abs(totalDx) > viewConfiguration.touchSlop * PlayerHorizontalSeekTouchSlopMultiplier &&
                            abs(totalDx) > abs(totalDy) * PlayerHorizontalSeekDominanceRatio
                    val verticalDominant =
                        !systemEdge && !holdToSpeedActive &&
                            abs(totalDy) > verticalGestureActivationSlop &&
                            abs(totalDy) > abs(totalDx) * PlayerVerticalGestureDominanceRatio

                    gestureMode = when {
                        horizontalDominant && !subtitleGesturesActive && PlayerGestureOption.Seek.enabled(gestureOptions) -> {
                            deactivateHoldToSpeedState.value()
                            // The distance needed to recognise the swipe does not count, so the
                            // time does not jump by it when the seek starts.
                            horizontalSeekActivationDx = sign(totalDx) *
                                viewConfiguration.touchSlop * PlayerHorizontalSeekTouchSlopMultiplier
                            PlayerGestureMode.HorizontalSeek
                        }

                        verticalDominant && !canMoveCaption && region == PlayerSideGesture.Brightness && PlayerGestureOption.Brightness.enabled(gestureOptions) && initialBrightness != null -> {
                            verticalGestureActivationDy = totalDy
                            PlayerGestureMode.Brightness
                        }

                        verticalDominant && !canMoveCaption && region == PlayerSideGesture.Volume && PlayerGestureOption.Volume.enabled(gestureOptions) && initialVolume != null -> {
                            verticalGestureActivationDy = totalDy
                            PlayerGestureMode.Volume
                        }

                        verticalDominant && canMoveCaption -> {
                            verticalGestureActivationDy = totalDy
                            subtitleGestures?.begin?.value?.invoke()
                            PlayerGestureMode.SubtitleMove
                        }

                        else -> null
                    }

                    if (gestureMode == null) {
                        // A moving finger is not a press-and-hold. Consuming the movement
                        // cancels the pending long press in playerSurfaceTapGestures, so a
                        // slow system back swipe from the edge does not trigger 2x speed.
                        val touchSlop = viewConfiguration.touchSlop
                        if (!holdToSpeedActive &&
                            totalDx * totalDx + totalDy * totalDy > touchSlop * touchSlop
                        ) {
                            change.consume()
                        }
                        continue
                    }
                }

                when (gestureMode) {
                    PlayerGestureMode.HorizontalSeek -> {
                        val previewOffsetMs = horizontalSeekOffsetMs(
                            dx = totalDx - horizontalSeekActivationDx,
                            width = width,
                            durationMs = currentDurationMsState.value,
                        )
                        val unclampedPreviewMs = horizontalSeekBaselineMs + previewOffsetMs
                        horizontalSeekPreviewMs = currentDurationMsState.value
                            .takeIf { it > 0L }
                            ?.let { durationMs ->
                                unclampedPreviewMs.coerceIn(0L, durationMs)
                            }
                            ?: unclampedPreviewMs.coerceAtLeast(0L)
                        showHorizontalSeekPreviewState.value(
                            horizontalSeekPreviewMs,
                            horizontalSeekBaselineMs,
                        )
                    }

                    PlayerGestureMode.Brightness -> {
                        val activeTotalDy = totalDy - verticalGestureActivationDy
                        val gestureDeltaFraction =
                            (-activeTotalDy / height) * PlayerVerticalGestureSensitivity
                        controller?.previewBrightness((initialBrightness ?: 0f) + gestureDeltaFraction)?.let { level ->
                            lastBrightness = level
                            showBrightnessFeedbackState.value(level)
                        }
                    }

                    PlayerGestureMode.Volume -> {
                        val activeTotalDy = totalDy - verticalGestureActivationDy
                        val gestureDeltaFraction =
                            (-activeTotalDy / height) * PlayerVerticalGestureSensitivity
                        controller?.setVolume((initialVolume?.fraction ?: 0f) + gestureDeltaFraction)
                            ?.let(showVolumeFeedbackState.value)
                    }

                    PlayerGestureMode.SubtitleMove -> {
                        val activeTotalDy = totalDy - verticalGestureActivationDy
                        subtitleGestures?.update?.value?.invoke(1f, -activeTotalDy / height)
                    }

                    PlayerGestureMode.VideoZoom -> {
                        if (pressedPointers.size != 2) subtitleTransformEnded = true
                        if (!subtitleTransformEnded && subtitlePinchStartSpread > 0f) {
                            val spread = pointerSpread(pressedPointers)
                            val ratio = spread / subtitlePinchStartSpread
                            if (subtitleZoomActive) {
                                videoController?.setVideoZoomScale(pinchVideoZoomScale(initialVideoScale, ratio))
                            } else if (abs(ratio - 1f) > VideoPinchZoomDeadZone) {
                                subtitleZoomActive = true
                                subtitlePinchStartSpread = spread
                            }
                        }
                        event.changes.forEach { it.consume() }
                        continue
                    }

                    PlayerGestureMode.SubtitleTransform -> {
                        if (!subtitleTransformEnded && pressedPointers.size >= 2) {
                            val spread = pointerSpread(pressedPointers)
                            val centroidY = pointerCentroidY(pressedPointers)
                            if (subtitlePinchStartSpread > 0f && spread > 0f) {
                                // Small dead zones keep a pinch from also nudging the position and
                                // a two-finger drag from also resizing. Crossing one restarts from
                                // there, so the size or position follows on smoothly, not with a jump.
                                // A two-finger move no longer blocks the pinch: fingers rarely move
                                // apart without drifting a little, and that drift used to lock the
                                // gesture into moving, so the size never changed.
                                if (canResizeCaption && !subtitleZoomActive && abs(spread / subtitlePinchStartSpread - 1f) > SubtitlePinchZoomDeadZone) {
                                    subtitleZoomActive = true
                                    subtitlePinchStartSpread = spread
                                }
                                if (subtitleZoomActive) subtitleZoom = spread / subtitlePinchStartSpread
                            }
                            // A pinch moves its centre a little too: once resizing, moving needs a
                            // clearly bigger drag.
                            val panSlop = viewConfiguration.touchSlop * if (subtitleZoomActive) 6f else 3f
                            if (canMoveCaption && !subtitlePanActive && abs(centroidY - subtitlePinchStartCentroidY) > panSlop) {
                                subtitlePanActive = true
                                subtitlePinchStartCentroidY = centroidY
                            }
                            if (subtitlePanActive) subtitleUpwardFraction = -(centroidY - subtitlePinchStartCentroidY) / height
                            // Nothing is shown (no size/position hint) until the fingers really move.
                            if (subtitleZoomActive || subtitlePanActive) {
                                subtitleGestures?.update?.value?.invoke(subtitleZoom, subtitleUpwardFraction)
                            }
                        } else {
                            subtitleTransformEnded = true
                        }
                        event.changes.forEach { it.consume() }
                        continue
                    }
                }
                change.consume()
            }

            } finally {
                if (gestureMode == PlayerGestureMode.SubtitleMove || gestureMode == PlayerGestureMode.SubtitleTransform) {
                    subtitleGestures?.end?.value?.invoke()
                }
                lastBrightness?.let { controller?.commitBrightness(it) }
                if (gestureCompletedNormally && gestureMode == PlayerGestureMode.HorizontalSeek && !isHoldToSpeedGestureActiveState.value) {
                    commitHorizontalSeekState.value(horizontalSeekPreviewMs)
                    clearLiveGestureFeedbackState.value()
                } else if (gestureMode == PlayerGestureMode.HorizontalSeek) {
                    clearLiveGestureFeedbackState.value()
                }
            }
        }
    }

private const val SubtitlePinchZoomDeadZone = 0.05f
private const val VideoPinchZoomDeadZone = 0.10f
private val SubtitleTouchMargin = 36.dp
private val SubtitlePinchTouchMargin = 56.dp

internal const val PlayerHorizontalSeekTouchSlopMultiplier = 2.5f
internal const val PlayerHorizontalSeekDominanceRatio = 1.5f
internal const val VideoZoomMin = 1f
internal const val VideoZoomMax = 4f
private const val VideoZoomSnapToOriginal = 0.08f
private const val VideoZoomPinchDamping = 0.6f
private const val HorizontalSeekCurve = 1.12f

/**
 * Seek offset for a horizontal swipe of [dx] pixels on a surface [width] wide. The curve keeps
 * short swipes fine (a tenth of the width is 9 seconds in a film, half the width 55 seconds)
 * while a full-width swipe still reaches 1, 1.5 or 2 minutes depending on the length of the
 * video, as before. It used to be linear: a tenth of the width jumped 12 seconds, half the
 * width a whole minute. Whole seconds only.
 */
internal fun horizontalSeekOffsetMs(dx: Float, width: Float, durationMs: Long): Long {
    if (width <= 0f) return 0L
    val rangeSeconds = when {
        durationMs >= 3_600_000L -> 120f
        durationMs >= 1_800_000L -> 90f
        else -> 60f
    }
    val fraction = (abs(dx) / width).coerceAtMost(1.5f)
    val seconds = (fraction.pow(HorizontalSeekCurve) * rangeSeconds).roundToLong()
    return seconds * 1000L * sign(dx).toLong()
}

/**
 * Video scale for a pinch whose finger spread changed by [ratio]. The pinch is damped (the video
 * follows the fingers at a slower rate), never goes below the original size, and snaps back to
 * exactly the original when released near it.
 */
internal fun pinchVideoZoomScale(initialScale: Float, ratio: Float): Float {
    if (ratio <= 0f) return initialScale
    val scale = (initialScale * ratio.pow(VideoZoomPinchDamping)).coerceIn(VideoZoomMin, VideoZoomMax)
    return if (scale - VideoZoomMin < VideoZoomSnapToOriginal) VideoZoomMin else scale
}

private fun pointerSpread(pointers: List<androidx.compose.ui.input.pointer.PointerInputChange>): Float {
    if (pointers.size < 2) return 0f
    val first = pointers[0].position
    val second = pointers[1].position
    return hypot(first.x - second.x, first.y - second.y)
}

private fun pointerCentroid(pointers: List<androidx.compose.ui.input.pointer.PointerInputChange>): Offset {
    if (pointers.isEmpty()) return Offset.Zero
    return Offset(
        pointers.sumOf { it.position.x.toDouble() }.toFloat() / pointers.size,
        pointers.sumOf { it.position.y.toDouble() }.toFloat() / pointers.size,
    )
}

private fun pointerCentroidY(pointers: List<androidx.compose.ui.input.pointer.PointerInputChange>): Float {
    if (pointers.isEmpty()) return 0f
    return pointers.sumOf { it.position.y.toDouble() }.toFloat() / pointers.size
}
