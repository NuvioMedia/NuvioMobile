package com.nuvio.app.features.player

import android.content.Context
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.ui.graphics.toArgb
import com.nuvio.app.core.ui.ThemeColors
import kotlin.math.roundToInt
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView

/** Measure in the current TV viewport. Never scale a pre-rasterized/clipped view hierarchy. */
internal class TvOverlay(context: Context, private val ar: Boolean) : FrameLayout(context) {
    private val stage = FrameLayout(context)
    private val palette = ThemeColors.White
    private var accent = palette.secondary.toArgb()
    private var ink = palette.onSecondary.toArgb()
    private val sheet = palette.backgroundElevated.toArgb()
    private val muted = 0xffb8bec5.toInt()
    private val white = Color.WHITE
    private val regular = uiFont("regular", Typeface.DEFAULT)
    private val boldFace = uiFont("bold", Typeface.DEFAULT_BOLD)
    private val arRegular = arabicFont(bold = false, fallback = regular)
    private val arBoldFace = arabicFont(bold = true, fallback = boldFace)
    private fun uiFont(weight: String, fallback: Typeface): Typeface = runCatching {
        Typeface.createFromAsset(context.assets, "composeResources/nuvio.composeapp.generated.resources/font/jetbrains_sans_$weight.ttf")
    }.getOrDefault(fallback)
    private fun arabicFont(bold: Boolean, fallback: Typeface): Typeface {
        if (!ar) return fallback
        val arabic = runCatching { Typeface.createFromAsset(context.assets, "fonts/NotoSansArabic.ttf") }.getOrNull()
            ?: return fallback
        return if (bold) {
            if (android.os.Build.VERSION.SDK_INT >= 28) Typeface.create(arabic, 700, false)
            else Typeface.create(arabic, Typeface.BOLD)
        } else arabic
    }
    private fun tr(a: String, e: String) = if (ar) a else e
    private data class Bounds(val x: Int, val y: Int, val w: Int, val h: Int, val size: Int, val radius: Int)

    fun accent(color: Int) {
        accent = color or Color.BLACK
        if (Color.luminance(accent) < 0.1f) accent = palette.secondary.toArgb()
        ink = if (Color.luminance(accent) > 0.18f) Color.BLACK else Color.WHITE
    }

    init {
        addView(stage, LayoutParams(-1, -1))
        stage.layoutDirection = LAYOUT_DIRECTION_LTR
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val unit = minOf(w / 1280f, h / 720f)
        for (i in 0 until stage.childCount) {
            val view = stage.getChildAt(i)
            val bounds = view.tag as? Bounds ?: continue
            val params = view.layoutParams as LayoutParams
            params.leftMargin = ((w - 1280 * unit) / 2 + bounds.x * unit).roundToInt()
            params.topMargin = ((h - 720 * unit) / 2 + bounds.y * unit).roundToInt()
            params.width = (bounds.w * unit).roundToInt().coerceAtLeast(1)
            params.height = (bounds.h * unit).roundToInt().coerceAtLeast(1)
            if (view is TextView) view.setTextSize(TypedValue.COMPLEX_UNIT_PX, bounds.size * unit)
            if (bounds.radius >= 0) (view.background as? GradientDrawable)?.cornerRadius = bounds.radius * unit
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun begin(idle: Boolean) {
        stage.removeAllViews()
        visibility = VISIBLE
        background = if (idle) GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(palette.backgroundCard.toArgb(), palette.background.toArgb(), Color.BLACK)) else null
    }

    private fun place(view: View, x: Int, y: Int, w: Int, h: Int, size: Int = 0, radius: Int = -1) {
        view.tag = Bounds(if (ar) 1280 - x - w else x, y, w, h, size, radius)
        stage.addView(view, LayoutParams(w, h, Gravity.START or Gravity.TOP))
    }

    private fun box(x: Int, y: Int, w: Int, h: Int, color: Int, radius: Int = 18, border: Int = 0) {
        val tile = View(context)
        tile.background = GradientDrawable().apply {
            cornerRadius = radius.toFloat()
            setColor(color)
            if (border != 0) setStroke(2, border)
        }
        place(tile, x, y, w, h, radius = radius)
    }

    private fun label(text: String, x: Int, y: Int, w: Int, h: Int, size: Int, color: Int = white,
        bold: Boolean = false, align: Int = Gravity.START, lines: Int = 1, latin: Boolean = false) {
        val field = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat())
            setTextColor(color)
            layoutDirection = if (ar) LAYOUT_DIRECTION_RTL else LAYOUT_DIRECTION_LTR
            typeface = if (ar && !latin) (if (bold) arBoldFace else arRegular) else (if (bold) boldFace else regular)
            gravity = Gravity.CENTER_VERTICAL or align
            // Anchor Latin names and clocks to the same edge as the adjacent Arabic labels.
            textAlignment = when (align) {
                Gravity.START -> TEXT_ALIGNMENT_VIEW_START
                Gravity.END -> TEXT_ALIGNMENT_VIEW_END
                else -> TEXT_ALIGNMENT_CENTER
            }
            textDirection = if (latin) TEXT_DIRECTION_LTR else if (ar) TEXT_DIRECTION_FIRST_STRONG_RTL else TEXT_DIRECTION_FIRST_STRONG_LTR
            includeFontPadding = false
            maxLines = lines
            ellipsize = TextUtils.TruncateAt.END
            this.text = text
        }
        place(field, x, y, w, h, size = size)
    }

    fun lobby(
        device: String,
        code: String? = null,
        confirmed: Boolean = false,
        notice: String = "",
        canOpenFullApp: Boolean = false,
        hasTrusted: Boolean = false,
        lobbyFocus: Int = -1,
        endpoint: String? = null,
    ) {
        begin(true)
        label("Nuvio Plus", 82, 48, 270, 50, 32, accent, true, latin = true)
        label("Google TV", 878, 48, 320, 50, 23, muted, align = Gravity.END, latin = true)
        box(82, 119, 1116, 2, 0x35ffffff)
        val pairing = code != null
        val heading = when {
            confirmed -> tr("وافق التلفزيون", "TV confirmed")
            pairing -> tr("طابق الرمز", "Match the code")
            else -> tr("جاهز للاستقبال", "Ready to watch")
        }
        label(heading, 82, 185, 555, 94, 55, white, true)
        val lead = when {
            confirmed -> tr("أكّد الرمز على الجوال أو التابلت لبدء العرض.", "Confirm on your phone or tablet to start playback.")
            pairing -> tr("إذا تطابق الرمزان، اضغط OK بالريموت ثم أكّد على جهاز الإرسال.", "If both codes match, press OK on the remote and confirm on your device.")
            else -> tr("اختر هذا التلفزيون من تنزيلات Nuvio Plus على الجوال أو التابلت.", "Choose this TV in Nuvio Plus Downloads on your phone or tablet.")
        }
        label(lead, 82, 282, 530, 142, 29, muted, lines = 3)
        label(tr("اسم التلفزيون", "TV name"), 82, 475, 530, 38, 21, accent, true)
        label(device, 82, 515, 536, 52, 29, white, true)
        box(670, 182, 528, 380, palette.backgroundElevated.toArgb(), 32, 0x29ffffff)
        if (code == null && endpoint != null) {
            label(tr("اتصال مباشر", "Direct connection") + "   " + tvIsolate(endpoint),
                82, 552, 575, 38, 21, muted, latin = !ar)
        }
        if (code != null) {
            label(tr("رمز الاقتران", "Pairing code"), 698, 222, 472, 54, 26, muted, align = Gravity.CENTER)
            label(code, 688, 282, 492, 136, 108, white, true, Gravity.CENTER, latin = true)
            box(726, 447, 416, 68, accent, 34)
            label(if (confirmed) tr("بانتظار جهاز الإرسال", "Waiting for sender") else tr("موافقة    " + tvIsolate("OK"), "OK   Confirm"),
                730, 447, 408, 68, 27, ink, true, Gravity.CENTER)
        } else {
            val steps = if (ar) listOf("افتح التنزيلات", "اختر عرض على Google TV", "طابق الرمز على الجهازين")
                else listOf("Open Downloads", "Select Watch on Google TV", "Match both codes")
            steps.forEachIndexed { i, name ->
                val top = 232 + i * 105
                box(702, top, 55, 55, accent, 28)
                label((i + 1).toString(), 702, top, 55, 55, 26, ink, true, Gravity.CENTER)
                label(name, 779, top - 10, 395, 75, 26, white, true, lines = 2)
            }
        }
        val showButtons = !pairing && (canOpenFullApp || hasTrusted)
        if (showButtons) {
            val actions = buildList {
                if (canOpenFullApp) add(0 to tr("فتح التطبيق الكامل", "Open full app"))
                if (hasTrusted) add(1 to tr("نسيان الأجهزة المحفوظة", "Forget saved devices"))
            }
            actions.forEachIndexed { idx, (_, text) ->
                val bx = 82 + idx * 326
                val active = lobbyFocus == idx
                box(bx, 592, 306, 54, if (active) white else palette.focusBackground.toArgb(), 27, if (active) Color.BLACK else 0x33ffffff)
                label(text, bx + 12, 592, 282, 54, 21, if (active) Color.BLACK else white, active, Gravity.CENTER)
            }
            if (notice.isNotBlank()) {
                label(notice, 82, 654, 1116, 46, 21, 0xffffcc88.toInt(), lines = 1)
            } else {
                label(tr("استخدم الأسهم بالريموت للأزرار أو اترك الشاشة جاهزة للاستقبال", "Use D-pad for buttons or leave screen ready to receive"),
                    82, 654, 1116, 46, 20, muted, lines = 1)
            }
        } else {
            val footer = when {
                notice.isNotBlank() -> notice
                pairing -> tr("رجوع لإلغاء الاقتران", "Back to cancel pairing")
                else -> tr("نفس الشبكة المنزلية   •   زر القائمة لنسيان الجهاز", "Same home network   •   Menu to forget device")
            }
            label(footer, 82, 600, 1116, 72, 23, if (notice.isBlank()) muted else 0xffffcc88.toInt(), lines = 2)
        }
    }

    fun ready(title: String, resume: Long) {
        begin(true)
        label("Nuvio Plus", 90, 60, 1100, 56, 32, accent, true, Gravity.CENTER, latin = true)
        label(tr("تم الاقتران", "Connected"), 90, 162, 1100, 78, 48, white, true, Gravity.CENTER)
        label(title, 155, 249, 970, 115, 34, muted, true, Gravity.CENTER, lines = 2)
        box(370, 401, 540, 90, accent, 45)
        val action = if (resume > 0) tr("للمتابعة من", "Resume at") + " " + tvIsolate(tvTime(resume))
            else tr("لبدء العرض", "Start playback")
        label(tvIsolate("OK") + "    " + tvIsolate(action), 380, 401, 520, 90, 32, ink, true, Gravity.CENTER)
        label(tr("رجوع لإنهاء الاتصال", "Back to disconnect"), 120, 554, 1040, 52, 23, muted, align = Gravity.CENTER)
    }

    fun choices(title: String, rows: List<String>, selected: Int) {
        begin(false)
        val visibleRows = minOf(rows.size, 5)
        val first = (selected - 2).coerceIn(0, maxOf(rows.size - visibleRows, 0))
        val height = 96 + visibleRows * 64
        box(46, 36, 502, height, sheet, 22, 0x30ffffff)
        label(title, 74, 54, 442, 46, 29, white, true)
        if (rows.size > visibleRows) {
            val thumb = maxOf(14, 320 * visibleRows / rows.size)
            box(534, 118, 4, 320, 0x40ffffff, 2)
            box(534, 118 + first * (320 - thumb) / (rows.size - visibleRows), 4, thumb, accent, 2)
        }
        for (index in first until minOf(first + visibleRows, rows.size)) {
            val top = 118 + (index - first) * 64
            val active = selected == index
            if (active) box(60, top, 466, 59, accent, 13, white)
            val checked = rows[index].startsWith("✓")
            if (checked) label("✓", 68, top, 32, 59, 23, if (active) ink else accent, true, Gravity.CENTER)
            val indent = if (checked) 28 else 0
            label(rows[index].removePrefix("✓").trim(), 76 + indent, top,
                434 - indent, 59, 21,
                if (active) ink else white, active, lines = 2)
        }
    }

    // Move the controls, never the preview. The active row stays between its neighbours.
    fun subtitleSettings(title: String, rows: List<String>, selected: Int, values: List<String>, bottom: Int) {
        begin(false)
        val y = tvSettingsTop(bottom)
        box(56, y, 478, 232, sheet, 20, 0x30ffffff)
        label(title, 78, y + 6, 250, 48, 24, white, true)
        val hint = if (selected == rows.lastIndex) "OK" else tr("◀  ▶  للتعديل", "◀  ▶  Adjust")
        label(hint, 334, y + 6, 178, 48, 18, muted, align = Gravity.END)
        val first = (selected - 1).coerceIn(0, (rows.size - 3).coerceAtLeast(0))
        for (index in first until minOf(first + 3, rows.size)) {
            val top = y + 58 + (index - first) * 54
            val active = selected == index
            if (active) box(68, top, 454, 50, accent, 12, white)
            label(rows[index], 82, top, 210, 50, 21, if (active) ink else white, active)
            label(values[index], 296, top, 212, 50, 21, if (active) ink else muted, active, Gravity.END)
        }
    }

    fun banner(message: String) {
        begin(false)
        val height = 42 + (message.count { it == '\n' } + 2).coerceAtMost(5) * 37
        box(65, 43, 1150, height, sheet)
        label(message, 92, 48, 1096, height - 10, 24, white, lines = 5)
    }

    fun details(rows: List<Pair<String, String>>) {
        begin(false)
        box(56, 42, 650, 496, sheet, 24, 0x33ffffff)
        label(tr("معلومات التشغيل", "Playback details"), 88, 58, 586, 48, 30, white, true)
        rows.take(7).forEachIndexed { index, pair ->
            val y = 118 + index * 50
            box(88, y, 586, 1, 0x22ffffff, 0)
            label(pair.first, 88, y + 2, 200, 46, 22, muted)
            label(pair.second, 294, y + 2, 380, 46, 22, white, true, Gravity.END)
        }
        label(tr("اضغط رجوع للإغلاق", "Press Back to close"),
            88, 482, 586, 42, 20, muted)
    }

    fun confirmEnd(end: Boolean) {
        begin(false)
        box(0, 0, 1280, 720, 0x88000000.toInt(), 0)
        box(274, 224, 732, 272, sheet, 30, 0x44ffffff)
        label(tr("إنهاء البث؟", "End this stream?"), 316, 256, 648, 66, 34, white, true, Gravity.CENTER)
        val labels = listOf(tr("استمرار المشاهدة", "Keep watching"), tr("إنهاء البث", "End stream"))
        labels.forEachIndexed { i, name ->
            val active = (i == 1) == end
            val x = 316 + 336 * i
            box(x, 363, 312, 78, if (active) white else palette.focusBackground.toArgb(), 39)
            label(name, x, 363, 312, 78, 24, if (active) Color.BLACK else white, active, Gravity.CENTER)
        }
    }

    // Native View port of NuvioMedia/NuvioTV 1.1.1 PlayerScreen.ControlButton and
    // PlayerProgressFill (GPL-3.0). Keep the SurfaceView, existing remote focus owner and caption plane.
    private class Control(context: Context, val index: Int, val paused: Boolean, val focused: Boolean) : View(context) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        override fun onDraw(c: Canvas) {
            c.scale(width / 48f, height / 48f)
            if (focused) {
                pen.color = Color.WHITE
                c.drawCircle(24f, 24f, 23f, pen)
            }
            val glyphScale = if (index == 4) 0.78f else 0.88f
            c.scale(glyphScale, glyphScale, 24f, 24f)
            pen.color = if (focused) Color.BLACK else Color.WHITE
            when (index) {
                0 -> if (paused) {
                    path.rewind()
                    path.moveTo(18f, 12f); path.lineTo(36f, 24f); path.lineTo(18f, 36f); path.close()
                    c.drawPath(path, pen)
                } else {
                    c.drawRect(15f, 13f, 21f, 35f, pen)
                    c.drawRect(27f, 13f, 33f, 35f, pen)
                }
                1 -> {
                    c.drawRoundRect(9f, 13f, 39f, 35f, 3f, 3f, pen)
                    pen.color = if (focused) Color.WHITE else Color.BLACK
                    pen.textAlign = Paint.Align.CENTER
                    pen.typeface = Typeface.DEFAULT_BOLD
                    pen.textSize = 15f
                    c.drawText("CC", 24f, 29f, pen)
                }
                2 -> {
                    path.rewind()
                    path.moveTo(10f, 19f); path.lineTo(16f, 19f); path.lineTo(23f, 12f)
                    path.lineTo(23f, 36f); path.lineTo(16f, 29f); path.lineTo(10f, 29f); path.close()
                    c.drawPath(path, pen)
                    pen.style = Paint.Style.STROKE
                    pen.strokeWidth = 2.6f
                    c.drawArc(16f, 17f, 30f, 31f, -55f, 110f, false, pen)
                    c.drawArc(10f, 10f, 38f, 38f, -55f, 110f, false, pen)
                    pen.style = Paint.Style.FILL
                }
                3 -> {
                    c.drawCircle(24f, 24f, 13f, pen)
                    pen.color = if (focused) Color.WHITE else Color.BLACK
                    c.drawCircle(24f, 18f, 1.8f, pen)
                    c.drawRect(22.5f, 22f, 25.5f, 32f, pen)
                }
                4 -> {
                    for (row in 0..2) {
                        val y = 14f + row * 10f
                        c.drawRoundRect(9f, y - 1.5f, 39f, y + 1.5f, 1.5f, 1.5f, pen)
                        c.drawCircle(if (row == 1) 30f else 18f, y, 4.5f, pen)
                    }
                }
                else -> for (y in 15..31 step 8) {
                    c.drawCircle(12f, y.toFloat(), 2f, pen)
                    c.drawRect(18f, y - 1.5f, 37f, y + 1.5f, pen)
                }
            }
        }
    }

    fun playback(title: String, state: String, position: Long, duration: Long,
        paused: Boolean = false, preview: Long? = null, focused: Int = -1, hasEpisodes: Boolean = true, buffered: Long = 0L) {
        begin(false)
        fun shade(y: Int, h: Int, direction: GradientDrawable.Orientation) {
            val scrim = View(context)
            scrim.background = GradientDrawable(direction, intArrayOf(0xf5000000.toInt(), 0xe5000000.toInt(), 0xcc000000.toInt(), 0xb8000000.toInt(), Color.TRANSPARENT))
            place(scrim, 0, y, 1280, h)
        }
        val compact = preview != null
        val clockY = if (compact) 588 else 492
        if (!compact) {
            shade(0, 196, GradientDrawable.Orientation.TOP_BOTTOM)
            val parts = title.split(" - ", limit = 3)
            val hasEpisode = parts.size >= 2 && Regex("S[0-9]+E[0-9]+", RegexOption.IGNORE_CASE).matches(parts[1])
            if (hasEpisode) {
                label(parts[0], 60, 38, 1160, 46, 30, white, true)
                label(parts.drop(1).joinToString("  ·  ") { tvIsolate(it) }, 60, 84, 1160, 42, 22, muted)
            } else label(title, 60, 36, 1160, 86, 30, white, true, lines = 2)
            if (state.contains("Buffer") || state.contains("جارٍ") || state.contains("error") || state.contains("تعذّر")) {
                label(state, 60, 130, 1160, 40, 22, white)
            }
        }
        shade(clockY - 104, 720 - clockY + 104, GradientDrawable.Orientation.BOTTOM_TOP)
        val time = preview ?: position
        label(tvTime(time), if (ar) 1022 else 60, clockY, 198, 46, 22, white, true,
            if (ar) Gravity.END else Gravity.START, latin = true)
        label(tvTime(duration), if (ar) 60 else 1022, clockY, 198, 46, 22, white,
            align = if (ar) Gravity.START else Gravity.END, latin = true)
        if (preview != null) {
            val delta = preview - position
            val change = (if (delta >= 0) "+" else "−") + tvTime(kotlin.math.abs(delta))
            label(change, 480, clockY, 320, 46, 25, white, true, Gravity.CENTER, latin = true)
        }
        val thick = if (focused < 0) 8 else 5
        val y = clockY + 58
        box(60, y - thick / 2, 1160, thick, 0x38ffffff, 5)
        if (duration > 0) {
            val cached = (1160.0 * buffered.coerceIn(0, duration) / duration).roundToInt()
            if (cached > 0) box(if (ar) 1220 - cached else 60, y - thick / 2, cached, thick, 0x59ffffff, 5)
            val filled = (1160.0 * time.coerceIn(0, duration) / duration).roundToInt()
            if (filled > 0) box(if (ar) 1220 - filled else 60, y - thick / 2, filled, thick, accent, 5)
            val thumbLeft = 60 + filled - 10
            if (focused < 0) box(if (ar) 1280 - thumbLeft - 21 else thumbLeft, y - 10, 21, 21, white, 11)
        }
        if (compact) return
        val actions = listOf(if (paused) tr("تشغيل", "Play") else tr("إيقاف مؤقت", "Pause"),
            tr("الترجمة", "Subtitles"), tr("الصوت", "Audio"), tr("المعلومات", "Info"),
            tr("محرك التشغيل", "Playback engine"), tr("الحلقات", "Episodes")).take(if (hasEpisodes) 6 else 5)
        actions.forEachIndexed { index, name ->
            // Preserve D-pad order, with the less frequent actions at the opposite edge.
            val x = if (index < 3) 60 + index * 90 else 1148 - (actions.lastIndex - index) * 90
            val active = index == focused
            val icon = Control(context, index, paused, active)
            icon.contentDescription = name
            icon.isSelected = active
            place(icon, x, 580, 72, 72)
        }
        val currentAction = actions.getOrNull(focused) ?: return
        label(currentAction, 365, 583, 550, 66, 22, white, true, Gravity.CENTER)
    }
}
