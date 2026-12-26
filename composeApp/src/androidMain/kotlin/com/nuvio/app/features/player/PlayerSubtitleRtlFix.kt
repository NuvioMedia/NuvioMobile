package com.nuvio.app.features.player

import android.text.SpannableStringBuilder
import android.text.Spanned
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/**
 * Normalizes RTL subtitle cues for [androidx.media3.ui.SubtitleView] (LTR container / FIRSTSTRONG_LTR).
 * Wraps RTL lines in RLE+RLM...PDF and repairs visual-order tracks while preserving styling spans.
 *
 * NOTE: Media3 1.9.0+ wraps RTL cues in SubtitlePainter with leading LRM on LTR locales; re-verify
 * [PlayerSubtitleRtlFixMediaVersionTest] before upgrading past 1.8.0.
 */
@OptIn(UnstableApi::class)
internal object PlayerSubtitleRtlFix {

    private const val LRM = '\u200E' // Detection/stripping only; never emitted.
    private const val RLM = '\u200F'
    private const val ALM = '\u061C'
    private const val LRE = '\u202A'
    private const val RLE = '\u202B'
    private const val PDF = '\u202C'
    private const val LRO = '\u202D'
    private const val RLO = '\u202E'
    private const val LRI = '\u2066'
    private const val RLI = '\u2067'
    private const val FSI = '\u2068'
    private const val PDI = '\u2069'
    private const val BOM = '\uFEFF'
    private const val CR = '\r'
    private const val LF = '\n'
    private const val ELLIPSIS = '\u2026'
    private const val TATWEEL = '\u0640'

    private const val MAX_SCAN_LINES = 700
    private val SESSION_RECOMPUTE_THRESHOLDS = intArrayOf(1, 3, 8, 20, 60, 150, MAX_SCAN_LINES)

    // 1:1 same-width NFKC cache ("" = no replacement).
    private val presentationFormCache = ConcurrentHashMap<Int, String>(256)

    @VisibleForTesting(otherwise = VisibleForTesting.NONE)
    internal interface ReplaceableAppendable : Appendable, CharSequence {
        fun replaceRange(start: Int, end: Int, replacement: CharSequence)
    }

    @VisibleForTesting(otherwise = VisibleForTesting.NONE)
    internal var spannedBuilderFactory: (() -> Appendable)? = null

    internal enum class ReorderMode {
        LOGICAL,
        MIXED_BOUNDARY,
        BOUNDARY_SWAPPED,
        FULLY_VISUAL
    }

    internal data class Profile(
        val reorder: ReorderMode = ReorderMode.LOGICAL,
        val numbersMoved: Boolean = false,
        val reverseAsciiNumbers: Boolean = false,
        val dashesIntact: Boolean = true,
        val quotesIntact: Boolean = true,
        val normalizePresentationForms: Boolean = false
    )

    /** Progressive track classifier for streaming/built-in cues; call [reset] on track change. */
    internal class Session {
        private val samples = ArrayList<String>(64)
        private var nextThresholdIndex = 0

        internal var profile: Profile = Profile()
            private set

        internal val sampleCount: Int
            get() = samples.size

        fun reset() {
            samples.clear()
            nextThresholdIndex = 0
            profile = Profile()
        }

        fun fixCue(cue: Cue): Cue {
            val text = cue.text ?: return cue
            if (!containsStrongRtl(text)) return cue
            observeText(text)
            return fixCueText(cue, profile)
        }

        internal fun fixText(text: CharSequence): CharSequence? {
            if (!containsStrongRtl(text)) return null
            observeText(text)
            return PlayerSubtitleRtlFix.fixText(text, profile)
        }

        private fun observeText(text: CharSequence) {
            if (samples.size >= MAX_SCAN_LINES) return
            val before = samples.size
            for (line in splitLinesPreservingSpans(text)) {
                if (samples.size >= MAX_SCAN_LINES) break
                if (!isAlreadyWrapped(line) && containsStrongRtl(line)) {
                    samples.add(line.toString())
                }
            }
            if (samples.size == before) return

            var shouldRecompute = false
            while (nextThresholdIndex < SESSION_RECOMPUTE_THRESHOLDS.size &&
                samples.size >= SESSION_RECOMPUTE_THRESHOLDS[nextThresholdIndex]
            ) {
                nextThresholdIndex++
                shouldRecompute = true
            }
            if (shouldRecompute) {
                profile = analyzeLines(samples.asSequence())
            }
        }
    }

    fun newSession(): Session = Session()

    fun fixCueText(cue: Cue): Cue {
        val text = cue.text ?: return cue
        if (!containsStrongRtl(text)) return cue
        return fixCueText(cue, Profile())
    }

    fun fixTimedCues(cues: List<CuesWithTiming>): List<CuesWithTiming> {
        if (cues.isEmpty()) return cues
        val profile = analyzeLines(
            cues.asSequence()
                .flatMap { it.cues.asSequence() }
                .mapNotNull { it.text }
                .flatMap { splitLinesPreservingSpans(it).asSequence() }
        )

        var result: ArrayList<CuesWithTiming>? = null
        for (entryIndex in cues.indices) {
            val entry = cues[entryIndex]
            var fixedCues: ArrayList<Cue>? = null
            for (cueIndex in entry.cues.indices) {
                val original = entry.cues[cueIndex]
                val fixed = fixCueText(original, profile)
                if (fixed !== original) {
                    val target = fixedCues ?: ArrayList(entry.cues).also { fixedCues = it }
                    target[cueIndex] = fixed
                }
            }
            val fixedEntryCues = fixedCues ?: continue
            val target = result ?: ArrayList(cues).also { result = it }
            target[entryIndex] = copyTimedCues(entry, fixedEntryCues)
        }
        return result ?: cues
    }

    private fun fixCueText(cue: Cue, profile: Profile): Cue {
        val text = cue.text ?: return cue
        if (!containsStrongRtl(text)) return cue
        val fixed = fixText(text, profile) ?: return cue
        return cue.buildUpon().setText(fixed).build()
    }

    private fun copyTimedCues(entry: CuesWithTiming, cues: List<Cue>): CuesWithTiming =
        CuesWithTiming(cues, entry.startTimeUs, entry.durationUs)

    fun fixSyncCues(cues: List<SubtitleSyncCue>): List<SubtitleSyncCue> {
        if (cues.isEmpty()) return cues
        val profile = analyzeLines(
            cues.asSequence().flatMap { splitLinesPreservingSpans(it.text).asSequence() }
        )
        var result: ArrayList<SubtitleSyncCue>? = null
        for (i in cues.indices) {
            val original = cues[i]
            if (!containsStrongRtl(original.text)) continue
            val fixed = fixText(original.text, profile) ?: continue
            val target = result ?: ArrayList(cues).also { result = it }
            target[i] = original.copy(text = fixed.toString())
        }
        return result ?: cues
    }

    internal fun analyzeLines(lines: Sequence<CharSequence>): Profile {
        var totalRtl = 0
        var telltale = 0
        var hyphenatedNumberLines = 0
        var leadingDialogueDashLines = 0
        var displacedTrailingDashLines = 0
        var finalAtWordStart = 0
        var finalAtWordEnd = 0
        var reversedYears = 0
        var normalYears = 0
        var presentationFormLines = 0
        var openingQuotes = 0
        var closingQuotes = 0

        for (raw in lines) {
            if (totalRtl >= MAX_SCAN_LINES) break
            val line = stripLeadingOverrideTags(stripOuterBidiControls(raw))
            if (!containsStrongRtl(line)) continue
            totalRtl++

            if (isBoundarySwapTelltale(line)) telltale++
            if (startsWithHyphenatedNumber(line)) hyphenatedNumberLines++
            if (isDialogueLine(line)) leadingDialogueDashLines++
            if (hasDisplacedTrailingDash(line)) displacedTrailingDashLines++

            val finalStats = hebrewFinalLetterStats(line)
            finalAtWordStart += finalStats.first
            finalAtWordEnd += finalStats.second

            val yearStats = asciiYearStats(line)
            reversedYears += yearStats.first
            normalYears += yearStats.second

            if (containsArabicPresentationForm(line)) presentationFormLines++

            val quoteSide = singleEdgeQuoteKind(line)
            if (quoteSide > 0) openingQuotes++ else if (quoteSide < 0) closingQuotes++
        }

        if (totalRtl == 0) return Profile()

        val quotesBalanced = Math.abs(openingQuotes - closingQuotes) <= maxOf(2, (openingQuotes + closingQuotes) / 5)
        val trailingDashesDominate = displacedTrailingDashLines >= 2 && displacedTrailingDashLines > leadingDialogueDashLines
        val skewedQuoteCount = if (!quotesBalanced) Math.abs(openingQuotes - closingQuotes) else 0

        // Period-less Arabic visual tracks surface via trailing dashes or skewed edge quotes.
        val effectiveTelltale = telltale +
            (if (trailingDashesDominate) displacedTrailingDashLines else 0) +
            (if (skewedQuoteCount >= 3) skewedQuoteCount else 0)

        val fullyVisual =
            finalAtWordStart >= 3 &&
                finalAtWordStart > finalAtWordEnd * 3 &&
                finalAtWordStart * 100 >= totalRtl * 8

        val reorder = when {
            fullyVisual -> ReorderMode.FULLY_VISUAL
            effectiveTelltale >= 3 && effectiveTelltale * 5 >= totalRtl -> ReorderMode.BOUNDARY_SWAPPED
            effectiveTelltale >= 2 && (effectiveTelltale * 100 >= totalRtl * 4 || totalRtl <= 15) -> ReorderMode.MIXED_BOUNDARY
            effectiveTelltale >= 5 && effectiveTelltale * 100 >= totalRtl -> ReorderMode.MIXED_BOUNDARY
            else -> ReorderMode.LOGICAL
        }

        val swapped = reorder == ReorderMode.BOUNDARY_SWAPPED || reorder == ReorderMode.MIXED_BOUNDARY
        val dashesIntact = when (reorder) {
            ReorderMode.BOUNDARY_SWAPPED, ReorderMode.MIXED_BOUNDARY -> !trailingDashesDominate
            else -> true
        }
        val quotesIntact = when (reorder) {
            ReorderMode.MIXED_BOUNDARY -> quotesBalanced
            ReorderMode.BOUNDARY_SWAPPED -> false
            else -> true
        }

        val reverseAsciiNumbers =
            (reversedYears >= 3 && reversedYears > normalYears * 2) ||
                (fullyVisual && reversedYears >= 1 && normalYears == 0)

        val normalizePresentationForms =
            presentationFormLines >= 2 && presentationFormLines * 100 >= totalRtl * 10

        return Profile(
            reorder = reorder,
            numbersMoved = swapped && hyphenatedNumberLines > 0,
            reverseAsciiNumbers = reverseAsciiNumbers,
            dashesIntact = dashesIntact,
            quotesIntact = quotesIntact,
            normalizePresentationForms = normalizePresentationForms
        )
    }

    private fun isBoundarySwapTelltale(line: CharSequence): Boolean =
        startsWithSentencePunctuation(line) ||
            endsWithLrmNumber(line) ||
            startsWithUnmatchedClosingBracket(line) ||
            startsWithHyphenatedNumber(line) ||
            hasReversedBracketPair(line) ||
            hasDoubleOpenerBracket(line) ||
            hasDoubleCloserBracket(line) ||
            hasDisplacedPairedEdgeQuote(line) ||
            balancedOuterQuoteInner(line)?.let(::isBoundarySwapTelltale) == true

    private fun startsWithSentencePunctuation(line: CharSequence): Boolean {
        val end = line.contentEnd()
        val i = line.skip(0, end) { it.isBlankOrBidi() }
        if (i >= end) return false
        val c = line[i]
        if (!isSentencePunctuation(c)) return false
        if (c == ELLIPSIS || (c == '.' && i + 1 < end && line[i + 1] == '.')) return false
        val afterPunct = line.skip(i + 1, end) { isSentencePunctuation(it) || it.isBlankOrBidi() }
        return afterPunct < end && hasStrongRtl(line, afterPunct, end)
    }

    private fun endsWithLrmNumber(line: CharSequence): Boolean {
        val end = line.skipBack(line.contentEnd(), 0) { it.isWhitespace() || it == RLM || it == ALM }
        val start = line.skipBack(end, 0) { it.isDigit() || isNumberSeparator(it) }
        return start < end && start > 0 && line[start - 1] == LRM && (start until end).any { line[it].isDigit() }
    }

    private fun startsWithUnmatchedClosingBracket(line: CharSequence): Boolean {
        val end = line.contentEnd()
        val i = line.skip(0, end) { it.isBlankOrBidi() }
        return i < end && isClosingBracket(line[i]) && hasStrongRtl(line, i + 1, end)
    }

    private fun startsWithHyphenatedNumber(line: CharSequence): Boolean {
        val end = leadingNumberEnd(line)
        return end != -1 && end + 1 < line.length && isDash(line[end]) && isStrongRtlAt(line, end + 1)
    }

    private fun hasDisplacedTrailingDash(line: CharSequence): Boolean {
        val end = line.contentEnd()
        val first = line.skip(0, end) { it.isBlankOrBidi() }
        val last = line.skipBack(end, first) { it.isBlankOrBidi() } - 1
        if (last <= first || !isDash(line[last]) || isDash(line[first])) return false
        if (last > first && isDash(line[last - 1])) return false
        return true
    }

    private fun hasSpacedTrailingHyphen(line: CharSequence): Boolean {
        val end = line.contentEnd()
        val first = line.skip(0, end) { it.isBlankOrBidi() }
        val last = line.skipBack(end, first) { it.isBlankOrBidi() } - 1
        return last > first + 1 && line[last] == '-' && line[last - 1].isWhitespace() && !isDash(line[first])
    }

    private fun singleEdgeQuoteKind(line: CharSequence): Int {
        val end = line.contentEnd()
        val quotes = (0 until end).filter { isQuote(line[it]) && !isInsideWord(line, it) }
        if (quotes.size != 1) return 0
        return when {
            looksLikeOpeningQuote(line, quotes[0]) -> 1
            looksLikeClosingQuote(line, quotes[0]) -> -1
            else -> 0
        }
    }

    private fun asciiYearStats(line: CharSequence): Pair<Int, Int> {
        var reversed = 0
        var normal = 0
        var i = 0
        while (i < line.length) {
            if (!isAsciiDigit(line[i])) {
                i++
                continue
            }
            val start = i
            while (i < line.length && isAsciiDigit(line[i])) i++
            if (i - start == 4) {
                val s = line.subSequence(start, i).toString()
                if (isCommonYear(s)) normal++ else if (isCommonYear(s.reversed())) reversed++
            }
        }
        return reversed to normal
    }

    private fun isCommonYear(s: String): Boolean {
        if (s.length != 4) return false
        val n = s.toIntOrNull() ?: return false
        return n in 1800..2099
    }

    private fun hebrewFinalLetterStats(line: CharSequence): Pair<Int, Int> {
        var atStart = 0
        var atEnd = 0
        var i = 0
        while (i < line.length) {
            val cp = Character.codePointAt(line, i)
            if (isHebrewFinalLetter(cp)) {
                val before = previousCodePoint(line, i)
                val afterIndex = i + Character.charCount(cp)
                val after = if (afterIndex < line.length) Character.codePointAt(line, afterIndex) else -1
                val beforeHebrew = before != -1 && isHebrewLetter(before)
                val afterHebrew = after != -1 && isHebrewLetter(after)
                if (!beforeHebrew && afterHebrew) atStart++
                if (beforeHebrew && !afterHebrew) atEnd++
            }
            i += Character.charCount(cp)
        }
        return atStart to atEnd
    }

    private fun isHebrewFinalLetter(cp: Int): Boolean =
        cp == 0x05DA || cp == 0x05DD || cp == 0x05DF || cp == 0x05E3 || cp == 0x05E5

    private fun isHebrewLetter(cp: Int): Boolean =
        cp in 0x05D0..0x05EA || cp in 0x05F0..0x05F2

    internal fun fixText(text: CharSequence, profile: Profile = Profile()): CharSequence? {
        val lines = splitLinesPreservingSpans(text)
        val out = newBuilder(text, lines.size * 4)
        var changed = false
        for (i in lines.indices) {
            if (i > 0) out.append(LF)
            val original = lines[i]
            val fixed = fixLine(original, profile)
            if (fixed !== original) changed = true
            out.append(fixed)
        }
        return if (changed) finish(out) else null
    }

    internal fun fixLine(line: CharSequence, profile: Profile = Profile()): CharSequence {
        if (line.isEmpty() || !containsStrongRtl(line)) return line
        if (isAlreadyWrapped(line)) return line

        val hasCr = line.hasCr()
        val body = if (hasCr) line.subSequence(0, line.length - 1) else line
        if (body.isEmpty()) return line

        val core: CharSequence = stripOuterBidiControls(body)
        if (core.isEmpty() || !containsStrongRtl(core)) return line

        val tagEnd = leadingOverrideTagEnd(core)
        val bodyCore = if (tagEnd > 0) core.subSequence(tagEnd, core.length) else core
        var repaired = bodyCore

        if (profile.normalizePresentationForms && containsArabicPresentationForm(repaired)) {
            repaired = normalizeArabicPresentationForms(repaired)
        }

        when (profile.reorder) {
            ReorderMode.LOGICAL -> {
                if (profile.reverseAsciiNumbers) {
                    repaired = reverseAsciiNumbers(repaired)
                }
            }
            ReorderMode.MIXED_BOUNDARY -> {
                if (hasMixedBoundaryEvidence(repaired, profile)) {
                    repaired = repairBoundaryLine(repaired, profile)
                } else if (profile.reverseAsciiNumbers) {
                    repaired = reverseAsciiNumbers(repaired)
                }
            }
            ReorderMode.BOUNDARY_SWAPPED -> {
                repaired = repairBoundaryLine(repaired, profile)
            }
            ReorderMode.FULLY_VISUAL -> {
                repaired = reverseFullVisualLine(repaired, reverseDigits = profile.reverseAsciiNumbers)
            }
        }

        return wrapRtlLine(prependTag(core, tagEnd, bodyCore, repaired), appendCr = hasCr)
    }

    private fun hasMixedBoundaryEvidence(line: CharSequence, profile: Profile): Boolean {
        if (isBoundarySwapTelltale(line)) return true
        val end = line.contentEnd()
        if (leadingBracketIsDisplacedClosing(line, end)) return true
        if (hasSpacedTrailingHyphen(line)) return true
        if (!profile.dashesIntact && hasDisplacedTrailingDash(line)) return true
        if (!profile.quotesIntact && (displacedOpeningQuoteIndex(line) >= 0 || leadingQuoteIsDisplacedClosing(line))) {
            return true
        }
        val inner = balancedOuterQuoteInner(line)
        if (inner != null && (leadingBracketIsDisplacedClosing(inner, inner.length) || startsWithEllipsis(inner))) {
            return true
        }
        val dash = line.skip(0, end) { it.isBlankOrBidi() }
        if (!profile.dashesIntact && dash < end && isDash(line[dash]) && !hasDashAtBothEnds(line)) {
            val bodyStart = line.skip(dash + 1, end) { it.isWhitespace() }
            if (bodyStart < end) {
                val body = line.subSequence(bodyStart, end)
                if (isBoundarySwapTelltale(body) || leadingBracketIsDisplacedClosing(body, body.length)) return true
            }
        }
        return false
    }

    private fun startsWithEllipsis(line: CharSequence): Boolean {
        val end = line.contentEnd()
        val i = line.skip(0, end) { it.isBlankOrBidi() }
        if (i >= end) return false
        return line[i] == ELLIPSIS || (line[i] == '.' && i + 1 < end && line[i + 1] == '.')
    }

    // RLE+RLM forces FIRSTSTRONG_LTR to RTL and marks lines idempotent.
    private fun wrapRtlLine(line: CharSequence, appendCr: Boolean): CharSequence {
        val clean = stripOuterBidiControls(line)
        if (clean.isEmpty()) return line
        val out = newBuilder(clean, 4 + if (appendCr) 1 else 0)
        out.append(RLE)
        out.append(RLM)
        out.append(clean)
        out.append(PDF)
        if (appendCr) out.append(CR)
        return finish(out)
    }

    private fun isAlreadyWrapped(line: CharSequence): Boolean {
        val end = line.contentEnd()
        val start = line.skip(0, end) { it.isWhitespace() }
        return start + 2 < end &&
            line[start] == RLE &&
            line[start + 1] == RLM &&
            line[end - 1] == PDF
    }

    private fun stripOuterBidiControls(text: CharSequence): CharSequence {
        var start = 0
        var end = text.length
        while (start < end && isBidiControl(text[start])) start++
        while (end > start && isBidiControl(text[end - 1])) end--
        return if (start == 0 && end == text.length) text else text.subSequence(start, end)
    }

    // Media3 SubripParser passes legacy {\a6}-style tags through unchanged.
    private fun leadingOverrideTagEnd(line: CharSequence): Int {
        var i = 0
        val end = line.length
        while (i + 2 < end && line[i] == '{' && line[i + 1] == '\\') {
            var close = i + 2
            while (close < end) {
                val c = line[close]
                if (c == '}') break
                if (c == '{' || c == LF || c == CR) return i
                close++
            }
            if (close >= end || line[close] != '}') return i
            i = close + 1
        }
        return i
    }

    private fun stripLeadingOverrideTags(line: CharSequence): CharSequence {
        val tagEnd = leadingOverrideTagEnd(line)
        return if (tagEnd > 0) line.subSequence(tagEnd, line.length) else line
    }

    private fun prependTag(
        original: CharSequence,
        tagEnd: Int,
        body: CharSequence,
        repaired: CharSequence
    ): CharSequence {
        if (tagEnd == 0) return repaired
        if (repaired === body) return original
        return buildLike(original) {
            put(original, 0, tagEnd)
            append(repaired)
        }
    }

    private fun repairBoundaryLine(core: CharSequence, profile: Profile): CharSequence {
        var current = fixReversedBracketPairs(core)
        if (profile.dashesIntact && isDialogueLine(current)) {
            return if (profile.reverseAsciiNumbers) reverseAsciiNumbers(current) else current
        }
        if (profile.quotesIntact && isMultiLineQuoteEdge(current)) {
            return if (profile.reverseAsciiNumbers) reverseAsciiNumbers(current) else current
        }
        var fixed = applyBoundaryRules(current, profile.numbersMoved)
        if (profile.reverseAsciiNumbers) fixed = reverseAsciiNumbers(fixed)
        fixed = removeSpaceBeforePunctuation(fixed)
        return fixed
    }

    private fun hasReversedBracketPair(line: CharSequence): Boolean =
        isReversedBracketPair(line, '(', ')') ||
            isReversedBracketPair(line, '[', ']') ||
            isReversedBracketPair(line, '{', '}') ||
            isReversedBracketPair(line, '«', '»')

    private fun isReversedBracketPair(line: CharSequence, open: Char, close: Char): Boolean {
        var openCount = 0
        var closeCount = 0
        var normalDepth = 0
        var normalWentNegative = false
        var swappedDepth = 0
        val end = line.contentEnd()
        for (i in 0 until end) {
            val c = line[i]
            if (c == open) {
                openCount++
                normalDepth++
                swappedDepth--
                if (swappedDepth < 0) return false
            } else if (c == close) {
                closeCount++
                normalDepth--
                if (normalDepth < 0) normalWentNegative = true
                swappedDepth++
            }
        }
        return openCount > 0 && openCount == closeCount && normalWentNegative && swappedDepth == 0
    }

    private fun fixReversedBracketPairs(line: CharSequence): CharSequence {
        val swapParen = isReversedBracketPair(line, '(', ')')
        val swapSquare = isReversedBracketPair(line, '[', ']')
        val swapCurly = isReversedBracketPair(line, '{', '}')
        val swapGuillemet = isReversedBracketPair(line, '«', '»')
        if (!swapParen && !swapSquare && !swapCurly && !swapGuillemet) return line

        fun mapped(c: Char): Char = when {
            swapParen && c == '(' -> ')'
            swapParen && c == ')' -> '('
            swapSquare && c == '[' -> ']'
            swapSquare && c == ']' -> '['
            swapCurly && c == '{' -> '}'
            swapCurly && c == '}' -> '{'
            swapGuillemet && c == '«' -> '»'
            swapGuillemet && c == '»' -> '«'
            else -> c
        }

        val end = line.contentEnd()
        if (line is Spanned) {
            val factory = spannedBuilderFactory
            if (factory != null) {
                val target = (factory.invoke() as ReplaceableAppendable).apply { append(line) }
                for (i in 0 until end) {
                    val m = mapped(line[i])
                    if (m != line[i]) target.replaceRange(i, i + 1, m.toString())
                }
                return target
            }
            val target = SpannableStringBuilder(line)
            for (i in 0 until end) {
                val m = mapped(line[i])
                if (m != line[i]) target.replace(i, i + 1, m.toString())
            }
            return target
        }

        val out = StringBuilder(line.length)
        for (i in 0 until end) out.append(mapped(line[i]))
        if (end < line.length) out.append(line, end, line.length)
        return out.toString()
    }

    private fun applyBoundaryRules(line: CharSequence, nm: Boolean): CharSequence =
        restoreLeadingNumber(line, nm)
            ?: restoreLeadingQuote(line, nm)
            ?: repairOuterQuotePair(line, nm)
            ?: restoreTrailingDisplacedOpeningBracket(line, nm)
            ?: restoreTrailingLatinSegment(line, nm)
            ?: reorderMixedRuns(line)
            ?: restoreDoubleDash(line, nm)
            ?: (if (nm) restoreLeadingRun(line) else null)
            ?: repairPunctuation(line, nm)

    private fun isDialogueLine(line: CharSequence): Boolean {
        val end = line.contentEnd()
        val dash = line.skip(0, end) { it.isBlankOrBidi() }
        if (dash + 1 >= end || !isDash(line[dash])) return false
        val next = line.skip(dash + 1, end) { it.isBlankOrBidi() }
        if (next >= end) return false
        val last = line.skipBack(end, next + 1) { it.isBlankOrBidi() } - 1
        val c = line[next]
        val startsWithText = c.isLetterOrDigit() || isQuote(c) || isApostrophe(c) || c == '(' || c == '[' || c == '«' ||
            c == ELLIPSIS || (c == '.' && next + 1 < end && line[next + 1] == '.')
        return startsWithText && !isDash(line[last])
    }

    private fun isMultiLineQuoteEdge(line: CharSequence): Boolean {
        val end = line.contentEnd()
        val first = line.skip(0, end) { it.isBlankOrBidi() }
        val last = line.skipBack(end, first + 1) { it.isBlankOrBidi() } - 1
        if (first >= last) return false
        val quotes = (first..last).filter { isQuote(line[it]) && !isInsideWord(line, it) }
        if (quotes.size != 1) return false
        return when (quotes[0]) {
            first -> (line[first + 1].isLetterOrDigit() || line[first + 1] == '(') && !isDash(line[last])
            last -> !isSentencePunctuation(line[first]) && !isDash(line[first])
            else -> false
        }
    }

    private fun reverseAsciiNumbers(text: CharSequence): CharSequence {
        var out: Appendable? = null
        var copied = 0
        var i = 0
        while (i < text.length) {
            if (!isAsciiDigit(text[i])) {
                i++
                continue
            }
            val start = i++
            while (i < text.length && (
                    isAsciiDigit(text[i]) ||
                        (isNumberSeparator(text[i]) && text.getOrNull(i + 1)?.let(::isAsciiDigit) == true)
                    )
            ) i++
            val end = spacedNumberEnd(text, start, i) ?: i
            i = end
            if (end - start < 2) continue
            val original = text.subSequence(start, end).toString().replace(" ", "")
            val reversed = original.reversed()
            if (reversed == original) continue
            val target = out ?: newBuilder(text).also { out = it }
            target.put(text, copied, start)
            target.append(reversed)
            copied = end
        }
        val target = out ?: return text
        target.put(text, copied, text.length)
        return finish(target)
    }

    // Reversed separated numbers with stray space: "213, 12" -> "21,312", "31 :22" -> "22:13".
    private fun spacedNumberEnd(text: CharSequence, start: Int, groupEnd: Int): Int? {
        val length = groupEnd - start
        if (!(start until groupEnd).all { isAsciiDigit(text[it]) }) return null
        val (maxAfter, minAfter) = when {
            length == 3 && text.startsWith(", ", groupEnd) -> 3 to 1
            length == 2 && text.startsWith(" :", groupEnd) -> 2 to 2
            else -> return null
        }
        val digitsStart = groupEnd + 2
        val digitsEnd = text.skip(digitsStart, text.length) { isAsciiDigit(it) }
        return if (digitsEnd - digitsStart in minAfter..maxAfter) digitsEnd else null
    }

    private fun removeSpaceBeforePunctuation(text: CharSequence): CharSequence {
        var out: Appendable? = null
        var copied = 0
        var i = 0
        while (i < text.length) {
            if (!text[i].isWhitespace()) {
                i++
                continue
            }
            val spaceStart = i
            i = text.skip(i, text.length) { it.isWhitespace() }
            val punctuationEnd = text.skip(i, text.length) { isSentencePunctuation(it) && it != ':' && it != ';' }
            if (punctuationEnd == i || spaceStart == 0) continue
            val before = text[spaceStart - 1]
            if (!(before.isLetterOrDigit() || isQuote(before) || isApostrophe(before) || before == ')' || before == ']' || before == '»' ||
                    (isSentencePunctuation(before) && before != ':' && before != ';'))
            ) continue
            if (punctuationEnd < text.length) {
                val after = text[punctuationEnd]
                if (!(after.isWhitespace() || isQuote(after) || isApostrophe(after) || after == ')' || after == ']' || after == '»' || isDash(after))) continue
            }
            val target = out ?: newBuilder(text).also { out = it }
            target.put(text, copied, spaceStart)
            copied = i
            i = punctuationEnd
        }
        val target = out ?: return text
        target.put(text, copied, text.length)
        return finish(target)
    }

    private fun restoreLeadingNumber(line: CharSequence, numbersMoved: Boolean): CharSequence? {
        val end = line.contentEnd()
        var numberStart = end
        while (numberStart > 0 && isNumberCharBefore(line, numberStart, end)) numberStart--
        if (numberStart == end || numberStart == 0 || line[numberStart - 1] != LRM) return null
        val bodyEnd = line.skipBack(numberStart - 1, 0) { it.isBlankOrBidi() }
        if (bodyEnd == 0) return null

        val body = applyBoundaryRules(line.subSequence(0, bodyEnd), numbersMoved)
        return buildLike(line, cr = true) {
            put(line, numberStart, end)
            append(' ')
            append(body)
        }
    }

    private fun isNumberCharBefore(line: CharSequence, index: Int, end: Int): Boolean {
        val c = line[index - 1]
        return c.isDigit() || (isNumberSeparator(c) && index < end && line[index].isDigit() &&
            index >= 2 && line[index - 2].isDigit())
    }

    private fun restoreLeadingQuote(line: CharSequence, numbersMoved: Boolean): CharSequence? {
        val quoteIndex = displacedOpeningQuoteIndex(line)
        if (quoteIndex < 0) return null
        val body = applyBoundaryRules(line.subSequence(0, quoteIndex), numbersMoved)
        return buildLike(line, cr = true) {
            put(line, quoteIndex, quoteIndex + 1)
            append(body)
        }
    }

    private fun hasDisplacedPairedEdgeQuote(line: CharSequence): Boolean {
        val end = line.contentEnd()
        val first = line.skip(0, end) { isBoundaryPunctuation(it) || it.isBlankOrBidi() }
        if (first < end && isQuote(line[first]) && !isInsideWord(line, first)) {
            val others = quoteBalance(line, end, first)
            if (others.unclosedOpeners > 0 && others.unmatchedClosers == 0) return true
        }
        val last = end - 1
        if (last > 0 && isQuote(line[last]) && !isInsideWord(line, last)) {
            val others = quoteBalance(line, last, -1)
            if (others.unmatchedClosers > 0 && others.unclosedOpeners == 0) return true
        }
        return false
    }

    private fun hasDoubleOpenerBracket(line: CharSequence): Boolean {
        val end = line.contentEnd()
        val skipQuotes = leadingQuoteIsDisplacedClosing(line)
        return hasDoubleOpenerBracketOf(line, end, '(', ')', skipQuotes) ||
            hasDoubleOpenerBracketOf(line, end, '[', ']', skipQuotes) ||
            hasDoubleOpenerBracketOf(line, end, '{', '}', skipQuotes) ||
            hasDoubleOpenerBracketOf(line, end, '«', '»', skipQuotes)
    }

    private fun hasDoubleOpenerBracketOf(
        line: CharSequence,
        end: Int,
        open: Char,
        close: Char,
        skipQuotes: Boolean = false
    ): Boolean {
        val runEnd = line.skip(0, end) { isBoundaryPunctuation(it) || it.isBlankOrBidi() || (skipQuotes && isQuote(it)) }
        if ((0 until runEnd).none { line[it] == open }) return false
        var openers = 0
        var unmatched = 0
        for (i in 0 until end) when {
            line[i] == open && i >= runEnd -> openers++
            line[i] == close -> if (openers > 0) openers-- else unmatched++
        }
        return unmatched == 0 && openers > 0
    }

    private fun hasDoubleCloserBracket(line: CharSequence): Boolean =
        trailingDisplacedOpeningBracket(line) != null

    private fun trailingDisplacedOpeningBracket(line: CharSequence): Pair<Int, Char>? {
        val end = line.contentEnd()
        val suffixEnd = line.skipBack(end, 0) { it.isBlankOrBidi() }
        val directLast = suffixEnd - 1
        if (directLast <= 0) return null
        val directOpen = when (line[directLast]) {
            ')' -> '('
            ']' -> '['
            '}' -> '{'
            '»' -> '«'
            else -> null
        }
        val (closeIndex, open) = if (directOpen != null) {
            directLast to directOpen
        } else {
            val ellipsisStart = trailingEllipsisStart(line, suffixEnd)
            val candidate = if (ellipsisStart < suffixEnd) line.skipBack(ellipsisStart, 0) { it.isBlankOrBidi() } - 1 else -1
            if (candidate > 0 && line[candidate] == '»') candidate to '«' else return null
        }
        val close = line[closeIndex]
        var openers = 0
        var unmatched = 0
        for (i in 0 until closeIndex) when (line[i]) {
            open -> openers++
            close -> if (openers > 0) openers-- else unmatched++
        }
        return if (unmatched > 0 && openers == 0) closeIndex to open else null
    }

    private fun trailingEllipsisStart(line: CharSequence, end: Int): Int {
        if (end <= 0) return end
        if (line[end - 1] == ELLIPSIS) return line.skipBack(end, 0) { it == ELLIPSIS }
        val dotsStart = line.skipBack(end, 0) { it == '.' }
        return if (end - dotsStart >= 2) dotsStart else end
    }

    private fun restoreTrailingDisplacedOpeningBracket(line: CharSequence, numbersMoved: Boolean): CharSequence? {
        val (closeIndex, openChar) = trailingDisplacedOpeningBracket(line) ?: return null
        val end = line.contentEnd()
        val suffixEnd = line.skipBack(end, closeIndex + 1) { it.isBlankOrBidi() }
        val body = applyBoundaryRules(line.subSequence(0, closeIndex), numbersMoved)
        return buildLike(line, cr = true) {
            append(openChar)
            append(body)
            if (closeIndex + 1 < suffixEnd) put(line, closeIndex + 1, suffixEnd)
        }
    }

    private fun displacedOpeningQuoteIndex(line: CharSequence): Int {
        val index = line.contentEnd() - 1
        if (index <= 0 || !isQuote(line[index]) || isInsideWord(line, index)) return -1
        val others = quoteBalance(line, index, -1)
        return if (others.count == 0 || (others.unmatchedClosers > 0 && others.unclosedOpeners == 0)) index else -1
    }

    private fun leadingQuoteIsDisplacedClosing(line: CharSequence): Boolean {
        val end = line.contentEnd()
        val index = line.skip(0, end) { isBoundaryPunctuation(it) || it.isBlankOrBidi() }
        if (index >= end || isInsideWord(line, index)) return false
        if (isApostrophe(line[index])) return countApostrophesOutsideWords(line, end) == 1
        if (!isQuote(line[index])) return false
        val others = quoteBalance(line, end, index)
        return others.count == 0 || (others.unclosedOpeners > 0 && others.unmatchedClosers == 0)
    }

    private fun countApostrophesOutsideWords(line: CharSequence, end: Int) =
        (0 until end).count { isApostrophe(line[it]) && !isInsideWord(line, it) }

    private class QuoteBalance(val count: Int, val unmatchedClosers: Int, val unclosedOpeners: Int)

    private fun quoteBalance(line: CharSequence, end: Int, skip: Int): QuoteBalance {
        var count = 0
        var unmatched = 0
        var openers = 0
        for (i in 0 until end) {
            if (i == skip || !isQuote(line[i]) || isInsideWord(line, i)) continue
            count++
            when {
                looksLikeOpeningQuote(line, i) -> openers++
                looksLikeClosingQuote(line, i) -> if (openers > 0) openers-- else unmatched++
            }
        }
        return QuoteBalance(count, unmatched, openers)
    }

    // Tatweel (U+0640) is classified as a letter but acts as a prefix before opening quotes (لـ"...").
    private fun isInsideWord(line: CharSequence, i: Int) =
        i > 0 && i + 1 < line.length &&
            line[i - 1].isLetter() && line[i - 1] != TATWEEL &&
            line[i + 1].isLetter() && line[i + 1] != TATWEEL

    private fun looksLikeOpeningQuote(line: CharSequence, i: Int): Boolean {
        if (i + 1 >= line.length) return false
        if (i > 0 && line[i - 1].isLetterOrDigit() && line[i - 1] != TATWEEL) return false
        val next = line.skip(i + 1, line.length) {
            it == '!' || it == '?' || it == '\u061F' || it == ELLIPSIS || it == '.' ||
                it == '(' || it == '[' || it == '{' || it == '«'
        }
        return next < line.length && line[next].isLetterOrDigit() && line[next] != TATWEEL
    }

    private fun looksLikeClosingQuote(line: CharSequence, i: Int) = i > 0 && !line[i - 1].isWhitespace()

    private fun restoreTrailingLatinSegment(line: CharSequence, numbersMoved: Boolean): CharSequence? {
        findDecorationFrame(line)?.let { frame ->
            val repaired = restoreTrailingLatinSegment(line.subSequence(frame.first, frame.last + 1), numbersMoved) ?: return null
            return buildLike(line) {
                put(line, 0, frame.first)
                append(repaired)
                put(line, frame.last + 1, line.length)
            }
        }
        val restStart = skipNonStrongRtl(line, 0, line.length)
        if (restStart == 0 || restStart >= line.length) return null
        val segmentEnd = line.skipBack(restStart, 0) { it.isWhitespace() || isDash(it) }
        if (segmentEnd == 0 || (segmentEnd until restStart).none { line[it].isWhitespace() }) return null
        if (isDash(line[0]) || (0 until segmentEnd).none { line[it].isLetter() }) return null

        val rest = applyBoundaryRules(line.subSequence(restStart, line.length), numbersMoved)
        val punctuationEnd = line.skip(0, segmentEnd) { isSentencePunctuation(it) }
        return buildLike(line) {
            append(rest)
            put(line, segmentEnd, restStart)
            put(line, punctuationEnd, segmentEnd)
            put(line, 0, punctuationEnd)
        }
    }

    private fun findDecorationFrame(line: CharSequence): IntRange? {
        fun decoration(c: Char) = c.isWhitespace() || isDash(c) || c in "=<>*~_|#"
        val end = line.contentEnd()
        val start = line.skip(0, end) { decoration(it) }
        val last = line.skipBack(end, start) { decoration(it) } - 1
        if (start >= last + 1) return null
        val hasPrefix = (0 until start).any { !line[it].isWhitespace() }
        val hasSuffix = (last + 1 until end).any { !line[it].isWhitespace() }
        return if (hasPrefix && hasSuffix) start..last else null
    }

    private class Run(val start: Int, val end: Int, val isRtl: Boolean)

    private fun reorderMixedRuns(line: CharSequence): CharSequence? {
        val end = line.contentEnd()
        val coreStart = line.skip(0, end) { it.isWhitespace() || isDash(it) }
        val coreEnd = line.skipBack(end, coreStart) { it.isWhitespace() || isDash(it) }
        if (coreStart == coreEnd) return null
        if ((0 until coreStart).any { isDash(line[it]) } != (coreEnd until end).any { isDash(line[it]) }) return null

        val runs = splitIntoRuns(line, coreStart, coreEnd)
        if (runs.size < 3 || !runs.first().isRtl || !runs.last().isRtl) return null
        return buildLike(line) {
            put(line, 0, coreStart)
            for (i in runs.indices.reversed()) {
                val part = line.subSequence(runs[i].start, runs[i].end)
                append(if (runs[i].isRtl) moveLeadingPunctuationToEnd(part, allowLeadingGuillemet = false) else part)
                if (i > 0) put(line, runs[i - 1].end, runs[i].start)
            }
            put(line, coreEnd, line.length)
        }
    }

    private fun splitIntoRuns(line: CharSequence, start: Int, end: Int): List<Run> {
        val runs = ArrayList<Run>()
        var i = start
        while (i < end) {
            if (line[i].isWhitespace()) {
                i++
                continue
            }
            val wordStart = i
            i = line.skip(i, end) { !it.isWhitespace() }
            val word = line.subSequence(wordStart, i)
            val isRtl = containsStrongRtl(word)
            val isLatin = !isRtl && word.any { it.isLetter() }
            val last = runs.lastOrNull()
            when {
                last != null && (!isRtl && !isLatin || last.isRtl == isRtl) ->
                    runs[runs.size - 1] = Run(last.start, i, last.isRtl)
                else -> runs.add(Run(wordStart, i, isRtl))
            }
        }
        return runs
    }

    private fun balancedOuterQuoteInner(line: CharSequence): CharSequence? {
        val end = line.contentEnd()
        if (end < 3 || !isQuote(line[0]) || !isQuote(line[end - 1])) return null
        if (isInsideWord(line, end - 1) || quoteBalance(line, end - 1, 0).count != 0) return null
        return line.subSequence(1, end - 1)
    }

    private fun repairOuterQuotePair(line: CharSequence, numbersMoved: Boolean): CharSequence? {
        val inner = balancedOuterQuoteInner(line) ?: return null
        val repaired = applyBoundaryRules(inner, numbersMoved)
        if (repaired === inner) return null
        val end = line.contentEnd()
        return buildLike(line) {
            put(line, 0, 1)
            append(repaired)
            put(line, end - 1, line.length)
        }
    }

    private fun repairPunctuation(line: CharSequence, numbersMoved: Boolean): CharSequence {
        var source = line
        if (hasDashAtBothEnds(line)) {
            source = swapDashWithFollowingPunctuation(line)
            if (source === line) return swapAsymmetricEdgeDashes(line, numbersMoved) ?: line
        }
        return moveTrailingDashToFront(source, numbersMoved)
            ?: keepLeadingDashAndMovePunctuation(source, numbersMoved)
            ?: moveLeadingPunctuationToEnd(source, numbersMoved = numbersMoved)
    }

    private fun swapAsymmetricEdgeDashes(line: CharSequence, numbersMoved: Boolean): CharSequence? {
        val end = line.contentEnd()
        val leadStart = line.skip(0, end) { it.isBlankOrBidi() }
        val leadEnd = line.skip(leadStart, end) { isDash(it) }
        val trailEnd = line.skipBack(end, leadEnd) { it.isBlankOrBidi() }
        val trailStart = line.skipBack(trailEnd, leadEnd) { isDash(it) }
        if (leadEnd - leadStart < 2 || trailEnd - trailStart != 1) return null
        val bodyStart = line.skip(leadEnd, trailStart) { it.isWhitespace() }
        val bodyEnd = line.skipBack(trailStart, bodyStart) { it.isWhitespace() }
        if (bodyStart >= bodyEnd) return null
        val fixedBody = repairDashBody(line.subSequence(bodyStart, bodyEnd), numbersMoved, allowDash = false)
        return buildLike(line, cr = true) {
            put(line, trailStart, trailEnd)
            put(line, bodyEnd, trailStart)
            append(fixedBody)
            put(line, leadEnd, bodyStart)
            put(line, leadStart, leadEnd)
        }
    }

    private fun repairDashBody(body: CharSequence, numbersMoved: Boolean, allowDash: Boolean): CharSequence =
        repairOuterQuotePair(body, numbersMoved)
            ?: restoreTrailingDisplacedOpeningBracket(body, numbersMoved)
            ?: moveLeadingPunctuationToEnd(body, allowDash = allowDash, numbersMoved = numbersMoved)

    private fun keepLeadingDashAndMovePunctuation(line: CharSequence, numbersMoved: Boolean): CharSequence? {
        val end = line.contentEnd()
        val dash = line.skip(0, end) { it.isBlankOrBidi() }
        if (dash >= end || !isDash(line[dash]) || hasDashAtBothEnds(line)) return null
        val bodyStart = line.skip(dash + 1, end) { it.isWhitespace() }
        if (bodyStart >= end) return null
        val body = line.subSequence(bodyStart, end)
        val fixedBody = repairDashBody(body, numbersMoved, allowDash = false)
        if (fixedBody === body) return null
        return buildLike(line, cr = true) {
            put(line, 0, bodyStart)
            append(fixedBody)
        }
    }

    private fun swapDashWithFollowingPunctuation(line: CharSequence): CharSequence {
        val end = line.contentEnd()
        val dash = line.skip(0, end) { it.isBlankOrBidi() }
        if (dash >= end || !isDash(line[dash])) return line
        val punctuationStart = line.skip(dash + 1, end) { it.isWhitespace() }
        val loneApostrophe = countApostrophesOutsideWords(line, end) == 1
        val punctuationEnd = line.skip(punctuationStart, end) { isSentencePunctuation(it) || (loneApostrophe && isApostrophe(it)) }
        if (punctuationEnd == punctuationStart) return line
        return buildLike(line) {
            put(line, 0, dash)
            put(line, punctuationStart, punctuationEnd)
            put(line, dash + 1, punctuationStart)
            put(line, dash, dash + 1)
            put(line, punctuationEnd, line.length)
        }
    }

    private fun moveTrailingDashToFront(line: CharSequence, numbersMoved: Boolean): CharSequence? {
        val end = line.contentEnd()
        if (end <= 1 || !isDash(line[end - 1]) || isDash(line[0]) || isDash(line[end - 2])) return null
        val dash = end - 1
        val bodyEnd = line.skipBack(dash, 0) { it.isWhitespace() }
        val bodyStart = if (bodyEnd < dash) line.skip(0, bodyEnd) { it.isWhitespace() } else 0
        return buildLike(line, cr = true) {
            put(line, dash, dash + 1)
            put(line, bodyEnd, dash)
            append(repairDashBody(line.subSequence(bodyStart, bodyEnd), numbersMoved, allowDash = true))
        }
    }

    // Excludes '«' so logical multi-line quotes stay untouched in MIXED_BOUNDARY tracks.
    private fun leadingBracketIsDisplacedClosing(line: CharSequence, end: Int): Boolean =
        leadingOpenBracketIsDisplacedClosing(line, end, '(', ')') ||
            leadingOpenBracketIsDisplacedClosing(line, end, '[', ']') ||
            leadingOpenBracketIsDisplacedClosing(line, end, '{', '}')

    private fun leadingOpenBracketIsDisplacedClosing(
        line: CharSequence,
        end: Int,
        open: Char,
        close: Char,
        skipQuotes: Boolean = false
    ): Boolean {
        val runEnd = line.skip(0, end) { isBoundaryPunctuation(it) || it.isBlankOrBidi() || (skipQuotes && isQuote(it)) }
        if ((0 until runEnd).none { line[it] == open }) return false
        var openers = 0
        var unmatched = 0
        for (i in 0 until end) when {
            line[i] == open && i >= runEnd -> openers++
            line[i] == close -> if (openers > 0) openers-- else unmatched++
        }
        val restHasBrackets = (runEnd until end).any { line[it] == open || line[it] == close }
        return unmatched == 0 && (openers > 0 || !restHasBrackets)
    }

    private fun moveLeadingPunctuationToEnd(
        line: CharSequence,
        allowDash: Boolean = false,
        allowLeadingGuillemet: Boolean = true,
        numbersMoved: Boolean = false
    ): CharSequence {
        val end = line.contentEnd()
        if (end == 0) return line

        val quotesMovable = leadingQuoteIsDisplacedClosing(line)
        val parenMovable = leadingOpenBracketIsDisplacedClosing(line, end, '(', ')', skipQuotes = quotesMovable)
        val squareMovable = leadingOpenBracketIsDisplacedClosing(line, end, '[', ']', skipQuotes = quotesMovable)
        val curlyMovable = leadingOpenBracketIsDisplacedClosing(line, end, '{', '}', skipQuotes = quotesMovable)
        val guillemetMovable = allowLeadingGuillemet &&
            leadingOpenBracketIsDisplacedClosing(line, end, '«', '»', skipQuotes = quotesMovable)
        fun movableQuote(c: Char) = quotesMovable && (isQuote(c) || isApostrophe(c))
        fun mirroredOpenOrNull(c: Char): Char? = when {
            c == '(' && parenMovable -> ')'
            c == '[' && squareMovable -> ']'
            c == '{' && curlyMovable -> '}'
            c == '«' && guillemetMovable -> '»'
            else -> null
        }
        fun movable(c: Char) = when {
            c == '(' -> parenMovable
            c == '[' -> squareMovable
            c == '{' -> curlyMovable
            c == '«' -> guillemetMovable
            allowDash && isDash(c) -> true
            else -> isBoundaryPunctuation(c) || movableQuote(c)
        }

        var runEnd = 0
        var hasPunctuation = false
        while (runEnd < end) {
            val c = line[runEnd]
            if (movable(c)) hasPunctuation = true else if (!c.isBlankOrBidi()) break
            runEnd++
        }
        if (!hasPunctuation || runEnd >= end) return line

        val body = line.subSequence(runEnd, end)
        val repairedBody = if (allowLeadingGuillemet) repairOuterQuotePair(body, numbersMoved) else null
        val spaceStart = line.skipBack(runEnd, 0) { it.isWhitespace() }
        return buildLike(line, cr = true) {
            if (repairedBody != null) append(repairedBody) else put(line, runEnd, end)
            for (i in runEnd - 1 downTo 0) {
                val mirrored = mirroredOpenOrNull(line[i])
                if (movableQuote(line[i])) put(line, i, i + 1) else if (mirrored != null) append(mirrored)
            }
            put(line, spaceStart, runEnd)
            for (i in 0 until runEnd) {
                if (mirroredOpenOrNull(line[i]) == null && movable(line[i]) && !movableQuote(line[i])) put(line, i, i + 1)
            }
        }
    }

    private fun restoreDoubleDash(line: CharSequence, numbersMoved: Boolean): CharSequence? {
        val end = line.contentEnd()
        if (end < 3 || !isDash(line[0])) return null
        val second = line.skip(1, end) { it.isBlankOrBidi() }
        if (second >= end || !isDash(line[second]) || hasDashAtBothEnds(line)) return null
        if (second == 1) {
            val dashEnd = line.skip(0, end) { isDash(it) }
            if (dashEnd >= end) return null
            val fixedBody = repairDashBody(line.subSequence(dashEnd, end), numbersMoved, allowDash = false)
            return buildLike(line, cr = true) {
                append(fixedBody)
                put(line, 0, dashEnd)
            }
        }
        return buildLike(line, cr = true) {
            put(line, second, end)
            append(' ')
            put(line, 0, 1)
        }
    }

    private fun restoreLeadingRun(line: CharSequence): CharSequence? {
        val end = line.contentEnd()
        fun edge(c: Char) = c.isWhitespace() || isDash(c) || isBidiControl(c)
        val coreStart = line.skip(0, end) { edge(it) }
        val coreEnd = line.skipBack(end, coreStart) { edge(it) }
        if (coreStart == coreEnd || line[coreEnd - 1].isDigit()) return null

        val framed = hasDashAtBothEnds(line)
        val core = if (framed) line.subSequence(coreStart, coreEnd) else line
        if (leadingNumberEnd(core) == -1 || isPhoneLikeNumber(core)) return null
        val moved = moveLeadingRunToEnd(core)
        if (moved === core) return line
        return if (framed) {
            buildLike(line) {
                put(line, 0, coreStart)
                append(moved)
                put(line, coreEnd, line.length)
            }
        } else {
            moved
        }
    }

    private fun moveLeadingRunToEnd(line: CharSequence): CharSequence {
        val end = line.contentEnd()
        var runEnd = 0
        while (runEnd < end) {
            val c = line[runEnd]
            val inRun = isBoundaryPunctuation(c) || isDash(c) || c.isDigit() || c.isBlankOrBidi() || c in "\u066B\u066C"
            if (!inRun) break
            if (c == '«' && hasMatchingCloser(line, runEnd, end, '«', '»')) break
            runEnd++
        }
        if (runEnd == 0 || runEnd >= end) return line

        val chunks = ArrayList<IntRange>()
        var i = 0
        while (i < runEnd) {
            val c = line[i]
            when {
                isBidiControl(c) -> i++
                c.isDigit() -> {
                    val start = i++
                    while (i < runEnd && (
                            line[i].isDigit() ||
                                (isNumberSeparator(line[i]) && i + 1 < runEnd && line[i + 1].isDigit())
                            )
                    ) i++
                    chunks.add(start until i)
                }
                else -> chunks.add(i until ++i)
            }
        }
        if (chunks.isEmpty()) return line

        return buildLike(line, cr = true) {
            put(line, runEnd, end)
            for (chunk in chunks.asReversed()) {
                val c = line[chunk.first]
                when {
                    chunk.last > chunk.first -> put(line, chunk.first, chunk.last + 1)
                    c == '(' -> append(')')
                    c == ')' -> append('(')
                    c == '«' -> append('»')
                    c == '»' -> append('«')
                    else -> put(line, chunk.first, chunk.first + 1)
                }
            }
        }
    }

    private class VisualSegment(val start: Int, val end: Int, val isLtrRun: Boolean)

    private fun reverseFullVisualLine(line: CharSequence, reverseDigits: Boolean): CharSequence {
        val segments = splitVisualSegments(line)
        val out = StringBuilder(line.length)
        for (idx in segments.indices.reversed()) {
            val seg = segments[idx]
            if (seg.isLtrRun) {
                val raw = line.subSequence(seg.start, seg.end).toString()
                if (reverseDigits && raw.none(::isAsciiLetter) && raw.any(::isAsciiDigit)) {
                    out.append(reverseAsciiNumbers(raw))
                } else {
                    out.append(raw)
                }
            } else {
                var i = seg.end
                while (i > seg.start) {
                    val cp = Character.codePointBefore(line, i)
                    i -= Character.charCount(cp)
                    out.appendCodePoint(mirrorCodePoint(cp))
                }
            }
        }
        return out.toString()
    }

    private fun splitVisualSegments(line: CharSequence): List<VisualSegment> {
        val out = ArrayList<VisualSegment>()
        var i = 0
        while (i < line.length) {
            if (isLtrRunStart(line[i])) {
                val start = i
                var lastAlnumEnd = i + 1
                i++
                while (i < line.length) {
                    val c = line[i]
                    if (isLtrRunStart(c)) {
                        i++
                        lastAlnumEnd = i
                    } else if (isLtrInternalConnector(c)) {
                        i++
                    } else {
                        break
                    }
                }
                out.add(VisualSegment(start, lastAlnumEnd, isLtrRun = true))
                i = lastAlnumEnd
            } else {
                val start = i
                while (i < line.length && !isLtrRunStart(line[i])) {
                    val cp = Character.codePointAt(line, i)
                    i += Character.charCount(cp)
                }
                out.add(VisualSegment(start, i, isLtrRun = false))
            }
        }
        return out
    }

    private fun isLtrRunStart(c: Char): Boolean = isAsciiLetter(c) || isAsciiDigit(c)

    private fun isLtrInternalConnector(c: Char): Boolean =
        c == ' ' || c == '\'' || c == '.' || c == ',' || c == ':' || c == '/' ||
            c == '-' || c == '_' || c == '@' || c == '?' || c == '=' || c == '&' ||
            c == '#' || c == '%' || c == '+'

    private fun mirrorCodePoint(cp: Int): Int = when (cp) {
        '('.code -> ')'.code
        ')'.code -> '('.code
        '['.code -> ']'.code
        ']'.code -> '['.code
        '{'.code -> '}'.code
        '}'.code -> '{'.code
        '<'.code -> '>'.code
        '>'.code -> '<'.code
        '«'.code -> '»'.code
        '»'.code -> '«'.code
        '‹'.code -> '›'.code
        '›'.code -> '‹'.code
        else -> cp
    }

    // 1:1 same-width NFKC on Arabic presentation forms only (keeps spans/offsets and ﷺ/﷽/Latin intact).
    private fun normalizeArabicPresentationForms(text: CharSequence): CharSequence {
        if (text is Spanned) {
            return normalizeArabicPresentationFormsSpanned(text)
        }
        var out: StringBuilder? = null
        var copied = 0
        var i = 0

        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            val width = Character.charCount(cp)

            if (isArabicPresentationForm(cp)) {
                val cached = singleCharPresentationReplacement(cp, width)
                if (cached.isNotEmpty()) {
                    val target = out ?: StringBuilder(text.length).also { out = it }
                    target.append(text, copied, i)
                    target.append(cached)
                    copied = i + width
                }
            }

            i += width
        }

        val target = out ?: return text
        target.append(text, copied, text.length)
        return target.toString()
    }

    private fun normalizeArabicPresentationFormsSpanned(text: Spanned): CharSequence {
        var ssb: SpannableStringBuilder? = null
        var testBuf: ReplaceableAppendable? = null
        var i = 0

        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            val width = Character.charCount(cp)

            if (isArabicPresentationForm(cp)) {
                val cached = singleCharPresentationReplacement(cp, width)
                if (cached.isNotEmpty()) {
                    val factory = spannedBuilderFactory
                    if (factory != null) {
                        val target = testBuf ?: (factory.invoke() as ReplaceableAppendable).also {
                            it.append(text)
                            testBuf = it
                        }
                        target.replaceRange(i, i + width, cached)
                    } else {
                        val target = ssb ?: SpannableStringBuilder(text).also { ssb = it }
                        target.replace(i, i + width, cached)
                    }
                }
            }

            i += width
        }

        return testBuf ?: ssb ?: text
    }

    private fun singleCharPresentationReplacement(cp: Int, width: Int): String =
        presentationFormCache.getOrPut(cp) {
            val normalized = Normalizer.normalize(
                String(Character.toChars(cp)),
                Normalizer.Form.NFKC
            )
            if (normalized.codePointCount(0, normalized.length) == 1 &&
                normalized.length == width &&
                normalized.codePointAt(0) != cp
            ) {
                normalized
            } else {
                ""
            }
        }

    private fun isArabicPresentationForm(cp: Int): Boolean =
        cp in 0xFB50..0xFDFF || cp in 0xFE70..0xFEFE

    private fun containsArabicPresentationForm(text: CharSequence): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            if (isArabicPresentationForm(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    private fun hasMatchingCloser(line: CharSequence, openIndex: Int, end: Int, open: Char, close: Char): Boolean {
        var depth = 0
        for (i in openIndex until end) {
            when (line[i]) {
                open -> depth++
                close -> {
                    depth--
                    if (depth == 0) return true
                }
            }
        }
        return false
    }

    private fun leadingNumberEnd(line: CharSequence): Int {
        val start = line.skip(0, line.length) { !it.isLetterOrDigit() }
        var i = start
        while (i < line.length && (
                line[i].isDigit() ||
                    (isNumberSeparator(line[i]) && i > start && line.getOrNull(i + 1)?.isDigit() == true)
                )
        ) i++
        return if (i > start) i else -1
    }

    private fun isPhoneLikeNumber(line: CharSequence): Boolean {
        val start = line.skip(0, line.length) { !it.isLetterOrDigit() }
        val end = leadingNumberEnd(line)
        return end != -1 && (start until end).any { isDash(line[it]) } && end < line.length && isDash(line[end])
    }

    private fun hasDashAtBothEnds(line: CharSequence): Boolean {
        val start = line.skip(0, line.length) { it.isBlankOrBidi() }
        val end = line.skipBack(line.length, start) { it.isBlankOrBidi() } - 1
        return start < end && isDash(line[start]) && isDash(line[end])
    }

    internal fun containsStrongRtl(text: CharSequence): Boolean {
        var hasHighChar = false
        for (i in text.indices) {
            if (text[i].code >= 0x0590) {
                hasHighChar = true
                break
            }
        }
        if (!hasHighChar) return false

        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            if (isStrongRtl(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    private fun isStrongRtlAt(text: CharSequence, index: Int): Boolean {
        if (index < 0 || index >= text.length) return false
        return isStrongRtl(Character.codePointAt(text, index))
    }

    private fun hasStrongRtl(text: CharSequence, from: Int, to: Int): Boolean {
        var i = from.coerceAtLeast(0)
        val end = to.coerceAtMost(text.length)
        while (i < end) {
            val cp = Character.codePointAt(text, i)
            if (isStrongRtl(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    private fun skipNonStrongRtl(text: CharSequence, from: Int, to: Int): Int {
        var i = from
        while (i < to) {
            val cp = Character.codePointAt(text, i)
            if (isStrongRtl(cp)) return i
            i += Character.charCount(cp)
        }
        return to
    }

    private fun isStrongRtl(cp: Int): Boolean {
        if (cp == BOM.code) return false
        return when (Character.getDirectionality(cp)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> true
            Character.DIRECTIONALITY_UNDEFINED -> isKnownRtlScriptBlock(cp)
            else -> false
        }
    }

    // Fallback for newer RTL scripts undefined on older Android APIs; excludes U+FEFF (BOM).
    private fun isKnownRtlScriptBlock(cp: Int): Boolean =
        cp in 0x0590..0x05FF || cp in 0x0600..0x06FF || cp in 0x0700..0x074F ||
            cp in 0x0750..0x077F || cp in 0x0780..0x07BF || cp in 0x07C0..0x07FF ||
            cp in 0x0800..0x083F || cp in 0x0840..0x085F || cp in 0x0860..0x086F ||
            cp in 0x0870..0x089F || cp in 0x08A0..0x08FF || cp in 0xFB1D..0xFB4F ||
            cp in 0xFB50..0xFDFF || cp in 0xFE70..0xFEFE || cp in 0x10800..0x1083F ||
            cp in 0x10840..0x1085F || cp in 0x10860..0x1087F || cp in 0x10880..0x108AF ||
            cp in 0x108E0..0x108FF || cp in 0x10900..0x1091F || cp in 0x10920..0x1093F ||
            cp in 0x10980..0x1099F || cp in 0x109A0..0x109FF || cp in 0x10A00..0x10A5F ||
            cp in 0x10A60..0x10A7F || cp in 0x10A80..0x10A9F || cp in 0x10AC0..0x10AFF ||
            cp in 0x10B00..0x10B3F || cp in 0x10B40..0x10B5F || cp in 0x10B60..0x10B7F ||
            cp in 0x10B80..0x10BAF || cp in 0x10C00..0x10C4F || cp in 0x10D00..0x10D3F ||
            cp in 0x10E80..0x10EBF || cp in 0x10EC0..0x10EFF || cp in 0x10F00..0x10F2F ||
            cp in 0x10F30..0x10F6F || cp in 0x10F70..0x10FAF || cp in 0x10FB0..0x10FDF ||
            cp in 0x10FE0..0x10FFF || cp in 0x1E800..0x1E8DF || cp in 0x1E900..0x1E95F ||
            cp in 0x1EC70..0x1ECBF || cp in 0x1ED00..0x1ED4F || cp in 0x1EE00..0x1EEFF

    private const val DASHES = "-\u05BE\u2010\u2011\u2013\u2014\u2015"
    private const val SENTENCE = ".,?!:;\u2026\u05C3\u060C\u061B\u061F\u06D4"

    private fun isSentencePunctuation(c: Char): Boolean = c in SENTENCE
    private fun isBoundaryPunctuation(c: Char): Boolean = c in SENTENCE || c == '(' || c == '[' || c == '{' || c == '«' || isClosingBracket(c)
    private fun isDash(c: Char): Boolean = c in DASHES
    private fun isClosingBracket(c: Char): Boolean = c == ')' || c == ']' || c == '}' || c == '»'
    private fun isQuote(c: Char): Boolean = c in "\"\u05F4\u201C\u201D"
    private fun isApostrophe(c: Char): Boolean = c in "'\u05F3\u2019"
    private fun isAsciiDigit(c: Char): Boolean = c in '0'..'9'
    private fun isAsciiLetter(c: Char): Boolean = c in 'A'..'Z' || c in 'a'..'z'
    private fun isNumberSeparator(c: Char): Boolean = c in ",.:/\u066B\u066C" || isDash(c)

    private fun isBidiControl(c: Char): Boolean =
        c == LRM || c == RLM || c == ALM || c == BOM ||
            c in LRE..RLO || c in LRI..PDI

    private fun Char.isBlankOrBidi(): Boolean = isWhitespace() || isBidiControl(this)

    private inline fun CharSequence.skip(from: Int, to: Int, keep: (Char) -> Boolean): Int {
        var i = from
        while (i < to && keep(this[i])) i++
        return i
    }

    private inline fun CharSequence.skipBack(from: Int, floor: Int, keep: (Char) -> Boolean): Int {
        var i = from
        while (i > floor && keep(this[i - 1])) i--
        return i
    }

    private fun CharSequence.startsWith(prefix: String, offset: Int): Boolean =
        offset + prefix.length <= length && prefix.indices.all { this[offset + it] == prefix[it] }

    private fun CharSequence.hasCr(): Boolean = lastOrNull() == CR

    private fun CharSequence.contentEnd(): Int = if (hasCr()) length - 1 else length

    private fun previousCodePoint(text: CharSequence, beforeIndex: Int): Int {
        if (beforeIndex <= 0) return -1
        return Character.codePointBefore(text, beforeIndex)
    }

    // Uses subSequence instead of stdlib CharSequence.lines() to preserve Spanned styling.
    private fun splitLinesPreservingSpans(text: CharSequence): List<CharSequence> {
        var lineCount = 1
        for (i in text.indices) if (text[i] == LF) lineCount++
        if (lineCount == 1) return listOf(text)

        val parts = ArrayList<CharSequence>(lineCount)
        var start = 0
        for (i in text.indices) {
            if (text[i] == LF) {
                parts.add(text.subSequence(start, i))
                start = i + 1
            }
        }
        parts.add(text.subSequence(start, text.length))
        return parts
    }

    private fun newBuilder(source: CharSequence, extra: Int = 0): Appendable =
        if (source is Spanned) {
            spannedBuilderFactory?.invoke() ?: SpannableStringBuilder()
        } else {
            StringBuilder(source.length + extra)
        }

    private fun finish(builder: Appendable): CharSequence = when (builder) {
        is StringBuilder -> builder.toString()
        is CharSequence -> builder
        else -> builder.toString()
    }

    private inline fun buildLike(source: CharSequence, cr: Boolean = false, block: Appendable.() -> Unit): CharSequence {
        val out = newBuilder(source)
        out.block()
        if (cr && source.hasCr()) out.append(CR)
        return finish(out)
    }

    private fun Appendable.put(source: CharSequence, start: Int, end: Int) {
        append(source.subSequence(start, end))
    }
}
