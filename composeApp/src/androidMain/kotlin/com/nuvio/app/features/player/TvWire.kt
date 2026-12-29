package com.nuvio.app.features.player

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URLEncoder

internal const val ReceiverServiceType = "_nuvioplus._tcp."
internal const val ReceiverHello = "NuvioTV/1"
internal const val ReceiverLimit = 300

internal fun InetAddress.isTvLanAddress() = this is Inet4Address && isSiteLocalAddress && !isLoopbackAddress

internal data class TvEpisode(val id: String, val title: String, val video: String, val subtitle: String, val resume: Long = 0)
internal data class TvQueue(val port: Int, val token: String, val episodes: List<TvEpisode>) {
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

    fun write(output: DataOutputStream) {
        output.writeInt(port)
        output.writeUTF(token)
        output.writeInt(episodes.size)
        episodes.forEach { item ->
            output.writeUTF(item.id)
            output.writeUTF(item.title)
            output.writeUTF(item.video)
            output.writeUTF(item.subtitle)
            output.writeLong(item.resume)
        }
        output.flush()
    }

    companion object {
        fun read(input: DataInputStream): TvQueue {
            val port = input.readInt()
            val token = input.readUTF()
            val count = input.readInt()
            require(count in 1..ReceiverLimit)
            fun field(limit: Int) = input.readUTF().also { require(it.length <= limit) }
            return TvQueue(port, token, List(count) { TvEpisode(field(256), field(512), field(256), field(256), input.readLong()) })
        }
    }
}

internal enum class TvCommand {
    POLL, TOGGLE, BACKWARD, FORWARD, NEXT, PREVIOUS, BIGGER, SMALLER, HIGHER, LOWER, LIGHTER, DIMMER,
    FONT, CAPTIONS, LATER, EARLIER, RESET, INFO, RETRY, STOP
}

internal data class TvLook(val size: Int = 46, val bottom: Int = 9, val light: Int = 65, val font: Int = 0) {
    fun change(command: TvCommand): TvLook = when (command) {
        TvCommand.BIGGER -> copy(size = (size + 2).coerceAtMost(86))
        TvCommand.SMALLER -> copy(size = (size - 2).coerceAtLeast(22))
        TvCommand.HIGHER -> copy(bottom = (bottom + 2).coerceAtMost(75))
        TvCommand.LOWER -> copy(bottom = (bottom - 2).coerceAtLeast(1))
        TvCommand.LIGHTER -> copy(light = (light + 5).coerceAtMost(100))
        TvCommand.DIMMER -> copy(light = (light - 5).coerceAtLeast(10))
        TvCommand.FONT -> copy(font = (font + 1) % 3)
        TvCommand.RESET -> TvLook()
        else -> this
    }
}
