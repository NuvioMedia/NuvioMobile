package com.nuvio.app.features.player

import kotlin.test.*

class SubtitleEditorTest {
    private val cues = listOf(SubtitleSyncCue(999, 2245, "Hello"), SubtitleSyncCue(3600020, 3601021, "Bye"))
    private val track = EditorTrack("en", cues)
    private val editor = SubtitleEditor("Test S1 E4", listOf(track, track))
    private val answer = """[{"id":0,"text":"أهلًا"},{"id":1,"text":"وداعًا"}]"""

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
}
