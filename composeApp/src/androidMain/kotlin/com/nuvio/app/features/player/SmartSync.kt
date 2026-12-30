@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.player

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.MediaExtractorCompat
import androidx.media3.extractor.DefaultExtractorsFactory
import com.nuvio.app.features.audiosync.*
import com.nuvio.app.features.autosync.*
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient

internal enum class SmartMode { AUTO, AUDIO, REFERENCE }
internal data class SmartSource(val video: String, val headers: Map<String, String> = emptyMap(),
    val original: String? = null, val audio: String = video)
internal data class SmartText(val url: String, val headers: Map<String, String> = emptyMap(), val language: String? = null)
internal data class SyncOutput(val body: String, val extension: String, val changed: Boolean)
internal class SmartShift(val scale: Double, val shift: Double) : SubtitleTimeMapping {
    override fun mapStartMs(originalMs: Long) = (originalMs * scale + shift).roundToLong().coerceAtLeast(0)
    override fun mapEndMs(originalMs: Long) = mapStartMs(originalMs)
}

internal object SmartSync {
    private val lock = Mutex()
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(40, TimeUnit.SECONDS).build()
    private const val LIMIT = 3 * 1024 * 1024

    suspend fun body(context: Context, track: SmartText): String? {
        if (!isRemoteAutoSyncSubtitle(track.url)) return readLocalSubtitleText(track.url, context)?.takeIf { it.length <= LIMIT }
        val response = AutoSyncSubtitleHttp.get(track.url, track.headers, LIMIT, track.language)
        return response.body?.takeIf { response.status in 200..299 && !it.endsWith("...[truncated]") }
    }

    private suspend fun <T> attempt(block: suspend () -> T): T? = try { block() }
        catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }

    suspend fun run(context: Context, source: SmartSource, target: SmartText, raw: String,
        alternatives: List<SmartText>, mode: SmartMode, manual: SmartText? = null): SyncOutput? =
        withContext(Dispatchers.IO) {
            lock.withLock {
                withTimeoutOrNull(120_000) { attempt { analyze(context, source, target, raw, alternatives, mode, manual) } }
            }
        }

    private suspend fun analyze(context: Context, source: SmartSource, target: SmartText, raw: String,
        alternatives: List<SmartText>, mode: SmartMode, manual: SmartText?): SyncOutput? {
        if (raw.length !in 1..LIMIT) return null
        val cues = PlayerSubtitleCueParser.parse(raw, target.url)
        if (cues.size !in 18..9000 || cues.last().endTimeMs !in 45_000L..21_600_000L) return null
        val job = currentCoroutineContext().job
        val online = isRemoteAutoSyncSubtitle(source.video)
        val refs = mutableListOf<SubtitleTimeMapping>()
        fun compare(reference: List<SubtitleSyncCue>): SubtitleTimeMapping? {
            job.ensureActive()
            if (reference.size !in 18..9000) return null
            val result = AutoSyncTimelineRetimer.retime(reference, cues, 1.0, 0.0,
                discoverAlignment = true, cancellationCheck = { job.ensureActive() }) ?: return null
            if (!result.confident || result.targetCoverage < 0.78 || result.referenceCoverage < 0.65) return null
            return AutoSyncTimelineTimeMapper(result)
        }
        if (mode != SmartMode.AUDIO && manual == null) {
            val indexed = attempt {
                if (online) EmbeddedSubtitleTimelineLoader.load(source.video, source.headers)?.tracks.orEmpty()
                    .filterNot { it.sampled }.sortedByDescending { languageMatchesPreference(it.language, source.original.orEmpty()) }
                    .take(3).map { it.cues }
                else localReferences(context, source, job)
            }.orEmpty()
            for (reference in indexed) {
                val map = compare(reference) ?: continue
                refs += map
                break
            }
        }
        val anchored = refs.isNotEmpty()
        if (mode != SmartMode.AUDIO && !anchored) {
            val tried = mutableSetOf<Int>()
            val options = if (manual != null) listOf(manual) else alternatives
                .filter { it.url != target.url }.distinctBy { it.url }
                .sortedByDescending { languageMatchesPreference(it.language, source.original.orEmpty()) }
            for (option in options.take(4)) {
                val text = attempt { body(context, option) } ?: continue
                if (text == raw) continue
                val other = PlayerSubtitleCueParser.parse(text, option.url)
                if (!tried.add(other.map { it.startTimeMs }.hashCode())) continue
                compare(other)?.let { refs += it }
                if (refs.size >= 2) break
            }
        }
        val speech = if (mode == SmartMode.AUDIO || (mode == SmartMode.AUTO && !anchored) ||
            (mode == SmartMode.REFERENCE && !anchored && manual == null && refs.size == 1))
            attempt { audioMap(context, source, cues, job) } else null
        job.ensureActive()
        val map = choose(cues, refs, speech, anchored || manual != null, mode) ?: return null
        val changed = cues.any { abs(map.mapStartMs(it.startTimeMs) - it.startTimeMs) > 140 }
        val ext = PlayerSubtitleCueParser.fileExtension(raw, target.url)
        if (!changed) return SyncOutput(raw, ext, false)
        val result = AutoSyncSubtitleTextRetimer.retime(raw, map) ?: return null
        val parsed = PlayerSubtitleCueParser.parse(result, target.url)
        if (parsed.size != cues.size || parsed.zipWithNext().any { (a,b) -> b.startTimeMs < a.startTimeMs } ||
            parsed.indices.any { parsed[it].text != cues[it].text || parsed[it].endTimeMs <= parsed[it].startTimeMs }) return null
        return SyncOutput(result, ext, true)
    }

    internal fun choose(cues: List<SubtitleSyncCue>, refs: List<SubtitleTimeMapping>, audio: SubtitleTimeMapping?,
        trusted: Boolean, mode: SmartMode): SubtitleTimeMapping? {
        if (mode == SmartMode.AUDIO) return audio
        val first = refs.firstOrNull() ?: return if (mode == SmartMode.AUTO) audio else null
        if (!trusted && refs.size < 2 && audio == null) return null
        val checks = refs.drop(1) + listOfNotNull(audio)
        for (other in checks) {
            val errors = cues.count { abs(first.mapStartMs(it.startTimeMs) - other.mapStartMs(it.startTimeMs)) > 550 }
            if (errors * 10 > cues.size) return null
        }
        return first
    }

    private fun localReferences(context: Context, source: SmartSource, job: Job): List<List<SubtitleSyncCue>> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, Uri.parse(source.video), null)
            val tracks = (0 until extractor.trackCount).filter {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) in listOf(
                    "application/x-subrip", "text/vtt", "text/x-ssa", "application/x-quicktime-tx3g")
            }.sortedByDescending { languageMatchesPreference(extractor.getTrackFormat(it)
                .getString(MediaFormat.KEY_LANGUAGE), source.original.orEmpty()) }.take(3)
            if (tracks.isEmpty()) return emptyList()
            tracks.forEach { extractor.selectTrack(it) }
            val starts = tracks.associateWith { mutableListOf<Long>() }
            while (extractor.sampleTrackIndex >= 0) {
                job.ensureActive()
                val times = starts[extractor.sampleTrackIndex] ?: break
                if (times.size >= 9000) break
                times.add(extractor.sampleTime / 1000)
                if (!extractor.advance()) break
            }
            return starts.values.map { times -> times.distinct().sorted().mapIndexed { i, start ->
                SubtitleSyncCue(start, minOf(start + 2000, times.getOrNull(i + 1) ?: (start + 2000)), "Dialogue")
            } }
        } finally { extractor.release() }
    }

    private fun audioMap(context: Context, source: SmartSource, cues: List<SubtitleSyncCue>, job: Job): SmartShift? {
        val remote = isRemoteAutoSyncSubtitle(source.audio)
        val factory = DefaultDataSource.Factory(context, OkHttpDataSource.Factory(client).setDefaultRequestProperties(source.headers))
        var remaining = if (remote) 72L shl 20 else 640L shl 20
        val bounded = DataSource.Factory {
            val data = factory.createDataSource()
            object : DataSource by data {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    job.ensureActive()
                    check(remaining > 0)
                    val n = data.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
                    if (n > 0) remaining -= n
                    return n
                }
            }
        }
        val extractor = MediaExtractorCompat(DefaultExtractorsFactory(), bounded)
        val timeline = SpeechTimeline()
        var decoder: AudioSyncDecoder? = null
        try {
            extractor.setDataSource(Uri.parse(source.audio), 0L)
            val formats = (0 until extractor.trackCount).map { MediaFormatUtil.createFormatFromMediaFormat(extractor.getTrackFormat(it)) }
            val index = formats.indices.filter { formats[it].sampleMimeType?.startsWith("audio/") == true }
                .maxByOrNull { i ->
                    val f = formats[i]
                    (if (languageMatchesPreference(f.language, source.original.orEmpty())) 4 else 0) +
                        (if (f.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0) 1 else 0) -
                        (if (f.roleFlags and C.ROLE_FLAG_COMMENTARY != 0) 8 else 0)
                } ?: return null
            extractor.selectTrack(index)
            val analyzer = SpeechAnalyzer(SileroVad(SileroVadBundle.load()), timeline)
            val sink = AudioSyncDecoder(analyzer, analyzer, allowVendorDecoders = false)
            decoder = sink
            val buf = ByteBuffer.allocate(256 * 1024)
            val points = listOf(10, 37, 63, 87).map { (cues[it * cues.size / 100].startTimeMs - 3500).coerceAtLeast(0) }.distinct()
            for ((n, start) in points.withIndex()) {
                job.ensureActive()
                val stop = remaining - remaining / (points.size - n)
                extractor.seekTo(start * 1000, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
                if (abs(extractor.sampleTime / 1000 - start) > 12000) continue
                while (remaining > stop + 65536 && extractor.sampleTime in 0 until (start + 26000) * 1000) {
                    job.ensureActive()
                    if (extractor.sampleSize !in 1L..buf.capacity().toLong()) break
                    buf.clear()
                    val size = extractor.readSampleData(buf, 0)
                    if (size <= 0) break
                    while (!sink.offer(formats[index], extractor.sampleTime, buf.array(), 0, size)) {
                        job.ensureActive()
                        if (!sink.accepts(formats[index])) return null
                        Thread.sleep(6)
                    }
                    if (!extractor.advance()) break
                }
                sink.awaitDrained(3500)
                sink.discontinuity()
            }
        } finally {
            decoder?.release()
            extractor.release()
        }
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
