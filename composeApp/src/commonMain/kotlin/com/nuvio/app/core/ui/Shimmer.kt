package com.nuvio.app.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp

@Stable
private class SkeletonAnimation {
    val progress = Animatable(0f)
    var consumers by mutableIntStateOf(0)
}

private val LocalSkeletonAnimation = staticCompositionLocalOf<SkeletonAnimation?> { null }

@Composable
internal fun SkeletonAnimationProvider(content: @Composable () -> Unit) {
    val animation = remember { SkeletonAnimation() }
    val isActive by remember { derivedStateOf { animation.consumers > 0 } }
    if (isActive) {
        LaunchedEffect(animation) {
            animation.progress.snapTo(0f)
            animation.progress.animateTo(
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing)),
            )
        }
    }
    CompositionLocalProvider(LocalSkeletonAnimation provides animation, content = content)
}

@Composable
internal fun rememberSkeletonProgress(): State<Float> {
    val animation = LocalSkeletonAnimation.current
    SkeletonAnimationConsumer(animation)
    return animation?.progress?.asState() ?: remember { mutableFloatStateOf(0f) }
}

@Composable
private fun SkeletonAnimationConsumer(animation: SkeletonAnimation?) {
    val active = LocalScreenActive.current
    DisposableEffect(animation, active) {
        if (animation != null && active) animation.consumers++
        onDispose {
            if (animation != null && active) animation.consumers--
        }
    }
}

@Composable
internal fun Modifier.skeleton(
    shape: Shape = RoundedCornerShape(6.dp),
): Modifier {
    val progress = rememberSkeletonProgress()
    val base = MaterialTheme.nuvio.colors.skeleton
    val highlight = MaterialTheme.nuvio.colors.shimmer
    var rootWidth by remember { mutableFloatStateOf(0f) }
    var offsetX by remember { mutableFloatStateOf(0f) }

    return clip(shape)
        .onGloballyPositioned { coordinates ->
            rootWidth = coordinates.findRootCoordinates().size.width.toFloat()
            offsetX = coordinates.positionInRoot().x
        }
        .drawWithCache {
            if (size.width <= 0f || size.height <= 0f) {
                return@drawWithCache onDrawBehind {}
            }
            val width = rootWidth.takeIf { it > 0f } ?: size.width
            val bandWidth = (width * 0.7f).coerceAtLeast(1f)
            val shoulder = lerp(base, highlight, 0.35f)
            val stops = arrayOf(
                0f to base,
                0.25f to shoulder,
                0.5f to highlight,
                0.75f to shoulder,
                1f to base,
            )
            val cachedBrush = Brush.linearGradient(
                colorStops = stops,
                start = Offset.Zero,
                end = Offset(bandWidth, 0f),
            )
            onDrawBehind {
                val start = (width + bandWidth) * progress.value - bandWidth - offsetX
                drawSkeletonBand(
                    base = base,
                    cachedBrush = cachedBrush,
                    start = start,
                    bandWidth = bandWidth,
                )
            }
        }
}

internal data class SkeletonSegment(
    val start: Float,
    val end: Float,
)

internal data class SkeletonBandSegments(
    val left: SkeletonSegment?,
    val wave: SkeletonSegment?,
    val right: SkeletonSegment?,
)

internal fun skeletonSegments(
    start: Float,
    bandWidth: Float,
    width: Float,
): SkeletonBandSegments {
    if (width <= 0f) return SkeletonBandSegments(left = null, wave = null, right = null)
    val clampedBand = bandWidth.coerceAtLeast(0f)
    val waveStart = start.coerceIn(0f, width)
    val waveEnd = (start + clampedBand).coerceIn(0f, width)
    val left = if (waveStart > 0f) SkeletonSegment(0f, waveStart) else null
    val wave = if (waveEnd > waveStart) SkeletonSegment(waveStart, waveEnd) else null
    val right = if (waveEnd < width) SkeletonSegment(waveEnd, width) else null
    return SkeletonBandSegments(left = left, wave = wave, right = right)
}

internal fun DrawScope.drawSkeletonBand(
    base: Color,
    cachedBrush: Brush,
    start: Float,
    bandWidth: Float,
) {
    if (size.width <= 0f || size.height <= 0f) return
    val segments = skeletonSegments(start = start, bandWidth = bandWidth, width = size.width)
    segments.left?.let { seg ->
        drawRect(
            color = base,
            topLeft = Offset(seg.start, 0f),
            size = Size(seg.end - seg.start, size.height),
        )
    }
    segments.right?.let { seg ->
        drawRect(
            color = base,
            topLeft = Offset(seg.start, 0f),
            size = Size(seg.end - seg.start, size.height),
        )
    }
    segments.wave?.let { seg ->
        clipRect(left = seg.start, top = 0f, right = seg.end, bottom = size.height) {
            translate(left = start) {
                drawRect(
                    brush = cachedBrush,
                    size = Size(bandWidth, size.height),
                )
            }
        }
    }
}

@Composable
internal fun Modifier.shimmer(active: Boolean = true): Modifier {
    if (!active) return this
    val progress = rememberSkeletonProgress()

    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            if (size.width <= 0f || size.height <= 0f) {
                return@drawWithCache onDrawWithContent { drawContent() }
            }
            val bandWidth = (size.width * 0.8f).coerceAtLeast(1f)
            val dim = Color.Black.copy(alpha = 0.35f)
            val stops = arrayOf(
                0f to dim,
                0.5f to Color.Black,
                1f to dim,
            )
            val cachedBrush = Brush.linearGradient(
                colorStops = stops,
                start = Offset.Zero,
                end = Offset(bandWidth, 0f),
            )
            onDrawWithContent {
                drawContent()
                val start = (size.width + bandWidth) * progress.value - bandWidth
                if (start > 0f) {
                    drawRect(
                        color = dim,
                        topLeft = Offset.Zero,
                        size = Size(start.coerceAtMost(size.width), size.height),
                        blendMode = BlendMode.DstIn,
                    )
                }
                val rightStart = start + bandWidth
                if (rightStart < size.width) {
                    val left = rightStart.coerceAtLeast(0f)
                    drawRect(
                        color = dim,
                        topLeft = Offset(left, 0f),
                        size = Size(size.width - left, size.height),
                        blendMode = BlendMode.DstIn,
                    )
                }
                translate(left = start) {
                    drawRect(
                        brush = cachedBrush,
                        size = Size(bandWidth, size.height),
                        blendMode = BlendMode.DstIn,
                    )
                }
            }
        }
}
