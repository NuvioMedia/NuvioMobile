package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.nuvio.app.features.streams.ExpiringLink
import com.nuvio.app.features.streams.ExpiringLinks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_error_stream_expired
import org.jetbrains.compose.resources.getString
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * A small HTTP server on the loopback interface. [respond] gets the request head and returns the
 * whole response, after which the connection is closed. It stops with [scope] and [close].
 */
internal expect class LoopbackServer(
    scope: CoroutineScope,
    respond: suspend (requestHead: String) -> ByteArray,
) : AutoCloseable {
    val port: Int

    override fun close()
}

/** Serves an [ExpiringHlsSession] to the player: playlists and redirects, never video. */
@OptIn(ExperimentalUuidApi::class)
internal class ExpiringLinkRelay private constructor(
    private val session: ExpiringHlsSession,
    private val scope: CoroutineScope,
) : AutoCloseable {
    private val root = "/${Uuid.random()}/"
    private val server = LoopbackServer(scope, ::respond)

    val url = "http://127.0.0.1:${server.port}${root}p/0/stream.m3u8"

    private suspend fun respond(requestHead: String): ByteArray {
        val path = requestHead.substringBefore('\r').split(' ').getOrNull(1).orEmpty()
        val reply = if (path.startsWith(root)) {
            try {
                session.reply(path.removePrefix(root))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ExpiringHlsReply.Unavailable
            }
        } else {
            ExpiringHlsReply.NotFound
        }
        return when (reply) {
            is ExpiringHlsReply.Playlist ->
                httpResponse("200 OK", reply.text, "Content-Type: application/vnd.apple.mpegurl")
            is ExpiringHlsReply.Redirect -> httpResponse("302 Found", "", "Location: ${reply.url}")
            ExpiringHlsReply.NotFound -> httpResponse("404 Not Found")
            ExpiringHlsReply.Unavailable -> httpResponse("410 Gone")
        }
    }

    private fun httpResponse(status: String, text: String = "", vararg headers: String): ByteArray {
        val body = text.encodeToByteArray()
        val head = listOf("HTTP/1.1 $status", *headers, "Content-Length: ${body.size}", "Cache-Control: no-store", "Connection: close")
        return head.joinToString("\r\n", postfix = "\r\n\r\n").encodeToByteArray() + body
    }

    override fun close() {
        scope.cancel()
        server.close()
    }

    companion object {
        /** Null when [link] is not an HLS stream that can be read, which then plays as it is. */
        suspend fun open(
            link: ExpiringLink,
            headers: Map<String, String>,
            onFailed: suspend () -> Unit,
        ): ExpiringLinkRelay? {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ExpiringHlsSession(link, scope, onFailed = onFailed) { url -> fetchHlsDocument(url, headers) }
            var relay: ExpiringLinkRelay? = null
            try {
                if (session.open()) relay = ExpiringLinkRelay(session, scope)
            } finally {
                if (relay == null) scope.cancel()
            }
            return relay
        }
    }
}

/** What the player opens for [sourceUrl]: a relay when its link expires, null until that is ready. */
@Composable
internal fun rememberExpiringLinkUrl(
    sourceUrl: String,
    sourceHeaders: Map<String, String>,
    onFailed: (message: String) -> Unit,
): String? {
    val link = remember(sourceUrl) { ExpiringLinks.find(sourceUrl) } ?: return sourceUrl
    var playbackUrl by remember(sourceUrl, sourceHeaders) { mutableStateOf<String?>(null) }
    LaunchedEffect(sourceUrl, sourceHeaders) {
        val relay = ExpiringLinkRelay.open(link, sourceHeaders) {
            // The relay works in the background; the error belongs to the UI.
            launch { onFailed(getString(Res.string.player_error_stream_expired)) }
        }
        playbackUrl = relay?.url ?: sourceUrl
        relay?.use { awaitCancellation() }
    }
    return playbackUrl
}
