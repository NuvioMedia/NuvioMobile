package com.nuvio.app.features.player

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URLEncoder

internal const val ReceiverServiceType = "_nuvioplus._tcp."
internal const val ReceiverHello = "NuvioTV/1"
internal const val ReceiverControlsHello = "NuvioTV/2"
internal const val QueueHello = "NuvioTV/4"
internal const val QueuePinHello = "NuvioTV/4-pin"
internal const val QueueUxHello = "NuvioTV/6"
internal const val QueueUxPinHello = "NuvioTV/6-pin"
internal const val QueueWsHello = "NuvioTV/7"
internal const val QueueWsPinHello = "NuvioTV/7-pin"
internal const val ReceiverLimit = 300

internal fun InetAddress.isTvLanAddress() = this is Inet4Address && isSiteLocalAddress && !isLoopbackAddress

internal fun tvServiceMatches(type: String, name: String, expected: String): Boolean =
    type.trim('.').equals(ReceiverServiceType.trim('.'), ignoreCase = true) && name == expected

// Numeric LAN endpoints only. Never resolve arbitrary host names or open links entered here.
internal fun tvDirectEndpoint(value: String): java.net.InetSocketAddress? {
    val text = value.trim()
    val port = text.substringAfter(':', "").toIntOrNull()?.takeIf { it in 1024..65535 } ?: return null
    val parts = text.substringBefore(':').split('.')
    if (parts.size != 4) return null
    val bytes = parts.map { part ->
        if (part.length !in 1..3 || part.any { it !in '0'..'9' }) return null
        part.toInt().takeIf { it in 0..255 }?.toByte() ?: return null
    }.toByteArray()
    val host = InetAddress.getByAddress(bytes).takeIf { it.isTvLanAddress() } ?: return null
    return java.net.InetSocketAddress(host, port)
}

/** Both confirmations are mandatory. Never send a playlist while only one side has agreed. */
internal class TvPairing {
    private var local = false
    private var remote = false
    private var sent = false

    @Synchronized fun confirmLocal() { local = true }

    fun readRemote(input: DataInputStream) {
        check(input.readBoolean()) { "TV declined" }
        synchronized(this) { remote = true }
    }

    fun start(
        queue: TvQueue,
        output: DataOutputStream,
        extended: Boolean = false,
        ux: Boolean = false,
        startEpisode: Int = 0,
        startPositionMs: Long = 0L,
    ) {
        synchronized(this) {
            check(local && remote && !sent)
            sent = true
        }
        queue.write(output, extended)
        if (ux) {
            output.writeInt(startEpisode.coerceIn(0, queue.episodes.lastIndex))
            output.writeLong(startPositionMs.coerceIn(0L, 604800000L))
        }
        TvAction(TvCommand.POLL).write(output)
        output.flush()
    }
}

internal const val TvSubtitleLimit = 24
private const val SubtitleQueueMarker = 0x53554231

// Only labels and indices cross the control channel. Never accept a file path from a receiver.
internal data class TvSubtitles(
    val names: List<String>, val selected: Int, val delayMs: Int,
    val embeddedLanguage: String = "", val embeddedName: String = "",
) {
    init {
        require(names.size <= TvSubtitleLimit && names.all { it.length in 1..96 })
        require(selected in -1 until names.size && delayMs in -60000..60000)
        require(embeddedLanguage.length <= 32 && embeddedName.length <= 96)
    }
}

internal fun tvSubtitlePath(episode: Int, track: Int) = "tv-track-$episode-$track.srt"

internal data class TvEpisode(val id: String, val title: String, val video: String, val subtitle: String,
    val resume: Long = 0, val tracks: TvSubtitles? = null)
internal data class TvAudioPreference(
    val languages: List<String> = emptyList(),
    val original: Boolean = false,
    val track: String = "",
    val language: String = "",
) {
    init {
        require(languages.size <= 12 && languages.all { it.length <= 32 })
        require(track.length <= 160 && language.length <= 32)
    }
}

internal data class TvQueue(val port: Int, val token: String, val episodes: List<TvEpisode>,
    val audio: TvAudioPreference = TvAudioPreference(), val accent: Int = -1,
) {
    init {
        require(port in 1024..65535 && token.matches(Regex("[A-Za-z0-9]{12,64}")))
        require(episodes.size in 1..ReceiverLimit)
        episodes.forEach { item ->
            require(item.resume in 0..604800000L)
            require(item.id.length in 1..256 && item.title.length <= 512 && item.video.isNotBlank())
            for (name in listOf(item.video, item.subtitle)) {
                require(name.length <= 256 && name != "." && name != ".." &&
                    name.none { it.isISOControl() || it in "/\\" })
            }
        }
    }

    // Neither the host nor a URL scheme can be supplied by playlist metadata.
    fun url(peer: InetAddress, name: String): String {
        require(peer.isTvLanAddress())
        return "http://${peer.hostAddress}:$port/$token/" + URLEncoder.encode(name, "UTF-8").replace("+", "%20")
    }

    fun write(output: DataOutputStream, extended: Boolean = false) {
        output.writeInt(port)
        output.writeUTF(token)
        val withTracks = extended && episodes.all { it.tracks != null }
        if (withTracks) output.writeInt(SubtitleQueueMarker)
        output.writeInt(episodes.size)
        episodes.forEach { item ->
            output.writeUTF(item.id)
            output.writeUTF(item.title)
            output.writeUTF(item.video)
            output.writeUTF(item.subtitle)
            output.writeLong(item.resume)
            if (withTracks) with(requireNotNull(item.tracks)) {
                output.writeInt(names.size)
                names.forEach { output.writeUTF(it) }
                output.writeInt(selected)
                output.writeInt(delayMs)
                output.writeUTF(embeddedLanguage)
                output.writeUTF(embeddedName)
            }
        }
        if (extended) {
            output.writeInt(audio.languages.size)
            audio.languages.forEach { output.writeUTF(it) }
            output.writeBoolean(audio.original)
            output.writeUTF(audio.track)
            output.writeUTF(audio.language)
            output.writeInt(accent)
        }
        output.flush()
    }

    companion object {
        fun read(input: DataInputStream, extended: Boolean = false): TvQueue {
            val port = input.readInt()
            val token = readBoundedUtf(input, 128)
            val header = input.readInt()
            val withTracks = extended && header == SubtitleQueueMarker
            val count = if (withTracks) input.readInt() else header
            require(count in 1..ReceiverLimit)
            fun field(limit: Int) = readBoundedUtf(input, limit * 4).also { require(it.length <= limit) }
            val episodes = List(count) {
                val item = TvEpisode(field(256), field(512), field(256), field(256), input.readLong())
                if (!withTracks) item else {
                    val size = input.readInt()
                    require(size in 0..TvSubtitleLimit)
                    item.copy(tracks = TvSubtitles(List(size) { field(96) }, input.readInt(), input.readInt(), field(32), field(96)))
                }
            }
            if (!extended) return TvQueue(port, token, episodes)
            val n = input.readInt()
            require(n in 0..12)
            val audio = TvAudioPreference(List(n) { field(32) }, input.readBoolean(), field(160), field(32))
            return TvQueue(port, token, episodes, audio, input.readInt())
        }
    }
}

internal enum class TvCommand {
    POLL, TOGGLE, BACKWARD, FORWARD, NEXT, PREVIOUS, BIGGER, SMALLER, HIGHER, LOWER, LIGHTER, DIMMER,
    FONT, CAPTIONS, LATER, EARLIER, RESET, INFO, RETRY, STOP, EPISODE, AUDIO, CUSTOM_FONT,
    THICKER, THINNER, BOX, SHADOW, REPLACE, REPLACE_AT, SYNCED, NO_FIT, ALIGNED, TONE,
    SEEK_TO, SET_SIZE, SET_POSITION, SET_LIGHT, SET_DELAY, SUBTITLE_TRACK, SMART_SYNC, SWITCH_ENGINE, FONT_CHECK, BUILTIN_FONT
}

internal data class TvLook(val size: Int = 46, val bottom: Int = 9, val light: Int = 65, val font: Int = 0,
    val outline: Int = 2, val box: Int = 0, val shadow: Int = 1,
) {
    fun change(command: TvCommand): TvLook = when (command) {
        TvCommand.BIGGER -> copy(size = (size + 2).coerceAtMost(86))
        TvCommand.SMALLER -> copy(size = (size - 2).coerceAtLeast(22))
        TvCommand.HIGHER -> copy(bottom = (bottom + 2).coerceAtMost(75))
        TvCommand.LOWER -> copy(bottom = (bottom - 2).coerceAtLeast(1))
        TvCommand.LIGHTER -> copy(light = (light + 5).coerceAtMost(100))
        TvCommand.DIMMER -> copy(light = (light - 5).coerceAtLeast(10))
        TvCommand.FONT -> copy(font = (font + 1) % 3)
        TvCommand.THICKER -> copy(outline = (outline + 1).coerceAtMost(6))
        TvCommand.THINNER -> copy(outline = (outline - 1).coerceAtLeast(0))
        TvCommand.BOX -> copy(box = (box + 1) % 5)
        TvCommand.SHADOW -> copy(shadow = (shadow + 1) % 4)
        TvCommand.RESET -> TvLook()
        else -> this
    }
}

internal const val TvAudioLimit = 64

internal val TvCommand.isAdjustment get() = this == TvCommand.SET_SIZE || this == TvCommand.SET_POSITION ||
    this == TvCommand.SET_LIGHT || this == TvCommand.SET_DELAY

internal val TvCommand.isSyncReply get() = this == TvCommand.SYNCED || this == TvCommand.NO_FIT || this == TvCommand.ALIGNED

/** Sender indexes are valid only in the episode that produced the list. */
internal data class TvAction(val type: TvCommand, val index: Int = -1, val episode: Int = -1, val value: Long = 0L) {
    fun write(out: DataOutputStream) {
        out.writeUTF(type.name)
        when {
            type == TvCommand.AUDIO || type == TvCommand.EPISODE || type == TvCommand.SUBTITLE_TRACK ||
                type == TvCommand.SMART_SYNC || type == TvCommand.SWITCH_ENGINE ||
                type == TvCommand.BUILTIN_FONT || type.isSyncReply -> {
                out.writeInt(index)
                out.writeInt(episode)
            }
            type.isAdjustment -> { out.writeInt(episode); out.writeInt(index); out.writeLong(value) }
            type == TvCommand.SEEK_TO || type == TvCommand.REPLACE_AT -> { out.writeInt(episode); out.writeLong(value) }
        }
    }

    companion object {
        fun read(input: DataInputStream): TvAction {
            val rawName = readBoundedUtf(input, 64)
            val type = TvCommand.entries.firstOrNull { it.name == rawName }
                ?: throw IOException("Unknown TvCommand: $rawName")
            return when {
                type == TvCommand.AUDIO || type == TvCommand.EPISODE || type == TvCommand.SUBTITLE_TRACK ||
                    type == TvCommand.SMART_SYNC || type == TvCommand.SWITCH_ENGINE ||
                    type == TvCommand.BUILTIN_FONT || type.isSyncReply ->
                    TvAction(type, input.readInt(), input.readInt())
                type.isAdjustment -> {
                    val episode = input.readInt()
                    TvAction(type, input.readInt(), episode, input.readLong())
                }
                type == TvCommand.SEEK_TO || type == TvCommand.REPLACE_AT -> TvAction(type, episode = input.readInt(), value = input.readLong())
                else -> TvAction(type)
            }
        }
    }
}

/** Prefix maxima keep earlier, still-visible cues alive across short overlapping ones and seeks. */
internal class TvCueTimeline(input: List<SubtitleSyncCue>) {
    private val cues = input.sortedBy { it.startTimeMs }
    private val ends = LongArray(cues.size)
    init {
        for (i in cues.indices) ends[i] = maxOf(cues[i].endTimeMs, if (i == 0) 0L else ends[i - 1])
    }
    fun atPlayback(positionMs: Long, delayMs: Int) = at(positionMs - delayMs)

    fun at(time: Long): String {
        var left = 0
        var right = ends.size
        while (left < right) {
            val mid = (left + right) ushr 1
            if (ends[mid] <= time) left = mid + 1 else right = mid
        }
        if (left >= cues.size || cues[left].startTimeMs > time) return ""
        // The common single-cue case runs on every playback tick. Reuse the decoded string.
        if (left == cues.lastIndex || cues[left + 1].startTimeMs > time) return cues[left].text
        return buildString {
            for (i in left until cues.size) {
                val cue = cues[i]
                if (cue.startTimeMs > time) break
                if (cue.endTimeMs > time) {
                    if (isNotEmpty()) append('\n')
                    append(cue.text)
                }
            }
        }
    }
}

internal fun needsArabicDirection(text: String) = text.any {
    it in '\u0600'..'\u06ff' || it in '\u0750'..'\u077f' || it in '\ufb50'..'\ufdff' || it in '\ufe70'..'\ufeff'
}

internal fun tvTime(ms: Long): String {
    if (ms < 0) return "–:––"
    val seconds = ms / 1000
    val hours = seconds / 3600
    val minutes = (seconds / 60 % 60).toString().padStart(2, '0')
    return (if (hours > 0) "$hours:" else "") + minutes + ":" + (seconds % 60).toString().padStart(2, '0')
}

internal fun tvDolbyVision(codecs: String?): Boolean = tvDolbyVisionCodecTag(codecs) != null

private fun tvDolbyVisionCodecTag(codecs: String?): String? =
    codecs.orEmpty().split(',').map { it.trim().lowercase() }.firstOrNull {
        it.substringBefore('.') in setOf("dvhe", "dvh1", "dvav", "dva1", "dav1")
    }

internal fun tvDolbyVisionCodecProfile(codecs: String?): Int? =
    tvDolbyVisionCodecTag(codecs)?.split('.')?.getOrNull(1)?.toIntOrNull()

internal fun tvDolbyVisionProfile(codecs: String?): String? {
    val dv = tvDolbyVisionCodecTag(codecs) ?: return null
    val parts = dv.split('.')
    val profile = parts.getOrNull(1)?.toIntOrNull()
    val family = when (parts.firstOrNull()) {
        "dav1" -> "AV1"
        "dvav", "dva1" -> "AVC"
        else -> "HEVC"
    }
    return if (profile != null) "Dolby Vision Profile $profile ($family)" else "Dolby Vision ($family)"
}

internal data class TvSubtitleState(
    val sizePercent: Int = 100,
    val positionPercent: Int = 9,
    val brightnessPercent: Int = 65,
    val delayMs: Int = 0,
    val outlineLevel: Int = 2,
    val boxPercent: Int = 0,
    val shadowLevel: Int = 1,
    val fontIndex: Int = 0,
    val toneIndex: Int = 0,
    val captionsEnabled: Boolean = true,
    val selectedSubtitleTrack: Int = -1,
    val engineCode: Int = 0,
    val engineMode: Int = 0,
    val mpvPreset: Int = 0,
    val needsCustomFont: Boolean = false,
    val bufferedMs: Long = 0L,
    val subtitleNames: List<String> = emptyList(),
    val mediaBadges: String = "",
    val playbackReady: Boolean = false,
) {
    fun write(out: DataOutputStream) {
        out.writeInt(sizePercent)
        out.writeInt(positionPercent)
        out.writeInt(brightnessPercent)
        out.writeInt(delayMs)
        out.writeInt(outlineLevel)
        out.writeInt(boxPercent)
        out.writeInt(shadowLevel)
        out.writeInt(fontIndex)
        out.writeInt(toneIndex)
        out.writeBoolean(captionsEnabled)
        out.writeInt(selectedSubtitleTrack)
        out.writeInt(engineCode)
        out.writeInt(engineMode)
        out.writeInt(mpvPreset)
        out.writeBoolean(needsCustomFont)
        out.writeLong(bufferedMs)
        val safeNames = subtitleNames.take(64)
        out.writeInt(safeNames.size)
        safeNames.forEach { out.writeUTF(it.take(120)) }
        out.writeUTF(mediaBadges.take(120))
        out.writeBoolean(playbackReady)
    }

    companion object {
        fun read(input: DataInputStream): TvSubtitleState {
            val sizePercent = input.readInt().coerceIn(25, 250)
            val positionPercent = input.readInt().coerceIn(0, 100)
            val brightnessPercent = input.readInt().coerceIn(10, 100)
            val delayMs = input.readInt().coerceIn(-60000, 60000)
            val outlineLevel = input.readInt().coerceIn(0, 6)
            val boxPercent = input.readInt().coerceIn(0, 100)
            val shadowLevel = input.readInt().coerceIn(0, 3)
            val fontIndex = input.readInt().coerceIn(0, 7)
            val toneIndex = input.readInt().coerceIn(0, 2)
            val captionsEnabled = input.readBoolean()
            val selectedSubtitleTrack = input.readInt().coerceIn(-1, 96)
            val engineCode = input.readInt().coerceIn(0, 1)
            val engineMode = input.readInt().coerceIn(0, 2)
            val mpvPreset = input.readInt().coerceIn(0, 3)
            val needsCustomFont = input.readBoolean()
            val bufferedMs = input.readLong().coerceAtLeast(0L)
            val subCount = input.readInt().also { require(it in 0..64) }
            val subtitleNames = List(subCount) { readBoundedUtf(input, 480).also { require(it.length <= 120) } }
            val mediaBadges = readBoundedUtf(input, 480).also { require(it.length <= 120) }
            return TvSubtitleState(
                sizePercent = sizePercent,
                positionPercent = positionPercent,
                brightnessPercent = brightnessPercent,
                delayMs = delayMs,
                outlineLevel = outlineLevel,
                boxPercent = boxPercent,
                shadowLevel = shadowLevel,
                fontIndex = fontIndex,
                toneIndex = toneIndex,
                captionsEnabled = captionsEnabled,
                selectedSubtitleTrack = selectedSubtitleTrack,
                engineCode = engineCode,
                engineMode = engineMode,
                mpvPreset = mpvPreset,
                needsCustomFont = needsCustomFont,
                bufferedMs = bufferedMs,
                subtitleNames = subtitleNames,
                mediaBadges = mediaBadges,
                playbackReady = input.readBoolean(),
            )
        }
    }
}

internal fun readBoundedUtf(input: DataInputStream, maxBytes: Int): String {
    val len = input.readUnsignedShort()
    require(len <= maxBytes) { "Wire UTF field exceeds limit ($len > $maxBytes)" }
    val bytes = ByteArray(len)
    input.readFully(bytes)
    return bytes.decodeToString(throwOnInvalidSequence = true)
}

internal fun tvFontFingerprint(bytes: ByteArray): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

internal data class TvSound(val language: String, val label: String, val primary: Boolean, val alternate: Boolean, val dubbed: Boolean = false)

internal fun TvAudioPreference.choose(tracks: List<TvSound>): Int? {
    fun match(test: (TvSound) -> Boolean) = tracks.indexOfFirst(test).takeIf { it >= 0 }
    fun languageMatch(code: String, candidate: TvSound) = code.isNotBlank() &&
        code.substringBefore('-').equals(candidate.language.substringBefore('-'), true)
    if (track.isNotBlank()) match { it.label.equals(track, true) && (language.isBlank() || languageMatch(language, it)) }?.let { return it }
    match { !it.alternate && languageMatch(language, it) }?.let { return it }
    if (original) {
        match { !it.alternate && !it.dubbed && Regex("""(?i)\boriginal\b|الأصلي""").containsMatchIn(it.label) }?.let { return it }
        match { !it.alternate && !it.dubbed && it.primary }?.let { return it }
    }
    for (target in languages) {
        match { !it.alternate && languageMatch(target, it) && it.primary }?.let { return it }
        match { !it.alternate && languageMatch(target, it) }?.let { return it }
    }
    return null
}

// Use elapsed key time rather than the manufacturer's repeat cadence.
internal fun tvHeldStepMs(heldMs: Long): Long = when {
    heldMs >= 4500 -> 60000L
    heldMs >= 1800 -> 30000L
    else -> 10000L
}

// 720-unit viewport. Keep the 232-unit panel clear of the centered two-line caption.
internal fun tvSettingsTop(bottomPercent: Int): Int = if (bottomPercent >= 39) 452 else 36

internal fun tvCaptionInset(height: Int, width: Int, bottomPercent: Int, controlsTop: Int?): Int {
    val preferred = (height * bottomPercent.coerceIn(0, 100)) / 100
    if (controlsTop == null) return preferred
    val unit = minOf(height / 720f, width / 1280f)
    val top = (height - 720 * unit) / 2 + (controlsTop - 12) * unit
    return maxOf(preferred, height - top.toInt())
}

internal fun tvSeekTarget(position: Long, duration: Long, right: Boolean, repeats: Int): Long {
    val amount = when {
        repeats >= 15 -> 60000L
        repeats >= 5 -> 30000L
        else -> 10000L
    }
    return (position + if (right) amount else -amount).coerceIn(0L, duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
}

internal fun tvIsolate(value: String): String =
    "\u2068" + value.filterNot { it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' || it.isISOControl() } + "\u2069"
