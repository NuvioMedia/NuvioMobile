package com.nuvio.app.features.player

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.security.SecureRandom

internal const val TvWsMaxPayloadBytes = 4 * 1024 * 1024
internal const val TvWsReadTimeoutMs = 15_000
internal const val TvWsPingIntervalMs = 4_500L

/**
 * Full-duplex RFC 6455 WebSocket frame channel layered over the already-authenticated TV control
 * socket. Client frames are masked with a 4-byte random key (RFC 6455 §5.3); server frames are
 * unmasked. All writes are serialized under [sendLock] so urgent commands such as STOP are never
 * blocked behind a read or polling timeout.
 */
internal class TvWebSocketChannel(
    private val input: DataInputStream,
    private val output: DataOutputStream,
    private val isClient: Boolean,
    private val random: SecureRandom = SecureRandom(),
) {
    private val sendLock = Any()

    fun sendText(text: String) {
        val bytes = text.encodeToByteArray()
        require(bytes.size <= TvWsMaxPayloadBytes) { "WebSocket text payload too large: ${bytes.size}" }
        writeFrame(OP_TEXT, bytes)
    }

    fun sendPing(payload: ByteArray = ByteArray(0)) {
        require(payload.size <= 125) { "WebSocket control payload too large" }
        writeFrame(OP_PING, payload)
    }

    fun sendPong(payload: ByteArray = ByteArray(0)) {
        require(payload.size <= 125) { "WebSocket control payload too large" }
        writeFrame(OP_PONG, payload)
    }

    fun sendClose(code: Int = 1000) {
        val payload = byteArrayOf(((code ushr 8) and 0xFF).toByte(), (code and 0xFF).toByte())
        runCatching { writeFrame(OP_CLOSE, payload) }
    }

    /**
     * Reads the next complete UTF-8 text message, transparently answering PING control frames and
     * returning null cleanly on CLOSE or EOF.
     */
    fun readTextMessage(): String? {
        var fragmentBuffer: ByteArrayOutputStream? = null
        while (true) {
            val b0 = try {
                input.readUnsignedByte()
            } catch (_: EOFException) {
                return null
            }
            val b1 = input.readUnsignedByte()
            val fin = (b0 and 0x80) != 0
            val rsv = b0 and 0x70
            if (rsv != 0) throw IOException("Unsupported WebSocket RSV bits: $rsv")
            val opcode = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            var length = (b1 and 0x7F).toLong()
            when (length) {
                126L -> length = input.readUnsignedShort().toLong()
                127L -> {
                    length = input.readLong()
                    if (length < 0L) throw IOException("Invalid WebSocket 64-bit length")
                }
            }
            val maxLen = if (opcode >= 0x08) 125L else TvWsMaxPayloadBytes.toLong()
            if (length > maxLen) throw IOException("WebSocket frame exceeds limit: $length")
            val mask = if (masked) ByteArray(4).also { input.readFully(it) } else null
            val payload = ByteArray(length.toInt())
            if (payload.isNotEmpty()) {
                input.readFully(payload)
                if (mask != null) {
                    for (i in payload.indices) {
                        payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
                    }
                }
            }
            when (opcode) {
                OP_PING -> sendPong(payload)
                OP_PONG -> Unit
                OP_CLOSE -> return null
                OP_TEXT -> {
                    if (fragmentBuffer != null) {
                        throw IOException("Unexpected WebSocket text frame during fragmentation")
                    }
                    if (fin) {
                        return payload.decodeToString(throwOnInvalidSequence = true)
                    }
                    val buf = ByteArrayOutputStream(payload.size)
                    buf.write(payload)
                    fragmentBuffer = buf
                }
                OP_CONT -> {
                    val buf = fragmentBuffer ?: throw IOException("Unexpected WebSocket continuation frame")
                    if (buf.size() + payload.size > TvWsMaxPayloadBytes) {
                        throw IOException("Fragmented WebSocket message exceeds limit")
                    }
                    buf.write(payload)
                    if (fin) return buf.toByteArray().decodeToString(throwOnInvalidSequence = true)
                }
                else -> throw IOException("Unsupported WebSocket opcode: $opcode")
            }
        }
    }

    private fun writeFrame(opcode: Int, payload: ByteArray) {
        synchronized(sendLock) {
            output.writeByte(0x80 or (opcode and 0x0F))
            val maskBit = if (isClient) 0x80 else 0x00
            val len = payload.size
            when {
                len <= 125 -> output.writeByte(maskBit or len)
                len <= 65535 -> {
                    output.writeByte(maskBit or 126)
                    output.writeShort(len)
                }
                else -> {
                    output.writeByte(maskBit or 127)
                    output.writeLong(len.toLong())
                }
            }
            if (isClient) {
                val mask = ByteArray(4).also { random.nextBytes(it) }
                output.write(mask)
                if (payload.isNotEmpty()) {
                    val masked = ByteArray(payload.size)
                    for (i in payload.indices) {
                        masked[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
                    }
                    output.write(masked)
                }
            } else if (payload.isNotEmpty()) {
                output.write(payload)
            }
            output.flush()
        }
    }

    companion object {
        private const val OP_CONT = 0x0
        private const val OP_TEXT = 0x1
        private const val OP_CLOSE = 0x8
        private const val OP_PING = 0x9
        private const val OP_PONG = 0xA
    }
}

/**
 * Structured TV state pushed over WebSocket from receiver to sender. Explicit boolean flags
 * ([isPlaying], [isBuffering], [hasError]) eliminate fragile text scraping on the sender.
 */
internal data class TvWsState(
    val report: String,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val hasError: Boolean,
    val waitingForPlay: Boolean = false,
    val episode: Int,
    val positionMs: Long,
    val durationMs: Long,
    val audio: List<String>,
    val syncId: Int,
    val syncTrack: Int,
    val syncMode: Int,
    val subtitle: TvSubtitleState?,
) {
    fun toJson(): String = JSONObject().apply {
        put("kind", "state")
        put("report", report.take(400))
        put("playing", isPlaying)
        put("buffering", isBuffering)
        put("error", hasError)
        put("waitingForPlay", waitingForPlay)
        put("episode", episode)
        put("positionMs", positionMs)
        put("durationMs", durationMs)
        put("audio", JSONArray(audio.take(TvAudioLimit).map { it.take(160) }))
        put("syncId", syncId)
        put("syncTrack", syncTrack)
        put("syncMode", syncMode)
        subtitle?.let { put("subtitle", it.toJsonObject()) }
    }.toString()

    companion object {
        fun fromJson(text: String): TvWsState {
            val obj = JSONObject(text)
            require(obj.optString("kind") == "state") { "Unexpected WebSocket message kind" }
            val report = obj.optString("report").also { require(it.length <= 400) }
            val audioJson = obj.optJSONArray("audio")
            val audioCount = audioJson?.length() ?: 0
            require(audioCount in 0..TvAudioLimit)
            val audio = List(audioCount) { i ->
                audioJson!!.optString(i).also { require(it.length <= 160) }
            }
            val subObj = obj.optJSONObject("subtitle")
            return TvWsState(
                report = report,
                isPlaying = obj.optBoolean("playing", false),
                isBuffering = obj.optBoolean("buffering", false),
                hasError = obj.optBoolean("error", false),
                waitingForPlay = obj.optBoolean("waitingForPlay", false),
                episode = obj.optInt("episode", 0),
                positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
                durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L),
                audio = audio,
                syncId = obj.optInt("syncId", 0),
                syncTrack = obj.optInt("syncTrack", -1),
                syncMode = obj.optInt("syncMode", -1),
                subtitle = subObj?.let { tvSubtitleStateFromJson(it) },
            )
        }
    }
}

/**
 * Structured command sent immediately over WebSocket from sender to receiver.
 */
internal data class TvWsCommand(
    val seq: Long,
    val action: TvAction,
    val fontHash: String? = null,
    val fontLabel: String? = null,
    val fontBytes: ByteArray? = null,
    val queue: TvQueue? = null,
) {
    fun toJson(): String = JSONObject().apply {
        put("kind", "cmd")
        put("seq", seq)
        put("type", action.type.name)
        put("index", action.index)
        put("episode", action.episode)
        put("value", action.value)
        fontHash?.let { put("fontHash", it.take(64)) }
        fontLabel?.let { put("fontLabel", it.take(80)) }
        fontBytes?.let { put("fontBase64", Base64.encodeToString(it, Base64.NO_WRAP)) }
        queue?.let { put("queue", it.toJsonObject()) }
    }.toString()

    companion object {
        fun fromJson(text: String): TvWsCommand? {
            val obj = JSONObject(text)
            require(obj.optString("kind") == "cmd") { "Unexpected WebSocket message kind" }
            val rawType = obj.optString("type")
            val type = TvCommand.entries.firstOrNull { it.name == rawType } ?: return null
            val action = TvAction(
                type = type,
                index = obj.optInt("index", -1),
                episode = obj.optInt("episode", -1),
                value = obj.optLong("value", 0L),
            )
            val fontHash = obj.optString("fontHash").takeIf { it.isNotEmpty() }?.take(64)
            val fontLabel = obj.optString("fontLabel").takeIf { it.isNotEmpty() }
                ?.take(80)?.filterNot { it.isISOControl() }
            val fontBytes = obj.optString("fontBase64").takeIf { it.isNotEmpty() }?.let { encoded ->
                val decoded = Base64.decode(encoded, Base64.DEFAULT)
                require(decoded.size in 12..MaxSubtitleFontBytes) { "Invalid font payload size" }
                decoded
            }
            val queue = obj.optJSONObject("queue")?.let { tvQueueFromJson(it) }
            return TvWsCommand(
                seq = obj.optLong("seq", 0L),
                action = action,
                fontHash = fontHash,
                fontLabel = fontLabel,
                fontBytes = fontBytes,
                queue = queue,
            )
        }
    }
}

private fun TvSubtitleState.toJsonObject(): JSONObject = JSONObject().apply {
    put("sizePercent", sizePercent)
    put("positionPercent", positionPercent)
    put("brightnessPercent", brightnessPercent)
    put("delayMs", delayMs)
    put("outlineLevel", outlineLevel)
    put("boxPercent", boxPercent)
    put("shadowLevel", shadowLevel)
    put("fontIndex", fontIndex)
    put("toneIndex", toneIndex)
    put("captionsEnabled", captionsEnabled)
    put("selectedSubtitleTrack", selectedSubtitleTrack)
    put("engineCode", engineCode)
    put("engineMode", engineMode)
    put("mpvPreset", mpvPreset)
    put("needsCustomFont", needsCustomFont)
    put("bufferedMs", bufferedMs)
    put("subtitleNames", JSONArray(subtitleNames.take(64).map { it.take(120) }))
    put("mediaBadges", mediaBadges.take(120))
    put("playbackReady", playbackReady)
}

private fun tvSubtitleStateFromJson(obj: JSONObject): TvSubtitleState {
    val namesArr = obj.optJSONArray("subtitleNames")
    val count = namesArr?.length() ?: 0
    require(count in 0..64)
    val names = List(count) { i -> namesArr!!.optString(i).also { require(it.length <= 120) } }
    val badges = obj.optString("mediaBadges").also { require(it.length <= 120) }
    return TvSubtitleState(
        sizePercent = obj.optInt("sizePercent", 100).coerceIn(25, 250),
        positionPercent = obj.optInt("positionPercent", 9).coerceIn(0, 100),
        brightnessPercent = obj.optInt("brightnessPercent", 65).coerceIn(10, 100),
        delayMs = obj.optInt("delayMs", 0).coerceIn(-60000, 60000),
        outlineLevel = obj.optInt("outlineLevel", 2).coerceIn(0, 6),
        boxPercent = obj.optInt("boxPercent", 0).coerceIn(0, 100),
        shadowLevel = obj.optInt("shadowLevel", 1).coerceIn(0, 3),
        fontIndex = obj.optInt("fontIndex", 0).coerceIn(0, 7),
        toneIndex = obj.optInt("toneIndex", 0).coerceIn(0, 2),
        captionsEnabled = obj.optBoolean("captionsEnabled", true),
        selectedSubtitleTrack = obj.optInt("selectedSubtitleTrack", -1).coerceIn(-1, 96),
        engineCode = obj.optInt("engineCode", 0).coerceIn(0, 1),
        engineMode = obj.optInt("engineMode", 0).coerceIn(0, 2),
        mpvPreset = obj.optInt("mpvPreset", 0).coerceIn(0, 3),
        needsCustomFont = obj.optBoolean("needsCustomFont", false),
        bufferedMs = obj.optLong("bufferedMs", 0L).coerceAtLeast(0L),
        subtitleNames = names,
        mediaBadges = badges,
        playbackReady = obj.optBoolean("playbackReady", false),
    )
}

private fun TvQueue.toJsonObject(): JSONObject = JSONObject().apply {
    put("port", port)
    put("token", token)
    put("accent", accent)
    put("audio", JSONObject().apply {
        put("languages", JSONArray(audio.languages))
        put("original", audio.original)
        put("track", audio.track)
        put("language", audio.language)
    })
    put("episodes", JSONArray().apply {
        episodes.forEach { ep ->
            put(JSONObject().apply {
                put("id", ep.id)
                put("title", ep.title)
                put("video", ep.video)
                put("subtitle", ep.subtitle)
                put("resume", ep.resume)
                ep.tracks?.let { tr ->
                    put("tracks", JSONObject().apply {
                        put("names", JSONArray(tr.names))
                        put("selected", tr.selected)
                        put("delayMs", tr.delayMs)
                        put("embeddedLanguage", tr.embeddedLanguage)
                        put("embeddedName", tr.embeddedName)
                    })
                }
            })
        }
    })
}

private fun tvQueueFromJson(obj: JSONObject): TvQueue {
    val port = obj.getInt("port")
    val token = obj.getString("token")
    val epsArr = obj.getJSONArray("episodes")
    require(epsArr.length() in 1..ReceiverLimit)
    val episodes = List(epsArr.length()) { i ->
        val ep = epsArr.getJSONObject(i)
        val tracksObj = ep.optJSONObject("tracks")
        val tracks = tracksObj?.let { tr ->
            val namesArr = tr.optJSONArray("names")
            val count = namesArr?.length() ?: 0
            require(count in 0..TvSubtitleLimit)
            TvSubtitles(
                names = List(count) { j -> namesArr!!.getString(j) },
                selected = tr.optInt("selected", -1),
                delayMs = tr.optInt("delayMs", 0),
                embeddedLanguage = tr.optString("embeddedLanguage", ""),
                embeddedName = tr.optString("embeddedName", ""),
            )
        }
        TvEpisode(
            id = ep.getString("id"),
            title = ep.optString("title", ""),
            video = ep.getString("video"),
            subtitle = ep.optString("subtitle", ""),
            resume = ep.optLong("resume", 0L),
            tracks = tracks,
        )
    }
    val audioObj = obj.optJSONObject("audio")
    val audio = if (audioObj != null) {
        val langArr = audioObj.optJSONArray("languages")
        val langCount = langArr?.length() ?: 0
        require(langCount in 0..12)
        TvAudioPreference(
            languages = List(langCount) { i -> langArr!!.getString(i) },
            original = audioObj.optBoolean("original", false),
            track = audioObj.optString("track", ""),
            language = audioObj.optString("language", ""),
        )
    } else TvAudioPreference()
    return TvQueue(
        port = port,
        token = token,
        episodes = episodes,
        audio = audio,
        accent = obj.optInt("accent", -1),
    )
}
