package com.nuvio.app.features.audiosync

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Finds where a subtitle file lines up with detected speech.
 *
 * For each candidate playback-rate ratio the subtitle track is rendered to the 32 ms speech grid
 * and the masked Pearson correlation against speech probability is computed for every lag with
 * edge sums or FFTs. The mapping is media time = subtitle time * scale + shift.
 */
internal object SubtitleAudioAligner {
    /** Common frame-rate mismatches between subtitle and video releases. 1.0 must stay first. */
    val CANDIDATE_SCALES = doubleArrayOf(
        1.0,
        24_000.0 / 23_976.0,
        23_976.0 / 24_000.0,
        25.0 / 23.976,
        23.976 / 25.0,
        25.0 / 24.0,
        24.0 / 25.0,
    )

    /**
     * Silero reacts ~45 ms after speech starts and trails off after it ends, and subtitles usually
     * lead speech slightly, so the raw correlation peak sits this much after the subtitle author's
     * intended timing. Swept on 10 offline corpora (about 590 subtitles): at 100 ms, 27 synced files
     * showed lines over 250 ms after the release's own subtitle against 6 early; at 200 ms, 10 late
     * against 8 early, 15 more within 250 ms, and no more locks on other films' subtitles.
     */
    const val DETECTOR_BIAS_MS = 200.0

    /** Excluded neighbourhood around the peak when measuring how much it stands out. */
    private const val PROMINENCE_EXCLUSION_MS = 2_500.0

    /** Peaks this close to either end of the searched shift range are flagged as unreliable. */
    const val EDGE_MARGIN_MS = 1_500.0

    /** Searches over at most this many lags (about ±4 s) skip the FFTs; see [accumulateIntervalTerms]. */
    private const val INTERVAL_MAX_LAGS = 256

    // A 30 s spot spans ~938 frames. For longer audio FFT cost grows more slowly than edge sums.
    private const val EDGE_MAX_FRAMES = 2_048

    /** Keeps a mistaken ~0.1% ratio from winning on noise over the plain 1.0 hypothesis. */
    private const val SCALE_PREFERENCE_MARGIN = 0.01

    data class Estimate(
        val scale: Double,
        val shiftMs: Double,
        /** Pearson correlation at the peak. */
        val peak: Double,
        /** Peak minus the best correlation more than 2.5 s away from it. */
        val prominence: Double,
        val analysedSeconds: Double,
        val speechSeconds: Double,
        val cueCount: Int,
        /** True when the peak sits at the edge of the searched range, so it may not be a real maximum. */
        val atSearchEdge: Boolean = false,
        /**
         * Peak minus the best competing alignment: the highest correlation outside the peak's own
         * lobe. Dialogue lines last seconds, so the correlation falls off slowly around a true
         * match; [prominence] compares the peak with that slope 2.5 s away and so stays low for real
         * matches, while this compares it with another, separate peak.
         */
        val separation: Double = prominence,
    )

    /**
     * @param probabilities speech probability per frame starting at [fromFrame], NaN when unknown.
     * @param minShiftMs lowest shift considered; together with [maxShiftMs] bounds the lag search.
     */
    fun estimate(
        probabilities: FloatArray,
        fromFrame: Int,
        track: SubtitleSpeechTrack,
        scales: DoubleArray = CANDIDATE_SCALES,
        minShiftMs: Double,
        maxShiftMs: Double,
        /** Latency of the speech detector; 0 when [probabilities] is not detector output. */
        detectorBiasMs: Double = DETECTOR_BIAS_MS,
    ): Estimate? = estimate(listOf(SpeechSegment(fromFrame, probabilities)), track, scales, minShiftMs, maxShiftMs, detectorBiasMs)

    /** Like the single-array form, over separate stretches of known speech (see [SpeechTimeline.segments]). */
    fun estimate(
        segments: List<SpeechSegment>,
        track: SubtitleSpeechTrack,
        scales: DoubleArray = CANDIDATE_SCALES,
        minShiftMs: Double,
        maxShiftMs: Double,
        detectorBiasMs: Double = DETECTOR_BIAS_MS,
    ): Estimate? = prepare(segments, minShiftMs, maxShiftMs, detectorBiasMs)?.estimate(track, scales)

    fun prepare(
        probabilities: FloatArray,
        fromFrame: Int,
        minShiftMs: Double,
        maxShiftMs: Double,
        detectorBiasMs: Double = DETECTOR_BIAS_MS,
    ): PreparedSpeech? = prepare(listOf(SpeechSegment(fromFrame, probabilities)), minShiftMs, maxShiftMs, detectorBiasMs)

    /**
     * Prepares the speech side once so several subtitle files can be scored against the same
     * audio. The correlation terms are sums over frames, so
     * separate stretches are processed on their own and their terms added: exactly the result of
     * one array covering all of them, at the cost of only the known audio. Null when there is too
     * little known speech.
     */
    fun prepare(
        segments: List<SpeechSegment>,
        minShiftMs: Double,
        maxShiftMs: Double,
        detectorBiasMs: Double = DETECTOR_BIAS_MS,
        perWindowCenter: Boolean = false,
    ): PreparedSpeech? {
        val frameMs = SpeechTimeline.FRAME_DURATION_MS
        val minLag = (minShiftMs + detectorBiasMs).roundToInt().floorDiv(frameMs.toInt())
        val maxLag = (maxShiftMs + detectorBiasMs).roundToInt().floorDiv(frameMs.toInt()) + 1
        val lagCount = maxLag - minLag + 1

        val activeSegments = if (perWindowCenter) splitIntoWindows(segments) else segments

        // One mean and norm over every known frame (or per-window mean when perWindowCenter is set).
        var count = 0
        var sum = 0.0
        for (segment in activeSegments) {
            var segKnown = 0
            var segSum = 0.0
            for (p in segment.probabilities) if (!p.isNaN()) {
                segKnown++
                segSum += p
            }
            if (perWindowCenter && segKnown < 2) continue
            count += segKnown
            sum += segSum
        }
        if (count < 2) return null
        val globalMean = sum / count
        var energy = 0.0
        var speechSeconds = 0.0
        val parts = ArrayList<Part>(activeSegments.size)
        for (segment in activeSegments) {
            val n = segment.probabilities.size
            if (n == 0) continue
            var segKnown = 0
            var segSum = 0.0
            for (p in segment.probabilities) if (!p.isNaN()) {
                segKnown++
                segSum += p
            }
            if (segKnown == 0) continue
            if (perWindowCenter && segKnown < 2) continue
            val mean = if (perWindowCenter) segSum / segKnown else globalMean
            // g covers frames [fromFrame - maxLag, fromFrame + n - minLag).
            val gLength = n + lagCount - 1
            if (lagCount <= INTERVAL_MAX_LAGS) {
                // Few lags: running sums of the audio side replace the transforms (see accumulateIntervalTerms).
                val centered = DoubleArray(n + 1)
                val mask = DoubleArray(n + 1)
                var known = 0
                for (i in 0 until n) {
                    val p = segment.probabilities[i]
                    var c = 0.0
                    if (!p.isNaN()) {
                        c = p - mean
                        energy += c * c
                        speechSeconds += p * frameMs / 1_000.0
                        known++
                    }
                    centered[i + 1] = centered[i] + c
                    mask[i + 1] = mask[i] + if (p.isNaN()) 0.0 else 1.0
                }
                if (known == 0) continue
                parts += Part(null, centered, mask, n, segment.fromFrame, gLength, knownCount = known)
                continue
            }
            if (n <= EDGE_MAX_FRAMES) {
                val runs = knownRuns(segment.probabilities)
                if (runs != null) {
                    if (runs.isEmpty()) continue
                    val reversed = DoubleArray(n)
                    for (i in 0 until n) {
                        val p = segment.probabilities[i]
                        if (p.isNaN()) continue
                        val c = p - mean
                        reversed[n - i - 1] = c
                        energy += c * c
                        speechSeconds += p * frameMs / 1_000.0
                    }
                    parts += Part(null, reversed, DoubleArray(0), n, segment.fromFrame, gLength, runs, knownCount = segKnown)
                    continue
                }
            }
            // Lags k < lagCount only read g[i + k] with i < n, so i + k < gLength: no wrap-around.
            val size = Fft.sizeFor(gLength)
            // The general masked path packs the mask into the imaginary channel. For a few
            // runs the mask is summed directly, so the transform holds just centered speech.
            val audioRe = DoubleArray(size)
            val audioIm = DoubleArray(size)
            var known = 0
            for (i in 0 until n) {
                val p = segment.probabilities[i]
                if (p.isNaN()) continue
                val c = p - mean
                audioRe[i] = c
                energy += c * c
                speechSeconds += p * frameMs / 1_000.0
                known++
            }
            if (known == 0) continue
            val runs = if (known == n) emptyList() else knownRuns(segment.probabilities)
            if (runs == null) {
                for (i in 0 until n) if (!segment.probabilities[i].isNaN()) audioIm[i] = 1.0
            }
            val fft = Fft.of(size)
            fft.transform(audioRe, audioIm)
            parts += Part(fft, audioRe, audioIm, n, segment.fromFrame, gLength, runs, knownCount = known)
        }
        if (energy <= 1e-9 || parts.isEmpty()) return null
        return PreparedSpeech(parts, count, sqrt(energy), speechSeconds, minLag, maxLag, detectorBiasMs, perWindowCenter)
    }

    /** Splits long continuous segments into ~30 s windows so silent openings cannot dominate the mean. */
    private fun splitIntoWindows(segments: List<SpeechSegment>): List<SpeechSegment> {
        val out = ArrayList<SpeechSegment>(segments.size)
        val chunk = WINDOW_CHUNK_FRAMES
        for (segment in segments) {
            val n = segment.probabilities.size
            if (n <= chunk * 3 / 2) {
                out += segment
                continue
            }
            var pos = 0
            while (pos < n) {
                val remaining = n - pos
                val take = if (remaining < chunk * 3 / 2) remaining else chunk
                out += SpeechSegment(segment.fromFrame + pos, segment.probabilities.copyOfRange(pos, pos + take))
                pos += take
            }
        }
        return out
    }

    private const val WINDOW_CHUNK_FRAMES = 938

    /** A few known runs are cheaper to sum directly. Fragmented masks use the general FFT. */
    private fun knownRuns(values: FloatArray): List<IntRange>? {
        val runs = ArrayList<IntRange>()
        var i = 0
        while (i < values.size) {
            if (values[i].isNaN()) {
                i++
                continue
            }
            if (runs.size == 8) return null
            val start = i
            while (i < values.size && !values[i].isNaN()) i++
            runs += start until i
        }
        return runs
    }

    /**
     * One stretch of speech. Without an FFT, narrow searches store centered and mask prefix
     * sums. Short wide searches store reversed centered audio in [audioRe] and use [runs]
     * for the mask. Unknown frames always contribute zero.
     */
    internal class Part(
        val fft: Fft?,
        val audioRe: DoubleArray,
        val audioIm: DoubleArray,
        val n: Int,
        val fromFrame: Int,
        val gLength: Int,
        /** Empty for continuous audio, null for fragmented masks or interval searches. */
        val runs: List<IntRange>? = null,
        val knownCount: Int = n,
    )

    /**
     * The speech side of a correlation, transformed once; see [prepare]. Correlations already
     * computed for a subtitle and ratio are kept, so asking again (another ratio subset, or a
     * narrower shift range) costs nothing. Not thread-safe.
     */
    class PreparedSpeech internal constructor(
        private val parts: List<Part>,
        private val count: Int,
        private val norm: Double,
        private val speechSeconds: Double,
        private val minLag: Int,
        private val maxLag: Int,
        private val detectorBiasMs: Double,
        private val perWindowCenter: Boolean = false,
    ) {
        // Dense dialogue can give unrelated scenes similar scores. In the fallback
        // search discount large offsets smoothly and prefer common release rates.
        // Keep this table out of the normal search and reuse it across the batch.
        private val offsetPenalties by lazy(LazyThreadSafetyMode.NONE) {
            DoubleArray(maxLag - minLag + 1) { i ->
                val offset = abs((maxLag - i) * SpeechTimeline.FRAME_DURATION_MS - detectorBiasMs)
                0.02 * kotlin.math.ln(1.0 + offset / 1_800.0)
            }
        }

        private fun ratePenalty(scale: Double): Double = when (scale) {
            1.0 -> 0.0
            25.0 / 23.976, 23.976 / 25.0 -> 0.025
            25.0 / 24.0, 24.0 / 25.0 -> 0.065
            else -> 0.045
        }

        // Search all rate/shift pairs together. A long opening without dialogue can make
        // coverage alone look good at many offsets. Line starts distinguish those offsets.
        fun jointMatch(
            track: SubtitleSpeechTrack,
            evidence: JointStarts,
            preferCommon: Boolean = false,
        ): JointMatch? {
            val starts = evidence.prepared
            require(minLag == starts.minLag && maxLag == starts.maxLag && detectorBiasMs == starts.detectorBiasMs)
            val scales = CANDIDATE_SCALES.toList()
            computeCorrelations(track, scales.filter { (track to it) !in correlations })
            // Only the current file needs its onset scores. Reuse the transform
            // and working buffers without keeping seven lag arrays per file.
            if (starts.correlations.size != scales.size || starts.correlations.keys.firstOrNull()?.first !== track.starts) {
                starts.correlations.clear()
                starts.computeCorrelations(track.starts, scales)
            }
            val penalties = if (preferCommon) offsetPenalties else null
            var top = 0.0
            var best = -1
            var rate = 0.0
            var overlap = 0.0
            var onset = 0.0
            var maxOverlap = 0.0
            var maxOnset = 0.0
            for (scale in scales) {
                val x = correlations.getValue(track to scale)
                val y = starts.correlations.getValue(track.starts to scale)
                val penalty = ratePenalty(scale)
                for (i in x.indices) {
                    if (x[i] > maxOverlap) maxOverlap = x[i]
                    if (y[i] > maxOnset) maxOnset = y[i]
                    val score = if (penalties == null) x[i] + y[i] else x[i] + 0.8 * y[i] - penalty - penalties[i]
                    if (score > top) {
                        top = score
                        best = i
                        rate = scale
                        overlap = x[i]
                        onset = y[i]
                    }
                }
            }
            if (best < 0) return null
            var rival = 0.0
            var family = 0.0
            for (scale in scales) {
                val x = correlations.getValue(track to scale)
                val y = starts.correlations.getValue(track.starts to scale)
                val penalty = ratePenalty(scale)
                for (i in x.indices) {
                    if (scale == rate && abs(i - best) * SpeechTimeline.FRAME_DURATION_MS <= 1_000.0) continue
                    val score = if (penalties == null) x[i] + y[i] else x[i] + 0.8 * y[i] - penalty - penalties[i]
                    if (score > rival) rival = score
                    if (abs(scale - rate) > 0.002 && score > family) family = score
                }
            }
            val shift = (maxLag - best) * SpeechTimeline.FRAME_DURATION_MS - detectorBiasMs
            return JointMatch(rate, shift, overlap, onset, top - rival, top - family, maxOverlap - overlap, maxOnset - onset)
        }

        // Use the ordinary sub-frame overlap timing when the two peaks agree. Prefer
        // the earlier of the two, since line starts can lead speech. Never jump to a
        // different dialogue line just because its coverage score was slightly higher.
        fun jointEstimate(
            track: SubtitleSpeechTrack,
            fit: JointMatch,
            allowWeakerOverlap: Boolean = false,
        ): Estimate? {
            val ordinary = estimate(track, doubleArrayOf(fit.scale)) ?: return null
            if (fit.shiftMs - ordinary.shiftMs in 0.0..400.0) return ordinary
            val frameMs = SpeechTimeline.FRAME_DURATION_MS
            val index = maxLag - ((fit.shiftMs + detectorBiasMs) / frameMs).roundToInt()
            val peak = correlationPeak(
                correlations.getValue(track to fit.scale), maxLag, fit.scale, frameMs, detectorBiasMs, index,
            ) ?: return null
            // Only independent scene or file support may overrule a better coverage peak.
            if (!allowWeakerOverlap && peak.separation < 0.0) return null
            return withEvidence(peak, track)
        }

        private val correlations = HashMap<Pair<SubtitleSpeechTrack, Double>, DoubleArray>()
        private val scratchBySize = HashMap<Int, Scratch>()

        private val renderBuffers = HashMap<Int, ArrayList<DoubleArray>>()

        private fun scratch(size: Int): Scratch = scratchBySize.getOrPut(size) { Scratch(size) }

        private fun renderBuffers(length: Int, count: Int): List<DoubleArray> {
            val buffers = renderBuffers.getOrPut(length) { ArrayList() }
            while (buffers.size < count) buffers += DoubleArray(length)
            return buffers
        }

        /**
         * Best mapping of [track] onto the prepared speech among [scales], with the shift searched
         * in [minShiftMs, maxShiftMs] (clipped to the prepared range; null keeps the full range).
         */
        fun estimate(
            track: SubtitleSpeechTrack,
            scales: DoubleArray = CANDIDATE_SCALES,
            minShiftMs: Double? = null,
            maxShiftMs: Double? = null,
        ): Estimate? {
            if (track.size == 0) return null
            val frameMs = SpeechTimeline.FRAME_DURATION_MS
            // Index k = maxLag - lag; a narrower shift range is a slice of the same lags.
            val rangeMaxLag = maxShiftMs?.let { (it + detectorBiasMs).roundToInt().floorDiv(frameMs.toInt()) + 1 }
                ?.coerceAtMost(maxLag) ?: maxLag
            val rangeMinLag = minShiftMs?.let { (it + detectorBiasMs).roundToInt().floorDiv(frameMs.toInt()) }
                ?.coerceAtLeast(minLag) ?: minLag
            if (rangeMinLag > rangeMaxLag) return null
            val fromIndex = maxLag - rangeMaxLag
            val toIndex = maxLag - rangeMinLag + 1
            var best: Estimate? = null
            var bestPeak = Double.NEGATIVE_INFINITY
            var unitScale: Estimate? = null
            // A ratio computed as e.g. 1.0 / (24000 / 23976) differs from the listed one in the last
            // bit; use the listed value so its cached correlation is reused instead of recomputed.
            val ratios = scales.map { s -> CANDIDATE_SCALES.firstOrNull { abs(it - s) < 1e-12 } ?: s }
            computeCorrelations(track, ratios.filter { (track to it) !in correlations }.distinct())
            for (scale in ratios) {
                val full = correlations.getValue(track to scale)
                val correlation = if (fromIndex == 0 && toIndex == full.size) full else full.copyOfRange(fromIndex, toIndex)
                val estimate = correlationPeak(correlation, rangeMaxLag, scale, frameMs, detectorBiasMs) ?: continue
                val complete = withEvidence(estimate, track)
                if (scale == 1.0) unitScale = complete
                if (complete.peak > bestPeak) {
                    bestPeak = complete.peak
                    best = complete
                }
            }
            val unit = unitScale
            if (unit != null && best != null && best !== unit && unit.peak >= best.peak - SCALE_PREFERENCE_MARGIN &&
                isNearUnit(best.scale)
            ) {
                return unit
            }
            return best
        }

        private fun withEvidence(estimate: Estimate, track: SubtitleSpeechTrack): Estimate {
            val frameMs = SpeechTimeline.FRAME_DURATION_MS
            val cues = parts.sumOf { part ->
                track.countCuesIn(
                    fromMs = part.fromFrame * frameMs,
                    toMs = (part.fromFrame + part.n) * frameMs,
                    scale = estimate.scale,
                    shiftMs = estimate.shiftMs,
                )
            }
            return estimate.copy(
                analysedSeconds = count * frameMs / 1_000.0,
                speechSeconds = speechSeconds,
                cueCount = cues,
            )
        }

        /**
         * Masked Pearson correlation of [track] at each of [scales] for every prepared lag (NaN
         * where undefined), added to the cache. For a small number of known runs, two ratios
         * share each transform and the mask terms come from per-run window sums.
         */
        private fun computeCorrelations(track: SubtitleSpeechTrack, scales: List<Double>) {
            if (scales.isEmpty()) return
            val lagCount = maxLag - minLag + 1
            val c1 = List(scales.size) { DoubleArray(lagCount) }
            val cm = List(scales.size) { DoubleArray(lagCount) }
            val cm2 = List(scales.size) { DoubleArray(lagCount) }
            val partCm = if (perWindowCenter) DoubleArray(lagCount) else null
            val partCm2 = if (perWindowCenter) DoubleArray(lagCount) else null
            for (part in parts) {
                // Only a pair of renderings is live at once, even for the full seven-rate search.
                val pair = renderBuffers(part.gLength, minOf(2, scales.size))
                val invPartKnown = 1.0 / part.knownCount
                for (first in scales.indices step 2) {
                    val last = minOf(first + 1, scales.lastIndex)
                    for (j in first..last) {
                        track.renderInto(pair[j - first], part.fromFrame - maxLag, scales[j])
                    }
                    val fft = part.fft
                    fun accumulateMasks(j: Int, fill: (DoubleArray, DoubleArray) -> Unit) {
                        if (partCm != null && partCm2 != null) {
                            partCm.fill(0.0)
                            partCm2.fill(0.0)
                            fill(partCm, partCm2)
                            addWindowVariance(cm[j], cm2[j], partCm, partCm2, invPartKnown)
                        } else {
                            fill(cm[j], cm2[j])
                        }
                    }
                    if (fft == null && part.runs != null) {
                        val buffers = scratch(part.gLength + 1)
                        for (j in first..last) {
                            val g = pair[j - first]
                            accumulateEdges(part.audioRe, g, lagCount, c1[j], buffers.a)
                            accumulateMasks(j) { m, m2 -> accumulateWindowSums(g, part, lagCount, m, m2, buffers) }
                        }
                    } else if (fft == null) {
                        for (j in first..last) {
                            accumulateMasks(j) { m, m2 -> accumulateIntervalTerms(part, pair[j - first], lagCount, c1[j], m, m2) }
                        }
                    } else if (part.runs != null) {
                        val second = last.takeIf { it != first }
                        accumulateCrossTerms(
                            part, pair[0], second?.let { pair[1] }, lagCount,
                            c1[first], second?.let(c1::get), scratch(fft.size),
                        )
                        // Reuse the inverse transform's storage for both prefix sums.
                        val prefix = scratch(maxOf(fft.size, part.gLength + 1))
                        for (j in first..last) {
                            accumulateMasks(j) { m, m2 -> accumulateWindowSums(pair[j - first], part, lagCount, m, m2, prefix) }
                        }
                    } else {
                        for (j in first..last) {
                            accumulateMasks(j) { m, m2 -> accumulateTerms(part, pair[j - first], lagCount, c1[j], m, m2, scratch(fft.size)) }
                        }
                    }
                }
            }
            for (j in scales.indices) {
                val result = c1[j]
                for (k in 0 until lagCount) {
                    val variance = if (perWindowCenter) cm2[j][k] else cm2[j][k] - cm[j][k] * cm[j][k] / count
                    result[k] = if (variance > 1e-6 * count && cm[j][k] > 0.5) {
                        result[k] / (norm * sqrt(variance))
                    } else Double.NaN
                }
                correlations[track to scales[j]] = result
            }
        }

        private fun addWindowVariance(
            sumG: DoubleArray,
            varG: DoubleArray,
            partCm: DoubleArray,
            partCm2: DoubleArray,
            invPartKnown: Double,
        ) {
            for (k in sumG.indices) {
                sumG[k] += partCm[k]
                val v = partCm2[k] - partCm[k] * partCm[k] * invPartKnown
                if (v > 0.0) varG[k] += v
            }
        }
    }

    /**
     * C(k) = sum_i audio[i] * g[i + k]. Compute C(0) directly. Each change of coverage
     * at frame j contributes (g[j] - g[j-1]) * audio[j-k] to C(k) - C(k-1). Reversing
     * audio lets both arrays stream forward. This includes fractional cue edges, overlaps,
     * and every lag. The caller computes the two mask terms over the same known frames.
     */
    private fun accumulateEdges(
        x: DoubleArray, g: DoubleArray, lagCount: Int, result: DoubleArray, delta: DoubleArray,
    ) {
        val n = x.size
        var sum = 0.0
        for (i in 0 until n) sum += x[n - 1 - i] * g[i]
        delta.fill(0.0, 0, lagCount)
        for (j in 1 until g.size) {
            val step = g[j] - g[j - 1]
            if (step == 0.0) continue
            val offset = n - 1 - j
            val end = minOf(j + 1, lagCount)
            for (k in maxOf(1, -offset) until end) delta[k] += step * x[offset + k]
        }
        for (k in 0 until lagCount) {
            sum += delta[k]
            result[k] += sum
        }
    }

    private fun isNearUnit(scale: Double): Boolean = abs(scale - 1.0) < 0.002

    private class Scratch(val size: Int) {
        val a by lazy(LazyThreadSafetyMode.NONE) { DoubleArray(size) }
        val b by lazy(LazyThreadSafetyMode.NONE) { DoubleArray(size) }
        val c by lazy(LazyThreadSafetyMode.NONE) { DoubleArray(size) }
        val d by lazy(LazyThreadSafetyMode.NONE) { DoubleArray(size) }
        val e by lazy(LazyThreadSafetyMode.NONE) { DoubleArray(size) }
        val f by lazy(LazyThreadSafetyMode.NONE) { DoubleArray(size) }
    }

    /**
     * Adds this stretch's correlation terms per lag: c1 = sum(centered * g), cm = sum(mask * g) and
     * cm2 = sum(mask * g^2), where index k = maxLag - lag.
     */
    private fun accumulateTerms(
        part: Part,
        g: DoubleArray,
        lagCount: Int,
        c1: DoubleArray,
        cm: DoubleArray,
        cm2: DoubleArray,
        scratch: Scratch,
    ) {
        val fft = part.fft!!
        val size = fft.size
        val audioRe = part.audioRe
        val audioIm = part.audioIm
        // Subtitle side, packed as (g + i * g^2).
        val subRe = scratch.a
        val subIm = scratch.b
        for (i in g.indices) {
            subRe[i] = g[i]
            subIm[i] = g[i] * g[i]
        }
        subRe.fill(0.0, g.size, size)
        subIm.fill(0.0, g.size, size)
        fft.transform(subRe, subIm)

        // Unpack X = FFT(centered), M = FFT(mask), G = FFT(g), G2 = FFT(g^2) from the packed spectra
        // and form conj(X) * G + i * conj(M) * G (-> c1 + i * cm) and conj(M) * G2 (-> cm2).
        val c1cmRe = scratch.c
        val c1cmIm = scratch.d
        val cm2Re = scratch.e
        val cm2Im = scratch.f
        for (k in 0 until size) {
            val j = if (k == 0) 0 else size - k
            val aRe = audioRe[k]; val aIm = audioIm[k]
            val aRej = audioRe[j]; val aImj = -audioIm[j]
            val xRe = 0.5 * (aRe + aRej); val xIm = 0.5 * (aIm + aImj)
            val mRe = 0.5 * (aIm - aImj); val mIm = -0.5 * (aRe - aRej)
            val sRe = subRe[k]; val sIm = subIm[k]
            val sRej = subRe[j]; val sImj = -subIm[j]
            val gRe = 0.5 * (sRe + sRej); val gIm = 0.5 * (sIm + sImj)
            val g2Re = 0.5 * (sIm - sImj); val g2Im = -0.5 * (sRe - sRej)
            // conj(X) * G
            val p1Re = xRe * gRe + xIm * gIm
            val p1Im = xRe * gIm - xIm * gRe
            // conj(M) * G
            val p2Re = mRe * gRe + mIm * gIm
            val p2Im = mRe * gIm - mIm * gRe
            c1cmRe[k] = p1Re - p2Im
            c1cmIm[k] = p1Im + p2Re
            cm2Re[k] = mRe * g2Re + mIm * g2Im
            cm2Im[k] = mRe * g2Im - mIm * g2Re
        }
        fft.transform(c1cmRe, c1cmIm, inverse = true)
        fft.transform(cm2Re, cm2Im, inverse = true)
        val inv = 1.0 / size
        for (k in 0 until lagCount) {
            c1[k] += c1cmRe[k] * inv
            cm[k] += c1cmIm[k] * inv
            cm2[k] += cm2Re[k] * inv
        }
    }

    /**
     * Adds sum(centered * g) per lag for one or two subtitle renderings [gA] and [gB] of a stretch
     * with unknown frames zeroed. Both share one forward and one inverse transform.
     */
    private fun accumulateCrossTerms(
        part: Part,
        gA: DoubleArray,
        gB: DoubleArray?,
        lagCount: Int,
        c1A: DoubleArray,
        c1B: DoubleArray?,
        scratch: Scratch,
    ) {
        val fft = part.fft!!
        val size = fft.size
        val audioRe = part.audioRe
        val audioIm = part.audioIm
        // Subtitle side, packed as (gA + i * gB).
        val subRe = scratch.a
        val subIm = scratch.b
        gA.copyInto(subRe)
        subRe.fill(0.0, gA.size, size)
        if (gB != null) {
            gB.copyInto(subIm)
            subIm.fill(0.0, gB.size, size)
        } else {
            subIm.fill(0.0)
        }
        fft.transform(subRe, subIm)
        // Both subtitle signals use the same real speech signal, so one complex product
        // conj(FFT(speech)) * FFT(gA + i*gB) yields their correlations in separate lanes.
        for (k in 0 until size) {
            val re = subRe[k]
            val im = subIm[k]
            subRe[k] = audioRe[k] * re + audioIm[k] * im
            subIm[k] = audioRe[k] * im - audioIm[k] * re
        }
        fft.transform(subRe, subIm, inverse = true)
        val inv = 1.0 / size
        for (k in 0 until lagCount) {
            c1A[k] += subRe[k] * inv
            c1B?.let { it[k] += subIm[k] * inv }
        }
    }

    /**
     * Sum coverage and squared coverage over known frames only, for every lag.
     */
    private fun accumulateWindowSums(
        g: DoubleArray, part: Part, lagCount: Int, cm: DoubleArray, cm2: DoubleArray, scratch: Scratch,
    ) {
        val prefix = scratch.a
        val prefixSquares = scratch.b
        prefix[0] = 0.0
        prefixSquares[0] = 0.0
        for (i in g.indices) {
            prefix[i + 1] = prefix[i] + g[i]
            prefixSquares[i + 1] = prefixSquares[i] + g[i] * g[i]
        }
        val runs = checkNotNull(part.runs)
        if (runs.isNotEmpty()) {
            for (run in runs) {
                val start = run.first
                val end = run.last + 1
                for (k in 0 until lagCount) {
                    cm[k] += prefix[k + end] - prefix[k + start]
                    cm2[k] += prefixSquares[k + end] - prefixSquares[k + start]
                }
            }
            return
        }
        val n = part.n
        for (k in 0 until lagCount) {
            cm[k] += prefix[k + n] - prefix[k]
            cm2[k] += prefixSquares[k + n] - prefixSquares[k]
        }
    }

    /**
     * The same terms as [accumulateTerms] for a stretch prepared without transforms. The rendered
     * subtitle is constant over runs of frames, so each run adds its value times a difference of
     * running sums per lag: work grows with runs times lags rather than with the stretch's length.
     */
    private fun accumulateIntervalTerms(part: Part, g: DoubleArray, lagCount: Int, c1: DoubleArray, cm: DoubleArray, cm2: DoubleArray) {
        val centered = part.audioRe
        val mask = part.audioIm
        val n = part.n
        var from = 0
        while (from < g.size) {
            val value = g[from]
            var to = from + 1
            while (to < g.size && g[to] == value) to++
            // Audio frames i with i + k in [from, to), clipped to [0, n).
            if (value != 0.0) for (k in maxOf(0, from - n + 1)..minOf(lagCount - 1, to - 1)) {
                val lo = maxOf(from - k, 0)
                val hi = minOf(to - k, n)
                if (hi <= lo) continue
                val known = mask[hi] - mask[lo]
                c1[k] += value * (centered[hi] - centered[lo])
                cm[k] += value * known
                cm2[k] += value * value * known
            }
            from = to
        }
    }

    /** Peak of [correlation] (index k = [maxLag] - lag), its prominence and refined shift. */
    private fun correlationPeak(
        correlation: DoubleArray,
        maxLag: Int,
        scale: Double,
        frameMs: Double,
        detectorBiasMs: Double,
        selectedIndex: Int? = null,
    ): Estimate? {
        val lagCount = correlation.size
        var peakIndex = selectedIndex ?: -1
        if (selectedIndex == null) {
            for (k in 0 until lagCount) {
                val value = correlation[k]
                if (!value.isNaN() && (peakIndex < 0 || value > correlation[peakIndex])) peakIndex = k
            }
        }
        if (peakIndex !in 0 until lagCount) return null
        val peak = correlation[peakIndex]
        if (peak.isNaN()) return null
        val exclusion = (PROMINENCE_EXCLUSION_MS / frameMs).toInt()
        var runnerUp = Double.NEGATIVE_INFINITY
        for (k in 0 until lagCount) {
            val value = correlation[k]
            if (!value.isNaN() && abs(k - peakIndex) > exclusion && value > runnerUp) runnerUp = value
        }
        // The peak's lobe: outwards from the peak while the curve keeps falling. A rise smaller than
        // LOBE_TOLERANCE is noise on the slope; a larger one starts another peak.
        var lobeFrom = peakIndex
        var lowest = peak
        while (lobeFrom > 0) {
            val value = correlation[lobeFrom - 1]
            if (value.isNaN() || value > lowest + LOBE_TOLERANCE) break
            if (value < lowest) lowest = value
            lobeFrom--
        }
        var lobeTo = peakIndex
        lowest = peak
        while (lobeTo < lagCount - 1) {
            val value = correlation[lobeTo + 1]
            if (value.isNaN() || value > lowest + LOBE_TOLERANCE) break
            if (value < lowest) lowest = value
            lobeTo++
        }
        lobeFrom = minOf(lobeFrom, peakIndex - exclusion)
        lobeTo = maxOf(lobeTo, peakIndex + exclusion)
        var competitor = Double.NEGATIVE_INFINITY
        for (k in 0 until lagCount) {
            val value = correlation[k]
            if (!value.isNaN() && (k < lobeFrom || k > lobeTo) && value > competitor) competitor = value
        }
        var refinedIndex = peakIndex.toDouble()
        if (selectedIndex == null && peakIndex in 1 until lagCount - 1) {
            val left = correlation[peakIndex - 1]
            val right = correlation[peakIndex + 1]
            val curvature = left - 2 * peak + right
            if (!left.isNaN() && !right.isNaN() && curvature < 0) {
                refinedIndex += (0.5 * (left - right) / curvature).coerceIn(-0.5, 0.5)
            }
        }
        val lagFrames = maxLag - refinedIndex
        val edgeFrames = (EDGE_MARGIN_MS / frameMs).toInt()
        return Estimate(
            scale = scale,
            shiftMs = lagFrames * frameMs - detectorBiasMs,
            peak = peak,
            prominence = if (runnerUp.isFinite()) peak - runnerUp else peak,
            analysedSeconds = 0.0,
            speechSeconds = 0.0,
            cueCount = 0,
            atSearchEdge = peakIndex < edgeFrames || peakIndex >= lagCount - edgeFrames,
            separation = if (competitor.isFinite()) peak - competitor else peak,
        )
    }

    // One batch of alternative files shares the same onset transform.
    class JointStarts(val rises: List<SpeechSegment>, val prepared: PreparedSpeech)

    data class JointMatch(
        val scale: Double, val shiftMs: Double, val overlap: Double, val onset: Double,
        val margin: Double, val familyMargin: Double, val overlapLoss: Double, val onsetLoss: Double,
    )

    // Two short box filters give the speech rises a triangular tolerance for subtitle lead-in.
    // Unknown frames remain unknown, including the edges of gaps.
    fun smoothStarts(segments: List<SpeechSegment>): List<SpeechSegment> = speechStarts(segments).map { part ->
        var x = part.probabilities
        repeat(2) {
            val input = x
            x = FloatArray(input.size) { i ->
                var sum = 0f
                for (j in maxOf(0, i - 4)..minOf(i + 4, input.lastIndex)) sum += input[j]
                sum / 9f
            }
        }
        SpeechSegment(part.fromFrame, x)
    }

    /**
     * Where speech starts in [segments]: how much the speech probability rises across about 100 ms
     * either side of each frame (0 where it falls or stays), unknown where either side is unknown.
     * Correlated with a track's [SubtitleSpeechTrack.starts].
     */
    fun speechStarts(segments: List<SpeechSegment>): List<SpeechSegment> = segments.mapNotNull { segment ->
        val p = segment.probabilities
        // The first and last START_SPAN_FRAMES have no neighbour on one side: left out rather than
        // kept unknown, so a stretch with no gaps keeps the cheaper gap-free correlation.
        val size = p.size - 2 * START_SPAN_FRAMES
        if (size <= 0) return@mapNotNull null
        val rises = FloatArray(size) { j ->
            val i = j + START_SPAN_FRAMES
            val before = p[i - START_SPAN_FRAMES]
            val after = p[i + START_SPAN_FRAMES]
            if (before.isNaN() || after.isNaN() || p[i].isNaN()) Float.NaN else maxOf(after - before, 0f)
        }
        SpeechSegment(segment.fromFrame + START_SPAN_FRAMES, rises)
    }

    /** Frames either side of a frame compared by [speechStarts]: about 100 ms. */
    private const val START_SPAN_FRAMES = 3

    /** Rises on a peak's slope smaller than this are noise, not the start of another peak. */
    private const val LOBE_TOLERANCE = 0.02
}
