package com.nuvio.app.features.player

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView

/** A 16:9 design surface, scaled independently of Android TV's logical density.
 * Only the controls are scaled. The video SurfaceView and captions are siblings. */
internal class TvOverlay(context: Context, private val ar: Boolean) : FrameLayout(context) {
    private val stage = FrameLayout(context)
    private val mint = 0xff76efcc.toInt()
    private val ink = 0xff071722.toInt()
    private val muted = 0xffbdcdda.toInt()
    private val white = Color.WHITE
    private fun tr(a: String, e: String) = if (ar) a else e

    init {
        addView(stage, LayoutParams(1280, 720, Gravity.CENTER))
        stage.layoutDirection = if (ar) LAYOUT_DIRECTION_RTL else LAYOUT_DIRECTION_LTR
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val scale = minOf(w / 1280f, h / 720f)
        stage.scaleX = scale
        stage.scaleY = scale
    }

    private fun begin(idle: Boolean) {
        stage.removeAllViews()
        visibility = VISIBLE
        background = if (idle) GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xff103844.toInt(), 0xff081624.toInt(), 0xff111327.toInt())) else null
    }

    private fun place(view: View, x: Int, y: Int, w: Int, h: Int) {
        stage.addView(view, LayoutParams(w, h, Gravity.START or Gravity.TOP).apply {
            marginStart = x
            topMargin = y
        })
    }

    private fun box(x: Int, y: Int, w: Int, h: Int, color: Int, radius: Int = 18, border: Int = 0) {
        val tile = View(context)
        tile.background = GradientDrawable().apply {
            cornerRadius = radius.toFloat()
            setColor(color)
            if (border != 0) setStroke(2, border)
        }
        place(tile, x, y, w, h)
    }

    private fun label(text: String, x: Int, y: Int, w: Int, h: Int, size: Int, color: Int = white,
        bold: Boolean = false, align: Int = Gravity.START, lines: Int = 1, latin: Boolean = false) {
        val field = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat())
            setTextColor(color)
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            gravity = Gravity.CENTER_VERTICAL or align
            // Anchor Latin names and clocks to the same edge as the adjacent Arabic labels.
            textAlignment = when (align) {
                Gravity.START -> TEXT_ALIGNMENT_VIEW_START
                Gravity.END -> TEXT_ALIGNMENT_VIEW_END
                else -> TEXT_ALIGNMENT_CENTER
            }
            textDirection = if (latin) TEXT_DIRECTION_LTR else TEXT_DIRECTION_FIRST_STRONG
            includeFontPadding = false
            maxLines = lines
            ellipsize = TextUtils.TruncateAt.END
            this.text = text
        }
        place(field, x, y, w, h)
    }

    fun lobby(device: String, code: String? = null, confirmed: Boolean = false, notice: String = "") {
        begin(true)
        label("NUVIO +", 82, 48, 270, 50, 32, mint, true, latin = true)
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
        label(tr("اسم التلفزيون", "TV name"), 82, 475, 530, 38, 21, mint, true)
        label(device, 82, 515, 536, 52, 29, white, true)
        box(670, 182, 528, 380, 0xc0142939.toInt(), 32, 0x3549dfc6)
        if (code != null) {
            label(tr("رمز الاقتران", "Pairing code"), 698, 222, 472, 54, 26, muted, align = Gravity.CENTER)
            label(code, 688, 282, 492, 136, 108, white, true, Gravity.CENTER, latin = true)
            box(726, 447, 416, 68, mint, 34)
            label(if (confirmed) tr("بانتظار جهاز الإرسال", "Waiting for sender") else tr("OK   للموافقة", "OK   Confirm"),
                730, 447, 408, 68, 27, ink, true, Gravity.CENTER)
        } else {
            val steps = if (ar) listOf("افتح التنزيلات", "اختر عرض على Google TV", "طابق الرمز على الجهازين")
                else listOf("Open Downloads", "Select Watch on Google TV", "Match both codes")
            steps.forEachIndexed { i, name ->
                val top = 232 + i * 105
                box(702, top, 55, 55, mint, 28)
                label((i + 1).toString(), 702, top, 55, 55, 26, ink, true, Gravity.CENTER)
                label(name, 779, top - 10, 395, 75, 26, white, true, lines = 2)
            }
        }
        val footer = when {
            notice.isNotBlank() -> notice
            pairing -> tr("رجوع لإلغاء الاقتران", "Back to cancel pairing")
            else -> tr("نفس الشبكة المنزلية   •   زر القائمة لنسيان الجهاز", "Same home network   •   Menu to forget device")
        }
        label(footer, 82, 600, 1116, 72, 23, if (notice.isBlank()) muted else 0xffffcc88.toInt(), lines = 2)
    }

    fun ready(title: String, resume: Long) {
        begin(true)
        label("NUVIO +", 90, 60, 1100, 56, 32, mint, true, Gravity.CENTER, latin = true)
        label(tr("تم الاقتران", "Connected"), 90, 162, 1100, 78, 48, white, true, Gravity.CENTER)
        label(title, 155, 249, 970, 115, 34, muted, true, Gravity.CENTER, lines = 2)
        box(370, 401, 540, 90, mint, 45)
        val action = if (resume > 0) tr("للمتابعة من", "Resume at") + " " + tvTime(resume)
            else tr("لبدء العرض", "Start playback")
        label("OK    $action", 380, 401, 520, 90, 32, ink, true, Gravity.CENTER)
        label(tr("رجوع لإنهاء الاتصال", "Back to disconnect"), 120, 554, 1040, 52, 23, muted, align = Gravity.CENTER)
    }

    fun choices(title: String, rows: List<String>, selected: Int, values: List<String>? = null) {
        begin(false)
        val first = (selected - 2).coerceIn(0, maxOf(rows.size - 5, 0))
        box(64, 48, 552, 496, 0xf30b1926.toInt(), 24, 0x3649dfc6)
        label(title, 96, 67, 355, 56, 29, white, true)
        label("${selected + 1} / ${rows.size}", 455, 67, 128, 56, 22, mint, align = Gravity.END, latin = true)
        for (index in first until minOf(first + 5, rows.size)) {
            val top = 136 + (index - first) * 68
            val active = selected == index
            if (active) box(82, top, 516, 62, mint, 14)
            label(rows[index], 101, top, if (values == null) 478 else 248, 62, if (values == null) 22 else 24,
                if (active) ink else white, active, lines = if (values == null) 2 else 1)
            if (values != null) label(values[index], 350, top, 228, 62, 22, if (active) ink else muted, active, Gravity.END)
        }
        val hint = if (values == null) tr("OK اختيار     •     رجوع للإغلاق", "OK Select     •     Back to close")
            else tr("◀ ▶ تعديل     •     OK اختيار     •     رجوع", "◀ ▶ Adjust    •    OK Select    •    Back")
        label(hint, 96, 479, 490, 50, 20, muted)
    }

    fun banner(message: String) {
        begin(false)
        val height = 42 + (message.count { it == '\n' } + 2).coerceAtMost(5) * 37
        box(65, 43, 1150, height, 0xeb091724.toInt())
        label(message, 92, 48, 1096, height - 10, 24, white, lines = 5)
    }

    fun playback(title: String, state: String, position: Long, duration: Long) {
        begin(false)
        box(65, 43, 1150, 158, 0xed091724.toInt())
        label(title, 96, 55, 840, 51, 29, white, true)
        label(state, 944, 55, 241, 51, 24, mint, true, Gravity.END)
        box(96, 116, 1088, 6, 0x55ffffff)
        if (duration > 0) {
            val filled = (1088 * position.coerceIn(0, duration) / duration).toInt()
            if (filled > 0) box(if (ar) 1184 - filled else 96, 116, filled, 6, mint)
        }
        label("${tvTime(position)}  /  ${tvTime(duration)}", 96, 132, 330, 50, 23, white, latin = true)
        label(tr("OK تشغيل وإيقاف     •     ▲ خيارات     •     ▼ معلومات", "OK Play / pause     •     ▲ Options     •     ▼ Info"),
            427, 132, 757, 50, 22, muted, align = Gravity.END)
    }
}
