package com.nuvio.app.features.player

import com.nuvio.app.features.audiosync.*
import com.nuvio.app.features.autosync.SubtitleTimeMapping
import kotlin.math.abs
import kotlin.math.roundToLong

internal class SmartShift(
    val scale: Double,
    val shift: Double,
    val anchors: List<Pair<Long, Long>> = emptyList(),
) : SubtitleTimeMapping {
    override fun mapStartMs(originalMs: Long): Long {
        if (anchors.size < 2) {
            return (originalMs * scale + shift).roundToLong().coerceAtLeast(0L)
        }
        val first = anchors.first()
        if (originalMs <= first.first) {
            return (first.second + (originalMs - first.first) * scale).roundToLong().coerceAtLeast(0L)
        }
        val last = anchors.last()
        if (originalMs >= last.first) {
            return (last.second + (originalMs - last.first) * scale).roundToLong().coerceAtLeast(0L)
        }
        for (i in 0 until anchors.lastIndex) {
            val a = anchors[i]
            val b = anchors[i + 1]
            if (originalMs in a.first..b.first) {
                val span = (b.first - a.first).coerceAtLeast(1L)
                val fraction = (originalMs - a.first).toDouble() / span.toDouble()
                return (a.second + (b.second - a.second) * fraction).roundToLong().coerceAtLeast(0L)
            }
        }
        return (originalMs * scale + shift).roundToLong().coerceAtLeast(0L)
    }

    override fun mapEndMs(originalMs: Long): Long = mapStartMs(originalMs)
}

internal object SmartSpeech {
    private const val MIN_REFINE_SPAN_MS = 60_000.0
    private const val MIN_VALID_SCALE = 0.94
    private const val MAX_VALID_SCALE = 1.06
    private const val PIECEWISE_RESIDUAL_THRESHOLD_MS = 250.0
    private const val MAX_LOCAL_DRIFT_MS = 2_500.0

    /**
     * Refines a coarse (scale, shift) estimate using per-segment confident anchors
     * `(subtitleMs, videoMs, weight)`.
     *
     * 1. Computes weighted least-squares linear regression across anchors to remove micro-FPS
     *    drift (e.g., 23.976 vs 24.000 fps over a 60–120 minute runtime).
     * 2. When 3+ strictly monotonic anchors show real non-linear residuals (> 250 ms, such as
     *    WEB-DL vs BluRay commercial/scene cuts), retains piecewise linear anchors so timing
     *    stays locked both before and after mid-episode cuts.
     */
    internal fun refineAnchors(
        baseScale: Double,
        baseShift: Double,
        anchors: List<Triple<Long, Long, Double>>,
    ): SmartShift {
        val sorted = anchors
            .filter { it.third > 0.0 }
            .sortedBy { it.first }
        if (sorted.size < 2) return SmartShift(baseScale, baseShift)

        val spanMs = (sorted.last().first - sorted.first().first).toDouble()
        var refinedScale = baseScale
        var refinedShift = baseShift

        if (spanMs >= MIN_REFINE_SPAN_MS) {
            var sumW = 0.0
            var sumX = 0.0
            var sumY = 0.0
            for ((x, y, w) in sorted) {
                sumW += w
                sumX += w * x.toDouble()
                sumY += w * y.toDouble()
            }
            if (sumW > 0.0) {
                val meanX = sumX / sumW
                val meanY = sumY / sumW
                var num = 0.0
                var den = 0.0
                for ((x, y, w) in sorted) {
                    val dx = x.toDouble() - meanX
                    num += w * dx * (y.toDouble() - meanY)
                    den += w * dx * dx
                }
                if (den > 1.0) {
                    val candidateScale = num / den
                    if (candidateScale in MIN_VALID_SCALE..MAX_VALID_SCALE) {
                        refinedScale = candidateScale
                        refinedShift = meanY - candidateScale * meanX
                    }
                }
            }
        }

        val monotonic = sorted.zipWithNext().all { (a, b) ->
            b.first > a.first + 10_000L && b.second > a.second + 10_000L
        }
        val maxResidual = sorted.maxOf { (x, y, _) ->
            abs((x.toDouble() * refinedScale + refinedShift) - y.toDouble())
        }
        if (sorted.size >= 3 && monotonic && maxResidual > PIECEWISE_RESIDUAL_THRESHOLD_MS) {
            return SmartShift(
                scale = refinedScale,
                shift = refinedShift,
                anchors = sorted.map { it.first to it.second },
            )
        }
        return SmartShift(refinedScale, refinedShift)
    }

    fun fit(timeline: SpeechTimeline, cues: List<SubtitleSyncCue>): SmartShift? {
        val segments = timeline.segments(joinGapFrames = 15).filter { it.knownFrames >= 120 }
        if (segments.size < 2) return null
        val track = SubtitleSpeechTrack.fromCues(cues.map { Triple(it.startTimeMs, it.endTimeMs, it.text) })
        val fit = SubtitleAudioAligner.estimate(segments, track, minShiftMs = -120000.0, maxShiftMs = 120000.0) ?: return null
        if (fit.atSearchEdge || fit.analysedSeconds < 18 || fit.speechSeconds < 5 || fit.cueCount < 8 ||
            fit.peak < 0.36 || fit.separation < 0.05) return null

        val measured = segments.mapNotNull { seg ->
            val test = SubtitleAudioAligner.estimate(
                listOf(seg),
                track,
                doubleArrayOf(fit.scale),
                fit.shiftMs - 4000,
                fit.shiftMs + 4000,
            ) ?: return@mapNotNull null
            if (test.peak < 0.28 || abs(test.shiftMs - fit.shiftMs) > MAX_LOCAL_DRIFT_MS) return@mapNotNull null
            val videoMidMs = (((seg.fromFrame + seg.toFrame) * SpeechTimeline.FRAME_DURATION_MS) / 2.0).roundToLong()
            val subMidMs = ((videoMidMs - test.shiftMs) / fit.scale).roundToLong().coerceAtLeast(0L)
            Pair(seg, Triple(subMidMs, videoMidMs, test.peak.toDouble()))
        }

        // Strict agreement check for the majority of segments (within 650ms or consistent piecewise drift).
        val tightAgreed = measured.filter { (_, anchor) ->
            val expectedVideo = anchor.first * fit.scale + fit.shiftMs
            abs(expectedVideo - anchor.second) <= 650.0
        }
        val accepted = if (tightAgreed.size >= 2 && tightAgreed.size * 2 >= segments.size) {
            tightAgreed
        } else if (measured.size >= 3 && measured.size * 2 >= segments.size) {
            measured
        } else {
            return null
        }

        val spanMs = (accepted.last().first.fromFrame - accepted.first().first.fromFrame) * SpeechTimeline.FRAME_DURATION_MS
        if (spanMs < cues.last().endTimeMs * 0.20) return null

        return refineAnchors(fit.scale, fit.shiftMs, accepted.map { it.second })
    }

    fun fitLive(timeline: SpeechTimeline, cues: List<SubtitleSyncCue>): SmartShift? {
        val segments = timeline.segments(joinGapFrames = 15).filter { it.knownFrames >= 250 }
        if (segments.isEmpty()) return null
        val track = SubtitleSpeechTrack.fromCues(cues.map { Triple(it.startTimeMs, it.endTimeMs, it.text) })
        val fit = SubtitleAudioAligner.estimate(
            segments = segments,
            track = track,
            scales = doubleArrayOf(1.0),
            minShiftMs = -120000.0,
            maxShiftMs = 120000.0,
        ) ?: return null
        if (fit.atSearchEdge || fit.analysedSeconds < 12 || fit.speechSeconds < 4 || fit.cueCount < 5 ||
            fit.peak < 0.38 || fit.separation < 0.06) return null
        return SmartShift(1.0, fit.shiftMs)
    }
}
