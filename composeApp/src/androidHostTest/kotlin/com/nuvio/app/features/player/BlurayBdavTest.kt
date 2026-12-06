package com.nuvio.app.features.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BlurayBdavTest {

    /** [packets] BDAV packets: a 4-byte header, then a TS packet whose payload counts up from [first]. */
    private fun bdav(packets: Int, first: Int = 0): ByteArray = ByteArray(packets * 192).also { out ->
        for (p in 0 until packets) {
            val base = p * 192
            out[base] = 0x12 // Arrival timestamp bytes.
            out[base + 4] = 0x47
            for (i in 1 until 188) out[base + 4 + i] = ((first + p * 188 + i) and 0xFF).toByte()
        }
    }

    private fun ts(packets: Int): ByteArray = ByteArray(packets * 188).also { out ->
        for (p in 0 until packets) {
            out[p * 188] = 0x47
            for (i in 1 until 188) out[p * 188 + i] = ((p * 188 + i) and 0xFF).toByte()
        }
    }

    @Test fun `bdav packets are recognised and plain transport streams are not`() {
        assertTrue(BlurayPlaylistResolver.isBdavPacketPattern(bdav(3)))
        assertFalse(BlurayPlaylistResolver.isBdavPacketPattern(ts(4)))
        assertFalse(BlurayPlaylistResolver.isBdavPacketPattern(bdav(1)))
        assertFalse(BlurayPlaylistResolver.isBdavPacketPattern("<html><a href=\"BDMV/\">".toByteArray()))
    }

    @Test fun `only blu-ray and avchd extensions take the bdav path`() {
        assertTrue(BlurayPlaylistResolver.isLikelyBdavM2tsUrl("http://127.0.0.1:1/stream/a/00065.m2ts"))
        assertTrue(BlurayPlaylistResolver.isLikelyBdavM2tsUrl("https://host/clips/00001.MTS?token=1"))
        assertFalse(BlurayPlaylistResolver.isLikelyBdavM2tsUrl("https://host/hdv/tape.m2t"))
        assertFalse(BlurayPlaylistResolver.isLikelyBdavM2tsUrl("https://host/movie.mkv?f=a.m2ts"))
        assertFalse(BlurayPlaylistResolver.isLikelyBdavM2tsUrl("https://host/live/channel.ts"))
    }

    @Test fun `mpls play items give clip ids and duration`() {
        fun item(clip: String, inTime: Long, outTime: Long): ByteArray {
            val body = ByteArray(20)
            clip.toByteArray().copyInto(body, 0)
            "M2TS".toByteArray().copyInto(body, 5)
            for (i in 0..3) {
                body[12 + i] = (inTime shr (24 - 8 * i)).toByte()
                body[16 + i] = (outTime shr (24 - 8 * i)).toByte()
            }
            return byteArrayOf(0, 20) + body
        }
        val items = item("00800", 0, 90_000) + item("00801", 90_000, 270_000)
        val playlistStart = 16
        val data = ByteArray(playlistStart + 10 + items.size)
        "MPLS0200".toByteArray().copyInto(data, 0)
        data[11] = playlistStart.toByte()
        data[playlistStart + 4 + 3] = 2 // Two play items.
        items.copyInto(data, playlistStart + 10)

        val parsed = BlurayPlaylistResolver.parseMpls("00001.mpls", data)!!
        assertEquals(listOf("00800", "00801"), parsed.clipIds)
        assertEquals(270_000L, parsed.duration90kHz)
        assertNull(BlurayPlaylistResolver.parseMpls("x.mpls", ByteArray(40)))
    }

    @Test fun `directory listings of a disc folder are recognised`() {
        val listing = """<html><a href="BDMV/">BDMV/</a><a href="CERTIFICATE/">CERTIFICATE/</a></html>"""
        assertTrue(BlurayPlaylistResolver.looksLikeBlurayDirectoryHtml(listing))
        assertFalse(BlurayPlaylistResolver.looksLikeBlurayDirectoryHtml("<html><a href=\"movie.mkv\">"))
        assertEquals(listOf("00001.mpls", "00800.MPLS"),
            BlurayPlaylistResolver.extractPlaylistNames("""<a href="00001.mpls">00001.mpls</a> 00800.MPLS"""))
    }
}
