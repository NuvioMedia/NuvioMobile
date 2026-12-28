package com.nuvio.app.features.servers

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.streams.StreamSubtitle
import com.nuvio.app.features.tracking.TrackingExternalIds
import kotlinx.serialization.Serializable

@Serializable
enum class ServerMediaKind(val contentType: String) {
    MOVIE("movie"),
    SERIES("series"),
    COLLECTION("collection"),
    MIXED("mixed");

    companion object {
        fun fromContentType(type: String?): ServerMediaKind? = when (type?.trim()?.lowercase()) {
            "movie", "film" -> MOVIE
            "series", "show", "tv" -> SERIES
            else -> null
        }
    }
}

@Serializable
data class ServerLibrary(
    val id: String,
    val name: String,
    val kind: ServerMediaKind,
    val selected: Boolean = true,
) {
    fun holds(kind: ServerMediaKind): Boolean =
        this.kind == kind || (this.kind == ServerMediaKind.MIXED && kind != ServerMediaKind.COLLECTION)
}

@Serializable
data class ServerConnection(
    val id: String,
    val providerId: String,
    val name: String,
    val address: String,
    val remoteServerId: String,
    val remoteUserId: String,
    val userName: String,
    val credentialRef: String,
    val libraries: List<ServerLibrary> = emptyList(),
    val enabled: Boolean = true,
    val useCatalogMetadata: Boolean = false,
    val importWatchState: Boolean = false,
) {
    val selectedLibraries: List<ServerLibrary>
        get() = libraries.filter { it.selected }

    fun selectedLibraries(kind: ServerMediaKind): List<ServerLibrary> =
        selectedLibraries.filter { it.holds(kind) }
}

class ServerSession(
    val connection: ServerConnection,
    val token: String,
) {
    override fun toString(): String = "ServerSession(connection=${connection.id})"
}

class ServerSignIn(
    val address: String,
    val serverName: String,
    val serverId: String,
    val userId: String,
    val userName: String,
    val token: String,
) {
    override fun toString(): String = "ServerSignIn(serverId=$serverId)"
}

data class ServerItemRef(
    val connectionId: String,
    val itemId: String,
) {
    fun encode(): String = "$PREFIX$connectionId:${itemId.escapeSegment()}"

    companion object {
        private const val PREFIX = "srv1:"

        fun isServerId(id: String?): Boolean = id?.startsWith(PREFIX) == true

        fun parse(id: String?): ServerItemRef? {
            if (id == null || !id.startsWith(PREFIX)) return null
            val body = id.removePrefix(PREFIX)
            val separator = body.indexOf(':')
            if (separator <= 0 || separator == body.lastIndex) return null
            val itemId = body.substring(separator + 1).unescapeSegment() ?: return null
            return ServerItemRef(connectionId = body.substring(0, separator), itemId = itemId)
        }
    }
}

private fun String.escapeSegment(): String = replace("%", "%25").replace(":", "%3A")

private fun String.unescapeSegment(): String? {
    if (':' in this) return null
    return replace("%3A", ":", ignoreCase = true).replace("%25", "%")
}

data class ServerPlaybackTarget(
    val item: ServerItemRef,
    val mediaSourceId: String?,
)

data class ServerPage<T>(
    val items: List<T>,
    val totalCount: Int?,
)

data class ServerTitle(
    val preview: MetaPreview,
    val externalIds: TrackingExternalIds = TrackingExternalIds(),
)

data class ServerItemDetails(
    val meta: MetaDetails,
    val externalIds: TrackingExternalIds,
    val userStates: List<ServerUserState> = emptyList(),
)

data class ServerUserState(
    val videoId: String,
    val positionMs: Long,
    val durationMs: Long,
    val played: Boolean,
    val lastPlayedEpochMs: Long?,
    val season: Int? = null,
    val episode: Int? = null,
    val title: String? = null,
)

data class ServerCandidate(
    val target: ServerPlaybackTarget,
    val title: String,
    val description: String?,
    val filename: String?,
    val sizeBytes: Long?,
    val media: ServerMediaFacts = ServerMediaFacts(),
)

/**
 * What a server knows of a version's streams, for the stream formatter. [labels] are the server's own standard words
 * for the video and audio ("4K DoVi/HDR10 (HEVC Main 10)", "English - Dolby TrueHD + Dolby Atmos - 7.1", "eng"), read
 * the way a release name's tags are, so a renamed file still shows its formats; the titles a server's owner gives the
 * tracks are left out ([withoutTitle]). [resolution] is in lines, 2160 for 4K.
 */
data class ServerMediaFacts(
    val resolution: Int? = null,
    val videoCodec: String? = null,
    val labels: List<String> = emptyList(),
    val bitrateKbps: Long? = null,
) {
    companion object {
        private val STANDARD_LINES = listOf(4320, 2160, 1440, 1080, 720, 576, 480)
        private val LINES = Regex("(?<![0-9])([0-9]{3,4})p?(?![0-9])", RegexOption.IGNORE_CASE)
        private val FOUR_K = Regex("(?<![0-9a-z])(?:4k|uhd)(?![0-9a-z])", RegexOption.IGNORE_CASE)
        private val SPACES = Regex("\\s+")

        /** The standard height of a picture, letterboxing aside: 3840×1600 is 2160, 1920×800 is 1080. */
        fun lines(width: Int?, height: Int?): Int? {
            val lines = maxOf(height ?: 0, (width ?: 0) * 9 / 16)
            if (lines <= 0) return null
            return STANDARD_LINES.firstOrNull { lines >= it * 9 / 10 } ?: lines
        }

        /** Lines from a server's resolution label: "4k", "1080", "720p", "sd". */
        fun lines(label: String?): Int? = when {
            label.isNullOrBlank() -> null
            FOUR_K.containsMatchIn(label) -> 2160
            label.equals("sd", ignoreCase = true) -> 480
            else -> LINES.find(label)?.groupValues?.get(1)?.toInt()
        }

        /**
         * A server's description of a stream without the stream's own title. The title is free text its owner sets
         * ("Commentary with Stan Lee", "Extended commentary"), which servers put in front of their standard words:
         * "Commentary with Stan Lee - English - AC3", "Commentary (English AC3 Stereo)". Read as tags, it would name a
         * service or an edition the file does not have. Null when nothing else is left.
         */
        fun withoutTitle(display: String?, title: String?): String? {
            val text = display?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val own = title?.trim()?.takeIf { it.isNotEmpty() } ?: return text
            return text.replace(own, " ", ignoreCase = true).replace(SPACES, " ")
                .trim(' ', '-', '(', ')', ',', '·', '•').takeIf { it.isNotEmpty() }
        }

        /** A video codec under the labels release names give: hevc and h265 are HEVC, h264 is AVC. */
        fun codecLabel(codec: String?): String? = when (codec?.trim()?.lowercase()) {
            null, "" -> null
            "hevc", "h265", "x265" -> "HEVC"
            "h264", "avc", "x264" -> "AVC"
            "av1" -> "AV1"
            else -> codec.trim().uppercase()
        }
    }
}

data class ServerPlaybackRequest(
    val target: ServerPlaybackTarget,
    val capabilities: ServerPlayerCapabilities,
    val audioStreamIndex: Int? = null,
    val subtitleStreamIndex: Int? = null,
)

data class ServerPlayerCapabilities(
    val directPlayAll: Boolean,
    val allowDirectPlay: Boolean = true,
)

enum class ServerPlayMethod(val wireName: String) {
    DIRECT_PLAY("DirectPlay"),
    DIRECT_STREAM("DirectStream"),
    TRANSCODE("Transcode"),
}

class ServerDownload(
    val url: String,
    val headers: Map<String, String>,
    val subtitles: List<StreamSubtitle> = emptyList(),
) {
    override fun toString(): String = "ServerDownload(headers=${headers.size}, subtitles=${subtitles.size})"
}

class ServerPlaybackSession(
    val target: ServerPlaybackTarget,
    val mediaSourceId: String,
    val url: String,
    val headers: Map<String, String>,
    val subtitles: List<StreamSubtitle>,
    val playSessionId: String?,
    val playMethod: ServerPlayMethod,
    val audioTracks: List<ServerTrack> = emptyList(),
    val burnInSubtitles: List<ServerTrack> = emptyList(),
    val transcodeReasons: List<String> = emptyList(),
) {
    override fun toString(): String = "ServerPlaybackSession(item=${target.item.itemId}, method=$playMethod)"
}

data class ServerTrack(
    val index: Int,
    val label: String,
    val language: String?,
    val selected: Boolean,
)

enum class ServerPlaybackEventType {
    START,
    PROGRESS,
    PAUSE,
    RESUME,
    STOP,
}

data class ServerPlaybackEvent(
    val type: ServerPlaybackEventType,
    val positionMs: Long,
    val isPaused: Boolean,
)

enum class ServerFailure {
    AUTH_REQUIRED,
    FORBIDDEN,
    UNREACHABLE,
    UNSUPPORTED,
    NOT_FOUND,
    INCOMPLETE,
    REMOTE_PLAYBACK_BLOCKED,
    FAILED,
}

class ServerException(
    val failure: ServerFailure,
    message: String? = null,
) : Exception(message ?: failure.name)
