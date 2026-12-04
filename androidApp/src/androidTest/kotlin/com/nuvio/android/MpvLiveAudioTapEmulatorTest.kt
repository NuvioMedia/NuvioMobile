package com.nuvio.android

import android.net.Uri
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
// v2: queued (StandardTestDispatcher) effects resume on the main thread after withContext, like the app.
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.app.features.player.AndroidPlaybackEngine
import com.nuvio.app.features.player.PlatformPlayerSurface
import com.nuvio.app.features.player.PlayerEngineController
import com.nuvio.app.features.player.PlayerPlaybackSnapshot
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.streams.StreamSubtitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

@RunWith(AndroidJUnit4::class)
class MpvLiveAudioTapEmulatorTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun streamsContinuousPreGainPcmAcrossMutePauseAndSeek() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val wavFile = File(instrumentation.targetContext.cacheDir, "mpv-live-tap-test.wav")
        writeModulatedStereoWav(wavFile, durationSeconds = 20, sampleRate = 48_000)

        val visible = mutableStateOf(true)
        var controller: PlayerEngineController? = null
        var snapshot = PlayerPlaybackSnapshot()
        var playbackError: String? = null
        PlayerSettingsRepository.ensureLoaded()

        try {
            compose.setContent {
                if (visible.value) {
                    PlatformPlayerSurface(
                        sourceUrl = Uri.fromFile(wavFile).toString(),
                        modifier = Modifier.fillMaxSize(),
                        playbackEngine = AndroidPlaybackEngine.Libmpv,
                        playWhenReady = true,
                        onControllerReady = { controller = it },
                        onSnapshot = { snapshot = it },
                        onError = { playbackError = it },
                    )
                }
            }

            compose.waitUntil(30_000) {
                compose.runOnIdle {
                    assertNull("Unexpected playback error: $playbackError", playbackError)
                    controller != null && snapshot.durationMs >= 15_000L && snapshot.isPlaying
                }
            }

            val tapsClass = Class.forName("com.nuvio.app.features.audiosync.AudioSyncTaps")
            val tapsInstance = tapsClass.getField("INSTANCE").get(null)
            val currentTapMethod = tapsClass.declaredMethods.first { it.name.startsWith("currentMpvTap") }
            val tap = currentTapMethod.invoke(tapsInstance)
            assertNotNull("Expected AndroidMpvLiveAudioTap attached to AudioSyncTaps", tap)
            val tapClass = tap!!.javaClass

            val isSupported = tapClass.getMethod("isSupported").invoke(tap) as Boolean
            val isAvailable = tapClass.getMethod("isAvailable").invoke(tap) as Boolean
            // Stock mpv-android-lib has no tap: skip rather than fail until the patched AAR ships.
            assumeTrue("libmpv build has no live audio tap (0010-audio-tap.patch)", isSupported)
            assertTrue("Expected patched libmpv live audio tap isAvailable == true", isAvailable)

            // Mute mpv output to prove the tap hooks pre-gain / pre-mute audio in ao_process().
            val mpvObj = tapClass.declaredMethods.first { it.name.startsWith("getMpv") }.invoke(tap)!!
            mpvObj.javaClass.getMethod("setPropertyBoolean", String::class.java, Boolean::class.javaPrimitiveType)
                .invoke(mpvObj, "mute", true)

            val enableMethod = tapClass.getMethod("enable", Int::class.javaPrimitiveType)
            val setPausedMethod = tapClass.getMethod(
                "setPaused",
                Long::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            )
            val disableMethod = tapClass.getMethod("disable", Long::class.javaPrimitiveType)

            val chunkClass = Class.forName("com.nuvio.app.features.audiosync.MpvAudioTapChunk")
            val readIntoMethod = tapClass.getMethod(
                "readInto",
                Long::class.javaPrimitiveType,
                FloatArray::class.java,
                Int::class.javaPrimitiveType,
                chunkClass,
            )

            val token = enableMethod.invoke(tap, 65_536) as Long
            assertNotEquals("Expected non-zero tap ownership token", 0L, token)

            val samples = FloatArray(4_096)
            val chunk = chunkClass.getDeclaredConstructor().newInstance()
            val getSampleRate = chunkClass.getMethod("getSampleRate")
            val getGeneration = chunkClass.getMethod("getGeneration")
            val getPtsUs = chunkClass.getMethod("getPtsUs")
            val getFlags = chunkClass.getMethod("getFlags")
            val clearChunk = chunkClass.getMethod("clear")

            var totalSamples = 0L
            var chunkCount = 0
            var observedSampleRate = 0
            var minPtsUs = Long.MAX_VALUE
            var maxPtsUs = Long.MIN_VALUE
            var lastPtsUs = -1L
            var monotonicPtsCount = 0
            var maxRms = 0.0
            var lastGeneration = -1

            val collectUntil = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < collectUntil) {
                clearChunk.invoke(chunk)
                val read = readIntoMethod.invoke(tap, token, samples, samples.size, chunk) as Int
                assertTrue("readInto returned error: $read", read >= 0)
                if (read > 0) {
                    chunkCount++
                    totalSamples += read
                    val sr = getSampleRate.invoke(chunk) as Int
                    val gen = getGeneration.invoke(chunk) as Int
                    val pts = getPtsUs.invoke(chunk) as Long
                    if (sr > 0) observedSampleRate = sr
                    if (pts < minPtsUs) minPtsUs = pts
                    if (pts > maxPtsUs) maxPtsUs = pts
                    if (lastPtsUs >= 0L && pts >= lastPtsUs) monotonicPtsCount++
                    lastPtsUs = pts
                    lastGeneration = gen

                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val s = samples[i].toDouble()
                        sumSq += s * s
                    }
                    val rms = sqrt(sumSq / read)
                    if (rms > maxRms) maxRms = rms
                } else {
                    Thread.sleep(20L)
                }
            }

            Log.i(
                TAG,
                "Continuous tap stats while MUTED: chunks=$chunkCount samples=$totalSamples sr=$observedSampleRate " +
                    "ptsRange=${minPtsUs}..${maxPtsUs}us maxRms=$maxRms gen=$lastGeneration",
            )
            assertTrue("Expected >= 5 PCM chunks, got $chunkCount", chunkCount >= 5)
            assertTrue("Expected >= 48000 samples (~1s+), got $totalSamples", totalSamples >= 48_000L)
            assertTrue("Expected valid sampleRate > 0, got $observedSampleRate", observedSampleRate > 0)
            assertTrue("Expected advancing PTS >= 800ms, got ${maxPtsUs - minPtsUs}us", maxPtsUs - minPtsUs >= 800_000L)
            assertTrue("Expected monotonic PTS chunks, got $monotonicPtsCount", monotonicPtsCount >= 4)
            assertTrue("Expected non-zero pre-gain RMS while muted, got $maxRms", maxRms > 0.05)

            // Pause tap capture without destroying tap.
            setPausedMethod.invoke(tap, token, true)
            // Drain anything already in the ring before pause took effect.
            val drainUntil = System.currentTimeMillis() + 300L
            while (System.currentTimeMillis() < drainUntil) {
                clearChunk.invoke(chunk)
                val r = readIntoMethod.invoke(tap, token, samples, samples.size, chunk) as Int
                if (r == 0) break
            }
            Thread.sleep(450L)
            clearChunk.invoke(chunk)
            val whilePaused = readIntoMethod.invoke(tap, token, samples, samples.size, chunk) as Int
            assertEquals("Expected 0 samples written while tap is paused", 0, whilePaused)

            // Resume tap capture and verify generation bump + samples resume.
            val genBeforeResume = lastGeneration
            setPausedMethod.invoke(tap, token, false)
            var resumedSamples = 0
            var genAfterResume = genBeforeResume
            val resumeDeadline = System.currentTimeMillis() + 2_500L
            while (System.currentTimeMillis() < resumeDeadline) {
                clearChunk.invoke(chunk)
                val r = readIntoMethod.invoke(tap, token, samples, samples.size, chunk) as Int
                if (r > 0) {
                    resumedSamples += r
                    genAfterResume = getGeneration.invoke(chunk) as Int
                    if (resumedSamples >= 4_096) break
                } else {
                    Thread.sleep(20L)
                }
            }
            Log.i(TAG, "After resume: samples=$resumedSamples gen=$genBeforeResume->$genAfterResume")
            assertTrue("Expected samples to resume after unpausing tap", resumedSamples >= 4_096)
            assertTrue("Expected generation bump on resume ($genBeforeResume -> $genAfterResume)", genAfterResume > genBeforeResume)

            // Seek to 12s and verify reset_audio_state bumps generation and PTS jumps forward.
            val genBeforeSeek = genAfterResume
            compose.runOnIdle { controller!!.seekTo(12_000L) }
            var postSeekPtsUs = -1L
            var genAfterSeek = genBeforeSeek
            val seekDeadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < seekDeadline) {
                clearChunk.invoke(chunk)
                val r = readIntoMethod.invoke(tap, token, samples, samples.size, chunk) as Int
                if (r > 0) {
                    val g = getGeneration.invoke(chunk) as Int
                    val p = getPtsUs.invoke(chunk) as Long
                    if (g > genBeforeSeek && p >= 11_000_000L) {
                        genAfterSeek = g
                        postSeekPtsUs = p
                        break
                    }
                } else {
                    Thread.sleep(20L)
                }
            }
            Log.i(TAG, "After seek(12s): pts=${postSeekPtsUs}us gen=$genBeforeSeek->$genAfterSeek")
            assertTrue("Expected generation bump after seek ($genBeforeSeek -> $genAfterSeek)", genAfterSeek > genBeforeSeek)
            assertTrue("Expected post-seek PTS >= 11s, got ${postSeekPtsUs}us", postSeekPtsUs >= 11_000_000L)

            // Disable tap and verify EOF flag on subsequent read.
            disableMethod.invoke(tap, token)
            clearChunk.invoke(chunk)
            val afterDisable = readIntoMethod.invoke(tap, token, samples, samples.size, chunk) as Int
            val eofFlags = getFlags.invoke(chunk) as Int
            assertEquals(0, afterDisable)
            assertTrue("Expected EOF flag (4) after disable, got $eofFlags", (eofFlags and 4) != 0)
        } finally {
            compose.runOnIdle { visible.value = false }
            wavFile.delete()
        }
    }

    @Test
    fun audioSyncFallbackUsesLiveTapWithSpotSamplingOffOnLibmpv() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val wavFile = File(instrumentation.targetContext.cacheDir, "mpv-audiosync-e2e.wav")
        writeModulatedStereoWav(wavFile, durationSeconds = 25, sampleRate = 48_000)

        // Enable AutoSync + AudioSync fallback with spot sampling OFF (live tap only!).
        val autoPrefsCls = Class.forName("com.nuvio.app.features.autosync.AutoSyncPreferencesRepository")
        val autoPrefs = autoPrefsCls.getField("INSTANCE").get(null)
        autoPrefsCls.getMethod("ensureLoaded").invoke(autoPrefs)
        autoPrefsCls.getMethod("setPreferredSubtitleAutoSyncOnStart", Boolean::class.javaPrimitiveType)
            .invoke(autoPrefs, true)

        // initialize() loads persisted settings, so it must run before we override them below.
        val fallbackCompanion = Class.forName("com.nuvio.app.features.audiosync.AudioSyncFallback")
            .getField("Companion").get(null)
        fallbackCompanion.javaClass.getMethod("initialize", android.content.Context::class.java)
            .invoke(fallbackCompanion, instrumentation.targetContext)

        val audioSettingsCls = Class.forName("com.nuvio.app.features.audiosync.AudioSyncSettings")
        val audioSettings = audioSettingsCls.getField("INSTANCE").get(null)
        val samplingEnumCls = Class.forName("com.nuvio.app.features.audiosync.AudioSamplingMode")
        val samplingOff = java.lang.Enum.valueOf(samplingEnumCls as Class<out Enum<*>>, "OFF")
        audioSettingsCls.getMethod("setFallbackEnabled", Boolean::class.javaPrimitiveType)
            .invoke(audioSettings, true)
        audioSettingsCls.getMethod("setSamplingMode", samplingEnumCls)
            .invoke(audioSettings, samplingOff)

        val srtBody = buildString {
            // AudioSubtitleSyncController skips tracks under 20 dialogue cues.
            for (i in 1..22) {
                val startSec = i + 1
                append("$i\n")
                append(String.format("00:00:%02d,000 --> 00:00:%02d,600\n", startSec, startSec))
                append("Test dialogue line number $i\n\n")
            }
        }.toByteArray(Charsets.UTF_8)

        val visible = mutableStateOf(true)
        var controller: PlayerEngineController? = null
        var snapshot = PlayerPlaybackSnapshot()
        var playbackError: String? = null

        try {
            val wavBytes = wavFile.readBytes()
            withHttpFiles(
                mapOf(
                    "/test.wav" to ("audio/wav" to wavBytes),
                    "/test.srt" to ("application/x-subrip" to srtBody),
                ),
            ) { baseUrl ->
                val wavUrl = "$baseUrl/test.wav"
                val srtUrl = "$baseUrl/test.srt"
                compose.setContent {
                    if (visible.value) {
                        PlatformPlayerSurface(
                            sourceUrl = wavUrl,
                            externalSubtitles = listOf(StreamSubtitle(srtUrl, "en", "Shifted English")),
                            modifier = Modifier.fillMaxSize(),
                            playbackEngine = AndroidPlaybackEngine.Libmpv,
                            playWhenReady = false,
                            onControllerReady = { controller = it },
                            onSnapshot = { snapshot = it },
                            onError = { playbackError = it },
                        )
                    }
                }

                compose.waitUntil(30_000) {
                    compose.runOnIdle {
                        assertNull(playbackError)
                        controller != null && snapshot.durationMs >= 20_000L && controller!!.getSubtitleTracks().isNotEmpty()
                    }
                }

                val tapsClass0 = Class.forName("com.nuvio.app.features.audiosync.AudioSyncTaps")
                val tap0 = tapsClass0.declaredMethods.first { it.name.startsWith("currentMpvTap") }
                    .invoke(tapsClass0.getField("INSTANCE").get(null))
                assumeTrue(
                    "libmpv build has no live audio tap (0010-audio-tap.patch)",
                    tap0 != null && tap0.javaClass.getMethod("isSupported").invoke(tap0) == true,
                )

                // Trigger AutoSync on the external subtitle -> falls back to AudioSyncFallback.forMpv with sampling OFF.
                compose.runOnIdle {
                    val ctrl = controller!!
                    ctrl.javaClass.getMethod("setSubtitleUriWithSelectedAutoSync", String::class.java)
                        .invoke(ctrl, srtUrl)
                    ctrl.play()
                }

                // Wait up to 8s for live playback audio to flow through MpvLiveAudioReader -> Silero VAD -> SpeechTimeline.
                val coordField = controller!!.javaClass.getDeclaredField("coordinator").apply { isAccessible = true }
                val coordinator = coordField.get(controller!!)!!
                val fallbackField = coordinator.javaClass.getDeclaredField("audioFallback").apply { isAccessible = true }

                var nativeHandle = 0L
                var activeToken = 0L
                var spotOnly = true
                var knownFrames = 0
                val deadline = System.currentTimeMillis() + 10_000L
                while (System.currentTimeMillis() < deadline) {
                    val tapsClass = Class.forName("com.nuvio.app.features.audiosync.AudioSyncTaps")
                    val tapsInstance = tapsClass.getField("INSTANCE").get(null)
                    val tap = tapsClass.declaredMethods.first { it.name.startsWith("currentMpvTap") }.invoke(tapsInstance)
                    if (tap != null) {
                        val handleField = tap.javaClass.getDeclaredField("tapHandle").apply { isAccessible = true }
                        val activeTokenField = tap.javaClass.getDeclaredField("activeToken").apply { isAccessible = true }
                        nativeHandle = handleField.getLong(tap)
                        activeToken = activeTokenField.getLong(tap)
                    }
                    val fallback = fallbackField.get(coordinator)
                    if (fallback != null) {
                        val syncCtrlField = fallback.javaClass.getDeclaredField("controller").apply { isAccessible = true }
                        val syncCtrl = syncCtrlField.get(fallback)!!
                        spotOnly = syncCtrl.javaClass.getMethod("getSpotOnly").invoke(syncCtrl) as Boolean
                        val timelineField = syncCtrl.javaClass.getDeclaredField("timeline").apply { isAccessible = true }
                        val timeline = timelineField.get(syncCtrl)!!
                        knownFrames = timeline.javaClass.getMethod("knownFrameCount").invoke(timeline) as Int
                    }
                    if (nativeHandle != 0L && activeToken != 0L && !spotOnly && knownFrames >= 30) break
                    // Composition-scoped coroutines (the fallback ticker) run on the rule's virtual clock.
                    compose.mainClock.advanceTimeBy(150L)
                    Thread.sleep(150L)
                }

                Log.i(
                    TAG,
                    "AudioSyncFallback live tap state with sampling=OFF: handle=$nativeHandle token=$activeToken " +
                        "spotOnly=$spotOnly knownFrames=$knownFrames isPlaying=${snapshot.isPlaying} " +
                        "positionMs=${snapshot.positionMs} readerPaused=" +
                        runCatching {
                            val fb = fallbackField.get(coordinator)!!
                            val reader = fb.javaClass.getDeclaredField("mpvLiveReader").apply { isAccessible = true }.get(fb)!!
                            val flow = reader.javaClass.getDeclaredField("pausedFlow").apply { isAccessible = true }.get(reader)
                            (flow as kotlinx.coroutines.flow.StateFlow<*>).value
                        }.getOrElse { "n/a(${it.javaClass.simpleName})" } +
                        " bgOrPip=" + runCatching {
                            val tapsClass = Class.forName("com.nuvio.app.features.audiosync.AudioSyncTaps")
                            val tap = tapsClass.declaredMethods.first { it.name.startsWith("currentMpvTap") }
                                .invoke(tapsClass.getField("INSTANCE").get(null))!!
                            tap.javaClass.getMethod("isBackgroundOrPip").invoke(tap)
                        }.getOrElse { "n/a(${it.javaClass.simpleName})" } +
                        " dutyWindow=" + runCatching {
                            val fb = fallbackField.get(coordinator)!!
                            val sc = fb.javaClass.getDeclaredField("controller").apply { isAccessible = true }.get(fb)!!
                            sc.javaClass.getMethod("isInDutyWindowForLiveTap").invoke(sc)
                        }.getOrElse { "n/a(${it.javaClass.simpleName})" },
                )
                assertNotEquals(
                    "Expected AudioSyncFallback to have enabled libmpv live audio tap with sampling=OFF",
                    0L,
                    nativeHandle,
                )
                assertNotEquals(
                    "Expected non-zero activeToken held by AudioSyncFallback's MpvLiveAudioReader",
                    0L,
                    activeToken,
                )
                assertEquals("Expected spotOnly == false when patched live tap is active", false, spotOnly)
                assertTrue(
                    "Expected Silero VAD SpeechTimeline to ingest live libmpv PCM frames (got $knownFrames)",
                    knownFrames >= 30,
                )
            }
        } finally {
            compose.runOnIdle { visible.value = false }
            wavFile.delete()
        }
    }

    private fun writeModulatedStereoWav(file: File, durationSeconds: Int, sampleRate: Int) {
        val totalFrames = durationSeconds * sampleRate
        val channels = 2
        val dataBytes = totalFrames * channels * 2
        val out = ByteArrayOutputStream(44 + dataBytes)
        fun writeLEInt(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        fun writeLEShort(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeLEInt(36 + dataBytes)
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        writeLEInt(16)
        writeLEShort(1) // PCM
        writeLEShort(channels)
        writeLEInt(sampleRate)
        writeLEInt(sampleRate * channels * 2)
        writeLEShort(channels * 2)
        writeLEShort(16)
        out.write("data".toByteArray(Charsets.US_ASCII))
        writeLEInt(dataBytes)

        val pcmBuf = ByteArray(4096 * 4)
        var pos = 0
        for (n in 0 until totalFrames) {
            val t = n.toDouble() / sampleRate
            // Modulated harmonic speech-like waveform at ~0.25 amplitude.
            val env = 0.55 + 0.45 * sin(2.0 * PI * 3.0 * t)
            val s = 0.25 * env * (sin(2.0 * PI * 220.0 * t) + 0.5 * sin(2.0 * PI * 440.0 * t))
            val sample16 = (s * 32767.0).toInt().coerceIn(-32768, 32767)
            val lo = (sample16 and 0xFF).toByte()
            val hi = ((sample16 ushr 8) and 0xFF).toByte()
            pcmBuf[pos++] = lo
            pcmBuf[pos++] = hi
            pcmBuf[pos++] = lo
            pcmBuf[pos++] = hi
            if (pos == pcmBuf.size) {
                out.write(pcmBuf)
                pos = 0
            }
        }
        if (pos > 0) out.write(pcmBuf, 0, pos)
        file.writeBytes(out.toByteArray())
    }

    private fun withHttpFiles(files: Map<String, Pair<String, ByteArray>>, block: (String) -> Unit) {
        ServerSocket(0).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    while (!server.isClosed) {
                        val socket = server.accept()
                        thread(isDaemon = true) {
                            runCatching {
                                socket.use { s ->
                                    val reader = s.getInputStream().bufferedReader()
                                    val requestLine = reader.readLine().orEmpty()
                                    val path = requestLine.split(' ').getOrNull(1)?.substringBefore('?').orEmpty()
                                    var rangeHeader: String? = null
                                    while (true) {
                                        val line = reader.readLine()
                                        if (line.isNullOrEmpty()) break
                                        if (line.startsWith("Range:", ignoreCase = true)) {
                                            rangeHeader = line.substringAfter(':').trim()
                                        }
                                    }
                                    val entry = files[path]
                                    val out = DataOutputStream(s.getOutputStream())
                                    if (entry == null) {
                                        out.writeBytes("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                                        out.flush()
                                        return@use
                                    }
                                    val (contentType, body) = entry
                                    if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                                        val spec = rangeHeader.removePrefix("bytes=").substringBefore(',')
                                        val start = spec.substringBefore('-').toIntOrNull() ?: 0
                                        val end = (spec.substringAfter('-', "").toIntOrNull() ?: (body.size - 1))
                                            .coerceAtMost(body.size - 1)
                                        val len = (end - start + 1).coerceAtLeast(0)
                                        out.writeBytes(
                                            "HTTP/1.1 206 Partial Content\r\n" +
                                                "Content-Type: $contentType\r\n" +
                                                "Accept-Ranges: bytes\r\n" +
                                                "Content-Range: bytes $start-$end/${body.size}\r\n" +
                                                "Content-Length: $len\r\n" +
                                                "Connection: close\r\n\r\n",
                                        )
                                        if (len > 0) out.write(body, start, len)
                                        out.flush()
                                    } else {
                                        out.writeBytes(
                                            "HTTP/1.1 200 OK\r\n" +
                                                "Content-Type: $contentType\r\n" +
                                                "Accept-Ranges: bytes\r\n" +
                                                "Content-Length: ${body.size}\r\n" +
                                                "Connection: close\r\n\r\n",
                                        )
                                        out.write(body)
                                        out.flush()
                                    }
                                }
                            }
                        }
                    }
                }
            }
            block("http://127.0.0.1:${server.localPort}")
        }
    }

    private companion object {
        const val TAG = "MpvLiveAudioTapTest"
    }
}
