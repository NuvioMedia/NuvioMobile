package com.nuvio.app.features.player

import androidx.compose.ui.graphics.Color
import kotlin.test.*

class SubtitleAssExporterTest {
    @Test fun exportsStyleBrightnessSizePositionAndRtlCues() {
        val style = SubtitleStyleState(
            textColor = Color.White,
            backgroundColor = Color.Transparent,
            outlineColor = Color.Black,
            outlineEnabled = true,
            outlineWidth = 4,
            bold = true,
            fontSizeSp = 24,
            bottomOffset = 100,
            stripSdh = true,
            appearance = SubtitleAppearance(
                fontId = "serif",
                shadowEnabled = true,
                shadowOpacity = 80,
                shadowSize = 3,
                brightness = 50,
            ),
        )
        val srt = """
            1
            00:01:02,340 --> 00:01:05,780
            <i>مرحباً</i> بالعالم

            2
            00:01:06,000 --> 00:01:08,000
            [MUSIC PLAYING]
        """.trimIndent()

        val ass = requireNotNull(
            exportStyledAssFromText(
                rawSubtitleText = srt,
                sourceName = "Film.ar.srt",
                style = style,
                title = "Film (2024)",
            ),
        )

        assertTrue("Title: Film (2024)" in ass)
        assertTrue("Noto Naskh Arabic" in ass)
        // 50% dimmed white stays opaque: alpha 00, channels ~7F/80
        assertTrue("&H00808080" in ass || "&H007F7F7F" in ass)
        // Bold flag -1
        assertTrue(",-1,0,0,0," in ass)
        // ASS timing 0:01:02.34 .. 0:01:05.78 and RTL Arabic cue
        assertTrue("Dialogue: 0,0:01:02.34,0:01:05.78,Default,,0,0,0,," in ass)
        assertTrue("مرحباً بالعالم" in ass)
        assertTrue("\u202B" in ass)
        // SDH cue stripped
        assertFalse("MUSIC PLAYING" in ass)
    }

    @Test fun boxBackgroundUsesBorderStyleThree() {
        val style = SubtitleStyleState(
            backgroundColor = Color.Black.copy(alpha = 0.6f),
            appearance = SubtitleAppearance(fontId = "custom-1234"),
        )
        val ass = buildStyledAssSubtitle(
            cues = listOf(SubtitleSyncCue(0L, 1500L, "<i>Hello</i>")),
            style = style,
            fontNameOverride = "Cairo",
        )
        assertTrue(",Cairo," in ass)
        assertTrue(",3,4,0,2," in ass)
        assertTrue("Dialogue: 0,0:00:00.00,0:00:01.50," in ass)
        assertTrue("{\\i1}Hello{\\i0}" in ass)
    }
}
