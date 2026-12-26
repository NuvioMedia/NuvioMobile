package com.nuvio.app.features.autosync

import com.nuvio.app.features.audiosync.binarySearchCompat
import com.nuvio.app.features.player.SubtitleSyncCue
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Check cue starts independently of duration overlap. Dense dialogue can give a good
 * activity score even when a scene was cut and an entire section is several seconds off.
 */
internal object AutoSyncLocalAlignment {
    private const val MIN_CUES = 400
    private const val RADIUS_MS = 90_000
    private const val BIN_MS = 100
    private const val TOLERANCE_MS = 300L
    private const val MIN_STEP_MS = 1_500L
    private const val PLATEAU_MERGE_MS = 650L
    private const val MAX_SECTIONS = 4
    private const val MIN_SECTION_CUES = 25
    private const val MIN_WEAK_RUN = 3
    private const val MAX_WEAK_SPREAD_MS = 2_000L
    private const val MIN_DISPLACEMENT_MS = 4_500L
    const val WEAK_CUT_REJECTION = "inconsistent local timing across sections"

    // A median group residual above this suggests the global fit hides a local shift.
    private const val LOOSE_RESIDUAL_MS = 260.0

    private val standardScales = doubleArrayOf(
        1.0, 24.0 / 23.976, 23.976 / 24.0,
        25.0 / 23.976, 23.976 / 25.0, 25.0 / 24.0, 24.0 / 25.0,
    )

    // Reuse the histogram across windows. Only the full scan consults weaker peaks,
    // and only to veto a fit. They never become repair or drift anchors.
    private class PeakBuffer {
        val bins = IntArray(2 * RADIUS_MS / BIN_MS + 1)
        var best = 0

        fun tentativeShift(count: Int): Long? {
            val votes = bins[best]
            if (votes < count * 0.30) return null
            if (bins.indices.any { abs(it - best) >= 10 && bins[it] > votes - count * 0.05 }) return null
            // Tied bins outside this neighbourhood already failed the margin check.
            var last = minOf(best + 9, bins.lastIndex)
            while (bins[last] != votes) last--
            return (best + last).toLong() * BIN_MS / 2 - RADIUS_MS
        }
    }

    private data class Probe(
        val startIndex: Int,
        val endIndex: Int,
        val shiftMs: Long,
    )

    private class Plateau(
        var firstIndex: Int,
        var lastEndIndex: Int,
        val shifts: MutableList<Long>,
    ) {
        fun representativeShift(): Long {
            val sorted = shifts.sorted()
            return sorted[sorted.size / 2]
        }
    }

    fun validate(
        reference: List<SubtitleSyncCue>,
        target: List<SubtitleSyncCue>,
        result: AutoSyncTimelineRetimeResult,
        estimatedEnds: Set<Long>,
        cancellationCheck: (() -> Unit)?,
    ): AutoSyncTimelineRetimeResult {
        if (target.size < MIN_CUES || reference.size < MIN_CUES || result.activityScore < 0.55) return result
        val starts = LongArray(reference.size) { reference[it].startTimeMs }
        val checked = checkTransform(reference, target, starts, result, estimatedEnds, cancellationCheck)
        // A span-derived scale can absorb cuts. Retry nearby standard frame rates,
        // only replacing a result when the corrected timeline passes every gate.
        // A loose delay-only fit already gets a full affine retry in evaluatePair.
        // Weak evidence must not add another sweep through standard scales.
        val looseAffine = checked.alignmentSource == "activity-correlation" &&
            checked.medianGroupResidualMs > LOOSE_RESIDUAL_MS
        if (looseAffine || (!checked.confident && checked.rejectReason != WEAK_CUT_REJECTION)) {
            // Two 15-second edits distort an episode's span ratio much more than a movie's.
            val span = (target.last().startTimeMs - target.first().startTimeMs).coerceAtLeast(1)
            val rateWindow = (35_000.0 / span).coerceIn(0.006, 0.016)
            for (scale in standardScales) {
                val difference = abs(result.alignmentScale - scale)
                if (difference < 0.00001 || difference > rateWindow) continue
                val retry = checkTransform(
                    reference, target, starts, result.copy(confident = false, alignmentScale = scale),
                    estimatedEnds, cancellationCheck,
                )
                if (retry.confident) return retry
            }
        }
        return checked
    }

    private fun checkTransform(
        reference: List<SubtitleSyncCue>,
        target: List<SubtitleSyncCue>,
        starts: LongArray,
        result: AutoSyncTimelineRetimeResult,
        estimatedEnds: Set<Long>,
        cancellationCheck: (() -> Unit)?,
    ): AutoSyncTimelineRetimeResult {
        val mapped = LongArray(target.size) {
            (target[it].startTimeMs * result.alignmentScale + result.alignmentInterceptMs).roundToLong()
        }
        val window = minOf(120, target.size / 5)
        val buffer = PeakBuffer()
        fun accountForAnchors(offset: Long, safeIndex: Int, count: Int): Long {
            // Group anchoring may already have absorbed a small local shift. Compare
            // against the final cue times before treating it as conflicting evidence.
            if (abs(offset) >= MIN_STEP_MS && result.confident) {
                val corrected = (safeIndex until safeIndex + count).count { i ->
                    abs(result.cues[i].startTimeMs - mapped[i] - offset) <= TOLERANCE_MS
                }
                if (corrected >= count * 0.55) return 0L
            }
            return offset
        }

        fun peakAt(index: Int, count: Int = window): Long? {
            val safeIndex = index.coerceIn(0, (target.size - count).coerceAtLeast(0))
            val offset = peak(starts, mapped, safeIndex, count, cancellationCheck, buffer) ?: return null
            return accountForAnchors(offset, safeIndex, count)
        }

        val first = peakAt(0) ?: peak(starts, mapped, 0, window / 2, cancellationCheck, buffer)
        val last = peakAt(target.size - window)
            ?: peak(starts, mapped, target.size - window / 2, window / 2, cancellationCheck, buffer)
        val middle = peakAt((target.size - window) / 2)
        val fastPeaks = listOfNotNull(first, middle, last)

        // Fast path: confident match with consistent start, middle, and end and tight residual.
        if (result.confident &&
            first != null &&
            middle != null &&
            last != null &&
            fastPeaks.all { abs(it) < MIN_STEP_MS } &&
            result.medianGroupResidualMs <= LOOSE_RESIDUAL_MS
        ) {
            return result
        }

        // Scan across the whole timeline with 13 evenly spaced windows so cuts anywhere
        // (early intro, short middle act, or late act) have clean interior probes.
        val probeCount = 13
        val probeWindow = minOf(80, maxOf(35, target.size / 14))
        val probes = ArrayList<Probe>(probeCount)
        val tentative = if (result.confident && result.medianGroupResidualMs > LOOSE_RESIDUAL_MS &&
            (result.alignmentSource == "activity-correlation" || result.alignmentSource == "delay-only-validated")
        ) arrayOfNulls<Long>(probeCount) else null
        for (p in 0 until probeCount) {
            val startIdx = if (p == probeCount - 1) {
                target.size - probeWindow
            } else {
                ((target.size - probeWindow).toLong() * p / (probeCount - 1)).toInt()
            }
            val full = peakAt(startIdx, probeWindow)
            if (tentative != null) {
                tentative[p] = full ?: buffer.tentativeShift(probeWindow)?.let {
                    accountForAnchors(it, startIdx, probeWindow)
                }
            }
            val found = full
                ?: if (p == 0) peakAt(0, maxOf(30, probeWindow / 2))
                else if (p == probeCount - 1) peakAt(target.size - maxOf(30, probeWindow / 2), maxOf(30, probeWindow / 2))
                else null
            if (found != null) {
                probes += Probe(startIdx, startIdx + probeWindow, found)
            }
        }

        val allShifts = probes.map { it.shiftMs } + fastPeaks
        val hasStep = allShifts.any { abs(it) >= MIN_STEP_MS }

        if (!hasStep) {
            // Even below 1.5s, a gradual drift wave can push P90 over 1s when residual is loose.
            if (result.confident &&
                result.medianGroupResidualMs > LOOSE_RESIDUAL_MS &&
                probes.size >= 5
            ) {
                val minShift = probes.minOf { it.shiftMs }
                val maxShift = probes.maxOf { it.shiftMs }
                if (maxShift - minShift >= 500L) {
                    correctDrift(reference, target, starts, mapped, result, estimatedEnds, cancellationCheck)
                        ?.takeIf { it.medianGroupResidualMs + 60.0 < result.medianGroupResidualMs }
                        ?.let { return it }
                }
            }
            if (tentative != null && contradictsGlobalFit(tentative)) {
                return result.copy(confident = false, rejectReason = WEAK_CUT_REJECTION)
            }
            return result
        }

        // Smooth gradual drift check (no sharp jump between adjacent probes).
        val smoothDrift = result.confident &&
            probes.size >= 4 &&
            probes.all { abs(it.shiftMs) <= 5_000L } &&
            (1 until probes.size).all { abs(probes[it].shiftMs - probes[it - 1].shiftMs) <= 1_500L }
        if (smoothDrift) {
            correctDrift(reference, target, starts, mapped, result, estimatedEnds, cancellationCheck)
                ?.let { return it }
            // If every interior probe stayed below MIN_STEP_MS and no adjacent probes jumped,
            // only an edge window drifted slightly; keep the already-confident DP alignment
            // rather than falsely rejecting a smooth track.
            if (probes.all { abs(it.shiftMs) < MIN_STEP_MS } &&
                result.alignmentSource == "activity-correlation"
            ) {
                return result
            }
        }

        // Never apply a global fit contradicted by a distinct, well-supported local delay.
        fun reject() = result.copy(confident = false, rejectReason = "inconsistent local timing")

        // Cluster consecutive probes into constant-offset plateaus (up to 4 sections = 3 cuts).
        val rawPlateaus = mutableListOf<Plateau>()
        for (probe in probes) {
            val current = rawPlateaus.lastOrNull()
            if (current != null && abs(probe.shiftMs - current.representativeShift()) <= PLATEAU_MERGE_MS) {
                current.lastEndIndex = maxOf(current.lastEndIndex, probe.endIndex)
                current.shifts += probe.shiftMs
            } else {
                rawPlateaus += Plateau(probe.startIndex, probe.endIndex, mutableListOf(probe.shiftMs))
            }
        }

        fun attemptPlateauList(candidatePlateaus: List<Plateau>): AutoSyncTimelineRetimeResult? {
            if (candidatePlateaus.size !in 2..MAX_SECTIONS) return null
            val shifts = LongArray(candidatePlateaus.size) { candidatePlateaus[it].representativeShift() }
            // Require a net timeline shift across the film (reject a contradictory middle-only bump
            // where start and end already agree).
            if (abs(shifts.first() - shifts.last()) < MIN_STEP_MS) return null
            for (k in 1 until shifts.size) {
                if (abs(shifts[k] - shifts[k - 1]) < MIN_STEP_MS) return null
            }
            val searchRanges = Array(shifts.size - 1) { k ->
                val lo = if (k == 0) 0 else candidatePlateaus[k - 1].lastEndIndex.coerceAtMost(candidatePlateaus[k].firstIndex)
                val hi = if (k == shifts.size - 2) target.size else candidatePlateaus[k + 1].lastEndIndex
                lo to hi
            }
            return repairPlateaus(
                reference = reference,
                target = target,
                starts = starts,
                mapped = mapped,
                result = result,
                estimatedEnds = estimatedEnds,
                shifts = shifts,
                searchRanges = searchRanges,
                minSectionSize = MIN_SECTION_CUES,
                cancellationCheck = cancellationCheck,
            )
        }

        attemptPlateauList(rawPlateaus)?.let { return it }

        // If a single noisy transition probe split an otherwise clean 2- or 3-plateau movie
        // (e.g. an extra 1-probe cluster right next to a cut), retry with multi-probe plateaus
        // (keeping the first/last edge plateaus so early intro or late outro cuts still work).
        if (rawPlateaus.size > 2) {
            val pruned = rawPlateaus.filterIndexed { idx, plateau ->
                plateau.shifts.size >= 2 || idx == 0 || idx == rawPlateaus.lastIndex
            }
            if (pruned.size in 2 until rawPlateaus.size) {
                attemptPlateauList(pruned)?.let { return it }
            }
            val majorOnly = rawPlateaus.filter { it.shifts.size >= 2 }
            if (majorOnly.size in 2 until rawPlateaus.size) {
                attemptPlateauList(majorOnly)?.let { return it }
            }
        }

        return tryClassicCutRepair(
            reference, target, starts, mapped, result, estimatedEnds,
            first, middle, last, window, cancellationCheck,
        ) ?: reject()
    }

    // One run must agree with the fit, the other must be consistently far away.
    // Allow one inconclusive window (e.g. straddling a cut), never a gradual ramp.
    private fun contradictsGlobalFit(shifts: Array<Long?>): Boolean {
        for (start in 0..shifts.size - 2 * MIN_WEAK_RUN) {
            val startsAligned = abs(shifts[start] ?: continue) < MIN_STEP_MS
            var low = Long.MAX_VALUE
            var high = Long.MIN_VALUE
            var seen = 0
            var missed = false
            for (i in start until shifts.size) {
                val shift = shifts[i]
                if (shift == null) {
                    if (missed) break
                    missed = true
                    continue
                }
                val expectAligned = if (seen < MIN_WEAK_RUN) startsAligned else !startsAligned
                if (expectAligned) {
                    if (abs(shift) >= MIN_STEP_MS) break
                } else {
                    if (abs(shift) < MIN_DISPLACEMENT_MS) break
                    low = minOf(low, shift)
                    high = maxOf(high, shift)
                    if (high - low > MAX_WEAK_SPREAD_MS) break
                }
                if (++seen == 2 * MIN_WEAK_RUN) return true
            }
        }
        return false
    }

    private fun tryClassicCutRepair(
        reference: List<SubtitleSyncCue>,
        target: List<SubtitleSyncCue>,
        starts: LongArray,
        mapped: LongArray,
        result: AutoSyncTimelineRetimeResult,
        estimatedEnds: Set<Long>,
        first: Long?,
        middle: Long?,
        last: Long?,
        window: Int,
        cancellationCheck: (() -> Unit)?,
    ): AutoSyncTimelineRetimeResult? {
        if (first == null || last == null || abs(first - last) < MIN_STEP_MS) return null
        val twoCuts = middle != null && minOf(abs(middle - first), abs(middle - last)) >= MIN_STEP_MS
        if (!twoCuts && middle != null && minOf(abs(middle - first), abs(middle - last)) > 600) return null
        val shifts = if (twoCuts) longArrayOf(first, checkNotNull(middle), last) else longArrayOf(first, last)
        val searchRanges = Array(shifts.size - 1) { k ->
            val lo = if (k == 0) 0 else target.size / 2
            val hi = if (twoCuts && k == 0) target.size / 2 else target.size
            lo to hi
        }
        return repairPlateaus(
            reference = reference,
            target = target,
            starts = starts,
            mapped = mapped,
            result = result,
            estimatedEnds = estimatedEnds,
            shifts = shifts,
            searchRanges = searchRanges,
            minSectionSize = window / 2,
            cancellationCheck = cancellationCheck,
        )
    }

    private fun repairPlateaus(
        reference: List<SubtitleSyncCue>,
        target: List<SubtitleSyncCue>,
        starts: LongArray,
        mapped: LongArray,
        result: AutoSyncTimelineRetimeResult,
        estimatedEnds: Set<Long>,
        shifts: LongArray,
        searchRanges: Array<Pair<Int, Int>>,
        minSectionSize: Int,
        cancellationCheck: (() -> Unit)?,
    ): AutoSyncTimelineRetimeResult? {
        val deltas = LongArray(shifts.size) { ((shifts[it] - shifts[0]) / result.alignmentScale).roundToLong() }
        val boundaries = IntArray(shifts.size + 1)
        boundaries[shifts.size] = target.size
        for (section in 1 until shifts.size) {
            val (rawLo, rawHi) = searchRanges[section - 1]
            val lo = maxOf(rawLo, boundaries[section - 1])
            val hi = minOf(rawHi, target.size)
            if (hi - lo < minSectionSize * 2) return null
            boundaries[section] = findBoundary(
                starts, mapped, target, lo, hi, shifts[section - 1], shifts[section],
                deltas[section] - deltas[section - 1], cancellationCheck,
            ) ?: return null
            val split = boundaries[section]
            val deltaStep = deltas[section] - deltas[section - 1]
            // For positive cuts (inserted footage), preserve cue order on one-frame rounding.
            if (deltaStep >= 0L) {
                val earliest = target[split - 1].endTimeMs + deltas[section - 1] - target[split].startTimeMs
                deltas[section] = maxOf(deltas[section], earliest)
            }
        }
        for (section in shifts.indices) {
            if (boundaries[section + 1] - boundaries[section] < minSectionSize) return null
        }

        var section = 0
        var clampedCount = 0
        var prevStart = 0L
        val adjusted = ArrayList<SubtitleSyncCue>(target.size)
        for (i in target.indices) {
            if (i == boundaries[section + 1]) section++
            val cue = target[i]
            val delta = deltas[section]
            val rawStart = cue.startTimeMs + delta
            val rawEnd = cue.endTimeMs + delta
            val start = maxOf(rawStart, prevStart)
            if (start != rawStart) clampedCount++
            val end = maxOf(rawEnd, start + 1L)
            prevStart = start
            adjusted += if (start == cue.startTimeMs && end == cue.endTimeMs) {
                cue
            } else {
                cue.copy(startTimeMs = start, endTimeMs = end)
            }
        }
        // Allow bounded clamping proportional to any removed-scene gap (e.g. a 10â€“45s cut
        // containing cues not present in the video); full AutoSyncTimelineRetimer.retime
        // still enforces all coverage and cost gates on the resulting timeline.
        val totalNegativeCutMs = (1 until deltas.size).sumOf { k ->
            (deltas[k - 1] - deltas[k]).coerceAtLeast(0L)
        }
        val maxAllowedClamped = maxOf(8, (totalNegativeCutMs / 1_500L).toInt().coerceAtMost(35))
        if (clampedCount > maxAllowedClamped) return null

        // Run all original confidence gates again. No recursive local search.
        val verified = AutoSyncTimelineRetimer.retime(
            reference, adjusted, 1.0, 0.0, discoverAlignment = true,
            referenceEstimatedEndStartsMs = estimatedEnds,
            cancellationCheck = cancellationCheck,
        ) ?: return null
        if (!verified.confident) return null
        for (part in shifts.indices) {
            val checkStart = boundaries[part]
            val checkEnd = boundaries[part + 1] - 1
            for (i in intArrayOf(checkStart, checkEnd)) {
                // Allow cues immediately inside a removed-scene join to have been clamped.
                if (part > 0 && deltas[part] < deltas[part - 1] && i == checkStart) continue
                val actual = adjusted[i].startTimeMs * verified.alignmentScale + verified.alignmentInterceptMs
                if (abs(actual - mapped[i] - shifts[part]) > 750) return null
            }
        }
        return verified.copy(
            alignmentSource = "verified-edit",
            edits = (1 until shifts.size).map { part ->
                AutoSyncTimingEdit(target[boundaries[part]].startTimeMs, deltas[part] * verified.alignmentScale)
            },
            cues = verified.cues.mapIndexed { i, cue ->
                cue.copy(originalStartTimeMs = target[i].startTimeMs, originalEndTimeMs = target[i].endTimeMs)
            },
        )
    }

    // Maximize agreement on both sides. A boundary must preserve cue order and
    // have independent support in every block, including those next to the cut.
    private fun findBoundary(
        starts: LongArray,
        mapped: LongArray,
        target: List<SubtitleSyncCue>,
        from: Int,
        until: Int,
        before: Long,
        after: Long,
        delta: Long,
        cancellationCheck: (() -> Unit)?,
    ): Int? {
        val votes = IntArray(until - from)
        var score = 0
        var best = 0
        var strictSplit = -1
        var fallbackSplit = -1
        for (i in from until until) {
            if (i % 128 == 0) cancellationCheck?.invoke()
            val vote = hit(starts, mapped[i] + before) - hit(starts, mapped[i] + after)
            votes[i - from] = vote
            score += vote
            if (score > best) {
                best = score
                strictSplit = -1
                fallbackSplit = -1
            }
            if (score == best && i < until - 1) {
                if (strictSplit < 0 && target[i + 1].startTimeMs + delta + 42 >= target[i].endTimeMs) {
                    strictSplit = i + 1
                }
                if (fallbackSplit < 0 && delta < 0L) {
                    fallbackSplit = i + 1
                }
            }
        }
        val split = if (strictSplit >= 0) strictSplit else fallbackSplit
        if (split - from < MIN_SECTION_CUES || until - split < MIN_SECTION_CUES) return null
        fun supported(start: Int, end: Int, sign: Int): Boolean {
            val blocks = maxOf(1, (end - start) / 60)
            for (block in 0 until blocks) {
                val lo = start + (end - start) * block / blocks
                val hi = start + (end - start) * (block + 1) / blocks
                var evidence = 0
                for (i in lo until hi) evidence += votes[i - from] * sign
                if (evidence < (hi - lo) * 0.20) return false
            }
            return true
        }
        return split.takeIf { supported(from, split, 1) && supported(split, until, -1) }
    }

    /** A slowly changing residual needs several anchors, not a single jump. */
    private fun correctDrift(
        reference: List<SubtitleSyncCue>,
        target: List<SubtitleSyncCue>,
        starts: LongArray,
        mapped: LongArray,
        result: AutoSyncTimelineRetimeResult,
        estimatedEnds: Set<Long>,
        cancellationCheck: (() -> Unit)?,
    ): AutoSyncTimelineRetimeResult? {
        val blocks = (target.size / 60).coerceIn(5, 30)
        val anchors = mutableListOf<Pair<Int, Long>>()
        val buffer = PeakBuffer()
        for (block in 0 until blocks) {
            val lo = block * target.size / blocks
            val hi = (block + 1) * target.size / blocks
            val shift = peak(starts, mapped, lo, hi - lo, cancellationCheck, buffer) ?: continue
            val index = (lo + hi) / 2
            if (abs(shift) > 5_000L || index - (anchors.lastOrNull()?.first ?: 0) > 260) return null
            if (anchors.isNotEmpty() && abs(shift - anchors.last().second) > 1_400L) return null
            anchors += index to shift
        }
        if (anchors.size < blocks * 0.75 || anchors.first().first > 80 ||
            target.size - anchors.last().first > 80
        ) return null

        var next = 0
        val adjusted = target.mapIndexed { i, cue ->
            while (next < anchors.lastIndex && anchors[next].first < i) next++
            val (right, b) = anchors[next]
            val (left, a) = anchors[maxOf(0, next - 1)]
            val fraction = (i - left).toDouble() / maxOf(1, right - left)
            val delta = ((a + (b - a) * fraction.coerceIn(0.0, 1.0)) / result.alignmentScale).roundToLong()
            cue.copy(startTimeMs = cue.startTimeMs + delta, endTimeMs = cue.endTimeMs + delta)
        }
        if (adjusted.first().startTimeMs < 0 ||
            (1 until adjusted.size).any { adjusted[it].startTimeMs < adjusted[it - 1].startTimeMs }
        ) return null
        val verified = AutoSyncTimelineRetimer.retime(
            reference, adjusted, 1.0, 0.0, discoverAlignment = true,
            referenceEstimatedEndStartsMs = estimatedEnds,
            cancellationCheck = cancellationCheck,
        ) ?: return null
        if (!verified.confident || anchors.any { (i, shift) ->
                abs(adjusted[i].startTimeMs * verified.alignmentScale +
                    verified.alignmentInterceptMs - mapped[i] - shift) > 500
            }
        ) return null
        return verified.copy(
            alignmentSource = "verified-drift",
            cues = verified.cues.mapIndexed { i, cue ->
                cue.copy(originalStartTimeMs = target[i].startTimeMs, originalEndTimeMs = target[i].endTimeMs)
            },
        )
    }

    private fun hit(starts: LongArray, time: Long): Int {
        val i = starts.binarySearchCompat(time - TOLERANCE_MS)
        if (i >= 0) return 1
        val next = -i - 1
        return if (next < starts.size && starts[next] <= time + TOLERANCE_MS) 1 else 0
    }

    private fun peak(
        starts: LongArray,
        mapped: LongArray,
        from: Int,
        count: Int,
        cancellationCheck: (() -> Unit)?,
        buffer: PeakBuffer,
    ): Long? {
        if (count < 10 || from < 0 || from + count > mapped.size) return null
        // Count each target cue at most once per 500 ms window, even for stacked captions.
        val bins = buffer.bins
        bins.fill(0)
        for (i in from until from + count) {
            if (i % 32 == 0) cancellationCheck?.invoke()
            val lower = mapped[i] - RADIUS_MS
            val pos = starts.binarySearchCompat(lower)
            var j = if (pos >= 0) pos else -pos - 1
            var previous = -1
            while (j < starts.size && starts[j] <= mapped[i] + RADIUS_MS) {
                val bin = ((starts[j++] - lower + BIN_MS / 2) / BIN_MS).toInt()
                val end = minOf(bin + 2, bins.lastIndex)
                // Record the boundaries of each new range instead of incrementing
                // all five bins for every reference cue in the search radius.
                val start = maxOf(bin - 2, previous + 1)
                if (start <= end) {
                    bins[start]++
                    if (end < bins.lastIndex) bins[end + 1]--
                }
                previous = end
            }
        }
        // Recover the vote counts and retain the first maximum, as in maxBy.
        var best = 0
        var votes = 0
        for (i in bins.indices) {
            votes += bins[i]
            bins[i] = votes
            if (votes > bins[best]) best = i
        }
        buffer.best = best
        if (bins[best] < count * 0.55) return null
        if (bins.indices.any { abs(it - best) >= 10 && bins[it] >= bins[best] - count * 0.15 }) return null
        val last = bins.indexOfLast { it == bins[best] }
        val coarse = (best + last).toLong() * BIN_MS / 2 - RADIUS_MS
        // The histogram locates the peak cheaply. Use one nearest start per cue
        // to refine its position without carrying bin rounding across a cut.
        val offsets = LongArray(count)
        var matches = 0
        for (i in from until from + count) {
            val time = mapped[i] + coarse
            val pos = starts.binarySearchCompat(time)
            val right = if (pos >= 0) pos else -pos - 1
            val nearest = when {
                right == 0 -> starts.first()
                right == starts.size -> starts.last()
                time - starts[right - 1] < starts[right] - time -> starts[right - 1]
                else -> starts[right]
            }
            if (abs(nearest - time) <= TOLERANCE_MS) offsets[matches++] = nearest - mapped[i]
        }
        if (matches == 0) return null
        offsets.sort(0, matches)
        // Keep the modal bin for independently authored tracks with diffuse starts.
        // Only a tight cluster provides better precision than the histogram.
        val median = offsets[matches / 2]
        val tight = (0 until matches).count { abs(offsets[it] - median) <= 60 }
        return if (tight >= matches * 0.70) median else coarse
    }
}
