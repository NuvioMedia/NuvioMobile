package com.nuvio.app.features.player

import android.os.SystemClock
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.Protocol
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy

/** Only hostnames belong in the trace, never IP literals, paths or user information. */
internal fun String?.reportHost(): String? =
    this?.takeIf { name -> name.any(Char::isLetter) && name.all { it.isLetterOrDigit() || it in ".-_" } }
        ?.take(160)

/** Local to one opted-in playback. Includes in-progress calls so a stalled open is visible. */
internal class PlaybackConnectionEvents : EventListener.Factory {
    private val recent = ArrayDeque<Trace>()
    private var sequence = 0L
    private var resolvedHost: String? = null

    override fun create(call: Call): EventListener = Trace()

    @Synchronized
    fun rawLines(): List<String> = buildList {
        resolvedHost?.let { add("resolved_serving_host host=$it") }
        val now = SystemClock.elapsedRealtime()
        recent.forEach { add(it.line(now)) }
    }

    // OkHttp can invoke cancellation and connection callbacks from different threads.
    // Store only timings and scalar diagnostics. Do not retain a Call, Request or Response.
    private inner class Trace : EventListener() {
        private var id = 0L
        private var host = "unknown"
        private var protocol = "unknown"
        private var phase = "start"
        private var outcome = "pending"
        private var code = -1
        private var opens = 0
        private var inflight = 0
        private var hostInflight = 0
        private var bytes = -1L
        private var start = -1L
        private var dns = -1L
        private var dnsEnd = -1L
        private var connect = -1L
        private var connectEnd = -1L
        private var tls = -1L
        private var tlsEnd = -1L
        private var acquired = -1L
        private var headers = -1L
        private var body = -1L
        private var bodyEnd = -1L
        private var end = -1L

        private inline fun update(block: (Long) -> Unit) {
            synchronized(this@PlaybackConnectionEvents) {
                if (end < 0L) block(SystemClock.elapsedRealtime())
            }
        }

        override fun callStart(call: Call) = update {
            id = ++sequence
            start = it
            host = call.request().url.host.reportHost() ?: "unknown"
            inflight = recent.count { other -> other.end < 0L }
            hostInflight = recent.count { other -> other.end < 0L && other.host == host }
            if (recent.size == 50) {
                // Prefer evicting a completed request over a long-running stream.
                recent.removeAt(recent.indexOfFirst { other -> other.end >= 0L }.coerceAtLeast(0))
            }
            recent.addLast(this)
        }

        override fun dnsStart(call: Call, domainName: String) = update {
            phase = "dns"
            dns = it
            dnsEnd = -1L
        }

        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) = update {
            dnsEnd = it
        }

        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) = update {
            phase = "connect"
            opens++
            connect = it
            connectEnd = -1L
        }

        override fun secureConnectStart(call: Call) = update {
            phase = "tls"
            tls = it
            tlsEnd = -1L
        }

        override fun secureConnectEnd(call: Call, handshake: Handshake?) = update { tlsEnd = it }

        override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) =
            update { connectEnd = it }

        override fun connectFailed(
            call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?, ioe: IOException,
        ) = update {
            phase = "connectFailed"
            connectEnd = it
        }

        override fun connectionAcquired(call: Call, connection: Connection) = update {
            protocol = connection.protocol().toString()
            acquired = it
            phase = "headers"
        }

        override fun responseHeadersEnd(call: Call, response: Response) = update {
            headers = it
            code = response.code
            phase = "response"
            if (!response.isRedirect) resolvedHost = response.request.url.host.reportHost()
        }

        override fun responseBodyStart(call: Call) = update {
            phase = "read"
            body = it
            bodyEnd = -1L
            bytes = -1L
        }

        override fun responseBodyEnd(call: Call, byteCount: Long) = update {
            bodyEnd = it
            bytes = byteCount
        }

        override fun callEnd(call: Call) = finish("ok")
        override fun callFailed(call: Call, ioe: IOException) = finish("failed")
        override fun canceled(call: Call) = finish("canceled")

        private fun finish(result: String) = update {
            outcome = result
            end = it
        }

        fun line(now: Long): String {
            val until = if (end < 0) now else end
            fun ms(from: Long, to: Long) = if (from < 0 || to < from) -1L else to - from
            fun duration(from: Long, to: Long) = ms(from, if (to < 0) until else to)
            return "NET_CONN id=$id outcome=$outcome pooled=${opens == 0 && acquired >= 0} opens=$opens " +
                "dns=${duration(dns, dnsEnd)}ms connect=${duration(connect, connectEnd)}ms tls=${duration(tls, tlsEnd)}ms " +
                "headers=${ms(start, headers)}ms total=${ms(start, until)}ms " +
                "preDns=${ms(start, dns)}ms route=${ms(dnsEnd, connect)}ms " +
                "ttfb=${ms(connectEnd, headers)}ms acqToHdr=${ms(acquired, headers)}ms " +
                "inflight=$inflight hostInflight=$hostInflight code=$code proto=$protocol host=$host " +
                "phase=$phase read=${duration(body, bodyEnd)}ms bytes=$bytes"
        }
    }
}
