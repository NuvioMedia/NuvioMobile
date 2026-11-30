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
import kotlin.math.roundToLong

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
                tryAwaitRelease()
                deactivateHoldToSpeedState.value()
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
            val startsOnCaption = subtitleBounds?.contains(down.position, 24.dp.toPx()) == true
            // The broad side-control exclusion includes the normal subtitle baseline on phones.
            // A rendered caption there remains draggable up to the actual system gesture inset.
            val systemEdge = isInBackGestureEdge || down.position.y < systemTopPx ||
                down.position.y >= height - systemBottomPx || (isInSideGestureSystemEdge && !startsOnCaption)
            val subtitleGesturesActive = startsOnCaption && subtitleGestures?.enabled?.value == true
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

            while (true) {
                val event = awaitPointerEvent()
                if (playerControlsLockedState.value || !touchGesturesEnabledState.value) {
                    if (gestureMode == PlayerGestureMode.SubtitleMove || gestureMode == PlayerGestureMode.SubtitleTransform) {
                        subtitleGestures?.end?.value?.invoke()
                    }
                    clearLiveGestureFeedbackState.value()
                    return@awaitEachGesture
                }
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break

                val delta = change.position - change.previousPosition
                totalDx += delta.x
                totalDy += delta.y

                val pressedPointers = event.changes.filter { it.pressed }
                if (secondPointer != null && (pressedPointers.size != 2 || pressedPointers.none { it.id == secondPointer })) {
                    subtitleTransformEnded = true
                }
                if (gestureMode == null && !systemEdge && pressedPointers.size >= 2) {
                    // A second finger turns the gesture into a subtitle pinch/drag.
                    deactivateHoldToSpeedState.value()
                    if (pressedPointers.size != 2) return@awaitEachGesture
                    secondPointer = pressedPointers.first { it.id != down.id }.id
                    subtitlePinchStartSpread = pointerSpread(pressedPointers)
                    subtitlePinchStartCentroidY = pointerCentroidY(pressedPointers)
                    if (startsOnCaption && (!subtitleGesturesActive || !PlayerGestureOption.ResizeCaption.enabled(gestureOptions)) ||
                        !startsOnCaption && !PlayerGestureOption.ZoomVideo.enabled(gestureOptions)
                    ) return@awaitEachGesture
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
                            abs(totalDx) > viewConfiguration.touchSlop &&
                            abs(totalDx) > abs(totalDy)
                    val verticalDominant =
                        !systemEdge && !holdToSpeedActive &&
                            abs(totalDy) > verticalGestureActivationSlop &&
                            abs(totalDy) > abs(totalDx) * PlayerVerticalGestureDominanceRatio

                    gestureMode = when {
                        horizontalDominant && !startsOnCaption && PlayerGestureOption.Seek.enabled(gestureOptions) -> {
                            deactivateHoldToSpeedState.value()
                            PlayerGestureMode.HorizontalSeek
                        }

                        verticalDominant && !startsOnCaption && region == PlayerSideGesture.Brightness && PlayerGestureOption.Brightness.enabled(gestureOptions) && initialBrightness != null -> {
                            verticalGestureActivationDy = totalDy
                            PlayerGestureMode.Brightness
                        }

                        verticalDominant && !startsOnCaption && region == PlayerSideGesture.Volume && PlayerGestureOption.Volume.enabled(gestureOptions) && initialVolume != null -> {
                            verticalGestureActivationDy = totalDy
                            PlayerGestureMode.Volume
                        }

                        verticalDominant && subtitleGesturesActive && PlayerGestureOption.MoveCaption.enabled(gestureOptions) -> {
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
                        val sensitivitySeconds = when {
                            currentDurationMsState.value >= 3_600_000L -> 120f
                            currentDurationMsState.value >= 1_800_000L -> 90f
                            else -> 60f
                        }
                        val previewOffsetMs =
                            ((totalDx / width) * sensitivitySeconds * 1000f).roundToLong()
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
                                videoController?.setVideoZoomScale((initialVideoScale * ratio).coerceIn(0.5f, 4f))
                            } else if (abs(ratio - 1f) > SubtitlePinchZoomDeadZone) {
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
                                if (!subtitlePanActive && !subtitleZoomActive && abs(spread / subtitlePinchStartSpread - 1f) > SubtitlePinchZoomDeadZone) {
                                    subtitleZoomActive = true
                                    subtitlePinchStartSpread = spread
                                }
                                if (subtitleZoomActive) subtitleZoom = spread / subtitlePinchStartSpread
                            }
                            if (PlayerGestureOption.MoveCaption.enabled(gestureOptions) && !subtitleZoomActive && !subtitlePanActive && abs(centroidY - subtitlePinchStartCentroidY) > viewConfiguration.touchSlop * 2f) {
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

            if (gestureMode == PlayerGestureMode.SubtitleMove || gestureMode == PlayerGestureMode.SubtitleTransform) {
                subtitleGestures?.end?.value?.invoke()
            }
            lastBrightness?.let { controller?.commitBrightness(it) }
            if (gestureMode == PlayerGestureMode.HorizontalSeek && !isHoldToSpeedGestureActiveState.value) {
                commitHorizontalSeekState.value(horizontalSeekPreviewMs)
                clearLiveGestureFeedbackState.value()
            }
        }
    }

private const val SubtitlePinchZoomDeadZone = 0.06f

private fun pointerSpread(pointers: List<androidx.compose.ui.input.pointer.PointerInputChange>): Float {
    if (pointers.size < 2) return 0f
    val first = pointers[0].position
    val second = pointers[1].position
    return hypot(first.x - second.x, first.y - second.y)
}

private fun pointerCentroidY(pointers: List<androidx.compose.ui.input.pointer.PointerInputChange>): Float {
    if (pointers.isEmpty()) return 0f
    return pointers.sumOf { it.position.y.toDouble() }.toFloat() / pointers.size
}
