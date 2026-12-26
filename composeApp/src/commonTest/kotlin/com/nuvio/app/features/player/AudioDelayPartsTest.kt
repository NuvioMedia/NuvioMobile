package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AudioDelayPartsTest {
    private fun audio(language: String?) = AudioTrack(index = 0, id = "0", label = "", language = language)
    private fun subtitle(language: String?) = SubtitleTrack(index = 0, id = "0", label = "", language = language)

    @Test
    fun streamDelayAddsToTheDeviceDelayAndIsNeverSaved() {
        val parts = AudioDelayParts(deviceMs = 100).withStream(5_000, null)
        assertEquals(5_100, parts.totalMs)
        val tweaked = parts.withManualTotal(5_300)
        assertEquals(5_300, tweaked.totalMs)
        assertEquals(100, tweaked.deviceMs)
        assertNull(tweaked.persistableDeviceMs)
    }

    @Test
    fun changingStreamDropsTheTweakAndKeepsTheDeviceDelay() {
        val next = AudioDelayParts(deviceMs = 100).withStream(5_000, "it").withManualTotal(5_300).withStream(null, null)
        assertEquals(100, next.totalMs)
        assertEquals(100, next.persistableDeviceMs)
    }

    @Test
    fun totalIsClampedWithoutTouchingTheDeviceDelay() {
        val parts = AudioDelayParts(deviceMs = 1_000).withStream(60_000, null)
        assertEquals(AUDIO_DELAY_MAX_MS, parts.totalMs)
        assertEquals(1_000, parts.deviceMs)
    }

    @Test
    fun languageLimitsTheDelayToTheAddedAudio() {
        val parts = AudioDelayParts(deviceMs = 100).withStream(2_000, "it").withManualTotal(2_300)
        assertEquals(2_300, parts.withSelectedAudio(null).totalMs)
        assertEquals(2_300, parts.withSelectedAudio(audio("ita")).totalMs)
        val original = parts.withSelectedAudio(audio("eng"))
        assertEquals(100, original.totalMs)
        // A change on the original audio is a device one, and the stream tweak is back with its track.
        val changed = original.withManualTotal(150)
        assertEquals(150, changed.persistableDeviceMs)
        assertEquals(2_350, changed.withSelectedAudio(audio("it")).totalMs)
    }

    @Test
    fun onlyEmbeddedSubtitlesInTheStreamLanguageAreShifted() {
        val parts = AudioDelayParts(deviceMs = 100).withStream(2_000, "it")
        assertEquals(2_000, parts.subtitleOffsetMs(subtitle("ita")))
        assertEquals(0, parts.subtitleOffsetMs(subtitle("eng")))
        assertEquals(0, parts.subtitleOffsetMs(null))
        assertEquals(0, AudioDelayParts().withStream(2_000, null).subtitleOffsetMs(subtitle("ita")))
    }
}
