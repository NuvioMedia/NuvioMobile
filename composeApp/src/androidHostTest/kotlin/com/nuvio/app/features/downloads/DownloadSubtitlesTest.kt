package com.nuvio.app.features.downloads

import android.content.pm.ProviderInfo
import android.os.Bundle
import androidx.core.content.FileProvider
import com.nuvio.app.R
import com.nuvio.app.features.player.ExternalPlayerPlaybackRequest
import com.nuvio.app.features.player.PlayerSubtitleCueParser
import com.nuvio.app.features.player.SubtitleFileCache
import com.nuvio.app.features.player.prepareExternalPlayerLaunch
import com.nuvio.app.features.player.SubtitleAddonRequest
import com.nuvio.app.features.player.SubtitleRepository
import com.nuvio.app.features.streams.StreamSubtitle
import java.io.File
import java.net.URI
import java.util.Collections
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadSubtitlesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun backgroundDownloadSavesAddonAndStreamSubtitlesBeforeVideo(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val paths = Collections.synchronizedList(mutableListOf<String>())
        val playerSubtitles = SubtitleRepository.addonSubtitles.value
        val server = MockWebServer()
        server.start()
        val addonUrl = server.url("/english").toString()
        val frenchUrl = server.url("/french").toString()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                paths += request.path.orEmpty()
                return when (request.path) {
                    "/subtitles/series/tt123%3A1%3A2.json" -> MockResponse().setBody(
                        """{"subtitles":[{"id":"english","url":"$addonUrl","lang":"eng"},{"id":"french","url":"$frenchUrl","lang":"fre"}]}""",
                    )
                    "/english" -> MockResponse().setBody(srt)
                    "/french" -> if (request.getHeader("Authorization") == "Bearer subtitle") {
                        MockResponse().setBody("WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nBonjour\n")
                    } else MockResponse().setResponseCode(401)
                    "/video" -> MockResponse().setBody("complete video")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val scheduler = AndroidDownloadScheduler(context)
        val item = downloadItem(server.url("/video").toString()).copy(
            fileName = "offline-episode.mkv",
            contentType = "series",
            videoId = "tt123:1:2",
            subtitleRequests = listOf(SubtitleAddonRequest(
                server.url("/subtitles/series/tt123%3A1%3A2.json").toString(), "opensubtitles", "OpenSubtitles",
            )),
            sourceSubtitles = listOf(
                StreamSubtitle(server.url("/french").toString(), "fr", "French", mapOf("Authorization" to "Bearer subtitle")),
            ),
        )
        try {
            val transfer = scheduler.store.begin(item)
            assertFalse(scheduler.execute(transfer) { })
        } finally {
            server.shutdown()
        }

        val restored = AndroidDownloadScheduler(context).restore(item)
        val uri = assertNotNull(restored.localFileUri)
        val tracks = DownloadSubtitles.localSubtitles(uri)
        assertEquals(DownloadStatus.Completed, restored.status)
        assertEquals(setOf("en", "fr"), tracks.map { it.language }.toSet())
        assertEquals("/video", paths.last())
        assertEquals(1, paths.count { it == "/english" })
        assertEquals(1, paths.count { it == "/french" })
        assertTrue(tracks.single { it.language == "en" }.name.orEmpty().contains("OpenSubtitles"))
        assertEquals(playerSubtitles, SubtitleRepository.addonSubtitles.value)
        tracks.forEach {
            assertTrue(it.url.startsWith("file:"))
            assertTrue(it.headers.isNullOrEmpty())
            assertTrue(PlayerSubtitleCueParser.parse(File(URI(it.url)).readText(), it.url).isNotEmpty())
        }
        assertTrue(tracks.single { it.language == "fr" }.url.endsWith(".vtt"))
        withTimeout(1_000) { DownloadSubtitles.prepare(restored, uri) }
        assertEquals(tracks, DownloadSubtitles.localSubtitles(uri))

        scheduler.remove(item.fileName)
        withTimeout(5_000) {
            while (DownloadSubtitles.localSubtitles(uri).isNotEmpty()) delay(10)
        }
    }

    @Test
    fun oversizedSubtitleAndAbandonedTrackAreExcluded(): Unit = runBlocking {
        val video = File(temporary.newFolder(), "movie.mkv")
        val directory = File(video.path + ".subtitles").apply { mkdirs() }
        val orphan = File(directory, "22.srt").apply { writeText(srt) }
        val other = File(directory, "notes.txt").apply { writeText("keep") }
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(srt + "a".repeat(2 * 1024 * 1024)))
            DownloadSubtitles.prepare(downloadItem().copy(sourceSubtitles = listOf(
                StreamSubtitle(server.url("/large.srt").toString(), "en"),
            )), video.toURI().toString())
        }
        assertTrue(DownloadSubtitles.localSubtitles(video.toURI().toString()).isEmpty())
        assertFalse(orphan.exists())
        assertTrue(other.isFile)
    }

    @Test
    fun unavailableAndInvalidSubtitlesDoNotFailTheVideo(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/valid.srt" -> MockResponse().setBody(srt)
                    "/invalid.srt" -> MockResponse().setBody("<html>Access denied</html>")
                    "/video" -> MockResponse().setBody("video")
                    else -> MockResponse().setResponseCode(503)
                }
            }
            val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            val item = downloadItem(server.url("/video").toString()).copy(
                fileName = "partial-subtitles.mkv",
                subtitleRequests = listOf(SubtitleAddonRequest(server.url("/failed-addon").toString(), "failed", "Failed addon")),
                sourceSubtitles = listOf("valid", "invalid", "missing").map {
                    StreamSubtitle(server.url("/$it.srt").toString(), "en", it)
                },
            )
            val transfer = scheduler.store.begin(item)
            assertFalse(scheduler.execute(transfer) { })
            val completed = assertNotNull(scheduler.store.get(item.fileName)).item
            assertEquals(DownloadStatus.Completed, completed.status)
            assertEquals(listOf("valid"), DownloadSubtitles.localSubtitles(completed.localFileUri!!).map { it.name })
        }
    }

    @Test
    fun removingOneSavedTrackKeepsTheVideoAndOtherLanguage(): Unit = runBlocking {
        val video = File(temporary.newFolder(), "movie.mkv").apply { writeText("video") }
        val uri = video.toURI().toString()
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(MockResponse().setBody(srt)) }
            DownloadSubtitles.prepare(downloadItem().copy(sourceSubtitles = listOf(
                StreamSubtitle(server.url("/one").toString(), "en"),
                StreamSubtitle(server.url("/two").toString(), "ar"))), uri)
        }
        val track = DownloadSubtitles.localSubtitles(uri).first { it.language == "ar" }
        DownloadSubtitles.removeLocalTrack(uri, track.url)
        assertTrue(!File(URI(track.url)).exists())
        assertEquals("en", DownloadSubtitles.localSubtitles(uri).single().language)
        assertEquals("video", video.readText())
    }

    @Test
    fun savedSubtitlesFollowVideoDirectoryMovesAndIgnoreMissingFiles(): Unit = runBlocking {
        val oldDirectory = temporary.newFolder("old")
        val video = File(oldDirectory, "movie.mkv")
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(srt))
            val item = downloadItem().copy(sourceSubtitles = listOf(StreamSubtitle(server.url("/sub").toString(), "en")))
            DownloadSubtitles.prepare(item, video.toURI().toString())
        }
        val newDirectory = File(temporary.root, "new")
        assertTrue(oldDirectory.renameTo(newDirectory))
        val movedUri = File(newDirectory, video.name).toURI().toString()
        val track = DownloadSubtitles.localSubtitles(movedUri).single()
        assertEquals(srt, File(URI(track.url)).readText())
        File(URI(track.url)).delete()
        assertTrue(DownloadSubtitles.localSubtitles(movedUri).isEmpty())
    }

    @Test
    fun externalPlayersReceiveReadableLocalSubtitlesWithoutAddonRequests(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val provider = ProviderInfo().apply {
            authority = "${context.packageName}.fileprovider"
            name = FileProvider::class.java.name
            packageName = context.packageName
            applicationInfo = context.applicationInfo
            grantUriPermissions = true
            metaData = Bundle().apply { putInt("android.support.FILE_PROVIDER_PATHS", R.xml.file_paths) }
        }
        shadowOf(context.packageManager).addOrUpdateProvider(provider)
        SubtitleFileCache.initialize(context)
        val uri = File(temporary.newFolder(), "movie.mkv").toURI().toString()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(srt))
            DownloadSubtitles.prepare(
                downloadItem().copy(sourceSubtitles = listOf(StreamSubtitle(server.url("/en.srt").toString(), "en", "English"))),
                uri,
            )
        }
        val permanentTrack = DownloadSubtitles.localSubtitles(uri).single()
        val request = withTimeout(2_000) {
            prepareExternalPlayerLaunch(
                request = ExternalPlayerPlaybackRequest(uri, "Offline movie"),
                type = "movie",
                videoId = "offline",
                forwardSubtitles = true,
                sendSkipSegments = false,
                preferredLanguage = "en",
                secondaryLanguage = null,
                onOverlayMessage = {},
            )
        }
        val forwarded = assertNotNull(request.subtitles).single()
        assertTrue(forwarded.url.startsWith("content://"))
        assertEquals(srt, File(context.cacheDir, "subtitles/en_English.srt").readText())
        SubtitleFileCache.clearCache()
        assertEquals(srt, File(URI(permanentTrack.url)).readText())
    }

    @Test
    fun subtitleSourcesSurvivePersistenceAndLegacyDownloadsStillDecode() {
        val legacy = downloadItem()
        val item = legacy.copy(
            subtitleRequests = listOf(SubtitleAddonRequest("https://example.com/subtitles/movie/tt1.json", "addon", "Addon")),
            sourceSubtitles = listOf(StreamSubtitle("https://example.com/en.srt", "en", headers = mapOf("Authorization" to "subtitle"))),
        )
        assertEquals(item, Json.decodeFromString<DownloadItem>(Json.encodeToString(item)))
        val decodedLegacy = Json.decodeFromString<DownloadItem>(Json.encodeToString(legacy))
        assertTrue(decodedLegacy.subtitleRequests.isEmpty())
        assertTrue(decodedLegacy.sourceSubtitles.isEmpty())
    }

    @Test
    fun subtitlePolicyFiltersAndCapsWithSavedTracks() {
        val candidates = listOf("ara", "eng", "fra").flatMap { language ->
            (1..8).map { i -> StreamSubtitle("https://example.test/$language/$i.srt", language) }
        }
        val preferred = DownloadSubtitlePolicy(listOf("ar", "en"))
        val selected = selectDownloadSubtitles(candidates, preferred)
        assertEquals(10, selected.size)
        assertEquals(5, selected.count { it.language == "ara" })
        assertEquals(5, selected.count { it.language == "eng" })
        assertEquals(7, selectDownloadSubtitles(candidates, preferred, listOf("ar", "ar", "en")).size)
        assertTrue(selectDownloadSubtitles(candidates, DownloadSubtitlePolicy(emptyList())).isEmpty())
        assertEquals(10, selectDownloadSubtitles(candidates, DownloadSubtitlePolicy()).size)
        assertEquals(candidates, selectDownloadSubtitles(candidates, null))
    }

    @Test
    fun exactHashThenFilenameThenSourceOrderWithoutGuessing() {
        val hash = "1234567890abcdef"
        val generic = StreamSubtitle("https://example.test/first.srt", "en", "generic")
        val nameMatch = StreamSubtitle("https://example.test/Movie.2025.en.srt", "en")
        val hashMatch = StreamSubtitle("https://example.test/third.srt", "en")
        val misleading = StreamSubtitle("https://example.test/x.srt?token=$hash", "en", "other")
        val policy = DownloadSubtitlePolicy(listOf("en"), "Movie.2025.mkv", hash)
        val candidates = listOf(generic, nameMatch, misleading, hashMatch)
        assertEquals(listOf(hashMatch, nameMatch, generic, misleading),
            rankDownloadSubtitles(candidates, policy, mapOf(hashMatch.url to "match-$hash")))
        assertEquals(candidates, rankDownloadSubtitles(candidates, null))
        assertEquals(policy, Json.decodeFromString<DownloadSubtitlePolicy>(Json.encodeToString(policy)))
    }

    @Test
    fun brokenCandidatesAreReplacedWithoutExceedingLanguageCap(): Unit = runBlocking {
        val uri = File(temporary.newFolder(), "movie.mkv").toURI().toString()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.path.orEmpty().startsWith("/bad")) MockResponse().setBody("<html>invalid</html>")
                    else MockResponse().setBody(srt)
            }
            val candidates = (1..4).map { StreamSubtitle(server.url("/bad$it.srt").toString(), "en") } +
                (1..8).map { StreamSubtitle(server.url("/good$it.srt").toString(), "eng") } +
                (1..4).map { StreamSubtitle(server.url("/other$it.srt").toString(), "fr") }
            val item = downloadItem().copy(sourceSubtitles = candidates, subtitlePolicy = DownloadSubtitlePolicy(listOf("en")))
            DownloadSubtitles.prepare(item, uri)
            val tracks = DownloadSubtitles.localSubtitles(uri)
            assertEquals(5, tracks.size)
            assertTrue(tracks.all { it.language == "eng" })
            assertEquals(9, server.requestCount)
            DownloadSubtitles.prepare(item, uri)
            assertEquals(9, server.requestCount)
        }
    }

    @Test
    fun temporaryProviderFailureRetriesOnlyMissingTracksOnResume(): Unit = runBlocking {
        val uri = File(temporary.newFolder(), "movie.mkv").toURI().toString()
        MockWebServer().use { server ->
            var unavailable = true
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.path == "/second.srt" && unavailable) {
                        unavailable = false
                        return MockResponse().setResponseCode(503)
                    }
                    return MockResponse().setBody(srt)
                }
            }
            val tracks = listOf("first", "second").map { StreamSubtitle(server.url("/$it.srt").toString(), "en") }
            val item = downloadItem().copy(sourceSubtitles = tracks, subtitlePolicy = DownloadSubtitlePolicy(listOf("en")))
            DownloadSubtitles.prepare(item, uri)
            assertEquals(1, DownloadSubtitles.localSubtitles(uri).size)
            DownloadSubtitles.prepare(item, uri)
            assertEquals(2, DownloadSubtitles.localSubtitles(uri).size)
            DownloadSubtitles.prepare(item, uri)
            assertEquals(3, server.requestCount)
        }
    }

    @Test
    fun attemptsStayBoundedWhenEverySubtitleFails(): Unit = runBlocking {
        val uri = File(temporary.newFolder(), "movie.mkv").toURI().toString()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setBody("not a subtitle")
            }
            val candidates = listOf("en", "ar", "fr").flatMap { lang ->
                (1..40).map { StreamSubtitle(server.url("/$lang/$it.srt").toString(), lang) }
            }
            DownloadSubtitles.prepare(downloadItem().copy(sourceSubtitles = candidates,
                subtitlePolicy = DownloadSubtitlePolicy()), uri)
            assertTrue(DownloadSubtitles.localSubtitles(uri).isEmpty())
            assertEquals(30, server.requestCount)
            val requested = (1..30).map {
                server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS)?.path.orEmpty()
            }
            assertTrue(requested.all { it.isNotBlank() })
            assertTrue(requested.groupingBy { it.split('/')[1] }.eachCount().values.all { it <= 15 })
        }
    }

    @Test
    fun invalidManifestTrackCannotEscapeSubtitleDirectory(): Unit = runBlocking {
        val uri = File(temporary.newFolder(), "movie.mkv").toURI().toString()
        val storage = DownloadSubtitleStorage(uri)
        storage.write("manifest.json", """{"complete":true,"tracks":[{"sourceUrl":"https://example.test/a","fileName":"../outside.srt","language":"en"}]}""")
        assertTrue(DownloadSubtitles.localSubtitles(uri).isEmpty())
        DownloadSubtitles.prepare(downloadItem().copy(subtitlePolicy = DownloadSubtitlePolicy(emptyList())), uri)
        assertTrue(DownloadSubtitles.localSubtitles(uri).isEmpty())
    }

    private val srt = "1\n00:00:01,000 --> 00:00:02,000\nHello\n"
}
