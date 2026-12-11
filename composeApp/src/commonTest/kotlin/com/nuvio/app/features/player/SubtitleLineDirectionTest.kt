package com.nuvio.app.features.player

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** Independent review GEM-SUB-01: an Arabic line that starts with a Latin word still reads right to left. */
class SubtitleLineDirectionTest {
    @Test
    fun arabicLinesStartRightToLeftEvenAfterALatinWord() {
        assertEquals("‏Netflix تقدم.", withRightToLeftLineMarks("Netflix تقدم."))
        assertEquals("‏مرحبا.", withRightToLeftLineMarks("مرحبا."))
    }

    @Test
    fun otherLinesAndMarkedLinesAreLeftAlone() {
        assertEquals("Hello world.\n‏مرحبا.", withRightToLeftLineMarks("Hello world.\nمرحبا."))
        assertEquals("‫مرحبا.‬", withRightToLeftLineMarks("‫مرحبا.‬"))
        assertEquals("10:30", withRightToLeftLineMarks("10:30"))
    }

    @Test
    fun styledCuesGetTheSameMarksAndKeepTheirColoursOnTheSameWords() {
        val cue = buildAnnotatedString {
            append("Hello\n")
            withStyle(SpanStyle(color = Color.Yellow)) { append("مرحبا") }
            append(" world")
        }
        val marked = cue.markRightToLeftLines()
        assertEquals(withRightToLeftLineMarks(cue.text), marked.text)
        val span = marked.spanStyles.single()
        assertEquals("مرحبا", marked.text.substring(span.start, span.end))
        assertEquals(Color.Yellow, span.item.color)
    }

    @Test
    fun styledCuesWithoutRightToLeftLinesAreUnchanged() {
        val cue = AnnotatedString("Hello world")
        assertSame(cue, cue.markRightToLeftLines())
    }
}
