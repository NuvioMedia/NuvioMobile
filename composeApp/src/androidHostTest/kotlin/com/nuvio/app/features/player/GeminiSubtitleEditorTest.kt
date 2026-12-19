package com.nuvio.app.features.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okio.Buffer
import kotlin.test.*

class GeminiSubtitleEditorTest {
    private val editor = SubtitleEditor("Film", listOf(EditorTrack("en", List(81) {
        SubtitleSyncCue(it * 2000L, it * 2000L + 1500, "Line $it")
    })))

    private fun reply(range: IntRange) = buildJsonObject {
        putJsonArray("candidates") {
            addJsonObject {
                put("finishReason", "STOP")
                putJsonObject("content") {
                    putJsonArray("parts") {
                        addJsonObject {
                            put("text", buildJsonArray {
                                range.forEach { id -> addJsonObject { put("id", id); put("text", "جملة $id") } }
                            }.toString())
                        }
                    }
                }
            }
        }
    }.toString()

    @Test fun taskUsesPrivateHeaderAndKeepsGlobalCueIdsAcrossBatches() = runBlocking {
        val progress = mutableListOf<Int>()
        val result = editor.translate("fake-key", send = { request ->
            assertTrue(request.url.isHttps)
            assertEquals("generativelanguage.googleapis.com", request.url.host)
            assertEquals("fake-key", request.header("x-goog-api-key"))
            assertFalse("fake-key" in request.url.toString())
            val body = Buffer().also { requireNotNull(request.body).writeTo(it) }.readUtf8()
            assertFalse("fake-key" in body)
            if (progress.isEmpty()) {
                assertFalse("Line 80" in body)
                reply(0..79)
            } else {
                assertTrue("جملة 79" in body)
                assertTrue("Line 80" in body)
                reply(80..80)
            }
        }) { progress.add(it) }
        assertEquals(listOf(80, 81), progress)
        assertEquals(81, PlayerSubtitleCueParser.parse(result, "test.srt").size)
    }

    @Test fun cancelledOrTruncatedTasksNeverDeliverPartialFiles() {
        runBlocking {
            assertFailsWith<CancellationException> {
                editor.translate("fake", send = { reply(0..79) }) { throw CancellationException() }
            }
            assertFailsWith<IllegalArgumentException> {
                editor.translate("fake", send = { reply(0..79).replace("STOP", "MAX_TOKENS") }) {}
            }
        }
    }
}
