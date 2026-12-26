package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Some servers answer an address named like a playlist with the video file itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaylistAnsweredByFileTest {
    private val address = "https://example.test/mux/1/playlist.m3u8"

    @Test
    fun aFilmBehindAPlaylistAddressIsNotReadWhole() {
        val film = Upstream(size = 9_340_000_000L) { if (it < 4) MKV[it.toInt()] else (it % 251).toByte() }
        val source = HlsParameterSetInitDataSource(film) { film }

        assertEquals(film.size, source.open(DataSpec(Uri.parse(address))))
        assertTrue("read ${film.served} bytes just to open", film.served < 64 * 1024)
        assertArrayEquals(ByteArray(3_000) { film.at(it.toLong()) }, source.readBytes(3_000))
        assertEquals(MimeTypes.VIDEO_MATROSKA, HlsParameterSetInitDataSource.videoFiles[address])
    }

    /** The player asks what the address really is only after this very error. */
    @Test
    fun theFilmFailsAtOnceAsAPlaylist() {
        val film = Upstream(size = 9_340_000_000L) { if (it < 4) MKV[it.toInt()] else 1 }
        val source = HlsParameterSetInitDataSource(film) { film }
        val input = DataSourceInputStream(source, DataSpec(Uri.parse(address)))
        val error = assertThrows(ParserException::class.java) { HlsPlaylistParser().parse(Uri.parse(address), input) }
        assertTrue(error.contentIsMalformed)
        assertEquals(C.DATA_TYPE_MANIFEST, error.dataType)
        assertTrue("read ${film.served} bytes", film.served < 256 * 1024)
    }

    @Test
    fun aRealPlaylistStillArrivesWhole() {
        val text = ("#EXTM3U\n#EXT-X-VERSION:3\n" + "# line\n".repeat(400) + "#EXT-X-ENDLIST\n").toByteArray()
        val playlist = Upstream(text.size.toLong()) { text[it.toInt()] }
        val source = HlsParameterSetInitDataSource(playlist) { playlist }

        assertEquals(text.size.toLong(), source.open(DataSpec(Uri.parse("https://example.test/mux/2/playlist.m3u8"))))
        assertArrayEquals(text, source.readBytes(text.size))
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(8), 0, 8))
        assertNull(HlsParameterSetInitDataSource.videoFiles["https://example.test/mux/2/playlist.m3u8"])
    }

    @Test
    fun aFileOfAnUnknownTypeIsNotReadWholeEither() {
        val avi = "RIFF    AVI LIST".toByteArray()
        val film = Upstream(size = 9_340_000_000L) { if (it < avi.size) avi[it.toInt()] else 1 }
        val source = HlsParameterSetInitDataSource(film) { film }

        assertEquals(film.size, source.open(DataSpec(Uri.parse("https://example.test/mux/3/playlist.m3u8"))))
        assertTrue("read ${film.served} bytes just to open", film.served < 64 * 1024)
        assertArrayEquals(ByteArray(3_000) { film.at(it.toLong()) }, source.readBytes(3_000))
        assertNull(HlsParameterSetInitDataSource.videoFiles["https://example.test/mux/3/playlist.m3u8"])
    }

    @Test
    fun aPlaylistReplacesTheVideoFileSeenAtTheSameAddress() {
        val changing = "https://example.test/mux/4/playlist.m3u8"
        val film = Upstream(size = 9_340_000_000L) { if (it < 4) MKV[it.toInt()] else 1 }
        HlsParameterSetInitDataSource(film) { film }.open(DataSpec(Uri.parse(changing)))
        assertEquals(MimeTypes.VIDEO_MATROSKA, HlsParameterSetInitDataSource.videoFiles[changing])

        val text = "\uFEFF\n#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-ENDLIST\n".toByteArray()
        val playlist = Upstream(text.size.toLong()) { text[it.toInt()] }
        val source = HlsParameterSetInitDataSource(playlist) { playlist }
        assertEquals(text.size.toLong(), source.open(DataSpec(Uri.parse(changing))))
        assertArrayEquals(text, source.readBytes(text.size))
        assertNull(HlsParameterSetInitDataSource.videoFiles[changing])
    }

    private fun DataSource.readBytes(count: Int): ByteArray {
        val out = ByteArray(count)
        var filled = 0
        while (filled < count) {
            val read = read(out, filled, count - filled)
            if (read == C.RESULT_END_OF_INPUT) break
            filled += read
        }
        return out.copyOf(filled)
    }

    private class Upstream(val size: Long, val at: (Long) -> Byte) : DataSource {
        var served = 0L
        private var uri: Uri? = null
        override fun open(dataSpec: DataSpec): Long { uri = dataSpec.uri; served = 0; return size }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (served >= size) return C.RESULT_END_OF_INPUT
            check(served < 50_000_000L) { "the whole film is being read into memory" }
            val count = minOf(length.toLong(), size - served, 1_000L).toInt()
            for (i in 0 until count) buffer[offset + i] = at(served + i)
            served += count
            return count
        }
        override fun getUri() = uri
        override fun close() = Unit
        override fun addTransferListener(transferListener: TransferListener) = Unit
    }

    private companion object {
        val MKV = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())
    }
}
