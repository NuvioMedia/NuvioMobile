package com.nuvio.app.features.player

import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.streams.ExpiringLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.time.Clock

private const val MAX_RENEWAL_LEAD_MS = 30_000L
private const val RENEWAL_ATTEMPTS = 3
private const val RENEWAL_RETRY_DELAY_MS = 2_000L
private const val MAX_PLAYLIST_BYTES = 4 * 1024 * 1024

internal data class HlsDocument(val url: String, val text: String)

internal sealed interface ExpiringHlsReply {
    data class Playlist(val text: String) : ExpiringHlsReply
    data class Redirect(val url: String) : ExpiringHlsReply
    data object NotFound : ExpiringHlsReply
    data object Unavailable : ExpiringHlsReply
}

/**
 * Keeps an HLS stream whose link expires playing: the player gets playlists with local addresses
 * and each one is answered with a redirect to that segment under the link valid at that moment.
 * The video itself never passes through here.
 *
 * Playlist 0 is the link itself; playlist n is what the nth address of the master points to.
 */
internal class ExpiringHlsSession(
    link: ExpiringLink,
    private val scope: CoroutineScope,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val onFailed: suspend () -> Unit = {},
    private val fetch: suspend (String) -> HlsDocument?,
) {
    private class Links(val link: ExpiringLink) {
        val lock = Mutex()
        val playlists = mutableMapOf<Int, HlsPlaylist>()
    }

    private val lock = Mutex()
    private val layouts = mutableMapOf<Int, String>()
    private var renewal: Deferred<Unit>? = null

    @Volatile
    private var links = Links(link)

    @Volatile
    private var failed = false

    @Volatile
    private var isHls = true

    /** Whether the link is an HLS stream that can be played through [reply]. */
    suspend fun open(): Boolean = playlist(0) != null

    /** Answers a local address: `p/<playlist>/<name>` or `s/<playlist>/<address>/<name>`. */
    suspend fun reply(path: String): ExpiringHlsReply {
        val parts = path.split('/')
        val playlistIndex = parts.getOrNull(1)?.toIntOrNull() ?: return ExpiringHlsReply.NotFound
        val playlist = playlist(playlistIndex) ?: return unavailable()
        return when (parts[0]) {
            "p" -> ExpiringHlsReply.Playlist(playlist.localText(playlistIndex))
            "s" -> parts.getOrNull(2)?.toIntOrNull()
                ?.let(playlist.addresses::getOrNull)
                ?.let { ExpiringHlsReply.Redirect(it.url) }
                ?: ExpiringHlsReply.NotFound
            else -> ExpiringHlsReply.NotFound
        }
    }

    private suspend fun unavailable(): ExpiringHlsReply {
        val first = lock.withLock { !failed.also { failed = true } }
        if (first) onFailed()
        return ExpiringHlsReply.Unavailable
    }

    private suspend fun playlist(index: Int): HlsPlaylist? {
        if (failed) return null
        val current = currentLinks() ?: return null
        current.load(index)?.let { return it }
        if (!isHls) return null
        // The link stopped working before its time, or the request failed: once more on a new link.
        renew(replacing = current).await()
        return links.takeIf { it !== current }?.load(index)
    }

    /** The links to use now. Renewed ahead of time in the background; waited for only once expired. */
    private suspend fun currentLinks(): Links? {
        val current = links
        val expiresAtMs = current.link.expiresAtMs
        val lead = minOf(MAX_RENEWAL_LEAD_MS, (expiresAtMs - current.link.obtainedAtMs) / 3)
        if (now() < expiresAtMs - lead) return current
        val renewal = renew(replacing = current)
        if (now() < expiresAtMs) return current
        renewal.await()
        return links.takeIf { it !== current }
    }

    private suspend fun renew(replacing: Links): Deferred<Unit> = lock.withLock {
        renewal?.takeIf { it.isActive || links !== replacing }
            ?: scope.async { fetchNewLinks(replacing) }.also { renewal = it }
    }

    private suspend fun fetchNewLinks(replacing: Links) {
        repeat(RENEWAL_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(RENEWAL_RETRY_DELAY_MS)
            val renewed = try {
                replacing.link.renew()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (renewed != null && renewed.expiresAtMs > now()) {
                val fresh = Links(renewed)
                if (fresh.load(0) != null) {
                    links = fresh
                    return
                }
            }
        }
    }

    private suspend fun Links.load(index: Int): HlsPlaylist? = lock.withLock {
        playlists[index]?.let { return it }
        val url = if (index == 0) {
            link.url
        } else {
            val master = playlists[0] ?: read(0, link.url) ?: return null
            master.addresses.getOrNull(index - 1)?.takeIf { it.isPlaylist }?.url ?: return null
        }
        read(index, url)
    }

    private suspend fun Links.read(index: Int, url: String): HlsPlaylist? {
        val document = fetch(url) ?: return null
        if (!document.text.trimStart('\uFEFF').startsWith("#EXTM3U")) {
            // Some hosts answer an expired link with a page, so only the first answer tells.
            if (layouts.isEmpty()) isHls = false
            return null
        }
        val playlist = HlsPlaylist.parse(document)
        // A live playlist changes at every read and is fetched again each time.
        if (playlist.isLive) return playlist
        // Addresses are matched by their place, so a renewed playlist has to be the same one.
        val known = this@ExpiringHlsSession.lock.withLock { layouts.getOrPut(index) { playlist.layout } }
        return playlist.takeIf { it.layout == known }?.also { playlists[index] = it }
    }
}

internal suspend fun fetchHlsDocument(url: String, headers: Map<String, String>): HlsDocument? = try {
    httpRequestRaw("GET", url, headers, body = "", maxResponseBodyBytes = MAX_PLAYLIST_BYTES)
        .takeIf { it.status in 200..299 }
        ?.let { HlsDocument(it.url, it.body) }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

/** An HLS playlist split at its addresses: `texts[0] addresses[0] texts[1] … texts.last()`. */
internal class HlsPlaylist private constructor(
    private val texts: List<String>,
    val addresses: List<Address>,
    val isLive: Boolean,
) {
    class Address(val url: String, val isPlaylist: Boolean)

    /** What is left without the addresses. */
    val layout: String get() = texts.joinToString("\u0000")

    fun localText(index: Int): String = buildString {
        addresses.forEachIndexed { i, address ->
            append(texts[i])
            when {
                address.isPlaylist -> append("../../p/${i + 1}/${address.fileName}")
                // The addresses of a live playlist are as fresh as the playlist itself.
                isLive -> append(address.url)
                else -> append("../../s/$index/$i/${address.fileName}")
            }
        }
        append(texts.last())
    }

    /** Players check the extension of an address before they open it. */
    private val Address.fileName: String
        get() = url.substringBefore('#').substringBefore('?').substringAfterLast('/').ifEmpty { "stream" }

    companion object {
        private val uriAttribute = Regex("""([:,]URI=")([^"]+)"""")

        fun parse(document: HlsDocument): HlsPlaylist {
            val lines = document.text.lines()
            val isMaster = lines.any { it.startsWith("#EXT-X-STREAM-INF") }
            val texts = mutableListOf<String>()
            val addresses = mutableListOf<Address>()
            val text = StringBuilder()

            fun add(reference: String, isPlaylist: Boolean) {
                val url = resolveHttpUrl(document.url, reference)
                if (url == null) {
                    text.append(reference)
                    return
                }
                texts += text.toString()
                text.clear()
                addresses += Address(url, isPlaylist)
            }

            lines.forEach { line ->
                // A comment can differ between two copies of the same playlist.
                if (line.startsWith("#") && !line.startsWith("#EXT")) return@forEach
                val uri = if (line.startsWith("#EXT")) uriAttribute.find(line)?.groups?.get(2) else null
                when {
                    uri != null -> {
                        text.append(line, 0, uri.range.first)
                        add(
                            uri.value,
                            isPlaylist = line.startsWith("#EXT-X-MEDIA:") || line.startsWith("#EXT-X-I-FRAME-STREAM-INF:"),
                        )
                        text.append(line, uri.range.last + 1, line.length)
                    }
                    line.isNotBlank() && !line.startsWith("#EXT") -> add(line.trim(), isPlaylist = isMaster)
                    else -> text.append(line)
                }
                text.append('\n')
            }
            texts += text.toString()
            return HlsPlaylist(texts, addresses, isLive = !isMaster && lines.none { it.startsWith("#EXT-X-ENDLIST") })
        }
    }
}

/** [reference] as an absolute HTTP URL, byte for byte since it can be signed; null for other schemes. */
internal fun resolveHttpUrl(base: String, reference: String): String? {
    if (reference.startsWith("http://", ignoreCase = true) || reference.startsWith("https://", ignoreCase = true)) {
        return reference
    }
    if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(reference)) return null
    val page = base.substringBefore('#').substringBefore('?')
    val schemeEnd = page.indexOf("://") + 3
    val pathStart = page.indexOf('/', schemeEnd).takeIf { it >= 0 } ?: page.length
    return when {
        reference.startsWith("//") -> page.substring(0, schemeEnd - 2) + reference
        reference.startsWith("/") -> page.substring(0, pathStart) + reference
        reference.startsWith("?") -> page + reference
        else -> page.substring(0, maxOf(page.lastIndexOf('/'), pathStart)).trimEnd('/') + "/" + reference
    }
}
