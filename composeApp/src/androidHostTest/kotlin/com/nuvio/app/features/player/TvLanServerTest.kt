package com.nuvio.app.features.player

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.test.*

class TvLanServerTest {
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

    @Test fun parsesHttpRangesCleanly() {
        assertEquals(0L to 99L, parseHttpRange("bytes=0-", 100L))
        assertEquals(10L to 25L, parseHttpRange("bytes=10-25", 100L))
        assertEquals(90L to 99L, parseHttpRange("bytes=-10", 100L))
        assertNull(parseHttpRange("bytes=100-120", 100L))
        assertNull(parseHttpRange("bytes=50-10", 100L))
    }
}
