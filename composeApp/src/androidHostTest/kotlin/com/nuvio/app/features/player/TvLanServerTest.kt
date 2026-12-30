package com.nuvio.app.features.player

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.test.*

class TvLanServerTest {
    @Test fun reconnectMatchesTheFileEvenAfterReorderingAndRespectsOff() {
        val entry = TvServedEntry("ep3", "Episode", "file:///three", "three.mkv", "three", "three.ass",
            "three.srt", null, null, listOf(TvLocalTrack("ar", "Arabic"), TvLocalTrack("en", "English")),
            TvSubtitles(listOf("Arabic", "English"), 1, 0))
        val choice = TvReconnectText(1, "receiver", "ep3", entry.videoUri, "ar", -300)
        val restored = choice.restore(1, "receiver", entry)
        assertEquals(0, restored.tracks.selected)
        assertEquals(-300, restored.tracks.delayMs)
        assertEquals(-1, choice.copy(source = null).restore(1, "receiver", entry).tracks.selected)
        assertEquals(entry, choice.restore(2, "receiver", entry))
        assertEquals(entry, choice.restore(1, "other", entry))
        assertEquals(entry, choice.copy(id = "ep2").restore(1, "receiver", entry))
        assertEquals(entry, choice.copy(source = "deleted").restore(1, "receiver", entry))
    }

    @Test fun directVideoIsLimitedToHeaderFreeHttps() {
        val movie = "https://example.org/movie.mkv"
        assertEquals(movie, tvDirectUrl(movie, emptyMap()))
        assertNull(tvDirectUrl(movie, mapOf("Authorization" to "private")))
        assertNull(tvDirectUrl("$movie?token=private", emptyMap()))
        assertNull(tvDirectUrl("http://example.org/movie.mkv", emptyMap()))
        assertNull(tvDirectUrl("https://user:pass@example.org/movie.mkv", emptyMap()))
    }

    @Test fun subtitleRedirectDropsCredentialsAndRejectsOversizedChunkedBody() {
        val a = okhttp3.mockwebserver.MockWebServer()
        val b = okhttp3.mockwebserver.MockWebServer()
        a.start()
        b.start()
        try {
            a.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(302)
                .setHeader("Location", b.url("/file.srt").toString()))
            b.enqueue(okhttp3.mockwebserver.MockResponse().setBody("مرحبا"))
            val auth = mapOf("Authorization" to "test", "Cookie" to "session=test", "X-Api-Key" to "private")
            assertEquals("مرحبا", readRemoteSubtitleText(a.url("/sub").toString(), auth))
            assertEquals("test", a.takeRequest().getHeader("Authorization"))
            val received = b.takeRequest()
            auth.keys.forEach { assertNull(received.getHeader(it)) }
            b.enqueue(okhttp3.mockwebserver.MockResponse().setChunkedBody("x".repeat(MaxLocalSubtitleBytes + 1), 32768))
            assertNull(readRemoteSubtitleText(b.url("/large").toString()))
        } finally { a.shutdown(); b.shutdown() }
    }

    @Test fun onlyBoundReceiverCanReadEpisodeTracksByIndex() {
        val files = listOf("العربية", "English").map { text ->
            File.createTempFile("tv-sub", ".srt").apply { writeText("1\n00:00:01,000 --> 00:00:04,000\n$text") }
        }
        try {
            val sources = files.map { TvLocalTrack(it.toURI().toString(), it.name) }
            val entry = TvServedEntry("e", "Title", "", "sample.mkv", "sample", "sample.ass",
                "sample.srt", null, null, sources, TvSubtitles(listOf("ar", "en"), 1, 500),
                com.nuvio.app.features.profiles.ProfileRepository.activeProfileId)
            TvLanServer(null, listOf(entry), { error("No ASS conversion") }, hostAddress = "127.0.0.1").use { server ->
                fun url(i: Int) = URL("${server.baseUrl}/${tvSubtitlePath(0, i)}")
                assertFailsWith<java.io.FileNotFoundException> { url(0).readText() }
                server.onlyPeer = java.net.InetAddress.getByName("127.0.0.1")
                files.forEachIndexed { i, file -> assertEquals(file.readText(), url(i).readText()) }
                assertFailsWith<java.io.FileNotFoundException> { url(2).readText() }
            }
        } finally { files.forEach { it.delete() } }
    }

    @Test fun servesDirectoryM3uAssSrtAndPartialVideoRanges() {
        val tempFile = File.createTempFile("nuvio-tv-test", ".mkv")
        tempFile.writeBytes("0123456789ABCDEF".encodeToByteArray())
        val srt = "1\n00:00:00,500 --> 00:00:02,000\nمرحباً بالتلفزيون"
        var style = SubtitleStyleState(
            fontSizeSp = 22,
            appearance = SubtitleAppearance(brightness = 50),
        )
        val entry = TvServedEntry(
            id = "ep-1",
            title = "Movie (2024)",
            videoUri = tempFile.toURI().toString(),
            videoFileName = "Movie (2024).mkv",
            stem = "Movie (2024)",
            assFileName = "Movie (2024).ar.ass",
            srtFileName = "Movie (2024).ar.srt",
            subtitleText = srt,
            subtitleSourceName = "Movie (2024).ar.srt",
        )

        val server = TvLanServer(
            context = null,
            entries = listOf(entry),
            styleProvider = { style },
            hostAddress = "127.0.0.1",
        )
        try {
            // 1. Kodi-compatible directory listing defaults to .ar.ass
            val dirHtml = URL("${server.baseUrl}/").readText()
            assertTrue("Movie%20%282024%29.mkv" in dirHtml)
            assertTrue("Movie%20%282024%29.ar.ass" in dirHtml)
            assertFalse("Movie%20%282024%29.ar.srt" in dirHtml)

            // 2. Switching to plain SRT updates directory & M3U dynamically
            server.preferAss = false
            val srtDirHtml = URL("${server.baseUrl}/").readText()
            assertTrue("Movie%20%282024%29.ar.srt" in srtDirHtml)

            server.preferAss = true
            val m3u = URL(server.playlistUrl).readText()
            assertTrue("#EXTM3U" in m3u)
            assertTrue("#EXTVLCOPT:sub-file=${server.baseUrl}/Movie%20%282024%29.ar.ass" in m3u)
            assertTrue("${server.baseUrl}/Movie%20%282024%29.mkv" in m3u)

            // 3. ASS endpoint applies current HDR brightness & cues
            val ass = URL("${server.baseUrl}/Movie%20%282024%29.ar.ass").readText()
            assertTrue("[V4+ Styles]" in ass)
            assertTrue("مرحباً بالتلفزيون" in ass)
            assertTrue("&H00808080" in ass || "&H007F7F7F" in ass)

            // 4. SRT endpoint serves raw SRT
            val servedSrt = URL("${server.baseUrl}/Movie%20%282024%29.ar.srt").readText()
            assertEquals(srt, servedSrt)

            // 5. Partial Range request returns 206 with exact slice
            val conn = (URL("${server.baseUrl}/Movie%20%282024%29.mkv").openConnection() as HttpURLConnection).apply {
                setRequestProperty("Range", "bytes=4-9")
            }
            assertEquals(206, conn.responseCode)
            assertEquals("bytes 4-9/16", conn.getHeaderField("Content-Range"))
            assertEquals("456789", conn.inputStream.bufferedReader().readText())
            conn.disconnect()

            // 6. Wrong token returns 404
            val badConn = URL("http://127.0.0.1:${server.port}/wrongtoken/").openConnection() as HttpURLConnection
            assertEquals(404, badConn.responseCode)
            badConn.disconnect()
        } finally {
            server.close()
            tempFile.delete()
        }
    }

    @Test fun directPlayPreservesBytesAcrossFourGiBBoundary() {
        val file = File.createTempFile("remux-range", ".mkv")
        val start = (1L shl 32) - 8192
        val payload = ByteArray(262147) { (it % 251).toByte() }
        try {
            java.io.RandomAccessFile(file, "rw").use {
                it.seek(start)
                it.write(payload)
            }
            val entry = TvServedEntry("0", "Sample", file.toURI().toString(), "sample.mkv",
                "sample", "sample.ass", "sample.srt", null, null)
            TvLanServer(null, listOf(entry), { SubtitleStyleState() }, hostAddress = "127.0.0.1").use { server ->
                val conn = URL(server.videoUrl(entry)).openConnection() as HttpURLConnection
                try {
                    conn.setRequestProperty("Range", "bytes=$start-")
                    assertEquals(206, conn.responseCode)
                    assertEquals("bytes $start-${file.length() - 1}/${file.length()}", conn.getHeaderField("Content-Range"))
                    assertContentEquals(payload, conn.inputStream.use { it.readBytes() })
                } finally { conn.disconnect() }
            }
        } finally { file.delete() }
    }

    @Test fun parsesHttpRangesCleanly() {
        assertEquals(0L to 99L, parseHttpRange("bytes=0-", 100L))
        assertEquals(10L to 25L, parseHttpRange("bytes=10-25", 100L))
        assertEquals(90L to 99L, parseHttpRange("bytes=-10", 100L))
        assertNull(parseHttpRange("bytes=100-120", 100L))
        assertNull(parseHttpRange("bytes=50-10", 100L))
    }

    @Test fun convertsWebVttEvenWithoutExtensionAndEmitsDelayHeader() {
        val vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:03.500\nمرحباً"
        val file = File.createTempFile("tv-vtt", "").apply { writeText(vtt) }
        try {
            val track = TvLocalTrack(file.toURI().toString(), file.name)
            val entry = TvServedEntry(
                id = "e1",
                title = "Episode 1",
                videoUri = "",
                videoFileName = "ep1.mkv",
                stem = "ep1",
                assFileName = "ep1.ar.ass",
                srtFileName = "ep1.ar.srt",
                subtitleText = vtt,
                subtitleSourceName = file.name,
                sources = listOf(track),
                tracks = TvSubtitles(listOf("ar"), 0, 0),
                owner = com.nuvio.app.features.profiles.ProfileRepository.activeProfileId,
            )
            TvLanServer(null, listOf(entry), { SubtitleStyleState() }, hostAddress = "127.0.0.1").use { server ->
                server.onlyPeer = java.net.InetAddress.getByName("127.0.0.1")
                val conn = URL("${server.baseUrl}/${tvSubtitlePath(0, 0)}").openConnection() as HttpURLConnection
                try {
                    assertEquals(200, conn.responseCode)
                    assertEquals("0", conn.getHeaderField("X-Nuvio-Delay"))
                    val body = conn.inputStream.bufferedReader().readText()
                    assertFalse(body.startsWith("WEBVTT"))
                    assertTrue("00:00:01,000 --> 00:00:03,500" in body)
                    assertTrue("مرحباً" in body)
                } finally { conn.disconnect() }
            }
        } finally { file.delete() }
    }

    @Test fun preservesPostSmartSyncManualDelay() {
        val dir = java.nio.file.Files.createTempDirectory("tv-delay-test").toFile()
        val syncedAfterZero = File(dir, "sync_0.srt").apply { createNewFile() }
        val syncedAfterPreDelay = File(dir, "sync_-3000.srt").apply { createNewFile() }
        try {
            assertEquals(0, resolvePostSmartDelayMs(null, 0))
            assertEquals(200, resolvePostSmartDelayMs(null, 200))
            assertEquals(200, resolvePostSmartDelayMs(syncedAfterZero, 200))
            assertEquals(200, resolvePostSmartDelayMs(syncedAfterPreDelay, 200))
            assertEquals(0, resolvePostSmartDelayMs(syncedAfterPreDelay, -3000))
        } finally {
            dir.deleteRecursively()
        }
    }
}
