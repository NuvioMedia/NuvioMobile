package com.nuvio.app.features.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer

class SubtitleFontLineHeightTest {

    @Test
    fun `uses the windows ascent and descent like libass`() {
        val bytes = fontBytes(unitsPerEm = 2048, hhea = Triple(1900, -500, 0), win = 2146 to 555)
        assertEquals(2701f / 2048f, subtitleFontLineHeightEm(bytes)!!, 0.0001f)
    }

    @Test
    fun `includes the line gap a font builds into its windows metrics`() {
        val bytes = fontBytes(unitsPerEm = 2048, hhea = Triple(1556, -492, 410), win = 1944 to 598)
        assertEquals(2542f / 2048f, subtitleFontLineHeightEm(bytes)!!, 0.0001f)
    }

    @Test
    fun `falls back to hhea when the windows metrics are zero`() {
        val bytes = fontBytes(unitsPerEm = 1000, hhea = Triple(910, -290, 200), win = 0 to 0)
        assertEquals(1.2f, subtitleFontLineHeightEm(bytes)!!, 0.0001f)
    }

    @Test
    fun `falls back to hhea without an OS2 table`() {
        val bytes = fontBytes(unitsPerEm = 1000, hhea = Triple(800, -200, 0), win = null)
        assertEquals(1f, subtitleFontLineHeightEm(bytes)!!, 0.0001f)
    }

    @Test
    fun `returns null without a head table or with a truncated file`() {
        assertNull(subtitleFontLineHeightEm(fontBytes(unitsPerEm = null, hhea = Triple(800, -200, 0), win = 900 to 300)))
        assertNull(subtitleFontLineHeightEm(fontBytes(unitsPerEm = 1000, hhea = Triple(800, -200, 0), win = 900 to 300).copyOf(40)))
    }

    private fun fontBytes(unitsPerEm: Int?, hhea: Triple<Int, Int, Int>, win: Pair<Int, Int>?): ByteArray {
        val tables = buildList {
            if (unitsPerEm != null) add("head" to ByteBuffer.allocate(54).apply { putShort(18, unitsPerEm.toShort()) })
            add("hhea" to ByteBuffer.allocate(36).apply {
                putShort(4, hhea.first.toShort())
                putShort(6, hhea.second.toShort())
                putShort(8, hhea.third.toShort())
            })
            if (win != null) add("OS/2" to ByteBuffer.allocate(96).apply {
                putShort(74, win.first.toShort())
                putShort(76, win.second.toShort())
            })
        }
        val directorySize = 12 + tables.size * 16
        val buffer = ByteBuffer.allocate(directorySize + tables.sumOf { it.second.capacity() })
        buffer.put("OTTO".encodeToByteArray())
        buffer.putShort(tables.size.toShort())
        buffer.putShort(0)
        buffer.putShort(0)
        buffer.putShort(0)
        var offset = directorySize
        tables.forEach { (tag, data) ->
            buffer.put(tag.encodeToByteArray())
            buffer.putInt(0)
            buffer.putInt(offset)
            buffer.putInt(data.capacity())
            offset += data.capacity()
        }
        tables.forEach { (_, data) -> buffer.put(data.array()) }
        return buffer.array()
    }
}
