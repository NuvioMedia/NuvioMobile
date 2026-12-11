package com.nuvio.app.features.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Root coordinates shared only by the current player surface and its rendered cue. */
internal class SubtitleTouchBounds {
    var caption: Rect? = null
    var surfaceOrigin = Offset.Zero

    fun contains(position: Offset, margin: Float): Boolean =
        caption?.inflate(margin)?.contains(position + surfaceOrigin) == true
}

internal const val SubtitleBottomPaddingFraction = 0.025f

internal val LocalSubtitleTouchBounds = staticCompositionLocalOf<SubtitleTouchBounds?> { null }

private const val TOP_SUBTITLE_INSET_FRACTION = 0.08f
private const val SIDE_SUBTITLE_INSET_FRACTION = 0.05f
private const val SUBTITLE_EDGE_FRACTION = 0.0533f

/** One plain-text cue at the bottom centre (settings preview, simple callers). */
@Composable
internal fun StyledSubtitleOverlay(text: String, style: SubtitleStyleState, modifier: Modifier = Modifier) {
    StyledSubtitleOverlay(
        cues = if (text.isBlank()) StyledSubtitleCues() else StyledSubtitleCues(listOf(StyledSubtitleBlock(AnnotatedString(text)))),
        style = style,
        modifier = modifier,
    )
}

/**
 * Nuvio 1.1.0 places cues by their authored position (top, middle, sides) and keeps file colours.
 * Nuvio Plus keeps its own placement for bottom cues: the 0–1000 position range and the touch area
 * used to move and resize subtitles by hand. Cues placed elsewhere by the file are not draggable.
 */
@Composable
internal fun StyledSubtitleOverlay(cues: StyledSubtitleCues, style: SubtitleStyleState, modifier: Modifier = Modifier) {
    val fontFamily = rememberSubtitleFontFamily(style.appearance.fontId)
    val bounds = LocalSubtitleTouchBounds.current
    DisposableEffect(bounds) { onDispose { bounds?.caption = null } }
    // Only a cue drawn at the bottom can be moved by touch; forget the last one when none is shown.
    val hasBottomCue = !cues.isEmpty && cues.blocks.any { it.vertical == SubtitleVerticalPosition.BOTTOM }
    SideEffect { if (!hasBottomCue) bounds?.caption = null }
    if (cues.isEmpty) return
    BoxWithConstraints(modifier.fillMaxSize()) {
        val scale = (maxHeight / 360.dp).coerceAtMost(1f)
        val edgeInset = maxHeight * SUBTITLE_EDGE_FRACTION
        val topInset = maxHeight * TOP_SUBTITLE_INSET_FRACTION
        val sideInset = maxWidth * SIDE_SUBTITLE_INSET_FRACTION
        cues.blocks.forEach { block ->
            val horizontalInset = 16.dp * scale + if (block.horizontal == SubtitleHorizontalPosition.CENTER) 0.dp else sideInset
            val bottom = block.vertical == SubtitleVerticalPosition.BOTTOM
            Box(
                Modifier.fillMaxSize().padding(
                    start = horizontalInset,
                    end = horizontalInset,
                    top = when (block.vertical) {
                        SubtitleVerticalPosition.TOP -> topInset
                        SubtitleVerticalPosition.BOTTOM -> edgeInset
                        SubtitleVerticalPosition.MIDDLE -> 0.dp
                    },
                    // Nuvio Plus (#161): the lowest bottom position (offset 0) sits 2.5% above the
                    // bottom edge (was 5.33%), so the subtitles can go a little lower.
                    bottom = if (bottom) maxHeight * SubtitleBottomPaddingFraction else 0.dp,
                ),
                contentAlignment = if (bottom) {
                    BiasAlignment(
                        horizontalBias = block.horizontal.bias,
                        verticalBias = 1f - 2f * style.bottomOffset.coerceIn(0, SUBTITLE_BOTTOM_OFFSET_MAX) / 1000f,
                    )
                } else {
                    block.alignment()
                },
            ) {
                StyledSubtitleText(
                    block.text, style, scale = scale, fontFamily = fontFamily, horizontal = block.horizontal,
                    touchBounds = if (bottom) bounds else null,
                )
            }
        }
    }
}

private val SubtitleHorizontalPosition.bias: Float
    get() = when (this) {
        SubtitleHorizontalPosition.START -> -1f
        SubtitleHorizontalPosition.CENTER -> 0f
        SubtitleHorizontalPosition.END -> 1f
    }

private fun StyledSubtitleBlock.alignment(): Alignment = when (vertical) {
    SubtitleVerticalPosition.TOP -> when (horizontal) {
        SubtitleHorizontalPosition.START -> Alignment.TopStart
        SubtitleHorizontalPosition.CENTER -> Alignment.TopCenter
        SubtitleHorizontalPosition.END -> Alignment.TopEnd
    }
    SubtitleVerticalPosition.MIDDLE -> when (horizontal) {
        SubtitleHorizontalPosition.START -> Alignment.CenterStart
        SubtitleHorizontalPosition.CENTER -> Alignment.Center
        SubtitleHorizontalPosition.END -> Alignment.CenterEnd
    }
    SubtitleVerticalPosition.BOTTOM -> when (horizontal) {
        SubtitleHorizontalPosition.START -> Alignment.BottomStart
        SubtitleHorizontalPosition.CENTER -> Alignment.BottomCenter
        SubtitleHorizontalPosition.END -> Alignment.BottomEnd
    }
}

@Composable
internal fun StyledSubtitleText(
    text: String,
    style: SubtitleStyleState,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    touchBounds: SubtitleTouchBounds? = null,
    fontFamily: FontFamily = rememberSubtitleFontFamily(style.appearance.fontId),
) {
    StyledSubtitleText(AnnotatedString(text), style, modifier, scale, fontFamily, touchBounds = touchBounds)
}

@Composable
internal fun StyledSubtitleText(
    text: AnnotatedString,
    style: SubtitleStyleState,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    fontFamily: FontFamily = rememberSubtitleFontFamily(style.appearance.fontId),
    horizontal: SubtitleHorizontalPosition = SubtitleHorizontalPosition.CENTER,
    touchBounds: SubtitleTouchBounds? = null,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier) {
        val paddingX = with(density) { (8.dp * scale).toPx() }
        val paddingY = with(density) { (4.dp * scale).toPx() }
        val maxTextWidth = (constraints.maxWidth - paddingX * 2).toInt().coerceAtLeast(1)
        val textStyle = TextStyle(
            fontFamily = fontFamily,
            fontSize = (style.fontSizeSp * scale).sp,
            fontWeight = if (style.bold) FontWeight.Bold else FontWeight.Normal,
            textAlign = when (horizontal) {
                SubtitleHorizontalPosition.START -> TextAlign.Left
                SubtitleHorizontalPosition.CENTER -> TextAlign.Center
                SubtitleHorizontalPosition.END -> TextAlign.Right
            },
            textDirection = TextDirection.ContentOrLtr,
        )
        val brightness = style.brightnessFactor
        val directed = text.markRightToLeftLines()
        val textConstraints = Constraints(maxWidth = maxTextWidth)
        val textAlpha = style.textColor.alpha
        // File colours are dimmed by the Plus subtitle brightness like the chosen text colour.
        val fillText = directed.mapColors { subtitleFileColor(it, textAlpha).dimmedBy(brightness) }
        val layout = measurer.measure(text = fillText, style = textStyle, constraints = textConstraints)
        val outlineLayout = if (directed.spanStyles.any { it.item.color.isSpecified }) {
            measurer.measure(text = directed.mapColors { Color.Unspecified }, style = textStyle, constraints = textConstraints)
        } else {
            layout
        }
        val lineLeft = (0 until layout.lineCount).minOfOrNull { layout.getLineLeft(it) } ?: 0f
        val lineRight = (0 until layout.lineCount).maxOfOrNull { layout.getLineRight(it) } ?: 0f
        val textHeight = with(density) { (layout.size.height + paddingY * 2).toDp() }
        val radius = with(density) { (style.appearance.backgroundRadius.dp * scale).toPx() }
        // Plus keeps its outline thickness (stroke = 2 × width) so existing subtitles look the same.
        val outline = with(density) { (normalizeSubtitleOutlineWidth(style.outlineWidth).dp * scale).toPx() }
        val shadowSize = with(density) { (style.appearance.shadowSize.dp * scale).toPx() }
        fun box(canvasWidth: Float): Triple<Float, Float, Float> = when (horizontal) {
            SubtitleHorizontalPosition.CENTER -> {
                val width = layout.size.width + paddingX * 2
                val boxLeft = (canvasWidth - width) / 2f
                Triple(boxLeft, width, boxLeft + paddingX)
            }
            SubtitleHorizontalPosition.START ->
                Triple(0f, lineRight - lineLeft + paddingX * 2, paddingX - lineLeft)
            SubtitleHorizontalPosition.END -> {
                val width = lineRight - lineLeft + paddingX * 2
                Triple(canvasWidth - width, width, canvasWidth - paddingX - lineRight)
            }
        }
        Canvas(
            Modifier.fillMaxWidth().height(textHeight).onGloballyPositioned { coordinates ->
                if (touchBounds != null) {
                    val (left, width, _) = box(coordinates.size.width.toFloat())
                    val origin = coordinates.positionInRoot()
                    touchBounds.caption = Rect(
                        origin.x + left, origin.y, origin.x + left + width, origin.y + coordinates.size.height,
                    )
                }
            }.semantics { this.text = text },
        ) {
            val (left, boxWidth, textLeft) = box(size.width)
            val origin = Offset(textLeft, paddingY)
            drawRoundRect(
                color = style.backgroundColor.dimmedBy(brightness),
                topLeft = Offset(left, 0f),
                size = androidx.compose.ui.geometry.Size(boxWidth, size.height),
                cornerRadius = CornerRadius(radius),
            )
            if (style.outlineEnabled && outline > 0) {
                drawText(
                    outlineLayout, color = style.outlineColor.copy(alpha = style.outlineColor.alpha * style.textColor.alpha).dimmedBy(brightness),
                    topLeft = origin, drawStyle = Stroke(outline * 2), shadow = Shadow.None,
                )
            }
            drawText(
                layout, color = style.textColor.dimmedBy(brightness), topLeft = origin, drawStyle = Fill,
                shadow = if (style.appearance.shadowEnabled) Shadow(
                    color = Color.Black.copy(alpha = style.appearance.shadowOpacity / 100f * style.textColor.alpha),
                    offset = Offset(shadowSize, shadowSize),
                    blurRadius = shadowSize * 2,
                ) else Shadow.None,
            )
        }
    }
}

/**
 * Each line with Arabic or Hebrew letters starts right to left, even when its first word is Latin
 * ("Netflix تقدم…."): the first strong letter decides a line's direction, so such a line was laid out
 * left to right and its end punctuation moved (independent review GEM-SUB-01). Lines without them
 * (English in a two-language subtitle) keep their own direction, and so do lines that already carry
 * direction marks (ExoPlayer's cues, set by PlayerSubtitleRtlFix): only libmpv's plain text changes.
 */
internal fun withRightToLeftLineMarks(text: String): String =
    text.split('\n').joinToString("\n") { line ->
        if (line.needsRightToLeftMark()) "‏$line" else line
    }

/** [withRightToLeftLineMarks] for styled cues: the marks are inserted and the styles shifted with them. */
internal fun AnnotatedString.markRightToLeftLines(): AnnotatedString {
    val source = this
    val lines = source.text.split('\n')
    if (lines.none { it.needsRightToLeftMark() }) return source
    // Offset in the new text of every position of the old one.
    val shift = IntArray(source.text.length + 1)
    var added = 0
    var position = 0
    lines.forEach { line ->
        if (line.needsRightToLeftMark()) added++
        for (i in 0..line.length) {
            if (position + i <= source.text.length) shift[position + i] = added
        }
        position += line.length + 1
    }
    val marked = withRightToLeftLineMarks(source.text)
    return buildAnnotatedString {
        append(marked)
        source.spanStyles.forEach { range ->
            addStyle(range.item, range.start + shift[range.start], range.end + shift[range.end])
        }
    }
}

private fun String.needsRightToLeftMark(): Boolean =
    any { it.isRightToLeftLetter() } && none { it.isDirectionMark() }

private fun Char.isDirectionMark(): Boolean = this in '‎'..'‏' || this in '‪'..'‮' || this in '⁦'..'⁩'

private fun Char.isRightToLeftLetter(): Boolean =
    this in '֐'..'ࣿ' || this in 'יִ'..'﷿' || this in 'ﹰ'..'﻿'

internal fun subtitleFileColor(color: Color, textAlpha: Float): Color =
    color.copy(alpha = color.alpha * textAlpha)

private fun AnnotatedString.mapColors(transform: (Color) -> Color): AnnotatedString = buildAnnotatedString {
    append(this@mapColors.text)
    this@mapColors.spanStyles.forEach { range ->
        val color = range.item.color
        addStyle(
            if (color.isSpecified) range.item.copy(color = transform(color)) else range.item,
            range.start,
            range.end,
        )
    }
}
