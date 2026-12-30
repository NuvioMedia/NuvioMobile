package com.nuvio.app.features.player

import androidx.compose.ui.graphics.Color
import kotlin.math.roundToInt

private val srtItalicOpen = Regex("""<\s*i\b[^>]*>""", RegexOption.IGNORE_CASE)
private val srtItalicClose = Regex("""<\s*/\s*i\s*>""", RegexOption.IGNORE_CASE)
private val srtBoldOpen = Regex("""<\s*b\b[^>]*>""", RegexOption.IGNORE_CASE)
private val srtBoldClose = Regex("""<\s*/\s*b\s*>""", RegexOption.IGNORE_CASE)
private val srtUnderlineOpen = Regex("""<\s*u\b[^>]*>""", RegexOption.IGNORE_CASE)
private val srtUnderlineClose = Regex("""<\s*/\s*u\s*>""", RegexOption.IGNORE_CASE)
private val srtOtherTag = Regex("""</?(?:font|span|ruby|rt|c|v)\b[^>]*>""", RegexOption.IGNORE_CASE)

/**
 * Exports timed cues to an ASS (Advanced SubStation Alpha) file that faithfully preserves the
 * user's Nuvio subtitle appearance (size, font, vertical margin, HDR-dimmed brightness, outline,
 * shadow, and optional box background) for external Google TV players such as Kodi and VLC.
 */
internal fun buildStyledAssSubtitle(
    cues: List<SubtitleSyncCue>,
    style: SubtitleStyleState = SubtitleStyleState.DEFAULT,
    title: String = "Nuvio",
    fontNameOverride: String? = null,
): String {
    val safeTitle = title.replace("\r", " ").replace("\n", " ").trim().ifBlank { "Nuvio" }
    val fontName = resolveAssFontName(style.appearance.fontId, fontNameOverride)
    val fontSizePx = (style.fontSizeSp.coerceIn(10, 80) * 2.85f).roundToInt().coerceIn(34, 180)
    val boldFlag = if (style.bold) -1 else 0

    val factor = style.brightnessFactor
    val primaryAss = style.textColor.dimmedBy(factor).toAssColor()
    val secondaryAss = primaryAss
    val outlineAss = if (style.outlineEnabled) {
        style.outlineColor.dimmedBy(factor).toAssColor()
    } else {
        "&H00000000"
    }

    val hasBoxBackground = style.backgroundColor.alpha > 0.01f
    val borderStyle = if (hasBoxBackground) 3 else 1
    val backAss = when {
        hasBoxBackground -> style.backgroundColor.dimmedBy(factor).toAssColor()
        style.appearance.shadowEnabled -> {
            val shadowAlpha = (style.appearance.shadowOpacity.coerceIn(0, 100) / 100f)
            Color.Black.copy(alpha = shadowAlpha).toAssColor()
        }
        else -> "&H80000000"
    }

    val outlinePx = when {
        hasBoxBackground -> 4
        style.outlineEnabled -> (style.outlineWidth.coerceIn(0, SUBTITLE_OUTLINE_WIDTH_MAX) * 0.9f).roundToInt().coerceAtLeast(1)
        else -> 0
    }
    val shadowPx = if (!hasBoxBackground && style.appearance.shadowEnabled) {
        style.appearance.shadowSize.coerceIn(1, 8)
    } else {
        0
    }
    val marginV = (28 + (style.bottomOffset.coerceIn(0, SUBTITLE_BOTTOM_OFFSET_MAX) / 1000f) * 260f).roundToInt()

    return buildString {
        appendLine("[Script Info]")
        appendLine("Title: $safeTitle")
        appendLine("ScriptType: v4.00+")
        appendLine("WrapStyle: 0")
        appendLine("ScaledBorderAndShadow: yes")
        appendLine("PlayResX: 1920")
        appendLine("PlayResY: 1080")
        appendLine()
        appendLine("[V4+ Styles]")
        appendLine("Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding")
        appendLine(
            "Style: Default,$fontName,$fontSizePx,$primaryAss,$secondaryAss,$outlineAss,$backAss," +
                "$boldFlag,0,0,0,100,100,0,0,$borderStyle,$outlinePx,$shadowPx,2,60,60,$marginV,178",
        )
        appendLine()
        appendLine("[Events]")
        appendLine("Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text")

        for (cue in cues) {
            val raw = cue.text.replace("\r\n", "\n").trim()
            if (raw.isEmpty()) continue
            val filtered = if (style.stripSdh) {
                SubtitleSdhFilter.filter(raw) ?: continue
            } else {
                raw
            }
            val start = formatAssTimestamp(cue.startTimeMs.coerceAtLeast(0L))
            val end = formatAssTimestamp(maxOf(cue.endTimeMs, cue.startTimeMs + 100L))
            val formattedText = formatAssCueText(filtered)
            if (formattedText.isNotEmpty()) {
                appendLine("Dialogue: 0,$start,$end,Default,,0,0,0,,$formattedText")
            }
        }
    }
}

internal fun exportStyledAssFromText(
    rawSubtitleText: String,
    sourceName: String,
    style: SubtitleStyleState = SubtitleStyleState.DEFAULT,
    title: String = "Nuvio",
    fontNameOverride: String? = null,
): String? {
    val cues = PlayerSubtitleCueParser.parse(rawSubtitleText, sourceName)
    if (cues.isEmpty()) return null
    return buildStyledAssSubtitle(cues, style, title, fontNameOverride)
}

internal fun resolveAssFontName(fontId: String, fontNameOverride: String? = null): String {
    val override = fontNameOverride?.replace(",", " ")?.trim()
    if (!override.isNullOrBlank()) return override
    return when (fontId) {
        "serif" -> "Noto Naskh Arabic"
        "mono" -> "monospace"
        "cairo" -> "Cairo"
        "noto_arabic", "sans" -> "Noto Sans Arabic"
        else -> "Noto Sans Arabic"
    }
}

internal fun Color.toAssColor(): String {
    fun hex(value: Float) = (value * 255f).roundToInt().coerceIn(0, 255).toString(16).padStart(2, '0').uppercase()
    // ASS uses inverted alpha: 00 is opaque, FF is fully transparent.
    val assAlpha = hex(1f - alpha.coerceIn(0f, 1f))
    return "&H$assAlpha${hex(blue)}${hex(green)}${hex(red)}"
}

private fun formatAssTimestamp(ms: Long): String {
    val totalCentis = (ms.coerceAtLeast(0L) / 10L)
    val cs = totalCentis % 100L
    val totalSeconds = totalCentis / 100L
    val secs = totalSeconds % 60L
    val mins = (totalSeconds / 60L) % 60L
    val hours = totalSeconds / 3600L
    return "$hours:${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}.${cs.toString().padStart(2, '0')}"
}

private fun formatAssCueText(text: String): String {
    var out = text
        .replace(srtItalicOpen) { "{\\i1}" }
        .replace(srtItalicClose) { "{\\i0}" }
        .replace(srtBoldOpen) { "{\\b1}" }
        .replace(srtBoldClose) { "{\\b0}" }
        .replace(srtUnderlineOpen) { "{\\u1}" }
        .replace(srtUnderlineClose) { "{\\u0}" }
        .replace(srtOtherTag, "")
    val lines = out.lines().mapNotNull { line ->
        val trimmed = line.trim()
        if (trimmed.isEmpty()) null
        else if (trimmed.any { it in 'ء'..'ي' } && !trimmed.startsWith("\u202B")) "\u202B$trimmed"
        else trimmed
    }
    return lines.joinToString("\\N")
}
