package com.nuvio.app.features.player

import android.text.Spanned
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class PlayerSubtitleRtlFixTest {

    private companion object {
        const val LRM = '\u200E'
        const val RLM = '\u200F'
        const val RLE = '\u202B'
        const val PDF = '\u202C'

        fun wrapped(body: String): String = "$RLE$RLM$body$PDF"
    }

    @After
    fun tearDown() {
        PlayerSubtitleRtlFix.spannedBuilderFactory = null
    }

    @Test
    fun logicalLines_areWrappedWithRleRlmPdf_neverLrm() {
        val arabic = PlayerSubtitleRtlFix.fixLine("- نحن نتحدث بالعربية")
        assertEquals(wrapped("- نحن نتحدث بالعربية"), arabic)
        assertFalse(arabic.contains(LRM))

        val hebrew = PlayerSubtitleRtlFix.fixLine("- אנחנו מדברים עברית")
        assertEquals(wrapped("- אנחנו מדברים עברית"), hebrew)
        assertFalse(hebrew.contains(LRM))

        val latinFirst = PlayerSubtitleRtlFix.fixLine("Netflix الأصلي")
        assertEquals(wrapped("Netflix الأصلي"), latinFirst)
        assertFalse(latinFirst.contains(LRM))
    }

    @Test
    fun fixLineAndFixText_areStrictlyIdempotent() {
        val firstLine = PlayerSubtitleRtlFix.fixLine("- שלום, מה שלומך?")
        val secondLine = PlayerSubtitleRtlFix.fixLine(firstLine)
        assertSame(firstLine, secondLine)

        val multi = "- שלום\r\nHello\r\n- מה קורה?\r"
        val firstText = PlayerSubtitleRtlFix.fixText(multi)
        assertEquals(
            "${wrapped("- שלום")}\r\nHello\r\n${wrapped("- מה קורה?")}\r",
            firstText
        )
        assertNull(PlayerSubtitleRtlFix.fixText(firstText!!))
    }

    @Test
    fun legacyRleWithoutRlm_isNormalizedOnceWithoutNesting() {
        val legacy = "${RLE}שלום$PDF"
        val fixed = PlayerSubtitleRtlFix.fixLine(legacy)
        assertEquals(wrapped("שלום"), fixed)
        assertSame(fixed, PlayerSubtitleRtlFix.fixLine(fixed))
    }

    @Test
    fun pureLtrText_isUnchanged() {
        val ltr = "Hello, world!\n- Second line."
        assertNull(PlayerSubtitleRtlFix.fixText(ltr))
        assertSame(ltr, PlayerSubtitleRtlFix.fixLine(ltr))
    }

    @Test
    fun bomUfeff_isNotTreatedAsRtlOrPresentationForm() {
        val withBom = "\uFEFFHello world"
        assertFalse(PlayerSubtitleRtlFix.containsStrongRtl(withBom))
        assertNull(PlayerSubtitleRtlFix.fixText(withBom))

        val profile = PlayerSubtitleRtlFix.analyzeLines(sequenceOf(
            "\uFEFFLine 1",
            "\uFEFFLine 2",
            "\uFEFFLine 3"
        ))
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.LOGICAL, profile.reorder)
        assertFalse(profile.normalizePresentationForms)
    }

    @Test
    fun arabicDigitsAndCommaOnly_areNotStrongRtl_andPunctuationOnlyIsNotSwapped() {
        assertFalse(PlayerSubtitleRtlFix.containsStrongRtl("١٢٣٤،"))
        assertFalse(PlayerSubtitleRtlFix.containsStrongRtl("۲۰۱۹"))

        val profile = PlayerSubtitleRtlFix.analyzeLines(sequenceOf("؟؟", "؟!", "؛؛", "مرحبا"))
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.LOGICAL, profile.reorder)
    }

    @Test
    fun persianUrduPashtoSorani_areRecognisedAsRtlLogical() {
        val lines = listOf(
            "فارسی: این یک آزمون است.",
            "اردو: یہ ایک امتحان ہے۔",
            "پښتو: دا يوه ازموينه ده.",
            "سۆرانی: ئەمە تاقیکردنەوەیە."
        )
        lines.forEach { assertTrue(PlayerSubtitleRtlFix.containsStrongRtl(it)) }
        val profile = PlayerSubtitleRtlFix.analyzeLines(lines.asSequence())
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.LOGICAL, profile.reorder)
    }

    @Test
    fun thaanaSyriacNkoAdlamRohingya_areRecognisedAsRtlLogical() {
        val lines = listOf(
            "ދިވެހި ބަހުގެ ޖުމްލަ",
            "ܠܫܢܐ ܣܘܪܝܝܐ",
            "ߒߞߏ ߞߊ߬ߙߊ߲߬",
            "𞤀𞤣𞤤𞤢𞤥",
            "\uD803\uDD00\uD803\uDD01" // Hanifi Rohingya U+10D00..U+10D01
        )
        lines.forEach { assertTrue(PlayerSubtitleRtlFix.containsStrongRtl(it)) }
        val profile = PlayerSubtitleRtlFix.analyzeLines(lines.asSequence())
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.LOGICAL, profile.reorder)
    }

    @Test
    fun logicalArabicAndHebrewDialogueTracks_areClassifiedLogical() {
        val arabicProfile = PlayerSubtitleRtlFix.analyzeLines(sequenceOf(
            "- نحن نتحدث بالعربية",
            "- مرحبا، كيف حالك؟",
            "- هذا فيلم من عام 2019.",
            "- اسم الشركة Netflix داخل السطر"
        ))
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.LOGICAL, arabicProfile.reorder)
        assertFalse(arabicProfile.reverseAsciiNumbers)

        val hebrewProfile = PlayerSubtitleRtlFix.analyzeLines(sequenceOf(
            "- אנחנו מדברים עברית",
            "- שלום, מה שלומך?",
            "- זה סרט משנת 2019.",
            "- שם החברה Netflix בתוך השורה"
        ))
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.LOGICAL, hebrewProfile.reorder)
    }

    @Test
    fun logicalTrack_doesNotRemoveSpacesBeforePunctuationOrReorder() {
        val profile = PlayerSubtitleRtlFix.Profile(reorder = PlayerSubtitleRtlFix.ReorderMode.LOGICAL)
        assertEquals(
            wrapped("שלום - מה קורה ?"),
            PlayerSubtitleRtlFix.fixLine("שלום - מה קורה ?", profile)
        )
        assertEquals(
            wrapped("Netflix שלום ."),
            PlayerSubtitleRtlFix.fixLine("Netflix שלום .", profile)
        )
    }

    @Test
    fun shortTrackWithTwoSwappedLines_isMixedBoundary_andLeavesCleanLinesAlone() {
        val profile = PlayerSubtitleRtlFix.analyzeLines(sequenceOf(
            ".שלום",
            "?מה שלומך",
            "- אנחנו מדברים עברית",
            "טקסט תקין אחד",
            "שורה תקינה שניה",
            "שורה תקינה שלישית",
            "שורה תקינה רביעית",
            "שורה תקינה חמישית",
            "שורה תקינה שישית",
            "שורה תקינה שביעית",
            "שורה תקינה שמינית"
        ))
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.MIXED_BOUNDARY, profile.reorder)

        assertEquals(wrapped("שלום."), PlayerSubtitleRtlFix.fixLine(".שלום", profile))
        assertEquals(
            wrapped("- אנחנו מדברים עברית"),
            PlayerSubtitleRtlFix.fixLine("- אנחנו מדברים עברית", profile)
        )
        assertEquals(
            wrapped("שלום - מה ?"),
            PlayerSubtitleRtlFix.fixLine("שלום - מה ?", profile)
        )
    }

    @Test
    fun heavilyBoundarySwappedTrack_isBoundarySwapped() {
        val profile = PlayerSubtitleRtlFix.analyzeLines(sequenceOf(
            ".שלום",
            "?מה קורה",
            "!תראה",
            ":אמרתי לך",
            ")בדיקה",
            "טקסט תקין"
        ))
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.BOUNDARY_SWAPPED, profile.reorder)
    }

    @Test
    fun boundarySwapped_preservesQuotesBracketsGershayimPhonesAndDialogueDashes() {
        val swapped = PlayerSubtitleRtlFix.Profile(
            reorder = PlayerSubtitleRtlFix.ReorderMode.BOUNDARY_SWAPPED,
            numbersMoved = true,
            dashesIntact = true,
            quotesIntact = false
        )

        assertEquals(wrapped("שלום."), PlayerSubtitleRtlFix.fixLine(".שלום", swapped))
        assertEquals(wrapped("מה קורה?"), PlayerSubtitleRtlFix.fixLine("?מה קורה", swapped))
        assertEquals(wrapped("שלום-2019"), PlayerSubtitleRtlFix.fixLine("2019-שלום", swapped))
        assertEquals(wrapped("2019 שלום"), PlayerSubtitleRtlFix.fixLine("שלום ${LRM}2019", swapped))

        assertEquals(wrapped("- שלום"), PlayerSubtitleRtlFix.fixLine("- שלום", swapped))
        assertEquals(wrapped("- שלום."), PlayerSubtitleRtlFix.fixLine("- .שלום", swapped))

        assertEquals(wrapped("\"שלום\""), PlayerSubtitleRtlFix.fixLine("\"שלום\"", swapped))
        assertEquals(wrapped("(שלום)"), PlayerSubtitleRtlFix.fixLine("(שלום)", swapped))
        assertEquals(wrapped("צה\"ל"), PlayerSubtitleRtlFix.fixLine("צה\"ל", swapped))
        assertEquals(wrapped("1-800-שלום"), PlayerSubtitleRtlFix.fixLine("1-800-שלום", swapped))

        assertEquals(wrapped("שלום)"), PlayerSubtitleRtlFix.fixLine("(שלום", swapped))
        assertEquals(wrapped("שלום."), PlayerSubtitleRtlFix.fixLine("שלום .", swapped))
    }

    @Test
    fun multiLineQuoteEdges_arePreservedWhenQuotesBalanced() {
        val profile = PlayerSubtitleRtlFix.Profile(
            reorder = PlayerSubtitleRtlFix.ReorderMode.MIXED_BOUNDARY,
            quotesIntact = true
        )
        assertEquals(wrapped("\"שורה ראשונה"), PlayerSubtitleRtlFix.fixLine("\"שורה ראשונה", profile))
        assertEquals(wrapped("שורה שניה\""), PlayerSubtitleRtlFix.fixLine("שורה שניה\"", profile))
    }

    @Test
    fun hebrewFinalLettersAtWordStart_detectsFullyVisual_andNormalHebrewDoesNot() {
        val visual = PlayerSubtitleRtlFix.analyzeLines(sequenceOf(
            "םולש", "ךלמ", "ןחבמ", "ףוס", "ץיק"
        ))
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.FULLY_VISUAL, visual.reorder)

        val normal = PlayerSubtitleRtlFix.analyzeLines(sequenceOf(
            "שלום", "מלך", "מבחן", "סוף", "קיץ"
        ))
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.LOGICAL, normal.reorder)
    }

    @Test
    fun fullyVisual_preservesLatinAndForwardNumbers_andDoesNotDoubleReverseReversedNumbers() {
        val forwardNumberProfile = PlayerSubtitleRtlFix.Profile(
            reorder = PlayerSubtitleRtlFix.ReorderMode.FULLY_VISUAL,
            reverseAsciiNumbers = false
        )
        assertEquals(
            wrapped("שלום עולם!"),
            PlayerSubtitleRtlFix.fixLine("!םלוע םולש", forwardNumberProfile)
        )
        assertEquals(
            wrapped("שם החברה Netflix בתוך השורה"),
            PlayerSubtitleRtlFix.fixLine("הרושה ךותב Netflix הרבחה םש", forwardNumberProfile)
        )
        assertEquals(
            wrapped("טוב The Matrix הסרט"),
            PlayerSubtitleRtlFix.fixLine("טרסה The Matrix בוט", forwardNumberProfile)
        )
        assertEquals(
            wrapped("הסרט יצא בשנת 2019"),
            PlayerSubtitleRtlFix.fixLine("2019 תנשב אצי טרסה", forwardNumberProfile)
        )
        assertEquals(
            wrapped("הסרט Netflix (2019) טוב"),
            PlayerSubtitleRtlFix.fixLine("בוט (2019) Netflix טרסה", forwardNumberProfile)
        )

        val reversedNumberTrack = listOf(
            "9102 תנשב אצי טרסה",
            "8102 תנשב היה עוריאה",
            "םולש",
            "ךלמ",
            "ןחבמ"
        )
        val analyzed = PlayerSubtitleRtlFix.analyzeLines(reversedNumberTrack.asSequence())
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.FULLY_VISUAL, analyzed.reorder)
        assertTrue(analyzed.reverseAsciiNumbers)
        assertEquals(
            wrapped("הסרט יצא בשנת 2019"),
            PlayerSubtitleRtlFix.fixLine("9102 תנשב אצי טרסה", analyzed)
        )
    }

    @Test
    fun reversedAsciiYears_areDetectedAndFixed_withoutTouchingArabicIndicDigits() {
        val reversedProfile = PlayerSubtitleRtlFix.analyzeLines(sequenceOf(
            "הסרט יצא בשנת 9102",
            "האירוע היה בשנת 8102",
            "המשך בשנת 0202",
            "טקסט אחר"
        ))
        assertTrue(reversedProfile.reverseAsciiNumbers)
        assertEquals(
            wrapped("הסרט יצא בשנת 2019"),
            PlayerSubtitleRtlFix.fixLine("הסרט יצא בשנת 9102", reversedProfile)
        )
        assertEquals(
            wrapped("فيلم عام ٢٠١٩"),
            PlayerSubtitleRtlFix.fixLine("فيلم عام ٢٠١٩", reversedProfile)
        )

        val normalProfile = PlayerSubtitleRtlFix.analyzeLines(sequenceOf(
            "הסרט יצא בשנת 2019",
            "האירוע היה בשנת 2018",
            "המשך בשנת 2020"
        ))
        assertFalse(normalProfile.reverseAsciiNumbers)
    }

    @Test
    fun arabicPresentationForms_areNormalizedToStandardArabic() {
        val lines = listOf(
            "\uFE8D\uFEDF\uFEF4\uFEEE\uFEE1",
            "\uFE8D\uFEAE\uFE98\uFE92\uFE8E\uFEAD"
        )
        val profile = PlayerSubtitleRtlFix.analyzeLines(lines.asSequence())
        assertTrue(profile.normalizePresentationForms)
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.LOGICAL, profile.reorder)

        val fixed = PlayerSubtitleRtlFix.fixLine(lines[0], profile)
        assertEquals(wrapped("اليوم"), fixed)
    }

    @Test
    fun presentationFormNormalization_preservesLineLengthSpansAndNonArabicChars() {
        PlayerSubtitleRtlFix.spannedBuilderFactory = { FakeSpannableBuilder() }
        val profile = PlayerSubtitleRtlFix.Profile(
            reorder = PlayerSubtitleRtlFix.ReorderMode.LOGICAL,
            normalizePresentationForms = true
        )

        val spanned = FakeSpannableBuilder().apply {
            appendWithSpan("\uFE8D\uFEDF\uFEF4\uFEEE\uFEE1", "ARABIC_BOLD")
            append(" \uFDFA ")
            appendWithSpan("ﬁle²", "LATIN_ITALIC")
        }

        val fixed = PlayerSubtitleRtlFix.fixText(spanned, profile) as? FakeSpannableBuilder
        assertNotNull(fixed)
        assertEquals(wrapped("اليوم \uFDFA ﬁle²"), fixed!!.toString())
        assertEquals(spanned.length + 3, fixed.length)
        assertEquals(2, fixed.getSpanStart("ARABIC_BOLD"))
        assertEquals(7, fixed.getSpanEnd("ARABIC_BOLD"))
        assertEquals("اليوم", fixed.subSequence(2, 7).toString())
        assertEquals(10, fixed.getSpanStart("LATIN_ITALIC"))
        assertEquals(14, fixed.getSpanEnd("LATIN_ITALIC"))
        assertEquals("ﬁle²", fixed.subSequence(10, 14).toString())
    }

    @Test
    fun fixTimedCues_preservesUnsetDuration() {
        val cue = Cue.Builder().setText("שלום").build()
        val input = listOf(CuesWithTiming(listOf(cue), 1_000_000L, C.TIME_UNSET))

        val output = PlayerSubtitleRtlFix.fixTimedCues(input)

        assertEquals(1_000_000L, output[0].startTimeUs)
        assertEquals(C.TIME_UNSET, output[0].durationUs)
        assertEquals(wrapped("שלום"), output[0].cues[0].text.toString())
    }

    @Test
    fun fixTimedCues_isStableWhenAppliedTwice() {
        val cue = Cue.Builder().setText("- שלום").build()
        val input = listOf(CuesWithTiming(listOf(cue), 0L, 2_000_000L))

        val once = PlayerSubtitleRtlFix.fixTimedCues(input)
        val twice = PlayerSubtitleRtlFix.fixTimedCues(once)

        assertEquals(wrapped("- שלום"), once[0].cues[0].text.toString())
        assertEquals(once[0].cues[0].text.toString(), twice[0].cues[0].text.toString())
        assertSame(once, twice)
    }

    @Test
    fun fixTimedCues_returnsSameInstanceForPureLtrTrack() {
        val cue1 = Cue.Builder().setText("Hello world").build()
        val cue2 = Cue.Builder().setText("Türkçe altyazı satırı").build()
        val input = listOf(
            CuesWithTiming(listOf(cue1), 0L, 2_000_000L),
            CuesWithTiming(listOf(cue2), 2_000_000L, 2_000_000L)
        )

        val output = PlayerSubtitleRtlFix.fixTimedCues(input)

        assertSame(input, output)
    }

    private data class RegressionCase(
        val input: String,
        val expected: String,
        val numbersMoved: Boolean = false,
        val numbersReversed: Boolean = false,
        val dialogueDashesIntact: Boolean = false,
        val quoteEdgesIntact: Boolean = false
    )

    private fun unwrapRtl(s: String): String {
        val hasCr = s.endsWith("\r")
        val body = if (hasCr) s.dropLast(1) else s
        val inner = if (body.startsWith("$RLE$RLM") && body.endsWith("$PDF")) {
            body.substring(2, body.length - 1)
        } else {
            body
        }
        return if (hasCr) "$inner\r" else inner
    }

    @Test
    fun boundarySwapped_handVerifiedRegressionCorpus() {
        val cases = listOf(
            // Leading punctuation
            RegressionCase(".שלום", "שלום."),
            RegressionCase("?מה שלומך", "מה שלומך?"),
            RegressionCase("...ואז הלכנו", "ואז הלכנו..."),
            RegressionCase("- שלום", "- שלום"), // Dialogue dash stays intact
            RegressionCase(".שלום\r", "שלום.\r"),
            RegressionCase(".הגענו אל ביה\"ס בזמן", "הגענו אל ביה\"ס בזמן."),

            // Dashes
            RegressionCase("- דנה לוי -", "- דנה לוי -"),
            RegressionCase("- הפתיחה ב-2008-", "- הפתיחה ב-2008-"),
            RegressionCase("... -זה לא סוף העולם -", "- זה לא סוף העולם...-"),
            RegressionCase("- ...זה לא סוף העולם -", "- זה לא סוף העולם...-"),
            RegressionCase("- 'השוק הגדול -", "- השוק הגדול'-"),
            RegressionCase("- 'שלום' -", "- 'שלום' -"),

            // LRM + number
            RegressionCase("מטרים \u200E70", "70 מטרים"),
            RegressionCase("מטר. תודה \u200E50", "50 מטר. תודה"),
            RegressionCase("מספר הרכב \u200E12-345-67", "12-345-67 מספר הרכב"),
            RegressionCase("בשנים \u200E1990-2000", "1990-2000 בשנים"),
            RegressionCase("בדקו את הדוחות, חדרים 1 ו-2", "בדקו את הדוחות, חדרים 1 ו-2"),
            RegressionCase("גובה 1,000. תודה", "גובה 1,000. תודה"),

            // Quotes & quote pairs
            RegressionCase("\"שלום\"", "\"שלום\""),
            RegressionCase("זה היה יום טוב\"", "\"זה היה יום טוב"),
            RegressionCase("\"אל הבית דרך הגן", "אל הבית דרך הגן\""),
            RegressionCase(":חברת שמש\" מציגים\"", "\"חברת שמש\" מציגים:"),
            RegressionCase(".\"הנסיך הקטן והדרקון\"", "\"הנסיך הקטן והדרקון\"."),
            RegressionCase("\"בעונה הקרובה של \"הסדרה", "בעונה הקרובה של \"הסדרה\""),
            RegressionCase(",\"ל\"שיר הנושא", "ל\"שיר הנושא\","),
            RegressionCase("\"?מה זה\"", "\"מה זה?\""),
            RegressionCase("\"!תודה רבה\"", "\"תודה רבה!\""),
            RegressionCase("\"?מה זה\"-", "-\"מה זה?\""),

            // Brackets
            RegressionCase("(מה שלומך? (בספרדית", "מה שלומך? (בספרדית)"),
            RegressionCase("(א ב. (ג ד", "א ב. (ג ד)"),
            RegressionCase("(שלום", "שלום)"),
            RegressionCase(".(כן, אולי משהו (הכלאה בין א לב", "כן, אולי משהו (הכלאה בין א לב)."),
            RegressionCase("(באנגלית, גם: שלום)", "(באנגלית, גם: שלום)"),
            RegressionCase(".(אוז - טקסט)", "(אוז - טקסט)."),

            // Apostrophe & geresh
            RegressionCase("!'אאוץ", "אאוץ'!"),
            RegressionCase("'אאוץ", "אאוץ'"),
            RegressionCase("'שלום'", "'שלום'"),
            RegressionCase("ג'ו אמר שלום", "ג'ו אמר שלום"),

            // Latin segments & decoration frames
            RegressionCase("John - תורגם על ידי", "תורגם על ידי - John"),
            RegressionCase("example.com - בלעדי לאתר", "בלעדי לאתר - example.com"),
            RegressionCase("[Site](https://example.com) - בלעדי לאתר", "בלעדי לאתר - [Site](https://example.com)"),
            RegressionCase("Jane תרגום ועריכה על ידי", "תרגום ועריכה על ידי Jane"),
            RegressionCase("!Fox צוות", "צוות Fox!"),
            RegressionCase("\u200FJohn - שלום\u200F", "שלום - John"),
            RegressionCase("--==< John צוות >==--", "--==< צוות John >==--"),
            RegressionCase("- John צוות -", "- צוות John -"),
            RegressionCase("--  תרגום וסנכרון  --", "--  תרגום וסנכרון  --"),
            RegressionCase("--==< צוות >==--", "--==< צוות >==--"),
            RegressionCase("שלום - Hello", "שלום - Hello"),
            RegressionCase("Hello - there", "Hello - there"),
            RegressionCase("iMri & thebarak", "iMri & thebarak"),
            RegressionCase("12 ביוני", "12 ביוני"),
            RegressionCase("abc123 :תיקון חלקי", "abc123 :תיקון חלקי"),

            // Mixed runs
            RegressionCase("- :גאים להציג Alpha צוות -", "- צוות Alpha גאים להציג: -"),
            RegressionCase("ג ד Fox א ב", "א ב Fox ג ד"),
            RegressionCase("א Fox ב Bar ג", "ג Bar ב Fox א"),
            RegressionCase("\u200F- :גאים להציג Alpha צוות -\u200F", "- צוות Alpha גאים להציג: -"),
            RegressionCase("שלום Hello", "שלום Hello"),

            // Lines wrapped in legacy RLM marks
            RegressionCase("\u200F:חברת שמש\" מציגים\"\u200F", "\"חברת שמש\" מציגים:"),
            RegressionCase("\u200F.\"הנסיך הקטן והדרקון\"\u200F", "\"הנסיך הקטן והדרקון\"."),
            RegressionCase("\u200F.שלום עולם\u200F", "שלום עולם."),
            RegressionCase("\u200Fמטרים \u200E70\u200F\r", "70 מטרים\r"),
            RegressionCase("\u200Fשלום עולם\u200F", "שלום עולם"),

            // Spacing
            RegressionCase("! אמא", "אמא!"),
            RegressionCase("?! מה זה", "מה זה?!"),
            RegressionCase("... מה קרה", "מה קרה..."),
            RegressionCase("שלום , עולם", "שלום, עולם"),
            RegressionCase("שלום עולם !", "שלום עולם!"),
            RegressionCase("שלום, עולם. מה קורה?", "שלום, עולם. מה קורה?"),
            RegressionCase("גובה 3 .5 מטר", "גובה 3 .5 מטר"),

            // Leading runs & double dash
            RegressionCase("?12-בית ספר", "בית ספר-12?", numbersMoved = true),
            RegressionCase(".45-זה טוב", "זה טוב-45.", numbersMoved = true),
            RegressionCase("?1990-2000 בערך", "בערך 1990-2000?", numbersMoved = true),
            RegressionCase("- \u200F- 21 במאי, 2019", "- 21 במאי, 2019 -"),
            RegressionCase("-- שלום עולם --", "-- שלום עולם --"),
            RegressionCase("- 2020 ,יום ראשון -", "- יום ראשון, 2020 -", numbersMoved = true),
            RegressionCase("- 10:30 בשעה -", "- בשעה 10:30 -", numbersMoved = true),
            RegressionCase("- 21 במאי, 2019 -", "- 21 במאי, 2019 -", numbersMoved = true),
            RegressionCase("- 1-800-שירות -", "- 1-800-שירות -", numbersMoved = true),

            // Reversed ASCII numbers
            RegressionCase("הבית נבנה ב-0691", "הבית נבנה ב-1960", numbersReversed = true),
            RegressionCase("הבית נבנה ב-0691", "הבית נבנה ב-0691"),
            RegressionCase("- 12 במאי, 9102 -", "- 21 במאי, 2019 -", numbersReversed = true),
            RegressionCase(".התחילו כבר ב-3591", "התחילו כבר ב-1953.", numbersReversed = true),
            RegressionCase(".ביצענו כבר 271 בדיקות", "ביצענו כבר 172 בדיקות.", numbersReversed = true),
            RegressionCase("יש 5 ו-33 ו-121", "יש 5 ו-33 ו-121", numbersReversed = true),
            RegressionCase(".במחוז רשומים 213, 12 רכבים", "במחוז רשומים 21,312 רכבים.", numbersReversed = true),
            RegressionCase("- בשעה 31 :22 -", "- בשעה 22:13 -", numbersReversed = true),

            // Arabic (including intact Arabic-Indic numbers moved without reversing digits)
            RegressionCase(".مرحبا بالعالم", "مرحبا بالعالم."),
            RegressionCase("؟كيف حالك", "كيف حالك؟"),
            RegressionCase("،مرحبا بكم", "مرحبا بكم،"),
            RegressionCase("- مرحبا -", "- مرحبا -"),
            RegressionCase("\"مرحبا بك", "مرحبا بك\""),
            RegressionCase("مرحبا \u200E٧٠", "٧٠ مرحبا"),
            RegressionCase(".٣٫٥-كان", "كان-٣٫٥.", numbersMoved = true),

            // Partially corrupted tracks
            RegressionCase("- אל תקנה לה כלום.", "- אל תקנה לה כלום.", dialogueDashesIntact = true),
            RegressionCase("- ...ואז הלכנו", "- ...ואז הלכנו", dialogueDashesIntact = true),
            RegressionCase("\u200F- אל תקנה לה כלום.\u200F", "- אל תקנה לה כלום.", dialogueDashesIntact = true),
            RegressionCase("\u200F  - אל תקנה לה כלום.\u200F", "  - אל תקנה לה כלום.", dialogueDashesIntact = true),
            RegressionCase(".תניח לזה -", "- תניח לזה.", dialogueDashesIntact = true),
            RegressionCase(".שלום", "שלום.", dialogueDashesIntact = true),
            RegressionCase("\"אה, לא, אנחנו מאוהבים.", "\"אה, לא, אנחנו מאוהבים.", dialogueDashesIntact = true, quoteEdgesIntact = true),
            RegressionCase("היא בסדר גמור.\"", "היא בסדר גמור.\"", dialogueDashesIntact = true, quoteEdgesIntact = true),
            RegressionCase("\u200F\"אה, לא, אנחנו מאוהבים.\u200F", "\"אה, לא, אנחנו מאוהבים.", dialogueDashesIntact = true, quoteEdgesIntact = true),
            RegressionCase("היא בסדר גמור.\"", "\"היא בסדר גמור.", dialogueDashesIntact = true),
            RegressionCase("\".הברורה של הלילה", "הברורה של הלילה\".", dialogueDashesIntact = true),
            RegressionCase("\"!כן, זה עובד\"", "\"כן, זה עובד!\"", dialogueDashesIntact = true),

            // Non-RTL
            RegressionCase(".Hello there", ".Hello there"),
            RegressionCase("- Hello there", "- Hello there"),
            RegressionCase("...and then", "...and then")
        )

        for ((idx, c) in cases.withIndex()) {
            val profile = PlayerSubtitleRtlFix.Profile(
                reorder = PlayerSubtitleRtlFix.ReorderMode.BOUNDARY_SWAPPED,
                numbersMoved = c.numbersMoved,
                reverseAsciiNumbers = c.numbersReversed,
                dashesIntact = c.dialogueDashesIntact,
                quotesIntact = c.quoteEdgesIntact
            )
            val actual = unwrapRtl(PlayerSubtitleRtlFix.fixLine(c.input, profile).toString())
            assertEquals("Case #$idx failed for input=[${c.input}]", c.expected, actual)
        }
    }

    @Test
    fun arabicTrackWithoutPeriods_repairsQuotesDialogueDashesAndParentheses() {
        val padding = (1..80).map { "لقد تسببت بمقتل رجل وهناك عواقب لذلك" }
        val track = listOf(
            "(أليسون) (أليسون)",
            "مطار \"بالم سبرينغز\" الدولي",
            "\"روّاد الرحلة 233 من \"ساكرمانتو",
            "بإمكانكم إستلام حقائبكم عن المخرج 2",
            "\"روّاد الرحلة 233 من \"ساكرمانتو",
            "آسفه",
            "هل قمتِ بإيداع حقائبكِ؟ هل أنتِ بعطلة؟ -",
            "كلاّ يا سيدتي، لن أكررها مرّة أخرى -",
            "حين تصل أمتعتكِ، إختاري شقة الإيجار التالية وتوجهي مباشرة لمأمور القسم",
            "هل هي مثيرة كفاية بالنسبة لكم؟ -",
            "من منكم أيها الحمقى الذي قام بإخباره؟ -",
            "لقد كان ذلك أنت يا (تشو)، أليس كذلك؟ -",
            "أجل كان هو -",
            "(بالطبع إتصل بي، إنّه (ردِ جون",
            "لا يمكنكِ أبعادي عن هذه القضيّة",
            "لماذا تفعلين ذلك؟"
        ) + padding

        val profile = PlayerSubtitleRtlFix.analyzeLines(track.asSequence())
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.MIXED_BOUNDARY, profile.reorder)
        assertFalse(profile.dashesIntact)

        assertEquals(
            wrapped("روّاد الرحلة 233 من \"ساكرمانتو\""),
            PlayerSubtitleRtlFix.fixLine("\"روّاد الرحلة 233 من \"ساكرمانتو", profile)
        )
        assertEquals(
            wrapped("- هل قمتِ بإيداع حقائبكِ؟ هل أنتِ بعطلة؟"),
            PlayerSubtitleRtlFix.fixLine("هل قمتِ بإيداع حقائبكِ؟ هل أنتِ بعطلة؟ -", profile)
        )
        assertEquals(
            wrapped("- كلاّ يا سيدتي، لن أكررها مرّة أخرى"),
            PlayerSubtitleRtlFix.fixLine("كلاّ يا سيدتي، لن أكررها مرّة أخرى -", profile)
        )
        assertEquals(
            wrapped("- لقد كان ذلك أنت يا (تشو)، أليس كذلك؟"),
            PlayerSubtitleRtlFix.fixLine("لقد كان ذلك أنت يا (تشو)، أليس كذلك؟ -", profile)
        )
        assertEquals(
            wrapped("- أجل كان هو"),
            PlayerSubtitleRtlFix.fixLine("أجل كان هو -", profile)
        )
        assertEquals(
            wrapped("بالطبع إتصل بي، إنّه (ردِ جون)"),
            PlayerSubtitleRtlFix.fixLine("(بالطبع إتصل بي، إنّه (ردِ جون", profile)
        )
        assertEquals(
            wrapped("- أيتها العميلة (ليزبن)"),
            PlayerSubtitleRtlFix.fixLine("(أيتها العميلة (ليزبن -", profile)
        )
        assertEquals(
            wrapped("(جون)؟"),
            PlayerSubtitleRtlFix.fixLine("جون)؟)", profile)
        )
        assertEquals(
            wrapped("(تاغ) و(أليسون)؟"),
            PlayerSubtitleRtlFix.fixLine("تاغ) و(أليسون)؟)", profile)
        )
        assertEquals(
            wrapped("- هيّا، هيّا، هذا كافٍ"),
            PlayerSubtitleRtlFix.fixLine(" هيّا، هيّا، هذا كافٍ -", profile)
        )

        assertEquals(
            wrapped("(أليسون) (أليسون)"),
            PlayerSubtitleRtlFix.fixLine("(أليسون) (أليسون)", profile)
        )
        assertEquals(
            wrapped("مطار \"بالم سبرينغز\" الدولي"),
            PlayerSubtitleRtlFix.fixLine("مطار \"بالم سبرينغز\" الدولي", profile)
        )
        assertEquals(
            wrapped("لماذا تفعلين ذلك؟"),
            PlayerSubtitleRtlFix.fixLine("لماذا تفعلين ذلك؟", profile)
        )
    }

    @Test
    fun arabicReversedPairedBracketsAndGuillemets_areDetectedAndRepaired_whileLogicalStaysUntouched() {
        val visualTrack = listOf(
            ")موسيقى(",
            "]صوت خطوات[",
            "»هذا رائع«",
            ".)مرحبا(",
            ")مرحبا( -",
            "[موسيقى",
            "سطر عادي"
        )
        val profile = PlayerSubtitleRtlFix.analyzeLines(visualTrack.asSequence())
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.BOUNDARY_SWAPPED, profile.reorder)

        assertEquals(wrapped("(موسيقى)"), PlayerSubtitleRtlFix.fixLine(")موسيقى(", profile))
        assertEquals(wrapped("[صوت خطوات]"), PlayerSubtitleRtlFix.fixLine("]صوت خطوات[", profile))
        assertEquals(wrapped("«هذا رائع»"), PlayerSubtitleRtlFix.fixLine("»هذا رائع«", profile))
        assertEquals(wrapped("(مرحبا)."), PlayerSubtitleRtlFix.fixLine(".)مرحبا(", profile))
        assertEquals(wrapped("- (مرحبا)"), PlayerSubtitleRtlFix.fixLine(")مرحبا( -", profile))
        assertEquals(wrapped("موسيقى]"), PlayerSubtitleRtlFix.fixLine("[موسيقى", profile))

        val logicalTrack = listOf(
            "(موسيقى)",
            "[صوت خطوات]",
            "«هذا رائع»",
            "- مرحبا",
            "انتظر--"
        )
        val logicalProfile = PlayerSubtitleRtlFix.analyzeLines(logicalTrack.asSequence())
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.LOGICAL, logicalProfile.reorder)
        for (line in logicalTrack) {
            assertEquals(wrapped(line), PlayerSubtitleRtlFix.fixLine(line, logicalProfile))
        }
    }

    @Test
    fun arabicQuotedAndTrailingDashDisplacedBrackets_areRepaired_withoutBreakingBalancedQuotes() {
        val padding = (1..60).map { "لقد تسببت بمقتل رجل وهناك عواقب لذلك" }
        val track = listOf(
            "\"أحثك على التحدث\" -",
            "\"(اسمي (مويرا\" -",
            "\"(يُعتبر مهندس اقتصاد (غيلياد\"",
            "\"إميلي)؟)\"",
            "\"تشارلي 472) جاهز)\"",
            "\"...أريد أن أقتل\"",
            "كيه)، ها هو، أيمكنك التوقيع من فضلك؟) -",
            "جاكسون)؟ حسناً) -",
            "\"!أمي\"",
            "\"أجب يا (إيكو 980)، أجب\"",
            "\"عُلم، (برافو 125)، نحن قادمون\" -",
            "...(هانا) -",
            "!(جون) -",
            "!(يا إلهي يا (جون",
            "(كلفوا (هانسن) بقضية اختطاف (نيكول",
            "ووترفورد)، (ووترفورد) أيها الحثالة القذر)"
        ) + padding

        val profile = PlayerSubtitleRtlFix.analyzeLines(track.asSequence())
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.MIXED_BOUNDARY, profile.reorder)
        assertFalse(profile.dashesIntact)

        assertEquals(wrapped("- \"أحثك على التحدث\""), PlayerSubtitleRtlFix.fixLine("\"أحثك على التحدث\" -", profile))
        assertEquals(wrapped("- \"اسمي (مويرا)\""), PlayerSubtitleRtlFix.fixLine("\"(اسمي (مويرا\" -", profile))
        assertEquals(wrapped("- \"اسمي (مويرا)\""), PlayerSubtitleRtlFix.fixLine("- \"(اسمي (مويرا\"", profile))
        assertEquals(
            wrapped("\"يُعتبر مهندس اقتصاد (غيلياد)\""),
            PlayerSubtitleRtlFix.fixLine("\"(يُعتبر مهندس اقتصاد (غيلياد\"", profile)
        )
        assertEquals(wrapped("\"(إميلي)؟\""), PlayerSubtitleRtlFix.fixLine("\"إميلي)؟)\"", profile))
        assertEquals(wrapped("- \"(إميلي)؟\""), PlayerSubtitleRtlFix.fixLine("\"إميلي)؟)\" -", profile))
        assertEquals(wrapped("\"(تشارلي 472) جاهز\""), PlayerSubtitleRtlFix.fixLine("\"تشارلي 472) جاهز)\"", profile))
        assertEquals(wrapped("\"أريد أن أقتل...\""), PlayerSubtitleRtlFix.fixLine("\"...أريد أن أقتل\"", profile))
        assertEquals(
            wrapped("- (كيه)، ها هو، أيمكنك التوقيع من فضلك؟"),
            PlayerSubtitleRtlFix.fixLine("كيه)، ها هو، أيمكنك التوقيع من فضلك؟) -", profile)
        )
        assertEquals(wrapped("- (جاكسون)؟ حسناً"), PlayerSubtitleRtlFix.fixLine("جاكسون)؟ حسناً) -", profile))
        assertEquals(wrapped("\"أمي!\""), PlayerSubtitleRtlFix.fixLine("\"!أمي\"", profile))
        assertEquals(wrapped("\"أجب يا (إيكو 980)، أجب\""), PlayerSubtitleRtlFix.fixLine("\"أجب يا (إيكو 980)، أجب\"", profile))
        assertEquals(
            wrapped("- \"عُلم، (برافو 125)، نحن قادمون\""),
            PlayerSubtitleRtlFix.fixLine("\"عُلم، (برافو 125)، نحن قادمون\" -", profile)
        )
        assertEquals(wrapped("- (هانا)..."), PlayerSubtitleRtlFix.fixLine("...(هانا) -", profile))
        assertEquals(wrapped("- (جون)!"), PlayerSubtitleRtlFix.fixLine("!(جون) -", profile))
        assertEquals(wrapped("يا إلهي يا (جون)!"), PlayerSubtitleRtlFix.fixLine("!(يا إلهي يا (جون", profile))
        assertEquals(
            wrapped("كلفوا (هانسن) بقضية اختطاف (نيكول)"),
            PlayerSubtitleRtlFix.fixLine("(كلفوا (هانسن) بقضية اختطاف (نيكول", profile)
        )
        assertEquals(
            wrapped("(ووترفورد)، (ووترفورد) أيها الحثالة القذر"),
            PlayerSubtitleRtlFix.fixLine("ووترفورد)، (ووترفورد) أيها الحثالة القذر)", profile)
        )

        val sparseQuotedTrack = listOf(
            "\"(اسمي (مويرا\"",
            "\"إميلي)؟)\"",
            "\"...أريد أن أقتل\""
        ) + padding.take(40)
        val sparseProfile = PlayerSubtitleRtlFix.analyzeLines(sparseQuotedTrack.asSequence())
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.MIXED_BOUNDARY, sparseProfile.reorder)
        assertEquals(wrapped("\"اسمي (مويرا)\""), PlayerSubtitleRtlFix.fixLine("\"(اسمي (مويرا\"", sparseProfile))
        assertEquals(wrapped("\"(إميلي)؟\""), PlayerSubtitleRtlFix.fixLine("\"إميلي)؟)\"", sparseProfile))
        assertEquals(wrapped("\"أريد أن أقتل...\""), PlayerSubtitleRtlFix.fixLine("\"...أريد أن أقتل\"", sparseProfile))
    }

    @Test
    fun arabicDisplacedGuillemets_areDetectedAndRepaired_withoutBreakingBalancedOrMultilineQuotes() {
        val guillemetOnlyTrack = listOf(
            "ديان»، خطرت لي مجدداً تلك الفكرة»",
            "«ماذا حدث حقاً بين «مارلين مونرو",
            "«العميل الخاص «دايل كوبر",
            "شيلي»، «نورما» جاءت»",
            "وعائلة «كيندي»؟",
            "سطر عادي"
        )
        val visualProfile = PlayerSubtitleRtlFix.analyzeLines(guillemetOnlyTrack.asSequence())
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.BOUNDARY_SWAPPED, visualProfile.reorder)

        assertEquals(
            wrapped("«ديان»، خطرت لي مجدداً تلك الفكرة"),
            PlayerSubtitleRtlFix.fixLine("ديان»، خطرت لي مجدداً تلك الفكرة»", visualProfile)
        )
        assertEquals(
            wrapped("ماذا حدث حقاً بين «مارلين مونرو»"),
            PlayerSubtitleRtlFix.fixLine("«ماذا حدث حقاً بين «مارلين مونرو", visualProfile)
        )
        assertEquals(
            wrapped("العميل الخاص «دايل كوبر»"),
            PlayerSubtitleRtlFix.fixLine("«العميل الخاص «دايل كوبر", visualProfile)
        )
        assertEquals(
            wrapped("«شيلي»، «نورما» جاءت"),
            PlayerSubtitleRtlFix.fixLine("شيلي»، «نورما» جاءت»", visualProfile)
        )
        assertEquals(
            wrapped("سيد «كوبر»، أنت لم تعرف «لورا بالمر»"),
            PlayerSubtitleRtlFix.fixLine("«سيد «كوبر»، أنت لم تعرف «لورا بالمر", visualProfile)
        )
        assertEquals(
            wrapped("طاب صباحك «بيت»،"),
            PlayerSubtitleRtlFix.fixLine("،«طاب صباحك «بيت", visualProfile)
        )
        assertEquals(
            wrapped("يا إلهي! «لورا»!"),
            PlayerSubtitleRtlFix.fixLine("!«يا إلهي! «لورا", visualProfile)
        )
        assertEquals(
            wrapped("عن نشاطات «لورا»..."),
            PlayerSubtitleRtlFix.fixLine("...«عن نشاطات «لورا", visualProfile)
        )
        assertEquals(
            wrapped("\"مركز شرطة «توين بيكس»\""),
            PlayerSubtitleRtlFix.fixLine("\"«مركز شرطة «توين بيكس\"", visualProfile)
        )
        assertEquals(
            wrapped("«مرحباً»،"),
            PlayerSubtitleRtlFix.fixLine("،«مرحباً»", visualProfile)
        )
        assertEquals(
            wrapped("وعائلة «كيندي»؟"),
            PlayerSubtitleRtlFix.fixLine("وعائلة «كيندي»؟", visualProfile)
        )

        val dashedProfile = visualProfile.copy(dashesIntact = false)
        assertEquals(
            wrapped("- هذا العميل الخاص «دايل كوبر»"),
            PlayerSubtitleRtlFix.fixLine("«هذا العميل الخاص «دايل كوبر -", dashedProfile)
        )
        assertEquals(
            wrapped("- «أندي»، الصور"),
            PlayerSubtitleRtlFix.fixLine("أندي»، الصور» -", dashedProfile)
        )
        assertEquals(
            wrapped("- «بين»، يا له من كابوس!"),
            PlayerSubtitleRtlFix.fixLine("!بين»، يا له من كابوس» -", dashedProfile)
        )

        val numberedProfile = visualProfile.copy(numbersMoved = true)
        assertEquals(
            wrapped("أمر» 12"),
            PlayerSubtitleRtlFix.fixLine("12 «أمر", numberedProfile)
        )
        assertEquals(
            wrapped("«كلمة» 12"),
            PlayerSubtitleRtlFix.fixLine("12 «كلمة»", numberedProfile)
        )
        assertEquals(
            wrapped("«أمر» و«ثان» 12"),
            PlayerSubtitleRtlFix.fixLine("12 «أمر» و«ثان»", numberedProfile)
        )
        assertEquals(
            wrapped("أمر «ثان»» 12"),
            PlayerSubtitleRtlFix.fixLine("12 «أمر «ثان»", numberedProfile)
        )

        val mixedRunLine = "«أهلاً hello دايل»"
        val mixedRunFixed = PlayerSubtitleRtlFix.fixLine(mixedRunLine, visualProfile)
        assertEquals(wrapped("دايل» hello «أهلاً"), mixedRunFixed)

        val unwrappedRepaired = listOf(
            "«ديان»، خطرت لي مجدداً تلك الفكرة",
            "ماذا حدث حقاً بين «مارلين مونرو»",
            "العميل الخاص «دايل كوبر»",
            "«شيلي»، «نورما» جاءت",
            "سيد «كوبر»، أنت لم تعرف «لورا بالمر»",
            "طاب صباحك «بيت»،",
            "\"مركز شرطة «توين بيكس»\""
        )
        for (line in unwrappedRepaired) {
            assertEquals(wrapped(line), PlayerSubtitleRtlFix.fixLine(line, visualProfile))
        }

        PlayerSubtitleRtlFix.spannedBuilderFactory = { FakeSpannableBuilder() }
        val leadingSpanned = FakeSpannableBuilder().apply {
            append("«العميل الخاص «")
            appendWithSpan("دايل كوبر", "BOLD")
        }
        val fixedLeadingSpanned = PlayerSubtitleRtlFix.fixText(leadingSpanned, visualProfile) as? FakeSpannableBuilder
        assertNotNull(fixedLeadingSpanned)
        assertEquals(wrapped("العميل الخاص «دايل كوبر»"), fixedLeadingSpanned!!.toString())
        assertEquals("دايل كوبر", fixedLeadingSpanned.subSequence(fixedLeadingSpanned.getSpanStart("BOLD"), fixedLeadingSpanned.getSpanEnd("BOLD")).toString())

        val trailingSpanned = FakeSpannableBuilder().apply {
            appendWithSpan("ديان", "ITALIC")
            append("»، خطرت لي مجدداً تلك الفكرة»")
        }
        val fixedTrailingSpanned = PlayerSubtitleRtlFix.fixText(trailingSpanned, visualProfile) as? FakeSpannableBuilder
        assertNotNull(fixedTrailingSpanned)
        assertEquals(wrapped("«ديان»، خطرت لي مجدداً تلك الفكرة"), fixedTrailingSpanned!!.toString())
        assertEquals("ديان", fixedTrailingSpanned.subSequence(fixedTrailingSpanned.getSpanStart("ITALIC"), fixedTrailingSpanned.getSpanEnd("ITALIC")).toString())

        assertEquals(
            wrapped("«دونا» كانت معها بالشريط،..."),
            PlayerSubtitleRtlFix.fixLine("،دونا» كانت معها بالشريط»...", visualProfile)
        )
        assertEquals(
            wrapped("«دونا» كانت معها بالشريط..."),
            PlayerSubtitleRtlFix.fixLine("دونا» كانت معها بالشريط»...", visualProfile)
        )
        assertEquals(
            wrapped("«دونا»..."),
            PlayerSubtitleRtlFix.fixLine("«دونا»...", visualProfile)
        )
        assertEquals(
            wrapped("«أودري»، لا--"),
            PlayerSubtitleRtlFix.fixLine("--أودري»، لا»", visualProfile)
        )
        assertEquals(
            wrapped("- «هانك»، أنا--"),
            PlayerSubtitleRtlFix.fixLine("--هانك»، أنا» -", dashedProfile)
        )
        assertEquals(
            wrapped("- كلا، ليس «بيت»--"),
            PlayerSubtitleRtlFix.fixLine("--«كلا، ليس «بيت -", dashedProfile)
        )
        assertEquals(
            wrapped("«ديان»؟"),
            PlayerSubtitleRtlFix.fixLine("«ديان» ؟", visualProfile)
        )
        assertEquals(
            wrapped("«ديان؟»"),
            PlayerSubtitleRtlFix.fixLine("«ديان ؟»", visualProfile)
        )
        val intactDashProfile = visualProfile.copy(dashesIntact = true)
        assertEquals(
            wrapped("- «اقتباس طويل"),
            PlayerSubtitleRtlFix.fixLine("- «اقتباس طويل", intactDashProfile)
        )
        for (line in listOf("«دونا» كانت معها بالشريط،...", "«أودري»، لا--", "- «هانك»، أنا--", "- كلا، ليس «بيت»--")) {
            assertEquals(wrapped(line), PlayerSubtitleRtlFix.fixLine(line, dashedProfile))
        }
        assertEquals(
            wrapped("-- سلام --"),
            PlayerSubtitleRtlFix.fixLine("-- سلام --", dashedProfile)
        )
        assertEquals(
            wrapped("بـ\"الضابط «برينان»\""),
            PlayerSubtitleRtlFix.fixLine("\"«بـ\"الضابط «برينان", visualProfile)
        )
        assertEquals(
            wrapped("بـ\"الضابط «برينان»\""),
            PlayerSubtitleRtlFix.fixLine("بـ\"الضابط «برينان»\"", visualProfile)
        )
        assertEquals(
            wrapped("قال لي \"(جون)\""),
            PlayerSubtitleRtlFix.fixLine("\"(قال لي \"(جون", visualProfile)
        )
        assertEquals(
            wrapped("قال لي \"(جون)\""),
            PlayerSubtitleRtlFix.fixLine("قال لي \"(جون)\"", visualProfile)
        )
        assertEquals(
            wrapped("قال لي \"«جون»\""),
            PlayerSubtitleRtlFix.fixLine("\"«قال لي \"«جون", visualProfile)
        )
        assertEquals(
            wrapped("قال لي \"«جون»\""),
            PlayerSubtitleRtlFix.fixLine("قال لي \"«جون»\"", visualProfile)
        )
        assertEquals(
            wrapped("لـ\"دعوة إلى الحب\""),
            PlayerSubtitleRtlFix.fixLine("\"لـ\"دعوة إلى الحب", visualProfile)
        )
        assertEquals(
            wrapped("لـ\"دعوة إلى الحب\""),
            PlayerSubtitleRtlFix.fixLine("لـ\"دعوة إلى الحب\"", visualProfile)
        )

        val padding = (1..60).map { "لقد تسببت بمقتل رجل وهناك عواقب لذلك" }
        val mixedTrack = listOf(
            "ديان»، خطرت لي مجدداً تلك الفكرة»",
            "«ماذا حدث حقاً بين «مارلين مونرو",
            "\"«مركز شرطة «توين بيكس\"",
            "«سطر أول من اقتباس طويل"
        ) + padding
        val mixedProfile = PlayerSubtitleRtlFix.analyzeLines(mixedTrack.asSequence())
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.MIXED_BOUNDARY, mixedProfile.reorder)
        assertEquals(
            wrapped("«ديان»، خطرت لي مجدداً تلك الفكرة"),
            PlayerSubtitleRtlFix.fixLine("ديان»، خطرت لي مجدداً تلك الفكرة»", mixedProfile)
        )
        assertEquals(
            wrapped("ماذا حدث حقاً بين «مارلين مونرو»"),
            PlayerSubtitleRtlFix.fixLine("«ماذا حدث حقاً بين «مارلين مونرو", mixedProfile)
        )
        assertEquals(
            wrapped("\"مركز شرطة «توين بيكس»\""),
            PlayerSubtitleRtlFix.fixLine("\"«مركز شرطة «توين بيكس\"", mixedProfile)
        )
        assertEquals(
            wrapped("«سطر أول من اقتباس طويل"),
            PlayerSubtitleRtlFix.fixLine("«سطر أول من اقتباس طويل", mixedProfile)
        )
        assertEquals(
            wrapped("بـ\"الضابط «برينان»\""),
            PlayerSubtitleRtlFix.fixLine("\"«بـ\"الضابط «برينان", mixedProfile.copy(quotesIntact = false))
        )

        assertEquals(
            wrapped("\"قصائد حب لـ«لورد بايرن»\"،"),
            PlayerSubtitleRtlFix.fixLine("،\"«قصائد حب لـ«لورد بايرن\"", visualProfile)
        )
        assertEquals(
            wrapped("سيد «نايلز»--"),
            PlayerSubtitleRtlFix.fixLine("--«سيد «نايلز", visualProfile)
        )
        assertEquals(
            wrapped("سيد «نايلز»--"),
            PlayerSubtitleRtlFix.fixLine("سيد «نايلز»--", visualProfile)
        )
        assertEquals(
            wrapped("\"قصائد حب لـ«لورد بايرن»\"،"),
            PlayerSubtitleRtlFix.fixLine("\"قصائد حب لـ«لورد بايرن»\"،", visualProfile)
        )
        assertEquals(
            wrapped("\"أمي!\"،"),
            PlayerSubtitleRtlFix.fixLine("،\"!أمي\"", visualProfile)
        )
        assertEquals(
            wrapped("\"أمي!\"،"),
            PlayerSubtitleRtlFix.fixLine("،\"!أمي\"", visualProfile)
        )
        assertEquals(
            wrapped("{\\a6}أهلاً، عميل «كوبر»."),
            PlayerSubtitleRtlFix.fixLine("{\\a6}.«أهلاً، عميل «كوبر", visualProfile)
        )
        assertEquals(
            wrapped("{\\a6}إن منحتني روحك، أبقيت على حياة «آني»."),
            PlayerSubtitleRtlFix.fixLine("{\\a6}.«إن منحتني روحك، أبقيت على حياة «آني", visualProfile)
        )
        assertEquals(
            wrapped("{\\a6}دعنا نرقص!"),
            PlayerSubtitleRtlFix.fixLine("{\\a6}!دعنا نرقص", visualProfile)
        )
        assertEquals(
            wrapped("{\\a6}من حيث أتينا،"),
            PlayerSubtitleRtlFix.fixLine("{\\a6}،من حيث أتينا", visualProfile)
        )
        assertEquals(
            wrapped("{\\a6}ولكن أليست هي تشبه «لورا بالمر» تماماً؟"),
            PlayerSubtitleRtlFix.fixLine("{\\a6}ولكن أليست هي تشبه «لورا بالمر» تماماً؟", visualProfile)
        )
        assertEquals(
            wrapped("{\\a6}أهلاً، عميل «كوبر»."),
            PlayerSubtitleRtlFix.fixLine("{\\a6}.«أهلاً، عميل «كوبر", mixedProfile)
        )
        val reversedNumProfile = PlayerSubtitleRtlFix.Profile(
            reorder = PlayerSubtitleRtlFix.ReorderMode.LOGICAL,
            reverseAsciiNumbers = true
        )
        assertEquals(
            wrapped("{\\a12}في 1960"),
            PlayerSubtitleRtlFix.fixLine("{\\a12}في 0691", reversedNumProfile)
        )
        assertEquals(
            wrapped("مرحباً}"),
            PlayerSubtitleRtlFix.fixLine("{مرحباً", visualProfile)
        )
        val logicalTrack = listOf(
            "«ديان»، خطرت لي مجدداً تلك الفكرة",
            "ماذا حدث حقاً بين «مارلين مونرو»",
            "«فندق «غريت نورذرن» هنا»",
            "«سطر أول من اقتباس طويل",
            "ونهاية الاقتباس»"
        )
        val logicalProfile = PlayerSubtitleRtlFix.analyzeLines(logicalTrack.asSequence())
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.LOGICAL, logicalProfile.reorder)
        for (line in logicalTrack) {
            assertEquals(wrapped(line), PlayerSubtitleRtlFix.fixLine(line, logicalProfile))
        }
    }

    @Test
    fun fixSyncCues_repairsArabicPreviewList_andReturnsSameInstanceForLtr() {
        val ltr = listOf(SubtitleSyncCue(0L, 2000L, "Hello world"))
        assertSame(ltr, PlayerSubtitleRtlFix.fixSyncCues(ltr))

        val arabic = listOf(
            SubtitleSyncCue(512_810L, 518_450L, " \"روّاد الرحلة 233 من \"ساكرمانتو\nبإمكانكم إستلام حقائبكم عن المخرج 2"),
            SubtitleSyncCue(523_170L, 527_120L, "هل قمتِ بإيداع حقائبكِ؟ هل أنتِ بعطلة؟ -\nكلاّ يا سيدتي، لن أكررها مرّة أخرى -"),
            SubtitleSyncCue(564_000L, 567_000L, "(بالطبع إتصل بي، إنّه (ردِ جون\nلا يمكنكِ أبعادي عن هذه القضيّة")
        )
        val fixed = PlayerSubtitleRtlFix.fixSyncCues(arabic)

        assertEquals(
            "${wrapped("روّاد الرحلة 233 من \"ساكرمانتو\"")}\n${wrapped("بإمكانكم إستلام حقائبكم عن المخرج 2")}",
            fixed[0].text
        )
        assertEquals(
            "${wrapped("- هل قمتِ بإيداع حقائبكِ؟ هل أنتِ بعطلة؟")}\n${wrapped("- كلاّ يا سيدتي، لن أكررها مرّة أخرى")}",
            fixed[1].text
        )
        assertEquals(
            "${wrapped("بالطبع إتصل بي، إنّه (ردِ جون)")}\n${wrapped("لا يمكنكِ أبعادي عن هذه القضيّة")}",
            fixed[2].text
        )
        assertSame(fixed, PlayerSubtitleRtlFix.fixSyncCues(fixed))
    }

    @Test
    fun session_recomputesAcrossThresholdsEvenWithMultiLineCues_andResetsOnTrackSwitch() {
        val session = PlayerSubtitleRtlFix.newSession()

        session.fixText(".שלום\n?מה קורה")
        assertEquals(2, session.sampleCount)
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.MIXED_BOUNDARY, session.profile.reorder)

        val repaired = session.fixText("!תראה\n:אמרתי לך")
        assertEquals(4, session.sampleCount)
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.BOUNDARY_SWAPPED, session.profile.reorder)
        assertEquals("${wrapped("תראה!")}\n${wrapped("אמרתי לך:")}", repaired)

        assertNull(session.fixText(repaired!!))
        assertEquals(4, session.sampleCount)

        session.reset()
        assertEquals(0, session.sampleCount)
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.LOGICAL, session.profile.reorder)

        val logicalAfterReset = session.fixText("- نحن نتحدث بالعربية")
        assertEquals(wrapped("- نحن نتحدث بالعربية"), logicalAfterReset)
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.LOGICAL, session.profile.reorder)
    }

    @Test
    fun fixText_preservesSpansAcrossMultiLineAndBoundaryRepair() {
        PlayerSubtitleRtlFix.spannedBuilderFactory = { FakeSpannableBuilder() }

        val multiSpanned = FakeSpannableBuilder().apply {
            appendWithSpan("Hello", "BOLD")
            append('\n')
            appendWithSpan("- שלום", "ITALIC")
        }
        val fixedMulti = PlayerSubtitleRtlFix.fixText(multiSpanned) as? FakeSpannableBuilder
        assertNotNull(fixedMulti)
        assertEquals("Hello\n${wrapped("- שלום")}", fixedMulti!!.toString())
        assertEquals(0, fixedMulti.getSpanStart("BOLD"))
        assertEquals(5, fixedMulti.getSpanEnd("BOLD"))
        assertEquals(8, fixedMulti.getSpanStart("ITALIC"))
        assertEquals(14, fixedMulti.getSpanEnd("ITALIC"))
        assertEquals("- שלום", fixedMulti.subSequence(8, 14).toString())

        val swappedSpanned = FakeSpannableBuilder().apply {
            append('.')
            appendWithSpan("שלום", "BOLD")
        }
        val swappedProfile = PlayerSubtitleRtlFix.Profile(reorder = PlayerSubtitleRtlFix.ReorderMode.BOUNDARY_SWAPPED)
        val fixedSwapped = PlayerSubtitleRtlFix.fixText(swappedSpanned, swappedProfile) as? FakeSpannableBuilder
        assertNotNull(fixedSwapped)
        assertEquals(wrapped("שלום."), fixedSwapped!!.toString())
        assertEquals(2, fixedSwapped.getSpanStart("BOLD"))
        assertEquals(6, fixedSwapped.getSpanEnd("BOLD"))
        assertEquals("שלום", fixedSwapped.subSequence(2, 6).toString())
    }

    private class FakeSpannableBuilder : PlayerSubtitleRtlFix.ReplaceableAppendable, Spanned {
        private data class SpanRecord(val what: Any, val start: Int, val end: Int, val flags: Int)

        private val text = StringBuilder()
        private val spans = ArrayList<SpanRecord>()

        override fun replaceRange(start: Int, end: Int, replacement: CharSequence) {
            text.replace(start, end, replacement.toString())
        }

        fun appendWithSpan(s: CharSequence, what: Any, flags: Int = 0): FakeSpannableBuilder {
            val start = text.length
            text.append(s)
            spans.add(SpanRecord(what, start, text.length, flags))
            return this
        }

        override val length: Int get() = text.length
        override fun get(index: Int): Char = text[index]
        override fun toString(): String = text.toString()

        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence {
            val sub = FakeSpannableBuilder()
            sub.text.append(text.subSequence(startIndex, endIndex))
            for (span in spans) {
                val s = maxOf(span.start, startIndex) - startIndex
                val e = minOf(span.end, endIndex) - startIndex
                if (s < e) sub.spans.add(SpanRecord(span.what, s, e, span.flags))
            }
            return sub
        }

        override fun append(csq: CharSequence?): Appendable {
            if (csq == null) return this
            val offset = text.length
            text.append(csq)
            if (csq is FakeSpannableBuilder) {
                for (span in csq.spans) {
                    spans.add(SpanRecord(span.what, span.start + offset, span.end + offset, span.flags))
                }
            }
            return this
        }

        override fun append(csq: CharSequence?, start: Int, end: Int): Appendable {
            if (csq == null) return this
            return append(csq.subSequence(start, end))
        }

        override fun append(c: Char): Appendable {
            text.append(c)
            return this
        }

        @Suppress("UNCHECKED_CAST")
        override fun <T : Any?> getSpans(start: Int, end: Int, type: Class<T>?): Array<T> {
            val matched = spans.filter {
                it.start < end && it.end > start && (type == null || type.isInstance(it.what))
            }.map { it.what }
            val result = java.lang.reflect.Array.newInstance(type ?: Any::class.java, matched.size) as Array<T>
            for (i in matched.indices) result[i] = matched[i] as T
            return result
        }

        override fun getSpanStart(tag: Any?): Int = spans.firstOrNull { it.what == tag }?.start ?: -1
        override fun getSpanEnd(tag: Any?): Int = spans.firstOrNull { it.what == tag }?.end ?: -1
        override fun getSpanFlags(tag: Any?): Int = spans.firstOrNull { it.what == tag }?.flags ?: 0
        override fun nextSpanTransition(start: Int, limit: Int, type: Class<*>?): Int = limit
    }
}
