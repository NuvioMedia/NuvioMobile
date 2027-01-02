package com.nuvio.app.features.player

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.nuvio.app.features.downloads.DocumentDownloads
import com.nuvio.app.features.downloads.DownloadDocuments
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadSubtitles
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

internal data class TvLocalTrack(val url: String, val name: String, val language: String = "", val headers: Map<String, String> = emptyMap())

internal data class TvServedEntry(
    val id: String,
    val title: String,
    val videoUri: String,
    val videoFileName: String,
    val stem: String,
    val assFileName: String,
    val srtFileName: String,
    val subtitleText: String?,
    val subtitleSourceName: String?,
    val sources: List<TvLocalTrack> = emptyList(),
    val tracks: TvSubtitles = TvSubtitles(emptyList(), -1, 0),
    val owner: Int? = null,
    val timingTarget: LocalSubtitleTarget? = null,
    val sourceHeaders: Map<String, String> = emptyMap(),
    val resumeMs: Long = 0L,
    val streamRequest: TvCastStreamRequest? = null,
)

internal fun tvTrackDelayKey(target: LocalSubtitleTarget, source: String): String =
    if (source.startsWith("file:") && source.contains("/personal-subtitles/")) {
        "personal/" + target.preferenceKey + "/" + source.substringAfterLast('/')
    } else "tv/" + target.preferenceKey + "/" + tvFontFingerprint(source.encodeToByteArray())

internal class TvLanServer(
    private val context: Context?,
    val entries: List<TvServedEntry>,
    private val styleProvider: () -> SubtitleStyleState,
    private val fontNameProvider: (String) -> String? = { null },
    hostAddress: String? = null,
) : Closeable {
    @Volatile var preferAss: Boolean = true
    private val relayHolder = lazy {
        okhttp3.OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    private val relayClient by relayHolder
    val token: String = randomSessionToken()
    @Volatile var onlyPeer: java.net.InetAddress? = null
    private val clients = java.util.concurrent.ConcurrentHashMap.newKeySet<Socket>()
    private val serverSocket = ServerSocket(0).apply { reuseAddress = true }
    val port: Int get() = serverSocket.localPort
    val host: String = hostAddress ?: findLocalLanIpv4Address() ?: "127.0.0.1"
    val baseUrl: String get() = "http://$host:$port/$token"
    val playlistUrl: String get() = "$baseUrl/playlist.m3u"

    private val trackLookup = buildMap<String, Pair<TvServedEntry, TvLocalTrack>> {
        this@TvLanServer.entries.forEachIndexed { i, entry ->
            entry.sources.forEachIndexed { j, track -> put(tvSubtitlePath(i, j), entry to track) }
        }
    }
    private val videoLookup = entries.associateBy { it.videoFileName }
    private val assLookup = entries.associateBy { it.assFileName }
    private val srtLookup = entries.associateBy { it.srtFileName }
    private val executor: ExecutorService = Executors.newFixedThreadPool(16) { runnable ->
        Thread(runnable, "nuvio-tv-lan").apply { isDaemon = true }
    }

    @Volatile private var closed = false

    init {
        Thread({ acceptLoop() }, "nuvio-tv-accept").apply {
            isDaemon = true
            start()
        }
    }

    fun primarySubtitleUrl(entry: TvServedEntry): String? {
        if (entry.subtitleText.isNullOrBlank()) return null
        val file = if (preferAss) entry.assFileName else entry.srtFileName
        return "$baseUrl/${encodeUrlSegment(file)}"
    }

    fun videoUrl(entry: TvServedEntry): String = "$baseUrl/${encodeUrlSegment(entry.videoFileName)}"

    private fun acceptLoop() {
        while (!closed && !serverSocket.isClosed) {
            try {
                val client = serverSocket.accept()
                if (closed) {
                    client.close()
                    break
                }
                if (onlyPeer != null && onlyPeer != client.inetAddress) {
                    client.close()
                    continue
                }
                if (clients.size >= 16) {
                    runCatching {
                        client.soTimeout = 1_000
                        client.getOutputStream().write(
                            "HTTP/1.1 503 Service Unavailable\r\nRetry-After: 1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                .toByteArray(),
                        )
                    }
                    client.close()
                    continue
                }
                clients.add(client)
                try {
                    executor.execute {
                        try { handleClient(client) } finally { clients.remove(client) }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    clients.remove(client)
                    client.close()
                }
            } catch (_: IOException) {
                break
            }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 20_000
                s.tcpNoDelay = true
                val input = BufferedInputStream(s.getInputStream(), 8192)
                val output = BufferedOutputStream(s.getOutputStream(), 65536)
                val requestLine = readAsciiLine(input) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) {
                    writeSimpleResponse(output, 400, "Bad Request", "text/plain; charset=utf-8", ByteArray(0), headOnly = false)
                    return
                }
                val method = parts[0].uppercase()
                val rawPath = parts[1].substringBefore('?')
                val headers = linkedMapOf<String, String>()
                var lines = 0
                while (true) {
                    if (++lines > 64) return
                    val line = readAsciiLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                    }
                }
                if (method != "GET" && method != "HEAD") {
                    writeSimpleResponse(output, 405, "Method Not Allowed", "text/plain; charset=utf-8", ByteArray(0), headOnly = false)
                    return
                }
                val headOnly = method == "HEAD"
                val prefix = "/$token"
                if (rawPath != prefix && !rawPath.startsWith("$prefix/")) {
                    writeSimpleResponse(output, 404, "Not Found", "text/plain; charset=utf-8", ByteArray(0), headOnly)
                    return
                }
                if (entries.any { it.streamRequest != null } && onlyPeer != socket.inetAddress) {
                    writeSimpleResponse(output, 403, "Forbidden", "text/plain", ByteArray(0), headOnly)
                    return
                }
                val subPath = rawPath.removePrefix(prefix).trimStart('/')
                val decodedName = runCatching { URLDecoder.decode(subPath.replace("+", "%2B"), "UTF-8") }.getOrDefault(subPath)
                when {
                    decodedName.isEmpty() -> {
                        val html = buildDirectoryHtml().encodeToByteArray()
                        writeSimpleResponse(output, 200, "OK", "text/html; charset=utf-8", html, headOnly)
                    }
                    decodedName == "playlist.m3u" -> {
                        val m3u = buildM3uPlaylist().encodeToByteArray()
                        writeSimpleResponse(output, 200, "OK", "audio/x-mpegurl; charset=utf-8", m3u, headOnly)
                    }
                    decodedName in trackLookup && onlyPeer == socket.inetAddress -> {
                        val (entry, track) = trackLookup.getValue(decodedName)
                        val raw = if (entry.owner == ProfileRepository.activeProfileId) {
                            readLocalSubtitleText(track.url, context, track.language)
                                ?: readRemoteSubtitleText(track.url, track.headers, relayClient, track.language)
                        } else null
                        var effectiveDelay = 0
                        val bytes = raw?.let {
                            val copy = entry.timingTarget?.let { key -> timingFiles(key, entry.videoUri, track.url).find(raw) }
                            effectiveDelay = resolvePostSmartDelayMs(copy, resolveTrackDelayMs(entry, track))
                            buildSrtBytes(entry.copy(subtitleText = copy?.readText() ?: raw,
                                subtitleSourceName = copy?.name ?: track.url.substringAfterLast('/').substringBefore("?")))
                        }
                        if (bytes == null || bytes.size > MaxLocalSubtitleBytes) {
                            writeSimpleResponse(output, 404, "Not Found", "text/plain", ByteArray(0), headOnly)
                        } else writeSimpleResponse(output, 200, "OK", "application/x-subrip; charset=utf-8", bytes, headOnly,
                            extraHeaders = "X-Nuvio-Delay: $effectiveDelay\r\n")
                    }
                    decodedName in assLookup -> {
                        val entry = assLookup.getValue(decodedName)
                        val bytes = buildAssBytes(entry)
                        if (bytes == null) {
                            writeSimpleResponse(output, 404, "Not Found", "text/plain; charset=utf-8", ByteArray(0), headOnly)
                        } else {
                            writeSimpleResponse(output, 200, "OK", "text/x-ssa; charset=utf-8", bytes, headOnly)
                        }
                    }
                    decodedName in srtLookup -> {
                        val entry = srtLookup.getValue(decodedName)
                        val bytes = buildSrtBytes(entry)
                        if (bytes == null) {
                            writeSimpleResponse(output, 404, "Not Found", "text/plain; charset=utf-8", ByteArray(0), headOnly)
                        } else {
                            writeSimpleResponse(output, 200, "OK", "application/x-subrip; charset=utf-8", bytes, headOnly)
                        }
                    }
                    decodedName.startsWith("hls/") && onlyPeer == socket.inetAddress -> {
                        serveHlsProxy(decodedName.removePrefix("hls/"), headers["range"], output, headOnly)
                    }
                    decodedName in videoLookup -> {
                        val entry = videoLookup.getValue(decodedName)
                        serveVideo(entry, headers["range"], output, headOnly)
                    }
                    else -> {
                        writeSimpleResponse(output, 404, "Not Found", "text/plain; charset=utf-8", ByteArray(0), headOnly)
                    }
                }
            }.onFailure { err ->
                if (err is IllegalArgumentException) {
                    runCatching {
                        writeSimpleResponse(BufferedOutputStream(s.getOutputStream(), 4096), 400, "Bad Request", "text/plain; charset=utf-8", ByteArray(0), headOnly = false)
                    }
                }
            }
        }
    }

    private fun buildAssBytes(entry: TvServedEntry): ByteArray? {
        val raw = entry.subtitleText?.takeIf { it.isNotBlank() } ?: return null
        val style = styleProvider()
        val fontOverride = fontNameProvider(style.appearance.fontId)
        val ass = exportStyledAssFromText(
            rawSubtitleText = raw,
            sourceName = entry.subtitleSourceName ?: entry.srtFileName,
            style = style,
            title = entry.title,
            fontNameOverride = fontOverride,
        ) ?: return null
        return ass.encodeToByteArray()
    }

    private fun buildSrtBytes(entry: TvServedEntry): ByteArray? {
        val raw = entry.subtitleText?.takeIf { it.isNotBlank() } ?: return null
        val ext = (entry.subtitleSourceName ?: "").substringAfterLast('.', missingDelimiterValue = "srt").lowercase()
        val trimmed = raw.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val looksSrt = ext == "srt" &&
            !trimmed.startsWith("WEBVTT", ignoreCase = true) &&
            !trimmed.startsWith("[Script Info]", ignoreCase = true)
        if (looksSrt) return raw.encodeToByteArray()
        val cues = PlayerSubtitleCueParser.parse(raw, entry.subtitleSourceName ?: "sub.$ext")
        if (cues.isEmpty()) return raw.encodeToByteArray()
        return cues.mapIndexed { index, cue ->
            "${index + 1}\n${srtStamp(cue.startTimeMs)} --> ${srtStamp(maxOf(cue.endTimeMs, cue.startTimeMs + 100L))}\n${cue.text}\n"
        }.joinToString("\n").encodeToByteArray()
    }

    private fun buildDirectoryHtml(): String = buildString {
        appendLine("<!DOCTYPE html><html><head><meta charset=\"utf-8\">")
        appendLine("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
        appendLine("<title>Nuvio Google TV</title>")
        appendLine("<style>body{background:#0d1117;color:#f0f6fc;font-family:sans-serif;padding:24px;max-width:860px;margin:auto}a{color:#58a6ff;text-decoration:none}li{margin:10px 0;padding:12px;background:#161b22;border-radius:10px;list-style:none}.sub{color:#8b949e;font-size:0.9em;margin-left:12px}</style>")
        appendLine("</head><body>")
        appendLine("<h2>Nuvio · Google TV</h2>")
        appendLine("<p><a href=\"playlist.m3u\">playlist.m3u</a></p>")
        appendLine("<ul>")
        for (entry in entries) {
            val encodedVideo = encodeUrlSegment(entry.videoFileName)
            append("<li><a href=\"$encodedVideo\">${escapeHtml(entry.videoFileName)}</a>")
            if (!entry.subtitleText.isNullOrBlank()) {
                val primarySub = if (preferAss) entry.assFileName else entry.srtFileName
                val encodedSub = encodeUrlSegment(primarySub)
                append(" <a class=\"sub\" href=\"$encodedSub\">${escapeHtml(primarySub)}</a>")
            }
            appendLine("</li>")
        }
        appendLine("</ul></body></html>")
    }

    private fun buildM3uPlaylist(): String = buildString {
        appendLine("#EXTM3U")
        for (entry in entries) {
            appendLine("#EXTINF:-1,${entry.title.replace(Regex("[\r\n]+"), " ")}")
            primarySubtitleUrl(entry)?.let { subUrl ->
                appendLine("#EXTVLCOPT:sub-file=$subUrl")
            }
            appendLine(videoUrl(entry))
        }
    }

    private fun serveVideo(
        entry: TvServedEntry,
        rangeHeader: String?,
        output: OutputStream,
        headOnly: Boolean,
    ) {
        if (entry.videoUri.startsWith("http://", ignoreCase = true) || entry.videoUri.startsWith("https://", ignoreCase = true)) {
            if (onlyPeer == null || entry.owner != ProfileRepository.activeProfileId) {
                writeSimpleResponse(output, 403, "Forbidden", "text/plain; charset=utf-8", ByteArray(0), headOnly)
                return
            }
            val direct = tvDirectUrl(entry.videoUri, entry.sourceHeaders)
            if (direct != null) {
                val redirect = buildString {
                    append("HTTP/1.1 307 Temporary Redirect\r\n")
                    append("Location: $direct\r\n")
                    append("Connection: close\r\n\r\n")
                }
                output.write(redirect.toByteArray(Charsets.US_ASCII))
                output.flush()
                return
            }
            relayHttpVideo(entry, rangeHeader, output, headOnly)
            return
        }
        val totalSize = resolveVideoSize(entry.videoUri)
        if (totalSize == null || totalSize <= 0L) {
            writeSimpleResponse(output, 404, "Not Found", "text/plain; charset=utf-8", ByteArray(0), headOnly)
            return
        }
        val parsedRange = parseHttpRange(rangeHeader, totalSize)
        if (rangeHeader != null && parsedRange == null) {
            val headers = buildString {
                append("HTTP/1.1 416 Range Not Satisfiable\r\n")
                append("Content-Range: bytes */$totalSize\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Connection: close\r\n\r\n")
            }
            output.write(headers.toByteArray(Charsets.US_ASCII))
            output.flush()
            return
        }
        val start = parsedRange?.first ?: 0L
        val end = parsedRange?.second ?: (totalSize - 1L)
        val length = end - start + 1L
        val mime = guessVideoMime(entry.videoFileName)
        val header = buildString {
            if (parsedRange != null) {
                append("HTTP/1.1 206 Partial Content\r\n")
                append("Content-Range: bytes $start-$end/$totalSize\r\n")
            } else {
                append("HTTP/1.1 200 OK\r\n")
            }
            append("Accept-Ranges: bytes\r\n")
            append("Content-Type: $mime\r\n")
            append("Content-Length: $length\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.US_ASCII))
        if (headOnly) {
            output.flush()
            return
        }
        streamVideoRange(entry.videoUri, start, length, output)
        output.flush()
    }

    private fun serveHlsProxy(
        rest: String,
        rangeHeader: String?,
        output: OutputStream,
        headOnly: Boolean,
    ) {
        val slash = rest.indexOf('/')
        val entryIndex = if (slash > 0) rest.substring(0, slash).toIntOrNull() else null
        val encodedTarget = if (slash > 0) rest.substring(slash + 1) else ""
        val entry = entryIndex?.let { entries.getOrNull(it) }
        if (entry == null || onlyPeer == null || entry.owner != ProfileRepository.activeProfileId) {
            writeSimpleResponse(output, 403, "Forbidden", "text/plain; charset=utf-8", ByteArray(0), headOnly)
            return
        }
        val targetUrl = decodeHlsTarget(encodedTarget)
        val parsed = targetUrl?.toHttpUrlOrNull()
        if (targetUrl == null || parsed == null || (parsed.scheme != "http" && parsed.scheme != "https")) {
            writeSimpleResponse(output, 400, "Bad Request", "text/plain; charset=utf-8", ByteArray(0), headOnly)
            return
        }
        val entryHost = entry.videoUri.toHttpUrlOrNull()?.host
        if (PlayerPlaybackNetworking.isLocalNetworkHost(parsed.host) &&
            !parsed.host.equals(entryHost, ignoreCase = true)
        ) {
            writeSimpleResponse(output, 403, "Forbidden", "text/plain; charset=utf-8", ByteArray(0), headOnly)
            return
        }
        relayHttpUrl(entry, entryIndex, targetUrl, rangeHeader, output, headOnly)
    }

    private fun relayHttpVideo(
        entry: TvServedEntry,
        rangeHeader: String?,
        output: OutputStream,
        headOnly: Boolean,
    ) {
        val entryIndex = entries.indexOf(entry)
        relayHttpUrl(entry, entryIndex, entry.videoUri, rangeHeader, output, headOnly)
    }

    private fun relayHttpUrl(
        entry: TvServedEntry,
        entryIndex: Int,
        targetUrl: String,
        rangeHeader: String?,
        output: OutputStream,
        headOnly: Boolean,
    ) {
        val targetHttp = targetUrl.toHttpUrlOrNull()
        val entryHttp = entry.videoUri.toHttpUrlOrNull()
        val sameOrigin = targetHttp != null && entryHttp != null &&
            targetHttp.scheme == entryHttp.scheme &&
            targetHttp.host == entryHttp.host &&
            targetHttp.port == entryHttp.port
        val safeHeaders = sanitizePlaybackHeaders(entry.sourceHeaders)
        val reqBuilder = okhttp3.Request.Builder().url(targetUrl)
        if (headOnly) reqBuilder.head() else reqBuilder.get()
        var hasUa = false
        safeHeaders.forEach { (k, v) ->
            if (k.equals("Accept-Encoding", ignoreCase = true)) return@forEach
            if (k.equals("User-Agent", ignoreCase = true)) {
                hasUa = true
                reqBuilder.header(k, v)
            } else if (sameOrigin) {
                reqBuilder.header(k, v)
            }
        }
        if (!hasUa) reqBuilder.header("User-Agent", PlayerPlaybackNetworking.DEFAULT_USER_AGENT)
        val isManifestPath = targetHttp?.encodedPath?.endsWith(".m3u8", ignoreCase = true) == true
        if (!headOnly && !isManifestPath && !rangeHeader.isNullOrBlank()) reqBuilder.header("Range", rangeHeader)
        var started = false
        runCatching {
            relayClient.tvRequest(reqBuilder.build()).use { resp ->
                val code = resp.code
                if (!resp.isSuccessful) {
                    started = true
                    val errExtra = if (code == 416) {
                        resp.header("Content-Range")?.takeIf { it.isNotBlank() }?.let { "Content-Range: $it\r\n" }.orEmpty()
                    } else ""
                    writeSimpleResponse(output, code, "Upstream error", "text/plain", ByteArray(0), headOnly, extraHeaders = errExtra)
                    return
                }
                val msg = resp.message.ifBlank { if (code == 206) "Partial Content" else "OK" }
                val cType = resp.header("Content-Type") ?: guessVideoMime(entry.videoFileName)
                val isHlsManifest = cType.contains("mpegurl", ignoreCase = true) ||
                    resp.request.url.encodedPath.endsWith(".m3u8", ignoreCase = true)
                if (isHlsManifest && entryIndex >= 0 && !headOnly) {
                    val body = resp.body
                    val source = body?.source()
                    if (source != null && !source.request(MaxHlsManifestBytes.toLong() + 1L)) {
                        val rawManifest = source.readUtf8()
                        val rewritten = rewriteHlsManifest(rawManifest, resp.request.url, entryIndex)
                        val bytes = rewritten.encodeToByteArray()
                        started = true
                        writeSimpleResponse(output, 200, "OK", "application/vnd.apple.mpegurl; charset=utf-8", bytes, headOnly = false)
                        return
                    }
                }
                val cLen = resp.header("Content-Length")
                val cRange = resp.header("Content-Range")
                val header = buildString {
                    append("HTTP/1.1 $code $msg\r\n")
                    append("Content-Type: $cType\r\n")
                    if (!cLen.isNullOrBlank()) append("Content-Length: $cLen\r\n")
                    if (!cRange.isNullOrBlank()) append("Content-Range: $cRange\r\n")
                    if (code == 206 || resp.header("Accept-Ranges").equals("bytes", true)) append("Accept-Ranges: bytes\r\n")
                    append("Connection: close\r\n\r\n")
                }
                started = true
                output.write(header.toByteArray(Charsets.US_ASCII))
                if (!headOnly) {
                    val stream = resp.body?.byteStream()
                    if (stream != null) {
                        val buf = ByteArray(64 * 1024)
                        while (!closed) {
                            val read = stream.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                        }
                    }
                }
                output.flush()
            }
        }.onFailure {
            // A second HTTP status in the middle of a Remux would corrupt the media bytes.
            if (!started) runCatching { writeSimpleResponse(output, 502, "Bad Gateway", "text/plain; charset=utf-8", ByteArray(0), headOnly) }
        }
    }

    private fun rewriteHlsManifest(manifest: String, manifestUrl: okhttp3.HttpUrl, entryIndex: Int): String {
        fun proxyUrl(rawRef: String): String {
            val resolved = manifestUrl.resolve(rawRef.trim()) ?: return rawRef
            if (resolved.scheme != "http" && resolved.scheme != "https") return rawRef
            return "$baseUrl/hls/$entryIndex/${encodeHlsTarget(resolved.toString())}"
        }
        val uriAttrRegex = Regex("URI=\"([^\"]+)\"")
        return manifest.lineSequence().joinToString("\n") { rawLine ->
            val line = rawLine.trimEnd('\r')
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#") -> uriAttrRegex.replace(line) { m ->
                    "URI=\"${proxyUrl(m.groupValues[1])}\""
                }
                else -> proxyUrl(trimmed)
            }
        }
    }

    private fun resolveVideoSize(videoUri: String): Long? {
        if (videoUri.startsWith("file:", ignoreCase = true)) {
            val file = runCatching { File(URI(videoUri)) }.getOrNull() ?: return null
            return file.takeIf { it.isFile }?.length()
        }
        val appContext = context ?: return null
        if (videoUri.startsWith("content:", ignoreCase = true)) {
            val stat = runCatching {
                appContext.contentResolver.openFileDescriptor(Uri.parse(videoUri), "r")?.use { it.statSize }
            }.getOrNull()?.takeIf { it > 0L }
            if (stat != null) return stat
            return DownloadDocuments.size(appContext, videoUri)
        }
        return null
    }

    private fun streamVideoRange(videoUri: String, start: Long, length: Long, output: OutputStream) {
        if (videoUri.startsWith("file:", ignoreCase = true)) {
            val file = File(URI(videoUri))
            FileInputStream(file).channel.use { channel ->
                copyChannelRange(channel, start, length, output)
            }
            return
        }
        val appContext = context ?: return
        if (videoUri.startsWith("content:", ignoreCase = true)) {
            val pfd = appContext.contentResolver.openFileDescriptor(Uri.parse(videoUri), "r")
            if (pfd != null) {
                pfd.use { descriptor ->
                    FileInputStream(descriptor.fileDescriptor).use { fis ->
                        val channel = fis.channel
                        val positioned = runCatching { channel.position(start); true }.getOrDefault(false)
                        if (positioned) {
                            copyChannelRange(channel, start, length, output, alreadyPositioned = true)
                            return
                        }
                    }
                }
            }
            appContext.contentResolver.openInputStream(Uri.parse(videoUri))?.use { stream ->
                skipExact(stream, start)
                copyStreamCount(stream, length, output)
            }
        }
    }

    private fun copyChannelRange(
        channel: java.nio.channels.FileChannel,
        start: Long,
        length: Long,
        output: OutputStream,
        alreadyPositioned: Boolean = false,
    ) {
        if (!alreadyPositioned) channel.position(start)
        val buffer = ByteArray(131_072)
        val byteBuffer = ByteBuffer.wrap(buffer)
        var remaining = length
        while (remaining > 0L && !closed) {
            byteBuffer.clear()
            byteBuffer.limit(minOf(buffer.size.toLong(), remaining).toInt())
            val read = channel.read(byteBuffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun skipExact(stream: InputStream, bytesToSkip: Long) {
        var left = bytesToSkip
        val scratch = ByteArray(16_384)
        while (left > 0L && !closed) {
            val skipped = stream.skip(left)
            if (skipped > 0L) {
                left -= skipped
            } else {
                val read = stream.read(scratch, 0, minOf(scratch.size.toLong(), left).toInt())
                if (read < 0) break
                left -= read
            }
        }
    }

    private fun copyStreamCount(stream: InputStream, length: Long, output: OutputStream) {
        val buffer = ByteArray(65_536)
        var remaining = length
        while (remaining > 0L && !closed) {
            val read = stream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read <= 0) break
            output.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun resolveTrackDelayMs(entry: TvServedEntry, track: TvLocalTrack): Int {
        val target = entry.timingTarget ?: return 0
        val scoped = PlayerTrackPreferenceStorage.loadSubtitleDelayMs(tvTrackDelayKey(target, track.url))
        if (scoped != null) return scoped.coerceIn(-60000, 60000)
        if (entry.sources.getOrNull(entry.tracks.selected)?.url != track.url) return 0
        val stored = PlayerTrackPreferenceStorage.loadSubtitleDelayMs(target.preferenceKey)
            ?: PlayerTrackPreferenceStorage.loadDeviceSubtitle(target.videoId)
                ?.takeIf { target.ownsLegacyPreference(it) }
                ?.let { PlayerTrackPreferenceStorage.loadSubtitleDelayMs(target.videoId) }
            ?: 0
        return stored.coerceIn(-60000, 60000)
    }

    private fun writeSimpleResponse(
        output: OutputStream,
        status: Int,
        reason: String,
        contentType: String,
        body: ByteArray,
        headOnly: Boolean,
        extraHeaders: String = "",
    ) {
        val header = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Accept-Ranges: none\r\n")
            if (extraHeaders.isNotEmpty()) append(extraHeaders)
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.US_ASCII))
        if (!headOnly && body.isNotEmpty()) output.write(body)
        output.flush()
    }

    override fun close() {
        closed = true
        if (relayHolder.isInitialized()) {
            relayClient.dispatcher.cancelAll()
            runCatching { relayClient.connectionPool.evictAll() }
            runCatching { relayClient.dispatcher.executorService.shutdown() }
        }
        runCatching { serverSocket.close() }
        clients.forEach { runCatching { it.close() } }
        runCatching { executor.shutdownNow() }
    }
}

internal fun parseHttpRange(header: String?, totalSize: Long): Pair<Long, Long>? {
    if (header == null || totalSize <= 0L) return null
    val spec = header.trim()
    if (!spec.startsWith("bytes=", ignoreCase = true)) return null
    val rangePart = spec.substring(6).substringBefore(',').trim()
    val dash = rangePart.indexOf('-')
    if (dash < 0) return null
    val startText = rangePart.substring(0, dash).trim()
    val endText = rangePart.substring(dash + 1).trim()
    return if (startText.isEmpty()) {
        val suffix = endText.toLongOrNull() ?: return null
        if (suffix <= 0L) return null
        val start = (totalSize - suffix).coerceAtLeast(0L)
        start to (totalSize - 1L)
    } else {
        val start = startText.toLongOrNull() ?: return null
        if (start < 0L || start >= totalSize) return null
        val end = if (endText.isEmpty()) totalSize - 1L else (endText.toLongOrNull() ?: return null).coerceAtMost(totalSize - 1L)
        if (end < start) return null
        start to end
    }
}

internal suspend fun prepareTvServedEntries(context: Context, items: List<DownloadItem>): List<TvServedEntry> {
    DeviceSubtitleStorage.initialize(context.applicationContext)
    val personalStore = PersonalSubtitleStorage.requireStore()
    val profileId = ProfileRepository.activeProfileId
    val usedStems = mutableSetOf<String>()
    return items.filter { it.isPlayable }.map { item ->
        val rawUri = requireNotNull(item.localFileUri)
        val rawVideoName = when {
            rawUri.startsWith("content:", ignoreCase = true) ->
                DownloadDocuments.displayName(context, rawUri) ?: DocumentDownloads.displayName(item)
            rawUri.startsWith("file:", ignoreCase = true) ->
                runCatching { File(URI(rawUri)).name }.getOrNull() ?: DocumentDownloads.displayName(item)
            else -> DocumentDownloads.displayName(item)
        }
        val ext = rawVideoName.substringAfterLast('.', missingDelimiterValue = "mkv")
            .lowercase().takeIf { it.isNotBlank() && it.length <= 6 } ?: "mkv"
        var stem = sanitizeServerFileStem(rawVideoName.substringBeforeLast('.', missingDelimiterValue = rawVideoName))
        if (!usedStems.add(stem)) {
            var n = 2
            while (!usedStems.add("$stem ($n)")) n++
            stem = "$stem ($n)"
        }
        val target = LocalSubtitleTarget(profileId, item.parentMetaId, item.videoId)
        check(ProfileRepository.activeProfileId == profileId)
        val saved = PlayerTrackPreferenceStorage.load(item.parentMetaId)
        val preferred = target.devicePreference()?.addonSubtitleUrl
        val key = if (item.isEpisode) PersonalSubtitleKey(profileId, item.parentMetaId,
            requireNotNull(item.seasonNumber), requireNotNull(item.episodeNumber)) else null
        val personal = key?.let { personalStore.load(it) }
        val personalUrl = personal?.url?.takeIf { key != null && !PersonalSubtitleStorage.isSuppressed(key) }
        val devices = DeviceSubtitleStorage.requireStore().copies(target)
        val locals = DownloadSubtitles.localSubtitles(rawUri)
        val settings = PlayerSettingsRepository.uiState.value
        val languages = resolvePreferredSubtitleLanguageTargets(settings.preferredSubtitleLanguage,
            settings.secondaryPreferredSubtitleLanguage, DeviceLanguagePreferences.preferredLanguageCodes())
        val sources = buildList {
            devices.forEach { add(TvLocalTrack(it.url, it.fileName)) }
            if (personal != null) add(TvLocalTrack(personal.url, personal.fileName))
            locals.forEach { add(TvLocalTrack(it.url, it.name ?: it.url.substringAfterLast('/'), it.language)) }
        }.distinctBy { it.url }
        val explicit = sources.firstOrNull { it.url == preferred } ?: sources.firstOrNull { it.url == personalUrl }
        val internal = explicit == null && saved?.subtitleType == PersistedSubtitleSelectionType.INTERNAL
        val off = explicit == null && saved?.subtitleType == PersistedSubtitleSelectionType.DISABLED
        val downloaded = sources.filter { track -> locals.any { it.url == track.url } }
        val best = explicit ?: downloaded.firstOrNull { it.url == saved?.addonSubtitleUrl }
            ?: downloaded.firstOrNull { it.name == saved?.subtitleName }
            ?: (listOfNotNull(saved?.subtitleLanguage) + languages + listOf("ar", "en")).firstNotNullOfOrNull { lang ->
                downloaded.firstOrNull { languageMatchesPreference(it.language, lang) }
            } ?: downloaded.firstOrNull() ?: sources.firstOrNull { it.url != personal?.url }
        val ordered = sources.sortedByDescending { it == best }.take(TvSubtitleLimit)
        val selected = if (internal || off || best == null) -1 else 0
        val legacy = PlayerTrackPreferenceStorage.loadDeviceSubtitle(target.videoId)
        val delay = if (best != null && selected >= 0) {
            PlayerTrackPreferenceStorage.loadSubtitleDelayMs(tvTrackDelayKey(target, best.url))
                ?: PlayerTrackPreferenceStorage.loadSubtitleDelayMs(target.preferenceKey)
                ?: if (legacy == null || target.ownsLegacyPreference(legacy)) PlayerTrackPreferenceStorage.loadSubtitleDelayMs(target.videoId) else null
        } else null
        val subSourceName = best?.name
        val subText = best?.let { readLocalSubtitleText(it.url, context, it.language) }
        val effectiveDelay = if (delay != null && delay != 0 && best != null && selected >= 0) {
            val cache = timingFiles(target, rawUri, best.url)
            val copy = if (cache.hasCopy()) subText?.let(cache::find) else null
            resolvePostSmartDelayMs(copy, delay)
        } else 0
        val tracks = TvSubtitles(ordered.mapIndexed { n, t ->
            ("${n+1} · " + listOf(t.language, t.name.substringAfterLast('/')).filter { it.isNotBlank() }.joinToString(" · "))
                .filterNot { it.isISOControl() }.take(96)
        }, selected, effectiveDelay.coerceIn(-60000, 60000),
            if (internal) saved?.subtitleLanguage.orEmpty().take(32) else "",
            if (internal) saved?.subtitleName.orEmpty().take(96) else "")
        check(ProfileRepository.activeProfileId == profileId)
        val displayTitle = if (item.isEpisode) {
            val code = "S${item.seasonNumber.toString().padStart(2, '0')}E${item.episodeNumber.toString().padStart(2, '0')}"
            listOfNotNull(item.title, code, item.episodeTitle?.takeIf { it.isNotBlank() }).joinToString(" - ")
        } else {
            item.title.ifBlank { stem }
        }
        TvServedEntry(
            id = item.id,
            title = displayTitle,
            videoUri = rawUri,
            videoFileName = "$stem.$ext",
            stem = stem,
            assFileName = "$stem.ar.ass",
            srtFileName = "$stem.ar.srt",
            subtitleText = subText,
            subtitleSourceName = subSourceName,
            sources = ordered, tracks = tracks, owner = profileId, timingTarget = target,
        )
    }
}

internal fun exportImprovedSidecarsIfDownloaded(
    context: Context,
    target: LocalSubtitleTarget,
    srtText: String,
    sourceName: String,
) {
    val item = DownloadsRepository.uiState.value.items.firstOrNull {
        it.isPlayable && it.parentMetaId == target.parentMetaId && it.videoId == target.videoId && it.targetFolderUri != null
    } ?: return
    runCatching {
        DocumentDownloads.exportSubtitleBesideVideo(context, item, ".ar.srt", srtText)
        val style = PlayerSettingsRepository.uiState.value.subtitleStyle
        val fontOverride = if (style.appearance.fontId.startsWith("custom-")) {
            SubtitleFonts.installed().firstOrNull { it.id == style.appearance.fontId }?.name
        } else null
        exportStyledAssFromText(srtText, sourceName, style, item.title, fontOverride)?.let { ass ->
            DocumentDownloads.exportSubtitleBesideVideo(context, item, ".ar.ass", ass)
        }
    }
}

internal fun readLocalSubtitleText(
    url: String,
    context: Context? = null,
    languageHint: String? = null,
    limit: Int = MaxLocalSubtitleBytes,
    checkActive: () -> Unit = {},
): String? = try {
    val stream = when {
        url.startsWith("content:", ignoreCase = true) -> context?.contentResolver?.openInputStream(Uri.parse(url))
        url.startsWith("/") -> File(url).inputStream()
        url.startsWith("file:", ignoreCase = true) -> File(URI(url)).inputStream()
        else -> null
    }
    stream?.use { input ->
        val bytes = java.io.ByteArrayOutputStream()
        val block = ByteArray(8192)
        while (true) {
            checkActive()
            val count = input.read(block, 0, minOf(block.size, limit - bytes.size() + 1))
            if (count < 0) break
            if (bytes.size() + count > limit) return@use null
            bytes.write(block, 0, count)
        }
        bytes.toByteArray().takeIf { it.isNotEmpty() }?.let {
            com.nuvio.app.features.autosync.SubtitleCharsetDetector.decode(it, languageHint = languageHint)
        }
    }
} catch (cancel: kotlinx.coroutines.CancellationException) {
    throw cancel
} catch (_: Exception) {
    null
}

internal fun findPreferredLanHost(): String? = findLocalLanIpv4Address()

private fun findLocalLanIpv4Address(): String? = runCatching {
    val candidates = mutableListOf<Pair<Int, String>>()
    val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
    while (interfaces.hasMoreElements()) {
        val nif = interfaces.nextElement()
        if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
        val name = nif.name.lowercase()
        if (name.startsWith("tun") || name.startsWith("tap") || name.startsWith("ppp") ||
            name.startsWith("wg") || name.startsWith("rmnet") || name.startsWith("ccmni") ||
            name.startsWith("veth") || name.startsWith("dummy")) continue
        val priority = when {
            name.startsWith("eth") -> 0
            name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan") -> 1
            else -> 2
        }
        val addrs = nif.inetAddresses
        while (addrs.hasMoreElements()) {
            val addr = addrs.nextElement()
            if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                addr.hostAddress?.let { candidates += priority to it }
            }
        }
    }
    candidates.minByOrNull { it.first }?.second
}.getOrNull()

private fun randomSessionToken(): String {
    val alphabet = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
    val rng = SecureRandom()
    return buildString(32) {
        repeat(32) { append(alphabet[rng.nextInt(alphabet.length)]) }
    }
}

private fun sanitizeServerFileStem(raw: String): String =
    raw.trim()
        .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim(' ', '.')
        .take(120)
        .ifBlank { "NuvioVideo" }

private fun encodeUrlSegment(segment: String): String =
    URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

private fun escapeHtml(value: String): String = buildString(value.length) {
    for (ch in value) {
        when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(ch)
        }
    }
}

private const val MaxHlsManifestBytes = 2 * 1024 * 1024

private fun encodeHlsTarget(url: String): String =
    url.encodeToByteArray().joinToString("") { "%02x".format(it.toInt() and 0xff) }

private fun decodeHlsTarget(hex: String): String? {
    if (hex.isEmpty() || hex.length > 8192 || hex.length % 2 != 0) return null
    val bytes = ByteArray(hex.length / 2)
    for (i in bytes.indices) {
        val hi = Character.digit(hex[i * 2], 16)
        val lo = Character.digit(hex[i * 2 + 1], 16)
        if (hi < 0 || lo < 0) return null
        bytes[i] = ((hi shl 4) or lo).toByte()
    }
    return bytes.decodeToString()
}

private fun guessVideoMime(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
    "mkv" -> "video/x-matroska"
    "mp4", "m4v" -> "video/mp4"
    "webm" -> "video/webm"
    "mov" -> "video/quicktime"
    "avi" -> "video/x-msvideo"
    "ts" -> "video/mp2t"
    "m3u8" -> "application/vnd.apple.mpegurl"
    "mpd" -> "application/dash+xml"
    else -> "application/octet-stream"
}

private fun srtStamp(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val h = safe / 3_600_000L
    val m = (safe / 60_000L) % 60L
    val s = (safe / 1000L) % 60L
    val rem = safe % 1000L
    return "${h.toString().padStart(2, '0')}:${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')},${rem.toString().padStart(3, '0')}"
}

private fun readAsciiLine(input: InputStream): String? {
    val out = StringBuilder(64)
    while (true) {
        val b = input.read()
        if (b < 0) return if (out.isEmpty()) null else out.toString()
        if (b == '\n'.code) break
        if (b != '\r'.code) out.append(b.toChar())
        if (out.length > 8192) throw IllegalArgumentException("Header line too long")
    }
    return out.toString()
}

internal fun resolvePostSmartDelayMs(copy: File?, storedDelay: Int): Int {
    if (copy == null) return storedDelay
    val prior = copy.savedSmartDelay()
    return if (prior != null && prior != 0 && prior == storedDelay) 0 else storedDelay
}

// Only public, header-free media may leave the tablet as a redirect.
internal fun tvDirectUrl(raw: String, headers: Map<String, String>): String? {
    if (headers.isNotEmpty() || raw.any { it.isISOControl() }) return null
    val url = raw.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null) return null
    val ext = url.encodedPath.substringAfterLast('.', "").lowercase()
    return url.toString().takeIf { ext in setOf("m3u8", "mp4", "mkv", "webm", "m4v") }
}

// Never forward source credentials to a different origin, even through a redirect chain.
internal fun okhttp3.OkHttpClient.tvRequest(initial: okhttp3.Request): okhttp3.Response {
    val http = if (followRedirects) newBuilder().followRedirects(false).build() else this
    var request = initial
    repeat(6) {
        val response = http.newCall(request).execute()
        if (!response.isRedirect) return response
        val old = request.url
        val next = response.use { it.header("Location")?.let(old::resolve) }
            ?: throw IOException("Invalid redirect")
        if ((old.isHttps && !next.isHttps) || next.username.isNotEmpty() || next.password.isNotEmpty())
            throw IOException("Unsafe redirect")
        val builder = request.newBuilder().url(next)
        if (old.scheme != next.scheme || old.host != next.host || old.port != next.port) {
            request.headers.names().filterNot { it.equals("Range", true) }.forEach { builder.removeHeader(it) }
        }
        request = builder.build()
    }
    throw IOException("Redirect limit")
}

private val sharedRemoteSubtitleClient: okhttp3.OkHttpClient by lazy {
    okhttp3.OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .build()
}

internal fun readRemoteSubtitleText(
    url: String,
    headers: Map<String, String> = emptyMap(),
    client: okhttp3.OkHttpClient? = null,
    languageHint: String? = null,
): String? = runCatching {
    if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) return null
    val http = client ?: sharedRemoteSubtitleClient
    val builder = okhttp3.Request.Builder().url(url).get()
    sanitizePlaybackHeaders(headers).forEach { (k, v) -> builder.header(k, v) }
    http.tvRequest(builder.build()).use { resp ->
        if (!resp.isSuccessful) return null
        val body = resp.body ?: return null
        if (body.contentLength() > MaxLocalSubtitleBytes) return null
        val source = body.source()
        if (source.request(MaxLocalSubtitleBytes.toLong() + 1)) return null
        val bytes = source.readByteArray()
        if (bytes.isEmpty()) return null
        com.nuvio.app.features.autosync.SubtitleCharsetDetector.decode(bytes, languageHint = languageHint)
    }
}.getOrNull()

internal suspend fun prepareTvServedEntryForStream(
    context: Context,
    request: TvCastStreamRequest,
): TvServedEntry {
    DeviceSubtitleStorage.initialize(context.applicationContext)
    val personalStore = PersonalSubtitleStorage.requireStore()
    val profileId = ProfileRepository.activeProfileId
    require(request.sourceUrl.toHttpUrlOrNull() != null)
    val rawName = request.sourceFilename?.takeIf { it.isNotBlank() }
        ?: request.sourceUrl.substringBefore('?').substringAfterLast('/').takeIf { it.contains('.') }
        ?: "stream.mkv"
    val manifest = request.sourceUrl.toHttpUrlOrNull()?.encodedPath?.endsWith(".m3u8", true) == true
    val ext = if (manifest) "m3u8" else rawName.substringAfterLast('.', "mkv").lowercase()
        .filter { it in 'a'..'z' || it in '0'..'9' }.takeIf { it.length in 2..5 } ?: "mkv"
    val stem = sanitizeServerFileStem(rawName.substringBeforeLast('.', request.title.ifBlank { "stream" }))
    val metaId = request.parentMetaId
    val vid = request.videoId
    val target = if (metaId.isNotBlank() && vid.isNotBlank()) LocalSubtitleTarget(profileId, metaId, vid) else null
    val saved = if (metaId.isNotBlank()) PlayerTrackPreferenceStorage.load(metaId) else null
    val preferred = target?.devicePreference()?.addonSubtitleUrl
    val key = if (metaId.isNotBlank() && request.seasonNumber != null && request.episodeNumber != null) {
        PersonalSubtitleKey(profileId, metaId, request.seasonNumber, request.episodeNumber)
    } else null
    val personal = key?.let { personalStore.load(it) }
    val personalUrl = personal?.url?.takeIf { key != null && !PersonalSubtitleStorage.isSuppressed(key) }
    val devices = target?.let { DeviceSubtitleStorage.requireStore().copies(it) }.orEmpty()
    val settings = PlayerSettingsRepository.uiState.value
    val languages = resolvePreferredSubtitleLanguageTargets(
        settings.preferredSubtitleLanguage,
        settings.secondaryPreferredSubtitleLanguage,
        DeviceLanguagePreferences.preferredLanguageCodes(),
    )
    val sources = buildList {
        devices.forEach { add(TvLocalTrack(it.url, it.fileName)) }
        if (personal != null) add(TvLocalTrack(personal.url, personal.fileName))
        request.externalSubtitles.filter { it.url.toHttpUrlOrNull() != null }.forEach {
            val label = it.name?.takeIf { n -> n.isNotBlank() } ?: it.language.ifBlank { "Subtitle" }
            add(TvLocalTrack(it.url, label, it.language, it.headers.orEmpty()))
        }
    }.distinctBy { it.url }
    val explicit = sources.firstOrNull { it.url == preferred } ?: sources.firstOrNull { it.url == personalUrl }
    val internal = explicit == null && saved?.subtitleType == PersistedSubtitleSelectionType.INTERNAL
    val off = explicit == null && saved?.subtitleType == PersistedSubtitleSelectionType.DISABLED
    val best = explicit
        ?: sources.firstOrNull { it.url == saved?.addonSubtitleUrl }
        ?: (listOfNotNull(saved?.subtitleLanguage) + languages + listOf("ar", "en")).firstNotNullOfOrNull { lang ->
            sources.firstOrNull { languageMatchesPreference(it.language, lang) }
        } ?: sources.firstOrNull()
    val ordered = sources.sortedByDescending { it == best }.take(TvSubtitleLimit)
    val selected = if (internal || off || best == null) -1 else 0
    val delay = if (target != null && best != null && selected >= 0) {
        PlayerTrackPreferenceStorage.loadSubtitleDelayMs(tvTrackDelayKey(target, best.url))
            ?: PlayerTrackPreferenceStorage.loadSubtitleDelayMs(target.preferenceKey)
    } else null
    val rawBestText = best?.let { readLocalSubtitleText(it.url, context, it.language) ?: readRemoteSubtitleText(it.url, it.headers, languageHint = it.language) }
    val effectiveDelay = if (target != null && delay != null && delay != 0 && best != null && selected >= 0) {
        val cache = timingFiles(target, request.sourceUrl, best.url)
        val copy = if (cache.hasCopy()) rawBestText?.let(cache::find) else null
        resolvePostSmartDelayMs(copy, delay)
    } else 0
    val tracks = TvSubtitles(
        ordered.mapIndexed { n, t ->
            ("${n + 1} · " + listOf(t.language, t.name.substringAfterLast('/')).filter { it.isNotBlank() }.joinToString(" · "))
                .filterNot { it.isISOControl() }.take(96)
        },
        selected,
        effectiveDelay.coerceIn(-60000, 60000),
        if (internal) saved?.subtitleLanguage.orEmpty().take(32) else "",
        if (internal) saved?.subtitleName.orEmpty().take(96) else "",
    )
    val displayTitle = if (request.seasonNumber != null && request.episodeNumber != null) {
        val code = "S${request.seasonNumber.toString().padStart(2, '0')}E${request.episodeNumber.toString().padStart(2, '0')}"
        listOfNotNull(request.title, code, request.episodeTitle?.takeIf { it.isNotBlank() }).joinToString(" - ")
    } else request.title.ifBlank { stem }
    return TvServedEntry(
        id = vid.ifBlank { "stream-0" },
        title = displayTitle,
        videoUri = request.sourceUrl,
        videoFileName = "$stem.$ext",
        stem = stem,
        assFileName = "$stem.ar.ass",
        srtFileName = "$stem.ar.srt",
        subtitleText = rawBestText,
        subtitleSourceName = best?.name,
        sources = ordered,
        tracks = tracks,
        owner = profileId,
        timingTarget = target,
        sourceHeaders = request.sourceHeaders,
        resumeMs = request.initialPositionMs.coerceIn(0L, 604800000L),
        streamRequest = request,
    )
}
