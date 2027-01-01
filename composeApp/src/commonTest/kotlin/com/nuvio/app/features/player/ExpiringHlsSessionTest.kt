package com.nuvio.app.features.player

import com.nuvio.app.features.plugins.PluginRuntimeResult
import com.nuvio.app.features.streams.ExpiringLink
import com.nuvio.app.features.streams.renewalOf
import com.nuvio.app.features.streams.toExpiringLink
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val LIFETIME_MS = 120_000L

class ExpiringHlsSessionTest {
    private var renewals = 0
    private var failures = 0
    private var renewalWorks = true
    private var segmentCount = 3
    private var endList = "#EXT-X-ENDLIST"

    private fun TestScope.link(generation: Int): ExpiringLink = ExpiringLink(
        url = "https://cdn.test/p/$generation/master.m3u8?sig=a%2Bb",
        obtainedAtMs = currentTime,
        expiresAtMs = currentTime + LIFETIME_MS,
        renew = {
            renewals++
            if (renewalWorks) link(generation + 1) else null
        },
    )

    private fun TestScope.session() = ExpiringHlsSession(
        link = link(1),
        scope = backgroundScope,
        now = { currentTime },
        onFailed = { failures++ },
        fetch = { url ->
            val text = if ("master" in url) {
                """
                #EXTM3U
                # made for ${url.hashCode()}
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="Italiano",URI="audio/it.m3u8"
                #EXT-X-STREAM-INF:BANDWIDTH=6000000,AUDIO="a"
                1080/video.m3u8
                """.trimIndent()
            } else {
                "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"/key?g=1\",IV=0x1\n" +
                    (0 until segmentCount).joinToString("") { "#EXTINF:6,\nseg$it.ts\n" } + endList
            }
            HlsDocument(url, text)
        },
    )

    private suspend fun ExpiringHlsSession.redirect(path: String) = assertIs<ExpiringHlsReply.Redirect>(reply(path)).url

    @Test
    fun `playlists point to local addresses that redirect to the real ones`() = runTest {
        val session = session()
        assertTrue(session.open())
        val master = assertIs<ExpiringHlsReply.Playlist>(session.reply("p/0/stream.m3u8")).text
        assertTrue("URI=\"../../p/1/it.m3u8\"" in master)
        assertTrue("\n../../p/2/video.m3u8" in master)
        val media = assertIs<ExpiringHlsReply.Playlist>(session.reply("p/2/video.m3u8")).text
        assertTrue("URI=\"../../s/2/0/key\",IV=0x1" in media)
        assertTrue("\n../../s/2/3/seg2.ts\n#EXT-X-ENDLIST" in media)
        assertEquals("https://cdn.test/key?g=1", session.redirect("s/2/0/key"))
        assertEquals("https://cdn.test/p/1/1080/seg2.ts", session.redirect("s/2/3/seg2.ts"))
        assertEquals(ExpiringHlsReply.NotFound, session.reply("s/2/99/x.ts"))
        assertEquals(0, renewals)
    }

    @Test
    fun `a link close to its end is renewed without holding the player`() = runTest {
        val session = session()
        session.redirect("s/2/1/seg0.ts")
        testScheduler.advanceTimeBy(LIFETIME_MS - 20_000L)
        assertEquals("https://cdn.test/p/1/1080/seg1.ts", session.redirect("s/2/2/seg1.ts"))
        runCurrent()
        assertEquals("https://cdn.test/p/2/1080/seg1.ts", session.redirect("s/2/2/seg1.ts"))
        assertEquals(1, renewals)
    }

    @Test
    fun `after a long pause the next segment waits for the new link`() = runTest {
        val session = session()
        session.redirect("s/2/1/seg0.ts")
        testScheduler.advanceTimeBy(LIFETIME_MS * 60)
        assertEquals("https://cdn.test/p/2/1080/seg1.ts", session.redirect("s/2/2/seg1.ts"))
        assertEquals(1, renewals)
    }

    @Test
    fun `a link that cannot be renewed is reported once`() = runTest {
        val session = session()
        session.redirect("s/2/1/seg0.ts")
        renewalWorks = false
        testScheduler.advanceTimeBy(LIFETIME_MS)
        assertEquals(ExpiringHlsReply.Unavailable, session.reply("s/2/2/seg1.ts"))
        assertEquals(ExpiringHlsReply.Unavailable, session.reply("s/2/3/seg2.ts"))
        assertEquals(1, failures)
    }

    @Test
    fun `segments of a different video are never served`() = runTest {
        val session = session()
        session.redirect("s/2/1/seg0.ts")
        segmentCount = 4
        testScheduler.advanceTimeBy(LIFETIME_MS)
        assertEquals(ExpiringHlsReply.Unavailable, session.reply("s/2/2/seg1.ts"))
    }

    @Test
    fun `a live playlist is read again each time`() = runTest {
        endList = ""
        val session = session()
        session.reply("p/2/video.m3u8")
        segmentCount = 4
        testScheduler.advanceTimeBy(LIFETIME_MS)
        val media = assertIs<ExpiringHlsReply.Playlist>(session.reply("p/2/video.m3u8")).text
        assertTrue("https://cdn.test/p/2/1080/seg3.ts" in media)
    }

    @Test
    fun `a link that is not a playlist is not searched again`() = runTest {
        val session = ExpiringHlsSession(link(1), backgroundScope, now = { currentTime }) { HlsDocument(it, "video") }
        assertFalse(session.open())
        assertEquals(0, renewals)
    }

    @Test
    fun `addresses are resolved without changing them`() {
        val base = "https://a.test/x/y.m3u8?t=1/2"
        assertEquals("https://a.test/x/s.ts?q=%2F+a", resolveHttpUrl(base, "s.ts?q=%2F+a"))
        assertEquals("https://a.test/s.ts", resolveHttpUrl(base, "/s.ts"))
        assertEquals("https://b.test/s.ts", resolveHttpUrl(base, "//b.test/s.ts"))
        assertEquals("https://a.test/s.ts", resolveHttpUrl("https://a.test", "s.ts"))
        assertNull(resolveHttpUrl(base, "data:text/plain,a"))
        assertNull(resolveHttpUrl(base, "skd://key"))
    }

    @Test
    fun `a new search gives back the same source`() = runTest {
        val sources = listOf("1080p", "720p").map { PluginRuntimeResult(title = "Film", url = "https://a.test/$it", quality = it) }
        assertEquals(sources[1], sources.reversed().renewalOf(sources[1], 1))
        assertNull(listOf(sources[0]).renewalOf(sources[1], 1))
        assertNull(sources[0].toExpiringLink(0) { sources })
    }
}
