package com.nuvio.app.features.player

import kotlin.test.*

class SubtitleEditorTest {
    private val cues = listOf(SubtitleSyncCue(999, 2245, "Hello"), SubtitleSyncCue(3600020, 3601021, "Bye"))
    private val track = EditorTrack("en", cues)
    private val editor = SubtitleEditor("Test S1 E4", listOf(track, track))
    private val answer = """[{"id":0,"text":"أهلًا"},{"id":1,"text":"وداعًا"}]"""

    @Test fun carriesReferenceMetadataIntoBothDestinations() {
        val job = SubtitleEditor("Film", listOf(track), "es", "nombre")
        for (payload in listOf(job.chat("Film.ar.srt"), job.batch(0..1, emptyList()))) {
            assertTrue("nombre" in payload)
            assertTrue("originalLanguage" in payload)
        }
        assertTrue("Film.ar.srt" in job.chat("Film.ar.srt"))
    }

    @Test fun timestampsAreOwnedByThePlayer() {
        val result = editor.render(editor.validated(0..1, answer))
        assertTrue("00:00:00,999 --> 00:00:02,245" in result)
        assertTrue("01:00:00,020 --> 01:00:01,021" in result)
        assertTrue("وداعًا" in result)
    }

    @Test fun rejectPartialReorderedOrInjectedContent() {
        for (bad in listOf("[]", answer.replace("0", "1"), answer.replace("1", "0"),
            answer.replace("أهلًا", "-->"), answer.replace("وداعًا", "<b>"), answer.replace("وداعًا", " "))) {
            assertFails { editor.validated(0..1, bad) }
        }
        assertFails { editor.render(listOf("أهلًا")) }
    }

    @Test fun deduplicateAndLimitContext() {
        assertEquals(1, Regex("Hello").findAll(editor.chat()).count())
        assertFalse("Bye" in editor.batch(0..0, emptyList()))
        assertTrue("أهلًا" in editor.batch(1..1, listOf("أهلًا")))
        assertEquals(listOf("وداعًا"), editor.validated(1..1, """[{"id":1,"text":"وداعًا"}]"""))
    }

    @Test fun sanitizeEditorCuesFixesBadDurationsAndSorts() {
        val raw = listOf(
            SubtitleSyncCue(5000, 4000, "Second"),
            SubtitleSyncCue(1000, 1000, "First"),
            SubtitleSyncCue(-10, 500, "Negative"),
            SubtitleSyncCue(2000, 3000, "   "),
        )
        val clean = sanitizeEditorCues(raw)
        assertEquals(2, clean.size)
        assertEquals("First", clean[0].text)
        assertEquals(1001L, clean[0].endTimeMs)
        assertEquals("Second", clean[1].text)
        assertEquals(5001L, clean[1].endTimeMs)
        assertTrue(validEditorCues(clean))
    }

    @Test fun seasonChatHeaderAndEpisodePayload() {
        val header = seasonChatHeader()
        assertTrue("=== FILE: <output> ===" in header)
        assertTrue("=== END FILE ===" in header)
        val payload = editor.episodeChatPayload("E01.ar.srt")
        assertTrue("\"output\":\"E01.ar.srt\"" in payload)
        assertTrue("\"input\":" in payload)
    }

    @Test fun allowsTinyNonArabicSliceWhileRenderRequiresArabic() {
        assertEquals(listOf("SFX"), editor.validated(0..0, """[{"id":0,"text":"SFX"}]"""))
        assertFails { editor.render(listOf("SFX", "Music")) }
    }

    @Test fun mergeGlossaryTermsDeduplicatesAndPreservesUserEntries() {
        val merged = mergeGlossaryTerms(
            existing = "Michael -> ميشال\nDunder Mifflin -> داندر ميفلين",
            discovered = "- Michael -> مايكل\n• Dwight -> دوايت\nPam -> بام",
        )
        assertTrue("Michael -> ميشال" in merged)
        assertFalse("Michael -> مايكل" in merged)
        assertTrue("Dwight -> دوايت" in merged)
        assertTrue("Pam -> بام" in merged)
        val capped = mergeGlossaryTerms("", "Alpha -> ألفا\nBeta -> بيتا", maxChars = 15)
        assertEquals("Alpha -> ألفا", capped)
    }

    @Test fun seasonChatHeaderIncludesBatchContextWhenMultiBatch() {
        val batchHeader = seasonChatHeader(batchNumber = 2, totalBatches = 4, batchRangeLabel = "S01E04–S01E06")
        assertTrue("2" in batchHeader && "4" in batchHeader)
        assertTrue("S01E04–S01E06" in batchHeader)
        assertTrue("=== FILE: <output> ===" in batchHeader)
        assertTrue("=== END FILE ===" in batchHeader)
    }
}

class EditorNamingTest {
    @Test fun safeWorkAndEpisodeNames() {
        assertEquals("Film (2021).ar.srt", editorName("Film (2021)", null, null, null))
        assertEquals("Dark - S01E04 - Double Lives.ar.srt", editorName("Dark", 1, 4, "Double Lives"))
        assertFalse('/' in editorName("../One", 2, 12, "A/B"))
    }
}
