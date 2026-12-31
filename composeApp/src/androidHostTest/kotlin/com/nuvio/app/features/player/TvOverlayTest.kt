package com.nuvio.app.features.player

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h720dp-land-mdpi")
class TvOverlayTest {
    @Test fun captureRemoteScreens() {
        val folder = File("build/reports/plus-screenshots").apply { mkdirs() }
        for (ar in listOf(true, false)) {
            val ui = TvOverlay(RuntimeEnvironment.getApplication(), ar)
            val lang = if (ar) "ar" else "en"
            fun capture(screen: String, expected: String) {
                val w = when (screen) { "details" -> 3840; "audio" -> 960; else -> if (ar) 1920 else 1280 }
                val h = w * 9 / 16
                ui.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                ui.layout(0, 0, w, h)
                val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                if (screen == "seek") image.eraseColor(android.graphics.Color.WHITE)
                ui.draw(Canvas(image))
                if (screen == "settings") assertTrue(labels.all { it.bottom < h * 4 / 10 })
                if (screen == "high-caption") assertTrue(labels.all { it.top > h * 6 / 10 })
                if (screen == "seek") {
                    // At 75%, sample the thumb above the track, then the scrim behind the clocks.
                    fun brightness(x: Int, y: Int) = android.graphics.Color.red(image.getPixel(x * w / 1280, y * h / 720))
                    assertTrue(brightness(922, 639) > 220)
                    assertTrue(brightness(75, 639) < 100)
                    assertTrue(brightness(280, 612) < 100)
                }
                val stage = ui.getChildAt(0) as ViewGroup
                val labels = (0 until stage.childCount).map { stage.getChildAt(it) }.filterIsInstance<TextView>()
                assertTrue(labels.any { it.text.toString().contains(expected) && it.width > 0 })
                if (screen == "settings") assertTrue(labels.all { it.bottom < h * 4 / 10 })
                if (screen == "high-caption") assertTrue(labels.all { it.top > h * 6 / 10 })
                if (screen == "seek") {
                    assertTrue(labels.size == 3)
                    assertTrue(labels.none { it.top < 588 * h / 720 })
                    assertTrue(labels.none { it.text.contains("S02E12") })
                }
                if (screen == "pause" || screen == "movie") {
                    val buttons = (0 until stage.childCount).map { stage.getChildAt(it) }
                        .filter { it.contentDescription != null }
                    assertTrue(buttons.size == if (screen == "movie") 5 else 6)
                    assertTrue(buttons.count { it.isSelected } == 1)
                    val centerLabel = labels.single { it.text.toString().contains(expected) }
                    assertTrue(buttons.all { it.right <= centerLabel.left || it.left >= centerLabel.right })
                    assertTrue(buttons.zipWithNext().all { (a, b) -> if (ar) a.left >= b.right else a.right <= b.left })
                }
                assertTrue(labels.all { it.left >= 0 && it.right <= stage.width && it.top >= 0 && it.bottom <= stage.height })
                File(folder, "tv-$screen-$lang.png").outputStream().use {
                    assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                val thumb = Bitmap.createScaledBitmap(image, 640, 360, true)
                File("build/reports/plus-thumbs").apply { mkdirs() }.resolve("tv-$screen-$lang.png").outputStream().use {
                    thumb.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                thumb.recycle()
                image.recycle()
            }
            ui.lobby("Nuvio • TCL C855")
            capture("ready", "C855")
            ui.lobby("Nuvio • TCL C855", "105827")
            capture("code", "105827")
            ui.lobby("Nuvio • TCL C855", "105827", true)
            capture("confirmed", if (ar) "وافق" else "confirmed")
            ui.ready("S01E03", 65000)
            capture("start", "01:05")
            ui.subtitleSettings(if (ar) "إعدادات الترجمة" else "Subtitle settings",
                if (ar) listOf("الحجم", "الارتفاع", "السطوع", "الخط", "التوقيت", "الحدود") else listOf("Size", "Position", "Brightness", "Font", "Delay", "Outline"),
                2, listOf("100%", "9%", "65%", "Noto Arabic", "0 s", "Thin"), 9)
            capture("settings", "65%")
            ui.subtitleSettings(if (ar) "إعدادات الترجمة" else "Subtitle settings",
                if (ar) listOf("الحجم", "الارتفاع", "السطوع") else listOf("Size", "Position", "Brightness"),
                1, listOf("122%", "75%", "90%"), 75)
            capture("high-caption", "75%")
            ui.playback("S01E03", if (ar) "قيد التشغيل" else "Playing", 65000, 190000)
            capture("transport", "01:05")
            ui.playback("S02E12 · رحلة إلى الفضاء — A Journey Beyond the Stars · Extended Edition 4K",
                if (ar) "قيد التشغيل" else "Playing", 65000, 9600000, preview = 7200000, hasEpisodes = false)
            capture("seek", "2:00:00")
            ui.playback("S01E03", if (ar) "متوقف مؤقتًا" else "Paused", 65000, 190000, paused = true, focused = 2)
            capture("pause", if (ar) "الصوت" else "Audio")
            ui.playback("Fjord", "Paused", 318000, 8734000, paused = true, focused = 4, hasEpisodes = false)
            capture("movie", if (ar) "محرك التشغيل" else "Playback engine")
            ui.confirmEnd(false)
            capture("continue", if (ar) "استمرار المشاهدة" else "Keep watching")
            ui.confirmEnd(true)
            capture("end", if (ar) "إنهاء البث" else "End stream")
            ui.choices(if (ar) "الترجمة" else "Subtitles", listOf(
                if (ar) "إعدادات الترجمة" else "Subtitle settings", if (ar) "إيقاف" else "Off",
                "✓  1 · العربية · S01E03.srt", "2 · English · S01E03.vtt"), 3)
            capture("tracks", "English")
            ui.choices(if (ar) "الصوت" else "Audio", listOf(tvIsolate("English") + " · " + tvIsolate("DTS-HD") + " · 6 ch",
                "العربية  ·  AAC"), 0)
            capture("audio", "DTS-HD")
            ui.details(listOf("المصدر" to "3840 × 2160  Dolby Vision", "Codec" to "dvhe.07.06", "Decoder" to "HEVC"))
            capture("details", "dvhe.07.06")
        }
    }
}
