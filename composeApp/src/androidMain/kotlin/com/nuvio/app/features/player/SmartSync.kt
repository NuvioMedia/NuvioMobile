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
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient

internal enum class SmartMode { AUTO, AUDIO, REFERENCE }
internal enum class SmartSyncReason {
    NOT_NEEDED,
    UNREADABLE_SUBTITLE,
    INVALID_SUBTITLE,
    UNSUPPORTED_OUTPUT_FORMAT,
    STREAM_NO_RANGE,
    NO_AUDIO_OR_SPEECH,
    REFERENCE_NOT_AVAILABLE,
    REFERENCE_UNREADABLE,
    REFERENCE_DUPLICATE,
    NO_REFERENCE_MATCH,
    TIMELINE_INCONSISTENT,
    TIMEOUT,
}
internal data class SmartSource(val video: String, val headers: Map<String, String> = emptyMap(),
    val original: String? = null, val audio: String = video)
internal data class SmartText(val url: String, val headers: Map<String, String> = emptyMap(), val language: String? = null)
internal data class SyncOutput(val body: String, val extension: String, val changed: Boolean)
internal data class SmartSyncOutcome(val output: SyncOutput? = null, val reason: SmartSyncReason? = null)

private class StreamNoRangeException : IOException("Stream does not support range reads")

internal enum class SyncStage { READING, EMBEDDED, REFERENCES, AUDIO, VERIFYING }

internal data class SyncAnalysis(val raw: String?, val outcome: SmartSyncOutcome)

// A native extractor may block past coroutine cancellation. Only read-only analysis runs here.
// The caller owns all writes and can stop waiting even while a platform read is unwinding.
internal class SyncAnalysisLane {
    private val gate = Mutex()
    private val workers = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun <T : Any> await(timeoutMs: Long, work: suspend () -> T): T? {
        currentCoroutineContext().ensureActive()
        val pending = workers.async {
            gate.withLock {
                ensureActive()
                work()
            }
        }
        return try {
            withTimeoutOrNull(timeoutMs) { pending.await() }
        } finally {
            pending.cancel()
        }
    }
}

internal object SmartSync {
    private val mediaLane = SyncAnalysisLane()
    private val manualLane = SyncAnalysisLane()
    private val rawClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(40, TimeUnit.SECONDS)
        .build()
    internal val client = rawClient.newBuilder()
        .addInterceptor { chain ->
            var request = chain.request()
            val originalHost = request.url.host
            var response = chain.proceed(request)
            var hops = 0
            while (response.code in setOf(301, 302, 303, 307, 308) && hops < 5) {
                val location = response.header("Location") ?: break
                val nextUrl = request.url.resolve(location) ?: break
                if (!nextUrl.scheme.equals("https", true) && !nextUrl.scheme.equals("http", true)) break
                response.close()
                val nextBuilder = request.newBuilder().url(nextUrl)
                if (!nextUrl.host.equals(originalHost, ignoreCase = true) || (request.url.isHttps && !nextUrl.isHttps)) {
                    nextBuilder.removeHeader("Authorization")
                    nextBuilder.removeHeader("Cookie")
                    nextBuilder.removeHeader("Proxy-Authorization")
                }
                request = nextBuilder.build()
                response = chain.proceed(request)
                hops++
            }
            if (request.header("Range") != null && response.code == 200) {
                response.close()
                throw StreamNoRangeException()
            }
            response
        }.build()
    private const val LIMIT = 3 * 1024 * 1024

    suspend fun body(context: Context, track: SmartText): String? {
        if (!isRemoteAutoSyncSubtitle(track.url)) {
            val job = currentCoroutineContext().job
            return readLocalSubtitleText(track.url, context, track.language, LIMIT, job::ensureActive)
        }
        val response = AutoSyncSubtitleHttp.get(track.url, track.headers, LIMIT, track.language)
        return response.body.takeIf { response.status in 200..299 && !it.endsWith("...[truncated]") }
    }

    private suspend fun <T> attempt(block: suspend () -> T): T? = try { block() }
        catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }

    suspend fun run(context: Context, source: SmartSource, target: SmartText, raw: String,
        alternatives: List<SmartText>, mode: SmartMode, manual: SmartText? = null): SyncOutput? =
        runDetailed(context, source, target, raw, alternatives, mode, manual).output

    suspend fun runDetailed(context: Context, source: SmartSource, target: SmartText, raw: String?,
        alternatives: List<SmartText>, mode: SmartMode, manual: SmartText? = null): SmartSyncOutcome {
        return analyzeFile(context, source, target, alternatives, mode, manual, read = { raw }).outcome
    }

    suspend fun analyzeFile(
        context: Context, source: SmartSource, target: SmartText, alternatives: List<SmartText>,
        mode: SmartMode, manual: SmartText? = null,
        progress: suspend (SyncStage) -> Unit = {},
        read: suspend () -> String? = { body(context, target) },
    ): SyncAnalysis {
        // A specifically chosen text reference never opens the video or waits for a season scan.
        val lane = if (manual != null && mode == SmartMode.REFERENCE) manualLane else mediaLane
        return lane.await(if (lane === manualLane) 30_000L else 60_000L) {
            progress(SyncStage.READING)
            val raw = attempt { read() }
            currentCoroutineContext().ensureActive()
            val outcome = if (raw == null) SmartSyncOutcome(reason = SmartSyncReason.UNREADABLE_SUBTITLE)
            else attempt { analyzeDetailed(context, source, target, raw, alternatives, mode, manual, progress) }
                ?: SmartSyncOutcome()
            SyncAnalysis(raw, outcome)
        } ?: SyncAnalysis(null, SmartSyncOutcome(reason = SmartSyncReason.TIMEOUT))
    }

    private suspend fun analyzeDetailed(context: Context, source: SmartSource, target: SmartText, raw: String,
        alternatives: List<SmartText>, mode: SmartMode, manual: SmartText?,
        progress: suspend (SyncStage) -> Unit): SmartSyncOutcome {
        if (raw.length !in 1..LIMIT) return SmartSyncOutcome(reason = SmartSyncReason.INVALID_SUBTITLE)
        val extension = PlayerSubtitleCueParser.fileExtension(raw, target.url)
        if (extension !in setOf("srt", "vtt", "ass")) {
            return SmartSyncOutcome(reason = SmartSyncReason.UNSUPPORTED_OUTPUT_FORMAT)
        }
        val cues = PlayerSubtitleCueParser.parse(raw, target.url)
        if (cues.size !in 18..9000 || cues.last().endTimeMs !in 45_000L..21_600_000L) {
            return SmartSyncOutcome(reason = SmartSyncReason.INVALID_SUBTITLE)
        }
        val job = currentCoroutineContext().job
        val online = isRemoteAutoSyncSubtitle(source.video)
        val safeHeaders = source.headers.filterKeys { it.lowercase() in setOf("user-agent", "referer", "origin", "accept") }
        val refs = mutableListOf<SubtitleTimeMapping>()
        var referenceAvailable = false
        var referenceRead = false
        var distinctReferenceRead = false
        val dialogueTargetCues = AutoSyncSdhCueFilter.dialogueCues(cues)
        fun compare(reference: List<SubtitleSyncCue>): SubtitleTimeMapping? {
            job.ensureActive()
            if (reference.size !in 18..9000) return null
            val dialogueReference = AutoSyncSdhCueFilter.dialogueCues(reference)
            val result = AutoSyncTimelineRetimer.retime(dialogueReference, dialogueTargetCues, 1.0, 0.0,
                discoverAlignment = true, cancellationCheck = { job.ensureActive() }) ?: return null
            if (!result.confident || result.targetCoverage < 0.65 || result.referenceCoverage < 0.50) return null
            return AutoSyncTimelineTimeMapper(result)
        }
        val manualEmbedded = manual?.embeddedTarget()
        if (mode != SmartMode.AUDIO && (manual == null || manualEmbedded != null)) {
            progress(SyncStage.EMBEDDED)
            val indexed = attempt {
                if (online) {
                    val rawTracks = EmbeddedSubtitleTimelineLoader.load(source.video, safeHeaders)?.tracks.orEmpty()
                    if (manualEmbedded != null) {
                        val lang = manualEmbedded.language.orEmpty()
                        val label = manualEmbedded.label.orEmpty()
                        val matched = rawTracks.sortedWith(
                            compareByDescending<ReferenceTrack> {
                                label.isNotBlank() && it.label.orEmpty().equals(label, ignoreCase = true)
                            }.thenByDescending {
                                lang.isNotBlank() && languageMatchesPreference(it.language, lang)
                            }.thenBy { it.sampled }
                                .thenBy { SyncReferenceRegistry.rankEmbeddedLanguage(it.language, source.original) },
                        )
                        val exact = matched.filter {
                            (lang.isBlank() || languageMatchesPreference(it.language, lang)) &&
                                (label.isBlank() || it.label.isNullOrBlank() || it.label.equals(label, ignoreCase = true))
                        }
                        (exact.ifEmpty { matched }).take(6).map { it.cues }
                    } else {
                        val ranked = rawTracks.sortedWith(
                            compareBy<ReferenceTrack> { it.sampled }
                                .thenBy { SyncReferenceRegistry.rankEmbeddedLanguage(it.language, source.original) },
                        )
                        ranked.take(6).map { it.cues }
                    }
                } else {
                    localReferences(context, source, job, manualEmbedded)
                }
            }.orEmpty()
            if (indexed.isNotEmpty()) {
                referenceAvailable = true
                referenceRead = true
                distinctReferenceRead = true
            }
            for (reference in indexed) {
                val map = compare(reference) ?: continue
                refs += map
                break
            }
        }
        val anchored = refs.isNotEmpty()
        if (mode != SmartMode.AUDIO && !anchored && manualEmbedded == null) {
            progress(SyncStage.REFERENCES)
            val tried = mutableSetOf<List<Pair<Long, Long>>>()
            val options = selectReferenceCandidates(target, alternatives, source.original, manual)
            referenceAvailable = referenceAvailable || options.isNotEmpty()
            for (option in options) {
                job.ensureActive()
                val text = withTimeoutOrNull(if (manual == null) 6_000L else 15_000L) {
                    attempt { body(context, option) }
                } ?: continue
                referenceRead = true
                if (text == raw) continue
                distinctReferenceRead = true
                val other = PlayerSubtitleCueParser.parse(text, option.url)
                if (!tried.add(other.map { it.startTimeMs to it.endTimeMs })) continue
                compare(other)?.let { refs += it }
                if (refs.size >= 3) break
            }
        }
        var rangeBlocked = false
        val speech = if (mode == SmartMode.AUDIO || (mode == SmartMode.AUTO && !anchored)) {
            progress(SyncStage.AUDIO)
            val direct = try {
                audioMap(context, source, cues, job)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                var cause: Throwable? = error
                while (cause != null) {
                    if (cause is StreamNoRangeException) {
                        rangeBlocked = true
                        break
                    }
                    cause = cause.cause
                }
                null
            }
            direct ?: attempt { livePlaybackAudioMap(source.video, cues, job) }
        } else null
        job.ensureActive()
        if (refs.isEmpty() && speech == null) {
            val reason = when {
                rangeBlocked -> SmartSyncReason.STREAM_NO_RANGE
                mode == SmartMode.AUDIO -> SmartSyncReason.NO_AUDIO_OR_SPEECH
                !referenceAvailable -> SmartSyncReason.REFERENCE_NOT_AVAILABLE
                !referenceRead -> SmartSyncReason.REFERENCE_UNREADABLE
                !distinctReferenceRead -> SmartSyncReason.REFERENCE_DUPLICATE
                else -> SmartSyncReason.NO_REFERENCE_MATCH
            }
            return SmartSyncOutcome(reason = reason)
        }
        progress(SyncStage.VERIFYING)
        val map = choose(cues, refs, speech, anchored || manual != null, mode)
            ?: return SmartSyncOutcome(reason = SmartSyncReason.TIMELINE_INCONSISTENT)
        val changed = needsCorrection(cues, map)
        if (!changed) return SmartSyncOutcome(SyncOutput(raw, extension, false), SmartSyncReason.NOT_NEEDED)
        val result = AutoSyncSubtitleTextRetimer.retime(raw, map)
            ?: return SmartSyncOutcome(reason = SmartSyncReason.TIMELINE_INCONSISTENT)
        if (!isRetimedSubtitleConsistent(cues, result, target.url, map)) {
            return SmartSyncOutcome(reason = SmartSyncReason.TIMELINE_INCONSISTENT)
        }
        return SmartSyncOutcome(SyncOutput(result, extension, true))
    }

    internal fun selectReferenceCandidates(
        target: SmartText,
        alternatives: List<SmartText>,
        originalLanguage: String?,
        manual: SmartText? = null,
        maxCandidates: Int = 8,
    ): List<SmartText> {
        if (manual != null) return listOf(manual)
        val orig = originalLanguage?.trim().orEmpty()
        val targetLang = target.language?.trim().orEmpty()
        val unique = alternatives.filter { it.url != target.url }.distinctBy { it.url }
        fun tier(track: SmartText): Int {
            val lang = track.language?.trim().orEmpty()
            return when {
                orig.isNotBlank() && languageMatchesPreference(lang, orig) -> 0
                languageMatchesPreference(lang, "en") -> 1
                lang.isNotBlank() && (targetLang.isBlank() || !languageMatchesPreference(lang, targetLang)) -> 2
                else -> 3
            }
        }
        val sorted = unique.sortedWith(
            compareBy<SmartText> { tier(it) }
                .thenBy { isRemoteAutoSyncSubtitle(it.url) }
        )
        // Reserve diversity across languages so a batch of same-language downloaded files cannot
        // crowd out original-language or English references.
        val hasMultipleLanguages = sorted.map { it.language?.trim()?.lowercase().orEmpty() }.distinct().size > 1
        if (!hasMultipleLanguages) return sorted.take(maxCandidates)
        val perLangCount = mutableMapOf<String, Int>()
        val selected = mutableListOf<SmartText>()
        val deferred = mutableListOf<SmartText>()
        for (candidate in sorted) {
            val key = candidate.language?.trim()?.lowercase().orEmpty()
            val count = perLangCount[key] ?: 0
            if (count < 2) {
                selected += candidate
                perLangCount[key] = count + 1
                if (selected.size >= maxCandidates) break
            } else {
                deferred += candidate
            }
        }
        if (selected.size < maxCandidates) {
            selected += deferred.take(maxCandidates - selected.size)
        }
        return selected
    }

    internal fun isRetimedSubtitleConsistent(
        originalCues: List<SubtitleSyncCue>,
        retimedText: String,
        targetUrl: String,
        map: SubtitleTimeMapping,
    ): Boolean {
        val parsed = PlayerSubtitleCueParser.parse(retimedText, targetUrl)
        if (parsed.isEmpty()) return false
        val clampedAtZeroCount = originalCues.count { map.mapStartMs(it.startTimeMs) == 0L }
        val maxAllowedDelta = maxOf(2, clampedAtZeroCount)
        if (parsed.size > originalCues.size || originalCues.size - parsed.size > maxAllowedDelta) return false
        val originalMonotonic = originalCues.zipWithNext().none { (a, b) -> b.startTimeMs < a.startTimeMs }
        if (originalMonotonic && parsed.zipWithNext().any { (a, b) -> b.startTimeMs < a.startTimeMs }) return false
        if (parsed.size == originalCues.size) {
            for (i in parsed.indices) {
                val orig = originalCues[i]
                val next = parsed[i]
                if (next.text.trim() != orig.text.trim()) return false
                val origHadValidDuration = orig.endTimeMs > orig.startTimeMs
                val clampedEarly = next.startTimeMs == 0L && map.mapStartMs(orig.startTimeMs) == 0L
                if (origHadValidDuration && !clampedEarly && next.endTimeMs <= next.startTimeMs) return false
            }
        } else {
            // When early cues clamped to 0ms were dropped by the parser, verify the remaining suffix aligns in order.
            var origIdx = 0
            for (cue in parsed) {
                val needle = cue.text.trim()
                while (origIdx < originalCues.size && originalCues[origIdx].text.trim() != needle) origIdx++
                if (origIdx >= originalCues.size) return false
                origIdx++
            }
        }
        return true
    }

    internal fun needsCorrection(cues: List<SubtitleSyncCue>, map: SubtitleTimeMapping): Boolean {
        // Speech boundaries are approximate. Do not nudge a well-timed file by detector latency.
        val tolerance = if (map is SmartShift) 300 else 140
        return cues.count { abs(map.mapStartMs(it.startTimeMs) - it.startTimeMs) > tolerance } >= maxOf(3, cues.size / 20)
    }

    internal fun choose(cues: List<SubtitleSyncCue>, refs: List<SubtitleTimeMapping>, audio: SubtitleTimeMapping?,
        trusted: Boolean, mode: SmartMode): SubtitleTimeMapping? {
        if (mode == SmartMode.AUDIO) return audio
        if (refs.isEmpty()) return if (mode == SmartMode.AUTO) audio else null
        if (trusted) return refs.first()
        fun agrees(a: SubtitleTimeMapping, b: SubtitleTimeMapping): Boolean {
            val errors = cues.count { abs(a.mapStartMs(it.startTimeMs) - b.mapStartMs(it.startTimeMs)) > 650 }
            return errors * 10 <= cues.size
        }
        // If audio is available, prefer any reference that agrees with the actual audio track.
        if (audio != null) {
            refs.firstOrNull { agrees(it, audio) }?.let { return it }
            // Single unanchored reference disagreeing with audio remains rejected for safety.
            if (refs.size == 1) return null
        }
        // Single reference with no conflicting audio: accept directly.
        if (refs.size == 1) return refs.first()
        // Multiple references: pick the first candidate confirmed by at least one peer (outlier filtering).
        var best: SubtitleTimeMapping? = null
        var bestSupport = 0
        for (i in refs.indices) {
            val support = refs.indices.count { j -> j != i && agrees(refs[i], refs[j]) }
            if (support > bestSupport) {
                bestSupport = support
                best = refs[i]
            }
        }
        return if (bestSupport >= 1) best else null
    }

    private fun localReferences(
        context: Context,
        source: SmartSource,
        job: Job,
        preferred: EmbeddedReferenceTarget? = null,
    ): List<List<SubtitleSyncCue>> {
        val started = System.nanoTime()
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, Uri.parse(source.video), null)
            val subtitleTrackIndices = (0 until extractor.trackCount).filter {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) in listOf(
                    "application/x-subrip", "text/vtt", "text/x-ssa", "application/x-quicktime-tx3g")
            }
            val tracks = subtitleTrackIndices.sortedWith(
                compareByDescending<Int> { idx ->
                    val lang = extractor.getTrackFormat(idx).getString(MediaFormat.KEY_LANGUAGE)
                    preferred?.language?.let { languageMatchesPreference(lang, it) } == true
                }.thenBy { idx ->
                    val lang = extractor.getTrackFormat(idx).getString(MediaFormat.KEY_LANGUAGE)
                    SyncReferenceRegistry.rankEmbeddedLanguage(lang, source.original)
                },
            ).take(6)
            if (tracks.isEmpty()) return emptyList()
            tracks.forEach { extractor.selectTrack(it) }
            val starts = tracks.associateWith { mutableListOf<Long>() }
            while (extractor.sampleTrackIndex >= 0) {
                job.ensureActive()
                // Discard a partial scan: aligning only the beginning can corrupt later scenes.
                if (System.nanoTime() - started > 15_000_000_000L) return emptyList()
                val times = starts[extractor.sampleTrackIndex] ?: break
                if (times.size > 9000) return emptyList()
                times.add(extractor.sampleTime / 1000)
                if (!extractor.advance()) break
            }
            return starts.values.map { it.distinct().sorted() }.map { times -> times.mapIndexed { i, start ->
                SubtitleSyncCue(start, minOf(start + 2000, times.getOrNull(i + 1) ?: (start + 2000)), "Dialogue")
            } }
        } finally { extractor.release() }
    }


    private fun isSameOrigin(a: String, b: String): Boolean {
        if (a == b) return true
        val ua = runCatching { Uri.parse(a) }.getOrNull() ?: return false
        val ub = runCatching { Uri.parse(b) }.getOrNull() ?: return false
        val hostA = ua.host?.lowercase() ?: return false
        val hostB = ub.host?.lowercase() ?: return false
        val schemeA = ua.scheme?.lowercase() ?: return false
        val schemeB = ub.scheme?.lowercase() ?: return false
        val portA = ua.port.takeIf { it > 0 } ?: if (schemeA == "https") 443 else 80
        val portB = ub.port.takeIf { it > 0 } ?: if (schemeB == "https") 443 else 80
        return schemeA == schemeB && hostA == hostB && portA == portB
    }

    private fun audioMap(context: Context, source: SmartSource, cues: List<SubtitleSyncCue>, job: Job): SmartShift? {
        val remote = isRemoteAutoSyncSubtitle(source.audio)
        if (!remote && Uri.parse(source.audio).scheme !in setOf("file", "content", null)) return null
        val headers = if (isSameOrigin(source.audio, source.video)) source.headers else emptyMap()
        val factory = DefaultDataSource.Factory(context, OkHttpDataSource.Factory(client).setDefaultRequestProperties(headers))
        var remaining = if (remote) 160L shl 20 else 640L shl 20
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
            val formats = (0 until extractor.trackCount).map {
                val format = extractor.getTrackFormat(it)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true)
                    MediaFormatUtil.createFormatFromMediaFormat(format) else androidx.media3.common.Format.Builder().build()
            }
            val index = formats.indices.filter { formats[it].sampleMimeType?.startsWith("audio/") == true }
                .maxByOrNull { i ->
                    val f = formats[i]
                    (if (languageMatchesPreference(f.language, source.original.orEmpty())) 4 else 0) +
                        (if (f.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0) 1 else 0) -
                        (if (f.roleFlags and C.ROLE_FLAG_COMMENTARY != 0) 8 else 0)
                } ?: return null
            extractor.selectTrack(index)
            val analyzer = SpeechAnalyzer(SileroVad(SileroVadBundle.load()), timeline)
            val sink = AudioSyncDecoder(analyzer, analyzer, allowVendorDecoders = true)
            decoder = sink
            val buf = ByteBuffer.allocate(256 * 1024)
            val dialogueCues = AutoSyncSdhCueFilter.dialogueCues(cues).ifEmpty { cues }
            if (dialogueCues.isEmpty()) return null
            val points = listOf(8, 22, 38, 54, 72, 88).map { pct ->
                val idx = (pct * dialogueCues.size / 100).coerceIn(0, dialogueCues.lastIndex)
                (dialogueCues[idx].startTimeMs - 3500).coerceAtLeast(0)
            }.distinct()
            for ((n, start) in points.withIndex()) {
                if (remaining < 1024 * 1024) break
                job.ensureActive()
                val stop = remaining - remaining / (points.size - n)
                extractor.seekTo(start * 1000, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
                val landedMs = extractor.sampleTime / 1000
                if (landedMs < 0 || abs(landedMs - start) > 25_000) continue
                val windowEndUs = (landedMs + 28_000L) * 1000L
                while (remaining > stop + 65536 && extractor.sampleTime in 0 until windowEndUs) {
                    job.ensureActive()
                    if (extractor.sampleSize !in 1L..buf.capacity().toLong()) break
                    buf.clear()
                    val size = extractor.readSampleData(buf, 0)
                    if (size <= 0) break
                    val enqueueStart = System.nanoTime()
                    while (!sink.offer(formats[index], extractor.sampleTime, buf.array(), 0, size, dropOnOverflow = false)) {
                        job.ensureActive()
                        if (!sink.accepts(formats[index]) || System.nanoTime() - enqueueStart > 2_000_000_000L) return null
                        Thread.sleep(6)
                    }
                    if (!extractor.advance()) break
                }
                if (!sink.awaitDrained(3500)) return null
                if (n != points.lastIndex) sink.discontinuity()
            }
        } finally {
            decoder?.release()
            extractor.release()
        }
        return SmartSpeech.fit(timeline, cues)
    }

    private class LivePcmChunk(
        val mono: FloatArray,
        val frames: Int,
        val sampleRate: Int,
        val mediaTimeUs: Long,
    )

    private suspend fun livePlaybackAudioMap(sourceUrl: String, cues: List<SubtitleSyncCue>, job: Job): SmartShift? {
        if (!AudioSyncTaps.hasAttachedSinkFor(sourceUrl)) return null
        val timeline = SpeechTimeline()
        val analyzer = SpeechAnalyzer(SileroVad(SileroVadBundle.load()), timeline)
        val queue = java.util.concurrent.ArrayBlockingQueue<LivePcmChunk>(64)
        val firstPcmNs = java.util.concurrent.atomic.AtomicLong(0L)
        val capturedSamples = java.util.concurrent.atomic.AtomicLong(0L)
        val discontinuity = java.util.concurrent.atomic.AtomicBoolean(false)
        val listener = object : PlaybackPcmListener {
            override fun wantsPlaybackPcm(mediaTimeUs: Long, durationUs: Long): Boolean =
                job.isActive && !discontinuity.get() && capturedSamples.get() < 18L * 48_000L

            override fun onPlaybackPcm(mono: FloatArray, frames: Int, sampleRate: Int, mediaTimeUs: Long) {
                if (!job.isActive || discontinuity.get() || frames <= 0 || sampleRate <= 0) return
                firstPcmNs.compareAndSet(0L, System.nanoTime())
                // Copy off the audio playback thread immediately; SileroVad runs on the worker coroutine.
                val copyLen = minOf(frames, mono.size)
                if (copyLen <= 0) return
                queue.offer(LivePcmChunk(mono.copyOf(copyLen), copyLen, sampleRate, mediaTimeUs))
            }
        }
        AudioSyncTaps.attachSmart(sourceUrl, listener)
        var lastMediaTimeUs = -1L
        try {
            val startedNs = System.nanoTime()
            while (job.isActive) {
                if (discontinuity.get()) return null
                var drained = false
                while (job.isActive) {
                    val chunk = queue.poll() ?: break
                    drained = true
                    if (lastMediaTimeUs >= 0L && (chunk.mediaTimeUs < lastMediaTimeUs - 500_000L || chunk.mediaTimeUs > lastMediaTimeUs + 2_500_000L)) {
                        discontinuity.set(true)
                        return null
                    }
                    lastMediaTimeUs = chunk.mediaTimeUs + (chunk.frames.toLong() * 1_000_000L) / chunk.sampleRate
                    analyzer.accept(chunk.mono, chunk.frames, chunk.sampleRate, chunk.mediaTimeUs)
                    capturedSamples.addAndGet((chunk.frames.toLong() * 48_000L) / chunk.sampleRate)
                    if (capturedSamples.get() >= 18L * 48_000L) break
                }
                val now = System.nanoTime()
                if (firstPcmNs.get() == 0L && now - startedNs > 1_500_000_000L) return null
                if (capturedSamples.get() >= 18L * 48_000L) break
                if (now - startedNs > 22_000_000_000L) break
                if (!AudioSyncTaps.hasAttachedSinkFor(sourceUrl)) return null
                if (!drained) delay(30)
            }
        } finally {
            AudioSyncTaps.detachSmart(listener)
        }
        if (discontinuity.get()) return null
        job.ensureActive()
        return SmartSpeech.fitLive(timeline, cues)
    }
}
