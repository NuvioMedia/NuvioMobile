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
                val w = if (ar) 1920 else 1280
                val h = w * 9 / 16
                ui.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                ui.layout(0, 0, w, h)
                val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                ui.draw(Canvas(image))
                val stage = ui.getChildAt(0) as ViewGroup
                val labels = (0 until stage.childCount).map { stage.getChildAt(it) }.filterIsInstance<TextView>()
                assertTrue(labels.any { it.text.toString().contains(expected) && it.width > 0 })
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
            ui.choices(if (ar) "خيارات العرض" else "Playback options",
                if (ar) listOf("الحلقات", "الصوت", "الحجم", "الارتفاع", "السطوع", "الخط", "التوقيت") else listOf("Episodes", "Audio", "Size", "Position", "Brightness", "Font", "Delay"),
                4, listOf("3 / 7", "eng", "46‰", "9%", "65%", "Cairo", "0 ms"))
            capture("settings", "65%")
            ui.playback("S01E03", if (ar) "قيد التشغيل" else "Playing", 65000, 190000)
            capture("transport", "01:05")
        }
    }
}
