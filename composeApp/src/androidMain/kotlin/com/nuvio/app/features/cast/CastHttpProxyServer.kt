package com.nuvio.app.features.cast

import android.util.Log
import fi.iki.elonen.NanoHTTPD
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * LAN HTTP bridge between the phone and the TV.
 *
 * The TV only ever receives a tokenized URL on the phone's Wi-Fi address. The
 * phone forwards Range requests to the real source with the headers the TV
 * cannot send, so protected streams and local P2P URLs work. If a compatibility
 * transcode was prepared, this server streams that local file instead.
 */
internal class CastHttpProxyServer(
    private val sourceUrl: String,
    private val sourceHeaders: Map<String, String>,
    private val mimeType: String,
    private val localFile: File? = null,
    private val subtitleHeaders: Map<String, Map<String, String>> = emptyMap(),
) : NanoHTTPD(0) {

    companion object {
        private const val TAG = "CastHttpProxy"
        private const val SOCKET_READ_TIMEOUT_MS = 15_000
    }

    private val token = UUID.randomUUID().toString().replace("-", "")
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun startProxy(): Boolean {
        return try {
            start(SOCKET_READ_TIMEOUT_MS, true)
            true
        } catch (error: Exception) {
            Log.e(TAG, "Unable to start local cast proxy", error)
            false
        }
    }

    fun stopProxy() {
        try {
            stop()
        } catch (error: Exception) {
            Log.w(TAG, "stop failed", error)
        }
    }

    fun videoUrl(localIp: String): String = "http://$localIp:$listeningPort/video/$token"

    fun localVideoUrl(): String = "http://127.0.0.1:$listeningPort/video/$token"

    fun subtitleUrl(localIp: String, remoteUrl: String): String =
        "http://$localIp:$listeningPort/subs/$token?url=${java.net.URLEncoder.encode(remoteUrl, "UTF-8")}"

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri ?: "/"
        if (uri == "/health") {
            return newFixedLengthResponse(Response.Status.OK, "text/plain", "ok")
        }
        if (!uri.startsWith("/video/$token") && !uri.startsWith("/subs/$token")) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "not found")
        }
        if (uri.startsWith("/subs/")) {
            return serveSubtitle(session)
        }
        return serveVideo(session)
    }

    private fun serveVideo(session: IHTTPSession): Response {
        val local = localFile
        return if (local != null && local.exists()) {
            serveLocalFile(session, local)
        } else {
            serveRemote(session)
        }
    }

    private fun serveRemote(session: IHTTPSession): Response {
        val range = session.headers["range"] ?: session.headers["Range"]
        val builder = Request.Builder().url(sourceUrl).get()
        sourceHeaders.forEach { (key, value) ->
            if (value.isNotBlank() && !key.equals("Host", ignoreCase = true)) {
                builder.header(key, value)
            }
        }
        if (!range.isNullOrBlank()) {
            builder.header("Range", range)
        }
        val request = builder.build()
        return try {
            val response = client.newCall(request).execute()
            val body = response.body
            if (body == null) {
                return newFixedLengthResponse(
                    Response.Status.INTERNAL_ERROR,
                    "text/plain",
                    "empty upstream body",
                )
            }
            val status = when (response.code) {
                206 -> Response.Status.PARTIAL_CONTENT
                200 -> Response.Status.OK
                else -> Response.Status.lookup(response.code) ?: Response.Status.OK
            }
            val contentType = response.header("Content-Type") ?: mimeType
            val contentLength = response.header("Content-Length")?.toLongOrNull()
            val length = contentLength ?: body.contentLength()
            val input = body.byteStream()
            val result = if (length >= 0 && session.method != Method.HEAD) {
                newFixedLengthResponse(status, contentType, input, length)
            } else if (session.method == Method.HEAD) {
                newFixedLengthResponse(status, contentType, ByteArray(0).inputStream(), 0)
            } else {
                newChunkedResponse(status, contentType, input)
            }
            result.addHeader("Accept-Ranges", response.header("Accept-Ranges") ?: "bytes")
            response.header("Content-Range")?.let { result.addHeader("Content-Range", it) }
            result.addHeader("Access-Control-Allow-Origin", "*")
            result.addHeader("transferMode.dlna.org", "Streaming")
            result.addHeader(
                "contentFeatures.dlna.org",
                "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01500000000000000000000000000000",
            )
            result
        } catch (error: Exception) {
            Log.e(TAG, "remote proxy failed", error)
            newFixedLengthResponse(
                Response.Status.INTERNAL_ERROR,
                "text/plain",
                "proxy error",
            )
        }
    }

    private fun serveLocalFile(session: IHTTPSession, file: File): Response {
        val totalLength = file.length()
        val range = parseRange(session.headers["range"] ?: session.headers["Range"], totalLength)
        val start = range?.first ?: 0L
        val end = range?.second ?: (totalLength - 1)
        val length = (end - start + 1).coerceAtLeast(0L)
        val input = FileInputStream(file).apply { skip(start) }
        val status = if (range != null) Response.Status.PARTIAL_CONTENT else Response.Status.OK
        val response = if (session.method == Method.HEAD) {
            newFixedLengthResponse(status, mimeType, ByteArray(0).inputStream(), 0)
        } else {
            newFixedLengthResponse(status, mimeType, input, length)
        }
        response.addHeader("Accept-Ranges", "bytes")
        if (range != null) {
            response.addHeader("Content-Range", "bytes $start-$end/$totalLength")
        }
        response.addHeader("Access-Control-Allow-Origin", "*")
        response.addHeader("transferMode.dlna.org", "Streaming")
        response.addHeader(
            "contentFeatures.dlna.org",
            "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01500000000000000000000000000000",
        )
        return response
    }

    private fun serveSubtitle(session: IHTTPSession): Response {
        val encoded = session.parms["url"] ?: return newFixedLengthResponse(
            Response.Status.BAD_REQUEST,
            "text/plain",
            "missing url",
        )
        val url = try {
            URLDecoder.decode(encoded, "UTF-8")
        } catch (_: Exception) {
            encoded
        }
        val builder = Request.Builder().url(url).get()
        subtitleHeaders[url]?.forEach { (key, value) ->
            if (value.isNotBlank()) builder.header(key, value)
        }
        return try {
            val response = client.newCall(builder.build()).execute()
            val body = response.body ?: return newFixedLengthResponse(
                Response.Status.NOT_FOUND,
                "text/plain",
                "no subtitle body",
            )
            val contentType = response.header("Content-Type") ?: "text/vtt"
            val length = body.contentLength()
            if (length >= 0) {
                newFixedLengthResponse(
                    Response.Status.OK,
                    contentType,
                    body.byteStream(),
                    length,
                )
            } else {
                newChunkedResponse(Response.Status.OK, contentType, body.byteStream())
            }
        } catch (error: Exception) {
            Log.e(TAG, "subtitle proxy failed", error)
            newFixedLengthResponse(
                Response.Status.INTERNAL_ERROR,
                "text/plain",
                "subtitle proxy error",
            )
        }
    }

    private fun parseRange(header: String?, total: Long): Pair<Long, Long>? {
        if (header.isNullOrBlank() || total <= 0) return null
        val value = header.trim()
        if (!value.startsWith("bytes=", ignoreCase = true)) return null
        val spec = value.substringAfter("=").substringBefore(",").trim()
        val parts = spec.split("-", limit = 2)
        if (parts.size != 2) return null
        val start = parts[0].toLongOrNull() ?: 0L
        val end = parts[1].toLongOrNull() ?: (total - 1)
        if (start >= total) return null
        return start.coerceAtLeast(0L) to end.coerceAtMost(total - 1)
    }
}
