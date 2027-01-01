package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals

class StreamAudioDelayTest {
    private fun hints(value: String): StreamBehaviorHints = StreamParser.parse(
        payload = """{"streams":[{"url":"https://a/1.m3u8","behaviorHints":{$value}}]}""",
        addonName = "Addon",
        addonId = "addon",
    ).single().behaviorHints

    @Test
    fun delayIsRoundedAndClampedAndBadValuesAreDropped() {
        assertEquals(1_250, hints(""""audioDelayMs":1250""").audioDelayMs)
        assertEquals(1_251, hints(""""audioDelayMs":1250.6""").audioDelayMs)
        assertEquals(-400, hints(""""audioDelayMs":-400.0""").audioDelayMs)
        assertEquals(60_000, hints(""""audioDelayMs":250000""").audioDelayMs)
        assertEquals(null, hints(""""audioDelayMs":"soon"""").audioDelayMs)
        assertEquals(null, hints(""""audioDelayMs":null""").audioDelayMs)
        assertEquals(null, hints(""""filename":"a.mkv"""").audioDelayMs)
    }

    @Test
    fun languageIsTrimmedAndBlankOrOversizedIsDropped() {
        assertEquals("es", hints(""""audioDelayLanguage":" es """").audioDelayLanguage)
        assertEquals(null, hints(""""audioDelayLanguage":" """").audioDelayLanguage)
        assertEquals(null, hints(""""audioDelayLanguage":"${"x".repeat(36)}"""").audioDelayLanguage)
        assertEquals(null, hints(""""audioDelayLanguage":{}""").audioDelayLanguage)
    }
}
