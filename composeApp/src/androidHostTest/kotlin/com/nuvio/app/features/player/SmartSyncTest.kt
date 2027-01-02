package com.nuvio.app.features.player

import android.app.Application
import java.io.*
import java.util.Locale
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.*
import kotlinx.coroutines.async
import com.nuvio.app.features.audiosync.SpeechTimeline
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmartSyncTest {
    @Test fun blockedReadCannotHoldCallerOrPublishLateResults() = runBlocking {
        val lane = SyncAnalysisLane()
        val release = java.util.concurrent.CountDownLatch(1)
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        try {
            val first = async {
                lane.await(500) {
                    entered.complete(Unit)
                    release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    "late"
                }
            }
            kotlinx.coroutines.withTimeout(2000) { entered.await() }
            assertNull(lane.await(50) { "queued" })
            assertNull(kotlinx.coroutines.withTimeout(2000) { first.await() })
            assertEquals("reference", SyncAnalysisLane().await(2000) { "reference" })
        } finally { release.countDown() }
        assertEquals("retry", lane.await(2000) { "retry" })
    }

    @Test fun speechSamplesRecoverPositiveAndNegativeOffsetsAndRejectSilence() {
        val random = Random(334)
        val timeline = SpeechTimeline()
        var start = 10000L
        val originals = List(200) {
            val end = start + random.nextLong(650, 2400)
            SubtitleSyncCue(start, end, "Dialogue").also { start = end + random.nextLong(300, 2900) }
        }
        assertNull(SmartSpeech.fit(timeline, originals))
        for (index in listOf(20, 74, 126, 174)) {
            val frame = SpeechTimeline.frameForTimeUs((originals[index].startTimeMs - 3500) * 1000)
            repeat(810) {
                val time = (frame + it) * 32L - 200L
                timeline.record(frame + it, if (originals.any { cue -> time in cue.startTimeMs until cue.endTimeMs }) 0.98f else 0.01f)
            }
        }
        for (offset in listOf(-3200L, 4800L)) {
            val shifted = originals.map { SubtitleSyncCue(it.startTimeMs + offset, it.endTimeMs + offset, it.text) }
            val fit = assertNotNull(SmartSpeech.fit(timeline, shifted))
            for (i in listOf(0, 100, 199)) assertTrue(abs(fit.mapStartMs(shifted[i].startTimeMs) - originals[i].startTimeMs) < 200)
        }
    }

    @Test fun rejectsConflictingOrUnverifiedTiming() {
        val cues = List(60) { SubtitleSyncCue(60000L * it, text = "Test") }
        val a = SmartShift(1.0, 600.0)
        val b = SmartShift(25.0 / 23.976, 600.0)
        assertFalse(SmartSync.needsCorrection(cues, SmartShift(1.0, -169.0)))
        assertTrue(SmartSync.needsCorrection(cues, a))
        assertSame(a, SmartSync.choose(cues, listOf(a), null, false, SmartMode.AUTO))
        assertNull(SmartSync.choose(cues, listOf(a), b, false, SmartMode.AUTO))
        assertNull(SmartSync.choose(cues, emptyList(), a, false, SmartMode.REFERENCE))
        assertSame(a, SmartSync.choose(cues, listOf(a), null, false, SmartMode.REFERENCE))
        assertSame(a, SmartSync.choose(cues, listOf(a), SmartShift(1.0, 650.0), false, SmartMode.AUTO))
        assertSame(b, SmartSync.choose(cues, emptyList(), b, false, SmartMode.AUDIO))
    }

    @Test fun correctedFileIsScopedAndReversible() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val a = SmartFiles(dir, "media-a", "ar")
            a.save("source", SyncOutput("fixed", "srt", true), -800)
            val first = assertNotNull(a.find("source"))
            assertEquals("fixed", first.readText())
            val second = a.save("source", SyncOutput("corrected again", "srt", true), 0)
            assertNotEquals(first, second)
            assertFalse(first.exists())
            assertEquals(second, a.find("source"))
            assertEquals(-800, second.savedSmartDelay())
            assertNull(a.find("changed"))
            assertNull(SmartFiles(dir, "media-b", "ar").find("source"))
            assertNull(SmartFiles(dir, "media-a", "en").find("source"))
            assertEquals(-800, a.undo())
            assertFailsWith<IllegalStateException> { a.save("source", SyncOutput("late", "srt", true)) }
            assertFalse(a.hasCopy())
        } finally { dir.deleteRecursively() }
    }

    @Test fun alignsArabicAgainstSelectedEnglishReferenceWithoutVideoDownload() = runBlocking {
        val reference = File.createTempFile("reference", ".srt")
        try {
            fun stamp(ms: Long) = String.format(Locale.ROOT, "%02d:%02d:%02d,%03d",
                ms / 3600000, ms / 60000 % 60, ms / 1000 % 60, ms % 1000)
            fun body(shift: Long, line: String) = buildString {
                var start = 20000L + shift
                val random = Random(34)
                repeat(190) { n ->
                    val end = start + random.nextLong(850, 3300)
                    append("${n+1}\n${stamp(start)} --> ${stamp(end)}\n$line $n\n\n")
                    start = end + random.nextLong(120, 4000)
                }
            }
            reference.writeText(body(0, "Hello"))
            val raw = body(4800, "مرحباً")
            val result = SmartSync.run(RuntimeEnvironment.getApplication(), SmartSource("https://example.invalid/no-fetch"),
                SmartText("ar.srt"), raw, emptyList(), SmartMode.REFERENCE, SmartText(reference.toURI().toString()))
            assertNotNull(result)
            val localReferenceOnly = SmartSync.run(RuntimeEnvironment.getApplication(),
                SmartSource("file:///nonexistent-video.mkv"), SmartText("ar.srt"), raw,
                listOf(SmartText(reference.toURI().toString())), SmartMode.REFERENCE)
            assertEquals(result, localReferenceOnly)
            val app = RuntimeEnvironment.getApplication()
            val missingVideo = SmartSource("file:///nonexistent-video.mkv")
            val target = SmartText("ar.srt")
            assertEquals(SmartSyncReason.REFERENCE_NOT_AVAILABLE,
                SmartSync.runDetailed(app, missingVideo, target, raw, emptyList(), SmartMode.REFERENCE).reason)
            val missing = SmartText("file:///nonexistent-reference.srt")
            assertEquals(SmartSyncReason.REFERENCE_UNREADABLE,
                SmartSync.runDetailed(app, missingVideo, target, raw, listOf(missing), SmartMode.REFERENCE).reason)
            reference.writeText(raw)
            assertEquals(SmartSyncReason.REFERENCE_DUPLICATE,
                SmartSync.runDetailed(app, missingVideo, target, raw, emptyList(), SmartMode.REFERENCE,
                    SmartText(reference.toURI().toString())).reason)
            assertTrue(result.changed)
            val output = PlayerSubtitleCueParser.parse(result.body, "ar.srt")
            val expected = PlayerSubtitleCueParser.parse(body(0, "مرحباً"), "ar.srt")
            assertEquals(expected.map { it.text }, output.map { it.text })
            assertTrue(expected.indices.all { abs(expected[it].startTimeMs - output[it].startTimeMs) < 160 })
        } finally { reference.delete() }
    }

    @Test fun readsUtf16AndLegacyArabicSubtitleFiles() = runBlocking {
        val file = File.createTempFile("legacy-subtitle", ".srt")
        try {
            val raw = "1\n00:00:01,000 --> 00:00:03,000\nمرحبًا بالعالم\n"
            for (charset in listOf(Charsets.UTF_16, charset("windows-1256"))) {
                file.writeBytes(raw.toByteArray(charset))
                val app = RuntimeEnvironment.getApplication()
                val source = file.toURI().toString()
                val analyzed = SmartSync.body(app, SmartText(source, language = "ar"))
                assertEquals(raw, analyzed)
                val relay = readLocalSubtitleText(source, app, "ar")
                val cache = SmartFiles(file.parentFile.resolve(file.nameWithoutExtension), "video", source)
                try {
                    val corrected = cache.save(requireNotNull(analyzed), SyncOutput("corrected", "srt", true))
                    assertEquals(corrected, cache.find(requireNotNull(relay)))
                } finally { cache.dir.deleteRecursively() }
            }
        } finally { file.delete() }
    }

    @Test fun readsOnlineSubtitleAndRejectsFailures() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val server = okhttp3.mockwebserver.MockWebServer()
        server.start()
        try {
            val raw = "1\n00:00:01,000 --> 00:00:03,000\nمرحبا بالعالم\n"
            val track = SmartText(server.url("/sub.srt").toString(), language = "ar")
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody(raw))
            assertEquals(raw, SmartSync.body(app, track))
            server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(404).setBody(raw))
            assertNull(SmartSync.body(app, track))
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("a".repeat(3 * 1024 * 1024 + 1)))
            assertNull(SmartSync.body(app, track))
        } finally { server.shutdown() }
    }

    @Test fun syncRepliesPreserveNextAction() {
        val out = ByteArrayOutputStream()
        val reply = TvAction(TvCommand.SYNCED, 412, 6)
        reply.write(DataOutputStream(out))
        TvAction(TvCommand.POLL).write(DataOutputStream(out))
        val input = DataInputStream(out.toByteArray().inputStream())
        assertEquals(reply, TvAction.read(input))
        assertEquals(TvCommand.POLL, TvAction.read(input).type)
    }

    @Test fun detailedOutcomesReportExplicitReasonsAndDiagnostics() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val unreadable = SmartSync.runDetailed(app, SmartSource("https://example.invalid/v.mp4"), SmartText("ar.srt"), null, emptyList(), SmartMode.AUTO)
        assertEquals(SmartSyncReason.UNREADABLE_SUBTITLE, unreadable.reason)
        assertNull(unreadable.output)

        val invalid = SmartSync.runDetailed(app, SmartSource("https://example.invalid/v.mp4"), SmartText("ar.srt"), "1\n00:00:01,000 --> 00:00:02,000\nHi\n", emptyList(), SmartMode.AUTO)
        assertEquals(SmartSyncReason.INVALID_SUBTITLE, invalid.reason)
        assertNull(invalid.output)

        val reference = File.createTempFile("sync-ref-match", ".srt")
        try {
            fun stamp(ms: Long) = String.format(Locale.ROOT, "%02d:%02d:%02d,%03d",
                ms / 3600000, ms / 60000 % 60, ms / 1000 % 60, ms % 1000)
            fun body(line: String) = buildString {
                var start = 10000L
                val random = Random(9)
                repeat(100) { n ->
                    val end = start + random.nextLong(900, 2800)
                    append("${n+1}\n${stamp(start)} --> ${stamp(end)}\n$line $n\n\n")
                    start = end + random.nextLong(200, 3000)
                }
            }
            reference.writeText(body("Hello"))
            val aligned = SmartSync.runDetailed(app, SmartSource("https://example.invalid/no-fetch"),
                SmartText("ar.srt"), body("مرحباً"), emptyList(), SmartMode.REFERENCE, SmartText(reference.toURI().toString()))
            assertEquals(SmartSyncReason.NOT_NEEDED, aligned.reason)
            assertEquals(false, aligned.output?.changed)
        } finally { reference.delete() }

        for (ar in listOf(false, true)) {
            assertTrue(smartSyncDiagnosticMessage(null, ar).isNotBlank())
            for (reason in SmartSyncReason.entries) {
                assertTrue(smartSyncDiagnosticMessage(reason, ar).isNotBlank(), "Empty message for $reason (ar=$ar)")
            }
        }
    }

    @Test fun streamClientFollowsCrossHostRedirectsWithoutLeakingAuthAndRejectsUnranged200() {
        val origin = okhttp3.mockwebserver.MockWebServer()
        val cdn = okhttp3.mockwebserver.MockWebServer()
        origin.start()
        cdn.start()
        try {
            val redirectTarget = "http://127.0.0.1:${cdn.port}/media.mkv"
            origin.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(302).addHeader("Location", redirectTarget))
            cdn.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(206).setBody("ok"))

            val req = okhttp3.Request.Builder()
                .url("http://localhost:${origin.port}/stream")
                .header("Range", "bytes=0-1023")
                .header("Authorization", "Bearer secret-token")
                .header("Cookie", "sid=secret")
                .header("Proxy-Authorization", "Basic secret")
                .build()
            SmartSync.client.newCall(req).execute().use { resp ->
                assertEquals(206, resp.code)
            }
            val originReq = origin.takeRequest()
            assertEquals("Bearer secret-token", originReq.getHeader("Authorization"))
            val cdnReq = cdn.takeRequest()
            assertNull(cdnReq.getHeader("Authorization"))
            assertNull(cdnReq.getHeader("Cookie"))
            assertNull(cdnReq.getHeader("Proxy-Authorization"))

            origin.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(200).setBody("full-body-ignored"))
            val noRangeReq = okhttp3.Request.Builder()
                .url("http://localhost:${origin.port}/no-range")
                .header("Range", "bytes=0-1023")
                .build()
            assertFailsWith<IOException> {
                SmartSync.client.newCall(noRangeReq).execute().close()
            }
        } finally {
            origin.shutdown()
            cdn.shutdown()
        }
    }

    @Test fun smartSyncedCachePathMatchesOnlyDeviceTimingCache() {
        assertTrue(isSmartSyncedCachePath("/data/user/0/com.nuvio.app/files/local-subtitles/1/work/vid/timing/abc.srt"))
        assertFalse(isSmartSyncedCachePath("/storage/emulated/0/Movies/timing/Movie.ar.srt"))
        assertFalse(isSmartSyncedCachePath("/storage/emulated/0/Movies/Movie.ar.srt"))
    }

    @Test fun referenceSelectionPrioritizesOriginalAndEnglishOverSameLanguageLocalCopies() {
        val target = SmartText("file:///downloads/movie.ar.0.srt", language = "ar")
        val locals = (1..5).map { SmartText("file:///downloads/movie.ar.$it.srt", language = "ar") }
        val onlineEn = SmartText("https://subs.example/en.srt", language = "en")
        val onlineJa = SmartText("https://subs.example/ja.srt", language = "ja")
        val onlineEs = SmartText("https://subs.example/es.srt", language = "es")
        val chosen = SmartSync.selectReferenceCandidates(
            target = target,
            alternatives = locals + listOf(onlineEs, onlineEn, onlineJa),
            originalLanguage = "ja",
        )
        assertEquals(onlineJa.url, chosen[0].url)
        assertEquals(onlineEn.url, chosen[1].url)
        assertEquals(onlineEs.url, chosen[2].url)
        assertTrue(chosen.size <= 8)
    }

    @Test fun negativeShiftClampingEarlyCueToZeroRemainsConsistent() {
        val raw = buildString {
            append("1\n00:00:00,800 --> 00:00:02,000\nترجمة تجريبية\n\n")
            var t = 10_000L
            repeat(24) { i ->
                val s = String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", t / 3600000, t / 60000 % 60, t / 1000 % 60, t % 1000)
                val e = String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", (t + 2000) / 3600000, (t + 2000) / 60000 % 60, (t + 2000) / 1000 % 60, (t + 2000) % 1000)
                append("${i + 2}\n$s --> $e\nسطر $i\n\n")
                t += 4_000L
            }
        }
        val cues = PlayerSubtitleCueParser.parse(raw, "ar.srt")
        val map = SmartShift(1.0, -3_000.0)
        val retimed = assertNotNull(com.nuvio.app.features.autosync.AutoSyncSubtitleTextRetimer.retime(raw, map))
        assertTrue(SmartSync.isRetimedSubtitleConsistent(cues, retimed, "ar.srt", map))
    }

    @Test fun chooseResolvesOutliersUsingAudioOrPeerConsensus() {
        val cues = List(60) { SubtitleSyncCue(60_000L * it, text = "Line $it") }
        val wrongCut = SmartShift(1.0, 5_000.0)
        val rightCutA = SmartShift(1.0, -1_200.0)
        val rightCutB = SmartShift(1.0, -1_100.0)
        assertSame(rightCutA, SmartSync.choose(cues, listOf(wrongCut, rightCutA), rightCutB, trusted = false, mode = SmartMode.AUTO))
        assertSame(rightCutA, SmartSync.choose(cues, listOf(wrongCut, rightCutA, rightCutB), null, trusted = false, mode = SmartMode.REFERENCE))
        assertSame(wrongCut, SmartSync.choose(cues, listOf(wrongCut), rightCutA, trusted = true, mode = SmartMode.AUTO))
    }

    @Test fun referenceRegistryPrioritizesBuiltInOriginalLanguageAboveArabicAddons() {
        val embedded = listOf(
            SubtitleTrack(index = 0, id = "emb-ar", label = "Arabic", language = "ar"),
            SubtitleTrack(index = 1, id = "emb-en", label = "English", language = "en"),
            SubtitleTrack(index = 2, id = "emb-ja", label = "Japanese", language = "ja"),
            SubtitleTrack(index = 3, id = "sidecar", label = "Device SRT", language = "ar", localFileKey = "local-1"),
        )
        val addons = listOf(
            AddonSubtitle(id = "a1", url = "https://sub.example/ar1.srt", language = "ar", display = "Arabic 1"),
            AddonSubtitle(id = "a2", url = "https://sub.example/ar2.srt", language = "ar", display = "Arabic 2"),
        )
        val choices = SyncReferenceRegistry.buildChoices(
            embeddedTracks = embedded,
            addonSubtitles = addons,
            deviceSubtitles = emptyList(),
            localRefs = emptyList(),
            selectedUrl = "https://sub.example/ar1.srt",
            originalLanguage = "ja",
            smartTrackOf = { SmartText(it.url, language = it.language) },
            embeddedBadge = "Built-in",
        )
        assertEquals(4, choices.size)
        assertTrue(choices[0].isEmbedded)
        assertEquals("ja", choices[0].language)
        assertTrue(choices[0].track.isEmbeddedReference())
        assertEquals(2, choices[0].track.embeddedTarget()?.trackIndex)
        assertTrue(choices[1].isEmbedded)
        assertEquals("en", choices[1].language)
        assertTrue(choices[2].isEmbedded)
        assertEquals("ar", choices[2].language)
        assertFalse(choices[3].isEmbedded)
    }

    @Test fun speechRefineAnchorsEliminatesMicroFpsDriftAcrossFullRuntime() {
        val trueScale = 1.001
        val trueShift = 500.0
        val anchors = listOf(300_000L, 1_200_000L, 2_400_000L, 3_600_000L).map { subMs ->
            val videoMs = (subMs * trueScale + trueShift).toLong()
            Triple(subMs, videoMs, 0.85)
        }
        val refined = SmartSpeech.refineAnchors(baseScale = 1.0, baseShift = 500.0, anchors = anchors)
        assertTrue(refined.anchors.isEmpty())
        assertTrue(abs(refined.mapStartMs(3_600_000L) - 3_604_100L) <= 15L)
        assertTrue(abs(refined.mapStartMs(1_800_000L) - 1_802_300L) <= 15L)
    }

    @Test fun speechRefineAnchorsSwitchesToPiecewiseMappingOnSceneCutJump() {
        val anchors = listOf(
            Triple(300_000L, 300_500L, 0.90),
            Triple(900_000L, 900_500L, 0.90),
            Triple(1_800_000L, 1_801_700L, 0.90),
            Triple(2_700_000L, 2_701_700L, 0.90),
        )
        val refined = SmartSpeech.refineAnchors(baseScale = 1.0, baseShift = 1_100.0, anchors = anchors)
        assertEquals(4, refined.anchors.size)
        assertTrue(abs(refined.mapStartMs(600_000L) - 600_500L) <= 20L)
        assertTrue(abs(refined.mapStartMs(2_250_000L) - 2_251_700L) <= 20L)
    }

    @Test fun unifiedCoordinatorRoutesOnlineVsLocalAndManualCorrectly() {
        assertEquals(
            SyncEngineRoute.NUVIO_LIVE_CONTINUOUS,
            UnifiedSyncCoordinator.decideRoute(
                sourceUrl = "https://cdn.example/video.mkv",
                subtitleUrl = "https://subs.example/ar.srt",
                isExplicitManualReference = false,
                mode = SmartMode.AUTO,
            ),
        )
        assertEquals(
            SyncEngineRoute.SMART_LOCAL_OR_MANUAL,
            UnifiedSyncCoordinator.decideRoute(
                sourceUrl = "https://cdn.example/video.mkv",
                subtitleUrl = "file:///storage/emulated/0/ar.srt",
                isExplicitManualReference = false,
                mode = SmartMode.AUTO,
            ),
        )
        assertEquals(
            SyncEngineRoute.SMART_LOCAL_OR_MANUAL,
            UnifiedSyncCoordinator.decideRoute(
                sourceUrl = "file:///storage/emulated/0/movie.mkv",
                subtitleUrl = "https://subs.example/ar.srt",
                isExplicitManualReference = false,
                mode = SmartMode.AUTO,
            ),
        )
        assertEquals(
            SyncEngineRoute.SMART_LOCAL_OR_MANUAL,
            UnifiedSyncCoordinator.decideRoute(
                sourceUrl = "https://cdn.example/video.mkv",
                subtitleUrl = "https://subs.example/ar.srt",
                isExplicitManualReference = true,
                mode = SmartMode.AUTO,
            ),
        )
        assertEquals(
            SyncEngineRoute.SMART_LOCAL_OR_MANUAL,
            UnifiedSyncCoordinator.decideRoute(
                sourceUrl = "https://cdn.example/video.mkv",
                subtitleUrl = "https://subs.example/ar.srt",
                isExplicitManualReference = false,
                mode = SmartMode.AUDIO,
            ),
        )
    }

    @Test fun unifiedCoordinatorGroupsBuiltInBeforeExternalReferences() {
        val choices = listOf(
            SmartReferenceChoice(id = "emb:0", display = "Japanese · Built-in", language = "ja", track = SmartText("nuvio-embedded://0", language = "ja"), isEmbedded = true, isLocal = false),
            SmartReferenceChoice(id = "ext:1", display = "Arabic", language = "ar", track = SmartText("https://subs.example/ar.srt", language = "ar"), isEmbedded = false, isLocal = false),
            SmartReferenceChoice(id = "emb:1", display = "English · Built-in", language = "en", track = SmartText("nuvio-embedded://1", language = "en"), isEmbedded = true, isLocal = false),
        )
        val grouped = UnifiedSyncCoordinator.groupReferences(choices)
        assertEquals(2, grouped.builtIn.size)
        assertEquals(1, grouped.external.size)
        assertTrue(grouped.builtIn.all { it.isEmbedded })
        assertTrue(grouped.external.none { it.isEmbedded })
    }
}
