package com.nuvio.app.features.player

import com.nuvio.app.features.audiosync.*
import com.nuvio.app.features.autosync.SubtitleTimeMapping
import kotlin.math.abs
import kotlin.math.roundToLong

internal class SmartShift(val scale: Double, val shift: Double) : SubtitleTimeMapping {
    override fun mapStartMs(originalMs: Long) = (originalMs * scale + shift).roundToLong().coerceAtLeast(0)
    override fun mapEndMs(originalMs: Long) = mapStartMs(originalMs)
}

internal object SmartSpeech {
    fun fit(timeline: SpeechTimeline, cues: List<SubtitleSyncCue>): SmartShift? {
        val segments = timeline.segments(joinGapFrames = 15).filter { it.knownFrames >= 120 }
        if (segments.size < 2) return null
        val track = SubtitleSpeechTrack.fromCues(cues.map { Triple(it.startTimeMs, it.endTimeMs, it.text) })
        val fit = SubtitleAudioAligner.estimate(segments, track, minShiftMs = -60000.0, maxShiftMs = 60000.0) ?: return null
        if (fit.atSearchEdge || fit.analysedSeconds < 18 || fit.speechSeconds < 5 || fit.cueCount < 8 ||
            fit.peak < 0.36 || fit.separation < 0.05) return null
        val agreed = segments.filter {
            val test = SubtitleAudioAligner.estimate(listOf(it), track, doubleArrayOf(fit.scale),
                fit.shiftMs - 4000, fit.shiftMs + 4000)
            test != null && test.peak >= 0.28 && abs(test.shiftMs - fit.shiftMs) <= 650
        }
        if (agreed.size < 2 || agreed.size * 3 < segments.size * 2 ||
            (agreed.last().fromFrame - agreed.first().fromFrame) * SpeechTimeline.FRAME_DURATION_MS < cues.last().endTimeMs * 0.25) return null
        return SmartShift(fit.scale, fit.shiftMs)
    }

    fun fitLive(timeline: SpeechTimeline, cues: List<SubtitleSyncCue>): SmartShift? {
        val segments = timeline.segments(joinGapFrames = 15).filter { it.knownFrames >= 250 }
        if (segments.isEmpty()) return null
        val track = SubtitleSpeechTrack.fromCues(cues.map { Triple(it.startTimeMs, it.endTimeMs, it.text) })
        val fit = SubtitleAudioAligner.estimate(
            segments = segments,
            subtitles = track,
            scales = doubleArrayOf(1.0),
            minShiftMs = -60000.0,
            maxShiftMs = 60000.0,
        ) ?: return null
        if (fit.atSearchEdge || fit.analysedSeconds < 12 || fit.speechSeconds < 4 || fit.cueCount < 5 ||
            fit.peak < 0.38 || fit.separation < 0.06) return null
        return SmartShift(1.0, fit.shiftMs)
    }
}
