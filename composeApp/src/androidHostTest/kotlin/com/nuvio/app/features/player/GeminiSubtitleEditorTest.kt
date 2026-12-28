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

    @Test fun splitsBatchWhenGeminiHitsMaxTokens() = runBlocking {
        var calls = 0
        val result = editor.translate("fake-key", send = { request ->
            calls++
            val body = Buffer().also { requireNotNull(request.body).writeTo(it) }.readUtf8()
            val payloadText = Json.parseToJsonElement(body).jsonObject
                .getValue("contents").jsonArray.first().jsonObject
                .getValue("parts").jsonArray.first().jsonObject
                .getValue("text").jsonPrimitive.content
            val cues = Json.parseToJsonElement(payloadText).jsonObject
                .getValue("input").jsonObject
                .getValue("tracks").jsonArray.first().jsonObject
                .getValue("cues").jsonArray
            val firstId = cues.first().jsonArray.first().jsonPrimitive.int
            val lastId = cues.last().jsonArray.first().jsonPrimitive.int
            if (cues.size > 40) reply(firstId..lastId).replace("STOP", "MAX_TOKENS")
            else reply(firstId..lastId)
        }) {}
        assertEquals(4, calls)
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

    @Test fun preservesTinySafetyBlockedSliceAndSkipsThoughtParts() = runBlocking {
        var calls = 0
        val result = editor.translate("fake", send = {
            if (calls++ == 0) {
                buildJsonObject {
                    putJsonArray("candidates") {
                        addJsonObject {
                            put("finishReason", "STOP")
                            putJsonObject("content") {
                                putJsonArray("parts") {
                                    addJsonObject { put("thought", true); put("text", "thinking...") }
                                    addJsonObject {
                                        put("text", buildJsonArray {
                                            (0..79).forEach { id -> addJsonObject { put("id", id); put("text", "جملة $id") } }
                                        }.toString())
                                    }
                                }
                            }
                        }
                    }
                }.toString()
            } else {
                buildJsonObject {
                    putJsonArray("candidates") { addJsonObject { put("finishReason", "SAFETY") } }
                }.toString()
            }
        }) {}
        val parsed = PlayerSubtitleCueParser.parse(result, "test.srt")
        assertEquals(81, parsed.size)
        assertEquals("Line 80", parsed.last().text)
        assertTrue("EditorHttpException" in EditorHttpException(403, "PERMISSION_DENIED").let { it.message.orEmpty() }.let {
            assertEquals("Gemini HTTP 403: PERMISSION_DENIED", it); "EditorHttpException"
        })
    }

    @Test fun extractGlossaryMemoryMergesProperNounsAcrossEpisodes() = runBlocking {
        val srt = "1\n00:00:00,000 --> 00:00:01,500\nأهلاً مايكل، أهلاً في داندر ميفلين"
        val updated = extractGlossaryMemory(
            key = "fake-key",
            title = "The Office",
            existingTerms = "Michael -> ميشال",
            sourceLines = listOf("Hello Michael, welcome to Dunder Mifflin"),
            translatedSrt = srt,
            send = {
                buildJsonObject {
                    putJsonArray("candidates") {
                        addJsonObject {
                            put("finishReason", "STOP")
                            putJsonObject("content") {
                                putJsonArray("parts") {
                                    addJsonObject { put("thought", true); put("text", "extracting...") }
                                    addJsonObject {
                                        put(
                                            "text",
                                            buildJsonArray {
                                                addJsonObject { put("src", "Michael"); put("ar", "مايكل") }
                                                addJsonObject { put("src", "Dunder Mifflin"); put("ar", "داندر ميفلين") }
                                            }.toString(),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }.toString()
            },
        )
        assertTrue("Michael -> ميشال" in updated)
        assertFalse("Michael -> مايكل" in updated)
        assertTrue("Dunder Mifflin -> داندر ميفلين" in updated)
    }

    @Test fun releaseHintMatchingPrefersMatchingSourceAcrossEpisodes() {
        val tokens = extractReleaseHintTokens("Dark.S01E01.1080p.NF.WEB-DL.ar.srt")
        assertTrue("web" in tokens)
        val matching = com.nuvio.app.features.streams.StreamSubtitle(
            url = "file:///subs/Dark.S01E02.WEB-DL.en.srt",
            language = "en",
            name = "Dark.S01E02.WEB-DL.en.srt",
        )
        val mismatched = com.nuvio.app.features.streams.StreamSubtitle(
            url = "file:///subs/Dark.S01E02.HDTV.en.srt",
            language = "en",
            name = "Dark.S01E02.HDTV.en.srt",
        )
        assertTrue(matchesReleaseHint(matching, tokens))
        assertFalse(matchesReleaseHint(mismatched, tokens))
    }
}

class EditorArchiveTest {
    private val text = "1\n00:00:00,999 --> 00:00:02,245\nأهلًا"
    @Test fun checksArabicOrderAndTiming() {
        val name = "A.ar.srt"
        assertEquals(text, readEditorResults(text.byteInputStream(), name)[name])
        for (bad in listOf("no", text.replace("أهلًا","..."), text + "\n\n" + text, text.replace("1\n", "2\n"))) {
            assertFails { readEditorResults(bad.byteInputStream(), name) }
        }
        assertNotEquals(PlayerSubtitleCueParser.parse(text, name).clockId(),
            PlayerSubtitleCueParser.parse(text.replace("999","998"), name).clockId())
    }

    @Test fun zipMatchesByBasenameAndRejectsAmbiguity() {
        fun bundle(second: String): java.io.InputStream {
            val bytes = java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(bytes).use { zip ->
                for (name in listOf("season/A.srt", second)) {
                    zip.putNextEntry(java.util.zip.ZipEntry(name))
                    zip.write(text.encodeToByteArray())
                    zip.closeEntry()
                }
            }
            return bytes.toByteArray().inputStream()
        }
        assertEquals(2, readEditorResults(bundle("B.srt"), "A.zip").size)
        val osJunkZip = java.io.ByteArrayOutputStream().also { bytes ->
            java.util.zip.ZipOutputStream(bytes).use { zip ->
                for (name in listOf("A.srt", "__MACOSX/._A.srt", ".DS_Store", "B.srt")) {
                    zip.putNextEntry(java.util.zip.ZipEntry(name))
                    zip.write(text.encodeToByteArray())
                    zip.closeEntry()
                }
            }
        }.toByteArray().inputStream()
        assertEquals(2, readEditorResults(osJunkZip, "A.zip").size)
        assertFails { readEditorResults(bundle("A.srt"), "A.zip") }
        assertFails { readEditorResults(bundle("B.exe"), "A.zip") }
    }

    @Test fun readsMultiEpisodeTxtBundleAndBenignSrtTags() {
        val txtBundle = """
            === FILE: Show - S01E01.ar.srt ===
            1
            00:00:00,999 --> 00:00:02,245
            <i>أهلًا</i>
            سطر ثانٍ
            سطر ثالث
            === END FILE ===

            === FILE: Show - S01E02.ar.srt ===
            ```srt
            1
            00:00:00,999 --> 00:00:02,245
            مرحبًا
            ```
            === END FILE ===
        """.trimIndent()
        val parsed = readEditorResults(txtBundle.byteInputStream(), "season.txt")
        assertEquals(2, parsed.size)
        assertTrue("<i>أهلًا</i>" in parsed.getValue("Show - S01E01.ar.srt"))
        assertFalse("```" in parsed.getValue("Show - S01E02.ar.srt"))
    }
}
