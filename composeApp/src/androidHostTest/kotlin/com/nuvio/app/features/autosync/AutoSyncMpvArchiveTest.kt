package com.nuvio.app.features.autosync

import android.app.Application
import com.nuvio.app.features.player.PlayerEngineController
import com.nuvio.app.features.player.SubtitleEpisode
import io.mockk.mockk
import io.mockk.verify
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** mpv opens add-on subtitle URLs itself and cannot read a ZIP: the extracted subtitle replaces that track. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AutoSyncMpvArchiveTest {
    private val server = MockWebServer()
    private val files = mutableMapOf<String, ByteArray>()
    private val requests = Collections.synchronizedList(mutableListOf<String>())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val written = Collections.synchronizedMap(mutableMapOf<String, String>())
    private val replaced = CompletableDeferred<Pair<String, String>>()
    private val replacements = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
    private val delays = mutableMapOf<String, Long>()
    private val base = mockk<PlayerEngineController>(relaxed = true)

    private fun srt(text: String) = "1\n00:00:01,000 --> 00:00:02,000\n$text\n"

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requests += path
                val body = files[path] ?: return MockResponse().setResponseCode(404)
                val range = request.getHeader("Range")?.removePrefix("bytes=")?.split('-')
                    ?: return MockResponse().setBody(Buffer().write(body)).setHeadersDelay(delays[path] ?: 0, TimeUnit.MILLISECONDS)
                val start = range[0].toInt()
                val end = minOf(range[1].toInt(), body.size - 1)
                if (start >= body.size) return MockResponse().setResponseCode(416)
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-$end/${body.size}")
                    .setBody(Buffer().write(body.copyOfRange(start, end + 1)))
            }
        }
        server.start()
        files["/pack.srt"] = zip("Show.S01E01.srt" to srt("One"), "Show.S01E02.srt" to srt("Two"))
        files["/plain.srt"] = srt("Plain").toByteArray()
        AutoSyncPreferencesRepository.setPreferredSubtitleAutoSyncOnStart(true)
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.shutdown()
    }

    private fun controller(
        sourceUrl: String,
        audioFallback: AutoSyncMpvAudioFallback? = null,
    ): AutoSyncMpvEngineController {
        val platform = object : AutoSyncMpvPlatform {
            override suspend fun writeSubtitleFile(fileName: String, stalePrefix: String, content: String): String {
                written[fileName] = content
                return "/cache/$fileName"
            }
        }
        val coordinator = AutoSyncMpvCoordinator(
            scope = scope,
            sourceUrl = sourceUrl,
            sourceHeaders = emptyMap(),
            getSubtitleHeaders = { emptyMap() },
            getPreferredLanguage = { "en" },
            platform = platform,
            audioFallbackFactory = audioFallback?.let { fallback -> { fallback } },
        )
        coordinator.setContent("series", "tt1:1:2", episode = SubtitleEpisode(season = 1, episode = 2))
        return coordinator.wrap(base) { url, path ->
            replacements += url to path
            replaced.complete(url to path)
        } as AutoSyncMpvEngineController
    }

    private suspend fun awaitReplacement(): Pair<String, String> = withTimeout(10_000) { replaced.await() }

    @Test
    fun `without AutoSync a zip is replaced by the playing episode's subtitle`() = runBlocking {
        val url = server.url("/pack.srt").toString()

        controller(server.url("/video.mkv").toString()).setSubtitleUri(url)

        val (replacedUrl, path) = awaitReplacement()
        verify { base.setSubtitleUri(url) }
        assertEquals(url, replacedUrl)
        assertTrue(path.substringAfterLast('/').startsWith("${LIBMPV_AUTOSYNC_FILE_PREFIX}zip_"))
        assertEquals(srt("Two"), written[path.substringAfterLast('/')])
    }

    @Test
    fun `a plain subtitle stays on the url mpv loads`() = runBlocking {
        val url = server.url("/plain.srt").toString()

        controller(server.url("/video.mkv").toString()).setSubtitleUri(url)

        withTimeout(10_000) { while ("/plain.srt" !in requests) delay(20) }
        delay(300)
        verify { base.setSubtitleUri(url) }
        assertFalse(replaced.isCompleted)
        assertTrue(written.isEmpty())
    }

    @Test
    fun `an AutoSync run shares its download with the zip replacement`() = runBlocking {
        val url = server.url("/pack.srt").toString()

        controller(server.url("/video.mkv").toString()).setSubtitleUriWithAutoSync(url)

        val (replacedUrl, path) = awaitReplacement()
        assertEquals(url, replacedUrl)
        assertEquals(srt("Two"), written[path.substringAfterLast('/')])
        // The video cannot be indexed here, so the run ends without a result; one download served both.
        withTimeout(10_000) { while ("/video.mkv" !in requests) delay(20) }
        delay(500)
        assertEquals(1, requests.count { it == "/pack.srt" })
    }

    @Test
    fun `a local video without AutoSync still gets the extracted subtitle`() = runBlocking {
        val url = server.url("/pack.srt").toString()

        controller("file:///storage/video.mkv").setSubtitleUriWithAutoSync(url)

        val (_, path) = awaitReplacement()
        assertEquals(srt("Two"), written[path.substringAfterLast('/')])
    }

    @Test
    fun `a subtitle with AutoSync turned off still gets the extracted subtitle`() = runBlocking {
        val url = server.url("/pack.srt").toString()
        val controller = controller(server.url("/video.mkv").toString())
        controller.setAutoSyncOverrides(mapOf(url to AutoSyncOverride.DISABLED))

        controller.setSubtitleUriWithAutoSync(url)

        val (replacedUrl, path) = awaitReplacement()
        assertEquals(url, replacedUrl)
        assertEquals(srt("Two"), written[path.substringAfterLast('/')])
        assertFalse("/video.mkv" in requests)
    }

    @Test
    fun `audio sync takes over from the extracted subtitle`() = runBlocking {
        val url = server.url("/pack.srt").toString()
        val takenOver = CompletableDeferred<Pair<String, String>>()
        val audio = object : AutoSyncMpvAudioFallback {
            override fun arm() = Unit
            override fun disarm() = Unit
            override fun takeOver(url: String, shownSource: String): Boolean = takenOver.complete(url to shownSource)
            override fun stop(restoreOriginalOnMpv: Boolean) = Unit
            override fun release() = Unit
        }
        val controller = controller(server.url("/video.mkv").toString(), audio)
        controller.setAutoSyncOverrides(mapOf(url to AutoSyncOverride.AUDIO))

        controller.setSubtitleUriWithAutoSync(url)

        val (takenOverUrl, shownSource) = withTimeout(10_000) { takenOver.await() }
        assertEquals(url, takenOverUrl)
        assertEquals(awaitReplacement().second, shownSource)
    }

    @Test
    fun `a synced result replaces the extracted subtitle`() = runBlocking {
        val video = serveVideo()
        files["/pack.srt"] = zip("Show.S01E01.srt" to srt("One"), "Show.S01E02.srt" to shiftedSubtitle(video))
        val url = server.url("/pack.srt").toString()

        controller(video).setSubtitleUriWithSelectedAutoSync(url)

        withTimeout(30_000) { while (replacements.size < 2) delay(20) }
        val (extracted, synced) = replacements.toList()
        assertEquals(url, extracted.first)
        assertTrue(extracted.second.substringAfterLast('/').startsWith("${LIBMPV_AUTOSYNC_FILE_PREFIX}zip_"))
        assertEquals(extracted.second, synced.first)
        assertFalse(synced.second.substringAfterLast('/').startsWith("${LIBMPV_AUTOSYNC_FILE_PREFIX}zip_"))
        assertEquals(1, requests.count { it == "/pack.srt" })
    }

    @Test
    fun `an extracted subtitle that comes late does not replace another synced one`() = runBlocking {
        val video = serveVideo()
        files["/fits.srt"] = shiftedSubtitle(video).toByteArray()
        delays["/pack.srt"] = 6_000
        val url = server.url("/pack.srt").toString()
        val fits = server.url("/fits.srt").toString()
        val controller = controller(video)
        controller.setAutoSyncSubtitleCandidates(
            listOf(url, fits).map { AutoSyncSubtitleCandidate(url = it, language = "en") },
        )

        controller.setSubtitleUriWithAutoSync(url)

        val (replacedUrl, path) = withTimeout(30_000) { replaced.await() }
        assertEquals(url, replacedUrl)
        assertFalse(path.substringAfterLast('/').startsWith("${LIBMPV_AUTOSYNC_FILE_PREFIX}zip_"))
        withTimeout(30_000) {
            while (written.keys.none { it.startsWith("${LIBMPV_AUTOSYNC_FILE_PREFIX}zip_") }) delay(20)
        }
        delay(300)
        assertEquals(1, replacements.size)
    }

    private fun serveVideo(): String {
        files["/video.mkv"] =
            checkNotNull(javaClass.classLoader?.getResourceAsStream("autosync/video_srt.mkv")).use { it.readBytes() }
        return server.url("/video.mkv").toString()
    }

    /** A subtitle with the video's own dialogue timing, two seconds late. */
    private suspend fun shiftedSubtitle(video: String): String {
        fun time(ms: Long) = "%02d:%02d:%02d,%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1_000 % 60, ms % 1_000)
        val cues = checkNotNull(EmbeddedSubtitleTimelineLoader.load(video)).tracks.single().cues
        return cues.withIndex().joinToString("\n") { (index, cue) ->
            "${index + 1}\n${time(cue.startTimeMs + 2_000)} --> ${time(cue.endTimeMs + 2_000)}\nThis is spoken line number $index\n"
        }
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, text) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }
}
