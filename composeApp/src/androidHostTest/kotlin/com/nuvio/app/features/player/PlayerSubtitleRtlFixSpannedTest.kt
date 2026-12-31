@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.player

import android.app.Application
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.compose.ui.text.font.FontStyle
import androidx.media3.common.text.Cue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayerSubtitleRtlFixSpannedTest {

    private companion object {
        const val RLE = '\u202B'
        const val RLM = '\u200F'
        const val PDF = '\u202C'

        fun wrapped(body: String): String = "$RLE$RLM$body$PDF"
    }

    @Test
    fun realSpannableStringBuilder_keepsBoldAndItalicSpansAcrossMultiLineAndPresentationForms() {
        val bold = StyleSpan(Typeface.BOLD)
        val italic = StyleSpan(Typeface.ITALIC)
        val input = SpannableStringBuilder().apply {
            val l0Start = length
            append("Hello")
            setSpan(bold, l0Start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append('\n')
            val l1Start = length
            append("- \uFE8D\uFEDF\uFEF4\uFEEE\uFEE1")
            setSpan(italic, l1Start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        val profile = PlayerSubtitleRtlFix.Profile(
            reorder = PlayerSubtitleRtlFix.ReorderMode.LOGICAL,
            normalizePresentationForms = true,
        )
        val fixed = PlayerSubtitleRtlFix.fixText(input, profile)

        assertTrue(fixed is Spanned)
        val spanned = fixed as Spanned
        assertEquals("Hello\n${wrapped("- اليوم")}", spanned.toString())

        val spans = spanned.getSpans(0, spanned.length, StyleSpan::class.java)
        assertEquals(2, spans.size)
        assertEquals(0, spanned.getSpanStart(bold))
        assertEquals(5, spanned.getSpanEnd(bold))
        assertEquals(8, spanned.getSpanStart(italic))
        assertEquals(15, spanned.getSpanEnd(italic))
        assertEquals("- اليوم", spanned.subSequence(8, 15).toString())
    }

    @Test
    fun subtitleCuePresenter_preservesItalicSpanAfterRtlWrapping() {
        val italic = StyleSpan(Typeface.ITALIC)
        val input = SpannableStringBuilder("- نحن نتحدث بالعربية").apply {
            setSpan(italic, 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val fixedCue = PlayerSubtitleRtlFix.fixCueText(Cue.Builder().setText(input).build())
        val presenter = SubtitleCuePresenter { SubtitleStyleState(appearance = SubtitleAppearance(shadowEnabled = true)) }

        presenter.present(listOf(fixedCue))

        val presented = presenter.cues.blocks.single().text
        assertEquals(wrapped("- نحن نتحدث بالعربية"), presented.text)
        val span = presented.spanStyles.single()
        assertEquals(FontStyle.Italic, span.item.fontStyle)
        assertEquals("- نحن نتحدث بالعربية", presented.text.substring(span.start, span.end))
    }
}
