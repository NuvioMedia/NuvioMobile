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
        val segments = timeline.segments(joinGapFrames = 15).filter { it.knownFrames >= 150 }
        if (segments.size < 2) return null
        val track = SubtitleSpeechTrack.fromCues(cues.map { Triple(it.startTimeMs, it.endTimeMs, it.text) })
        val fit = SubtitleAudioAligner.estimate(segments, track, minShiftMs = -60000.0, maxShiftMs = 60000.0) ?: return null
        if (fit.atSearchEdge || fit.analysedSeconds < 25 || fit.speechSeconds < 7 || fit.cueCount < 10 ||
            fit.peak < 0.43 || fit.separation < 0.065) return null
        val agreed = segments.filter {
            val test = SubtitleAudioAligner.estimate(listOf(it), track, doubleArrayOf(fit.scale),
                fit.shiftMs - 4000, fit.shiftMs + 4000)
            test != null && test.peak >= 0.32 && abs(test.shiftMs - fit.shiftMs) <= 480
        }
        if (agreed.size < 2 || agreed.size * 3 < segments.size * 2 ||
            (agreed.last().fromFrame - agreed.first().fromFrame) * SpeechTimeline.FRAME_DURATION_MS < cues.last().endTimeMs * 0.35) return null
        return SmartShift(fit.scale, fit.shiftMs)
    }
}
