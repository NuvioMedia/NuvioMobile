package com.nuvio.app.features.player

import android.app.Application
import java.io.*
import java.util.Locale
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmartSyncTest {
    @Test fun rejectsConflictingOrUnverifiedTiming() {
        val cues = List(60) { SubtitleSyncCue(60000L * it, text = "Test") }
        val a = SmartShift(1.0, 600.0)
        val b = SmartShift(25.0 / 23.976, 600.0)
        assertFalse(SmartSync.needsCorrection(cues, SmartShift(1.0, -169.0)))
        assertTrue(SmartSync.needsCorrection(cues, a))
        assertNull(SmartSync.choose(cues, listOf(a), null, false, SmartMode.AUTO))
        assertNull(SmartSync.choose(cues, listOf(a), b, false, SmartMode.AUTO))
        assertNull(SmartSync.choose(cues, emptyList(), a, false, SmartMode.REFERENCE))
        assertSame(a, SmartSync.choose(cues, listOf(a), SmartShift(1.0, 650.0), false, SmartMode.AUTO))
        assertSame(b, SmartSync.choose(cues, emptyList(), b, false, SmartMode.AUDIO))
    }

    @Test fun correctedFileIsScopedAndReversible() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val a = SmartFiles(dir, "media-a", "ar")
            a.save("source", SyncOutput("fixed", "srt", true), -800)
            assertEquals("fixed", a.find("source")?.readText())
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
            assertTrue(result.changed)
            val output = PlayerSubtitleCueParser.parse(result.body, "ar.srt")
            val expected = PlayerSubtitleCueParser.parse(body(0, "مرحباً"), "ar.srt")
            assertEquals(expected.map { it.text }, output.map { it.text })
            assertTrue(expected.indices.all { abs(expected[it].startTimeMs - output[it].startTimeMs) < 160 })
        } finally { reference.delete() }
    }

    @Test fun readsOnlineSubtitleAndRejectsFailures() = runBlocking {
        val app = RuntimeEnvironment.getApplication<Application>()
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
}
