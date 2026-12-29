package com.nuvio.app.features.player

import java.io.*
import java.net.InetAddress
import kotlin.test.*

class TvWireTest {
    private val item = TvEpisode("1", "مسلسل", "E 01.mkv", "E 01.ar.srt")
    private val queue = TvQueue(32100, "a12345678901", listOf(item, item.copy(id = "2")))

    @Test fun preservesEpisodeOrderAndUsesOnlyTheConnectedPeer() {
        val buffer = ByteArrayOutputStream()
        queue.write(DataOutputStream(buffer))
        assertEquals(queue, TvQueue.read(DataInputStream(buffer.toByteArray().inputStream())))
        val peer = InetAddress.getByName("192.168.0.14")
        assertEquals("http://192.168.0.14:32100/a12345678901/E%2001.mkv", queue.url(peer, item.video))
        assertFails { queue.url(InetAddress.getByName("127.0.0.1"), item.video) }
        assertFails { queue.copy(episodes = listOf(item.copy(video = "../other"))) }
        assertFails { queue.copy(episodes = List(301) { item }) }
        assertFails { queue.copy(token = "short") }
        assertFails { TvQueue.read(DataInputStream(buffer.toByteArray().dropLast(1).toByteArray().inputStream())) }
    }

    @Test fun remoteSettingsAreBoundedAndResettable() {
        var look = TvLook()
        repeat(100) { look = look.change(TvCommand.BIGGER).change(TvCommand.DIMMER).change(TvCommand.LOWER) }
        assertEquals(TvLook(86, 1, 10, 0), look)
        assertEquals(TvLook(), look.change(TvCommand.RESET))
    }
}
