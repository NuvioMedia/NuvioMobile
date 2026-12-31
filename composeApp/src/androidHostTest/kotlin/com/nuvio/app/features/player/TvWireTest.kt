package com.nuvio.app.features.player

import java.io.*
import java.net.InetAddress
import kotlin.test.*

class TvWireTest {
    @Test fun directConnectionAcceptsOnlyLocalAddressesAndValidReceiverPorts() {
        assertEquals("192.168.1.20", tvDirectEndpoint("192.168.1.20:45678")?.address?.hostAddress)
        assertEquals(65535, tvDirectEndpoint("10.0.0.3:65535")?.port)
        assertEquals(1024, tvDirectEndpoint("172.16.1.1:1024")?.port)
        for (invalid in listOf("host:8000", "8.8.8.8:1234", "127.0.0.1:9876", "192.168.0.2:80",
            "10.0.0.1:65536", "192.168.0.256:2000", "http://10.0.0.3:8797", "10.0.0.3:2000/")) {
            assertNull(tvDirectEndpoint(invalid))
        }
        assertTrue(tvServiceMatches("_nuvioplus._tcp", "TV", "TV"))
        assertTrue(tvServiceMatches(ReceiverServiceType, "TV", "TV"))
        assertFalse(tvServiceMatches(ReceiverServiceType, "Other TV", "TV"))
        assertFalse(tvServiceMatches("_http._tcp.", "TV", "TV"))
    }

    private val item = TvEpisode("1", "مسلسل", "E 01.mkv", "E 01.ar.srt")
    private val queue = TvQueue(32100, "a12345678901", listOf(item, item.copy(id = "2")))

    @Test fun absoluteAdjustmentsKeepTrackAndEpisodeAndLeaveNextActionAligned() {
        for (type in listOf(TvCommand.SET_SIZE, TvCommand.SET_POSITION, TvCommand.SET_LIGHT, TvCommand.SET_DELAY)) {
            val action = TvAction(type, index = 3, episode = 2, value = if (type == TvCommand.SET_DELAY) -700L else 42L)
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { action.write(it); TvAction(TvCommand.POLL).write(it) }
            val input = DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
            assertEquals(action, TvAction.read(input))
            assertEquals(TvCommand.POLL, TvAction.read(input).type)
            assertEquals(0, input.available())
        }
    }

    @Test fun settingsStayOutsideCenteredPreviewAtEveryHeight() {
        for (percent in 1..75) {
            val panelTop = tvSettingsTop(percent)
            val baseline = 720 - tvCaptionInset(720, 1280, percent, null)
            assertTrue(panelTop + 232 <= baseline - 160 || panelTop >= baseline + 12)
        }
    }

    @Test fun compactSeekLiftsOnlyAsFarAsNecessary() {
        assertEquals(21, tvCaptionInset(720, 1280, 3, null))
        assertEquals(144, tvCaptionInset(720, 1280, 3, 588))
        assertEquals(240, tvCaptionInset(720, 1280, 3, 492))
        assertEquals(540, tvCaptionInset(1080, 1920, 50, 492))
        assertEquals(10000L, tvHeldStepMs(0L))
        assertEquals(30000L, tvHeldStepMs(2200L))
        assertEquals(60000L, tvHeldStepMs(5000L))
    }

    @Test fun replacementCarriesStartEpisodeWithoutAnExtraPlayRequest() {
        val output = ByteArrayOutputStream()
        val action = TvAction(TvCommand.REPLACE_AT, episode = 1, value = 123000L)
        DataOutputStream(output).use { action.write(it); queue.write(it, true); TvAction(TvCommand.POLL).write(it) }
        val input = DataInputStream(ByteArrayInputStream(output.toByteArray()))
        assertEquals(action, TvAction.read(input))
        assertEquals(queue, TvQueue.read(input, true))
        assertEquals(TvCommand.POLL, TvAction.read(input).type)
        assertEquals(0, input.available())
    }

    @Test fun tracksPreserveTabletSelectionDelayAndOldQueueLayout() {
        val list = TvSubtitles(listOf("English", "العربية"), 1, -350)
        val off = TvSubtitles(listOf("Old"), -1, 0)
        val updated = queue.copy(episodes = listOf(item.copy(tracks = list), item.copy(id = "2", tracks = off)))
        for (extended in listOf(true, false)) {
            val bytes = ByteArrayOutputStream()
            val out = DataOutputStream(bytes)
            updated.write(out, extended)
            out.writeInt(915)
            val input = DataInputStream(bytes.toByteArray().inputStream())
            assertEquals(if (extended) updated else queue, TvQueue.read(input, extended))
            assertEquals(915, input.readInt())
        }
        assertFailsWith<IllegalArgumentException> { list.copy(selected = 2) }
        assertFailsWith<IllegalArgumentException> { list.copy(delayMs = 60001) }
        assertFailsWith<IllegalArgumentException> { list.copy(names = List(25) { "a" }) }
    }

    @Test fun mediaClockKeepsDelayAcrossLongPlaybackPausesAndBackwardSeeks() {
        val times = listOf(500L, 3600000L, 10800000L)
        val timeline = TvCueTimeline(times.map { SubtitleSyncCue(it, it + 1000, "cue$it") })
        for (delay in listOf(-300, 0, 850)) for (start in times + times.reversed()) {
            assertEquals("", timeline.atPlayback(start + delay - 1, delay))
            repeat(2) { assertEquals("cue$start", timeline.atPlayback(start + delay, delay)) }
            assertEquals("", timeline.atPlayback(start + delay + 1000, delay))
        }
    }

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

class TvSessionTest {
    @Test fun replaceQueueOnSameWirePreservesPreferencesAndNextAction() {
        val movie = TvEpisode("0", "Film", "one.mkv", "one.srt")
        val first = TvQueue(32101, "abc123456789", listOf(movie))
        val next = TvQueue(32102, "def123456789", listOf(movie.copy(video = "two.mkv")),
            TvAudioPreference(listOf("ar", "en"), false, "Main", "ar"), -123)
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        first.write(out, true)
        TvAction(TvCommand.REPLACE).write(out)
        next.write(out, true)
        TvAction(TvCommand.POLL).write(out)
        val input = DataInputStream(bytes.toByteArray().inputStream())
        assertEquals(first, TvQueue.read(input, true))
        assertEquals(TvCommand.REPLACE, TvAction.read(input).type)
        assertEquals(next, TvQueue.read(input, true))
        assertEquals(TvCommand.POLL, TvAction.read(input).type)
        assertEquals(0, input.available())
    }

    @Test fun preferSavedThenOriginalThenLanguageAndAvoidCommentary() {
        val tracks = listOf(TvSound("ar", "Dub", true, false, true), TvSound("en", "Commentary", false, true),
            TvSound("en", "Original", false, false), TvSound("fr", "Main", true, false))
        assertEquals(2, TvAudioPreference(listOf("ar"), true).choose(tracks))
        assertEquals(0, TvAudioPreference(listOf("ar")).choose(tracks))
        assertEquals(2, TvAudioPreference(listOf("en")).choose(tracks))
        assertEquals(3, TvAudioPreference(listOf("ar"), true, "Main", "fr").choose(tracks))
        assertNull(TvAudioPreference(listOf("de")).choose(tracks))
    }

    @Test fun seekingAcceleratesAndClampsAtBothEnds() {
        assertEquals(0L, tvSeekTarget(5000, 90000, false, 0))
        assertEquals(20000L, tvSeekTarget(10000, 90000, true, 0))
        assertEquals(40000L, tvSeekTarget(10000, 90000, true, 5))
        assertEquals(90000L, tvSeekTarget(55000, 90000, true, 16))
        assertEquals("\u2068English 5.1\u2069", tvIsolate("\u202eEnglish 5.1"))
    }

    @Test fun remembersOnlyMutuallyRecognizedDevicesAndExpires() {
        val generator = java.security.KeyPairGenerator.getInstance("EC").apply { initialize(256) }
        val sender = generator.generateKeyPair()
        val tv = generator.generateKeyPair()
        fun connect(savedSender: String?, savedTv: String?): Pair<TvPeer, TvPeer> {
            val address = java.net.InetAddress.getLoopbackAddress()
            java.net.ServerSocket(0, 1, address).use { server ->
                val receiver = java.util.concurrent.FutureTask {
                    server.accept().use { socket ->
                        socket.soTimeout = 5000
                        identifyTvPeer(tv, true, DataInputStream(socket.getInputStream()),
                            DataOutputStream(socket.getOutputStream())) { it == savedSender }
                    }
                }
                kotlin.concurrent.thread(isDaemon = true) { receiver.run() }
                val remote = java.net.Socket(address, server.localPort).use { socket ->
                    socket.soTimeout = 5000
                    identifyTvPeer(sender, false, DataInputStream(socket.getInputStream()),
                        DataOutputStream(socket.getOutputStream())) { it == savedTv }
                }
                return receiver.get() to remote
            }
        }
        val (phone, screen) = connect(null, null)
        assertEquals(phone.code, screen.code)
        assertEquals(6, screen.code.length)
        assertFalse(phone.remembered || screen.remembered)
        val linked = connect(phone.fingerprint, screen.fingerprint)
        assertTrue(linked.first.remembered && linked.second.remembered)
        val forgotten = connect(null, screen.fingerprint)
        assertFalse(forgotten.first.remembered || forgotten.second.remembered)
        assertTrue(isRecentTv("tv", 1, "tv", TrustWindowMs))
        assertFalse(isRecentTv("tv", 1, "tv", TrustWindowMs + 1))
        assertFalse(isRecentTv("tv", 200, "tv", 100))
        assertFalse(isRecentTv("tv", 1, "other", 2))
    }

    @Test fun distinguishDolbyVisionCodecLabelsFromOrdinaryHevc() {
        assertTrue(tvDolbyVision("dvhe.07.06"))
        assertTrue(tvDolbyVision("mp4a.40.2, dvh1.08.04"))
        assertFalse(tvDolbyVision("hvc1.2.4.L153.B0"))
        assertFalse(tvDolbyVision(null))
    }
    @Test fun playbackClockHandlesMoviesAndUnknownDuration() {
        assertEquals("01:05", tvTime(65999))
        assertEquals("2:05:07", tvTime(7507000))
        assertEquals("–:––", tvTime(Long.MIN_VALUE))
    }

    @Test fun pairedEpisodeStartsWithImmediatePollOnlyOnceInEitherOrder() {
        val episode = TvEpisode("0", "مسلسل S01E03", "show 03.mkv", "show 03.ar.srt", 41000)
        val queue = TvQueue(35432, "a12345678901", listOf(episode))
        for (localFirst in listOf(true, false)) {
            val pairing = TvPairing()
            val bytes = ByteArrayOutputStream()
            val out = DataOutputStream(bytes)
            fun confirmTv() = pairing.readRemote(DataInputStream(byteArrayOf(1).inputStream()))
            if (localFirst) pairing.confirmLocal() else confirmTv()
            assertFailsWith<IllegalStateException> { pairing.start(queue, out) }
            assertEquals(0, bytes.size())
            if (localFirst) confirmTv() else pairing.confirmLocal()
            pairing.start(queue, out)
            assertFailsWith<IllegalStateException> { pairing.start(queue, out) }
            val input = DataInputStream(bytes.toByteArray().inputStream())
            assertEquals(queue, TvQueue.read(input))
            assertEquals(TvAction(TvCommand.POLL), TvAction.read(input))
            assertEquals(0, input.available())
        }
    }

    @Test fun rejectedOrDisconnectedReceiverGetsNoPlaylist() {
        for (response in listOf(byteArrayOf(0), byteArrayOf())) {
            val pairing = TvPairing()
            pairing.confirmLocal()
            assertFails { pairing.readRemote(DataInputStream(response.inputStream())) }
            val bytes = ByteArrayOutputStream()
            assertFailsWith<IllegalStateException> {
                pairing.start(TvQueue(31234, "a12345678901", listOf(TvEpisode("1", "Movie", "a.mp4", ""))), DataOutputStream(bytes))
            }
            assertEquals(0, bytes.size())
        }
    }

    @Test fun overlappingCaptionsResumeIncludingAfterASeek() {
        val cues = TvCueTimeline(listOf(
            SubtitleSyncCue(500, 900, "short"), SubtitleSyncCue(0, 2000, "1. مرحبًا؟"),
            SubtitleSyncCue(500, 1100, "second"),
        ))
        assertEquals("", cues.at(-1))
        assertEquals("1. مرحبًا؟\nshort\nsecond", cues.at(500))
        assertEquals("1. مرحبًا؟\nsecond", cues.at(900))
        assertEquals("1. مرحبًا؟", cues.at(1500))
        assertEquals("", cues.at(2000))
        assertTrue(needsArabicDirection(cues.at(30)))
        assertFalse(needsArabicDirection("Episode 1"))
    }

    @Test fun controlMessagesPreserveEpisodeAndDoNotDesynchronizePolls() {
        val actions = listOf(TvAction(TvCommand.AUDIO, 2, 4), TvAction(TvCommand.TONE), TvAction(TvCommand.POLL), TvAction(TvCommand.EPISODE, 6))
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        actions.forEach { it.write(out) }
        val input = DataInputStream(bytes.toByteArray().inputStream())
        assertEquals(actions, actions.map { TvAction.read(input) })
        assertEquals(0, input.available())
    }

    @Test fun boundedEffectsResetToDefaults() {
        var look = TvLook()
        repeat(11) { look = look.change(TvCommand.THICKER).change(TvCommand.BOX).change(TvCommand.SHADOW) }
        assertEquals(6, look.outline)
        assertEquals(1, look.box)
        assertEquals(0, look.shadow)
        assertEquals(TvLook(), look.change(TvCommand.RESET))
    }

    @Test fun structuredSubtitleStateAndUxStartRoundTripCleanly() {
        val state = TvSubtitleState(sizePercent = 108, positionPercent = 14, brightnessPercent = 70, delayMs = -300, outlineLevel = 3, boxPercent = 50, shadowLevel = 2, fontIndex = 4, toneIndex = 1, captionsEnabled = false)
        val queue = TvQueue(8080, "AbCdEf123456", listOf(
            TvEpisode("e0", "Episode 1", "ep1.mkv", "ep1.srt"),
            TvEpisode("e1", "Episode 2", "ep2.mkv", "ep2.srt"),
        ))
        val pairing = TvPairing().apply {
            confirmLocal()
            readRemote(DataInputStream(ByteArrayOutputStream().also { DataOutputStream(it).apply { writeBoolean(true); flush() } }.toByteArray().inputStream()))
        }
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        pairing.start(queue, out, extended = true, ux = true, startEpisode = 1, startPositionMs = 45_000L)
        state.write(out)
        out.flush()
        val input = DataInputStream(bytes.toByteArray().inputStream())
        val readQueue = TvQueue.read(input, extended = true)
        assertEquals(2, readQueue.episodes.size)
        assertEquals(1, input.readInt())
        assertEquals(45_000L, input.readLong())
        assertEquals(TvAction(TvCommand.POLL), TvAction.read(input))
        assertEquals(state, TvSubtitleState.read(input))
        assertEquals(0, input.available())
    }

    @Test fun parsesDolbyVisionProfilesWithoutGuessing() {
        assertEquals("Dolby Vision Profile 7 (HEVC)", tvDolbyVisionProfile("dvhe.07.06, hev1.2.4.L153.B0"))
        assertEquals("Dolby Vision Profile 8 (HEVC)", tvDolbyVisionProfile("dvh1.08.06"))
        assertEquals("Dolby Vision Profile 5 (HEVC)", tvDolbyVisionProfile("dvhe.05.06"))
        assertEquals("Dolby Vision Profile 10 (AV1)", tvDolbyVisionProfile("dav1.10.01"))
        assertNull(tvDolbyVisionProfile("hev1.2.4.L150.B0"))
    }
}
