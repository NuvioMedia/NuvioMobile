package com.nuvio.app.features.player

import android.app.Application
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TvWebSocketTransportTest {

    private fun connectedPair(): Pair<TvWebSocketChannel, TvWebSocketChannel> {
        val c2sIn = PipedInputStream(64 * 1024)
        val c2sOut = PipedOutputStream(c2sIn)
        val s2cIn = PipedInputStream(64 * 1024)
        val s2cOut = PipedOutputStream(s2cIn)
        val client = TvWebSocketChannel(DataInputStream(s2cIn), DataOutputStream(c2sOut), isClient = true)
        val server = TvWebSocketChannel(DataInputStream(c2sIn), DataOutputStream(s2cOut), isClient = false)
        return client to server
    }

    @Test
    fun maskedAndUnmaskedFramesRoundTripSmallMediumAndLargePayloads() {
        val (client, server) = connectedPair()
        val small = "مرحبا بالتلفزيون"
        val medium = "A".repeat(2_500)
        val large = "B".repeat(70_000)

        val reader = thread {
            assertEquals(small, server.readTextMessage())
            assertEquals(medium, server.readTextMessage())
            assertEquals(large, server.readTextMessage())
            server.sendText(large)
            server.sendText(small)
            server.sendClose()
        }

        client.sendText(small)
        client.sendText(medium)
        client.sendText(large)
        assertEquals(large, client.readTextMessage())
        assertEquals(small, client.readTextMessage())
        assertNull(client.readTextMessage())
        reader.join(5_000)
        assertFalse(reader.isAlive)
    }

    @Test
    fun pingControlFramesAreAnsweredTransparentlyBeforeTextMessages() {
        val (client, server) = connectedPair()
        val reader = thread {
            assertEquals("hello", server.readTextMessage())
            server.sendClose()
        }
        client.sendPing("hb".encodeToByteArray())
        client.sendText("hello")
        // Server's automatic PONG is ignored by client.readTextMessage() until CLOSE arrives.
        assertNull(client.readTextMessage())
        reader.join(5_000)
        assertFalse(reader.isAlive)
    }

    @Test
    fun structuredJsonStatePreservesFlagsAndSubtitleState() {
        val original = TvWsState(
            report = "قيد التشغيل — الحلقة 1",
            isPlaying = true,
            isBuffering = false,
            hasError = false,
            waitingForPlay = true,
            episode = 2,
            positionMs = 123_456L,
            durationMs = 3_600_000L,
            audio = listOf("العربية · EAC3 5.1", "English · TrueHD"),
            syncId = 4,
            syncTrack = 1,
            syncMode = 2,
            subtitle = TvSubtitleState(
                sizePercent = 110,
                positionPercent = 14,
                brightnessPercent = 80,
                delayMs = -350,
                outlineLevel = 3,
                boxPercent = 25,
                shadowLevel = 2,
                fontIndex = 4,
                toneIndex = 1,
                captionsEnabled = true,
                selectedSubtitleTrack = 1,
                engineCode = 1,
                engineMode = 2,
                mpvPreset = 1,
                needsCustomFont = false,
                bufferedMs = 18_000L,
                subtitleNames = listOf("العربية", "English"),
                mediaBadges = "4K · HDR10",
                playbackReady = true,
            ),
        )

        val decoded = TvWsState.fromJson(original.toJson())
        assertEquals(original, decoded)
        assertTrue(decoded.isPlaying)
        assertFalse(decoded.isBuffering)
        assertFalse(decoded.hasError)
        assertTrue(decoded.waitingForPlay)
    }

    @Test
    fun structuredJsonCommandRoundTripsActionAndQueueAndIgnoresUnknownCommand() {
        val queue = TvQueue(
            port = 8442,
            token = "AbCdEf1234567890",
            episodes = listOf(
                TvEpisode(
                    id = "ep-1",
                    title = "Show - Part 1 - Finale",
                    video = "video-0.mkv",
                    subtitle = "sub-0.srt",
                    resume = 45_000L,
                    tracks = TvSubtitles(listOf("Arabic", "English"), selected = 0, delayMs = 200),
                ),
            ),
            audio = TvAudioPreference(listOf("ar", "en"), original = true, track = "Original", language = "en"),
            accent = 0xFF336699.toInt(),
        )
        val cmd = TvWsCommand(
            seq = 7L,
            action = TvAction(TvCommand.REPLACE_AT, index = 0, episode = 0, value = 45_000L),
            queue = queue,
        )
        val decoded = requireNotNull(TvWsCommand.fromJson(cmd.toJson()))
        assertEquals(7L, decoded.seq)
        assertEquals(cmd.action, decoded.action)
        assertEquals(queue, decoded.queue)

        assertNull(TvWsCommand.fromJson("""{"kind":"cmd","seq":9,"type":"FUTURE_UNKNOWN_CMD"}"""))
    }

    @Test
    fun rejectsInterleavedTextFrameDuringFragmentation() {
        val raw = java.io.ByteArrayOutputStream()
        // Frame 1: non-final OP_TEXT ("ab")
        raw.write(0x01)
        raw.write(0x02)
        raw.write("ab".encodeToByteArray())
        // Frame 2: interleaved final OP_TEXT ("cd") while fragmentation is open -> must throw IOException
        raw.write(0x81)
        raw.write(0x02)
        raw.write("cd".encodeToByteArray())
        val channel = TvWebSocketChannel(
            input = DataInputStream(java.io.ByteArrayInputStream(raw.toByteArray())),
            output = DataOutputStream(java.io.ByteArrayOutputStream()),
            isClient = true,
        )
        assertFailsWith<IOException> { channel.readTextMessage() }
    }
}
