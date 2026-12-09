package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

class MpvVideoProcessingTest {
    @Test
    fun `video processing settings survive storage encoding`() {
        val settings = MpvVideoProcessingSettings(
            preset = MpvPostProcessingPreset.Cinematic,
            brightness = -4,
            contrast = 12,
            saturation = -16,
            gamma = 3,
            hue = 2,
            sharpness = 8,
            effectStrength = 75,
        )

        assertEquals(settings, MpvVideoProcessingSettings.decode(settings.encode()))
    }

    @Test
    fun `invalid stored values fall back safely and adjustments are clamped`() {
        assertEquals(
            MpvVideoProcessingSettings(
                brightness = 100,
                contrast = -100,
                effectStrength = 100,
            ),
            MpvVideoProcessingSettings.decode("unknown,120,-120,broken,,0,0,500"),
        )
    }

    @Test
    fun `preset selection initializes its adjustment values`() {
        assertEquals(
            MpvVideoProcessingSettings(
                preset = MpvPostProcessingPreset.Anime,
                contrast = 8,
                saturation = 10,
                gamma = 2,
                sharpness = 18,
            ),
            MpvPostProcessingPreset.Anime.settings(),
        )
    }

    @Test
    fun `mpv conf overrides parse assignments and boolean lines while ignoring comments`() {
        assertEquals(
            listOf(
                MpvConfOption("hwdec", "auto-safe"),
                MpvConfOption("profile", "gpu-hq"),
                MpvConfOption("fullscreen", "yes"),
                MpvConfOption("ytdl", "no"),
            ),
            parseMpvConfOverrides(
                """
                # config comment
                hwdec=auto-safe
                --profile "gpu-hq"
                fullscreen
                no-ytdl
                """.trimIndent(),
            ),
        )
    }
}
