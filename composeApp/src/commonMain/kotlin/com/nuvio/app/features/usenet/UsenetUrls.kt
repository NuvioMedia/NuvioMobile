package com.nuvio.app.features.usenet

import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.Url

/**
 * [value] as an http or https URL with a valid host and port, as indexer endpoints and NZB links
 * must be; null otherwise. Stricter than Ktor's parser, which reads almost any text as a URL.
 */
internal fun httpUrlOrNull(value: String): Url? {
    val text = httpLinkOrNull(value) ?: return null
    val url = runCatching { Url(text) }.getOrNull() ?: return null
    if (url.protocol != URLProtocol.HTTP && url.protocol != URLProtocol.HTTPS) return null
    if (!isValidHost(url.host) || url.port !in 1..65535) return null
    return url
}

/**
 * [value] as an http or https URL with a valid host and port, written as [canonicalUrl] writes it;
 * null otherwise. Text, so a link keeps its parameters' order and escapes as the indexer wrote them.
 */
internal fun httpLinkOrNull(value: String): String? {
    val text = canonicalUrl(value.trim()) ?: return null
    // Credentials are accepted here and rejected where an endpoint is validated.
    val hostAndPort = HTTP_AUTHORITY.find(text)?.groupValues?.get(1)?.substringAfterLast('@') ?: return null
    val host = if (hostAndPort.startsWith('[')) hostAndPort.substringBefore(']') + "]" else hostAndPort.substringBefore(':')
    val port = hostAndPort.removePrefix(host).removePrefix(":")
    if (!isValidHost(host) || port.isNotEmpty() && port.toIntOrNull() !in 1..65535) return null
    return text
}

/** A host name, an IPv4 address or an IPv6 address, bracketed or not. */
internal fun isValidHost(host: String): Boolean {
    val bare = host.removeSurrounding("[", "]")
    if (bare.isEmpty() || bare.length > 253) return false
    if (bare.contains(':')) return IPV6.matches(bare)
    // A fully qualified name may end with a dot, as java.net.URI and OkHttp accept.
    return bare.removeSuffix(".").split('.').all { label -> label.isNotEmpty() && label.length <= 63 && HOST_LABEL.matches(label) }
}

private val HTTP_AUTHORITY = Regex("^(?i)https?://([^/?#\\s]+)")
private val HOST_LABEL = Regex("[\\p{L}\\p{N}_-]+")
private val IPV6 = Regex("[0-9A-Fa-f:.]+(%[\\w.]+)?")

internal fun Url.queryParameter(name: String): String? = parameters[name]

internal fun URLBuilder.setQueryParameter(name: String, value: String): URLBuilder = apply { parameters[name] = value }

/**
 * [reference] resolved against this URL as RFC 3986 does, as a link on a page is: an absolute URL
 * stands alone, a path replaces this one's last segment, and a reference without a query has none.
 * Written as [httpLinkOrNull] writes it; null when the result is no valid http(s) URL.
 */
internal fun Url.resolveLink(reference: String): String? {
    val ref = reference.trim()
    if (SCHEME.containsMatchIn(ref)) return httpLinkOrNull(ref)
    val origin = buildString {
        append(protocol.name).append("://").append(if (host.contains(':') && !host.startsWith("[")) "[$host]" else host)
        if (specifiedPort != 0 && specifiedPort != protocol.defaultPort) append(':').append(specifiedPort)
    }
    val path = encodedPath.ifEmpty { "/" }
    val resolved = when {
        ref.startsWith("//") -> "${protocol.name}:$ref"
        ref.startsWith("/") -> origin + removeDotSegments(ref)
        ref.isEmpty() || ref.startsWith("#") -> origin + path + (encodedQuery.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: "") + ref
        ref.startsWith("?") -> origin + path + ref
        else -> origin + removeDotSegments(path.substringBeforeLast('/') + "/" + ref)
    }
    return httpLinkOrNull(resolved)
}

/**
 * [value] as OkHttp writes a URL it reads, as Android wrote indexer endpoints and NZB links before
 * this code was common; release outcomes are stored under those links. The scheme and host are
 * lowercase, a default port and dot segments are dropped, an empty path is "/", and what a request
 * line cannot carry is percent-encoded: controls, non-ASCII, space, " < > and, in the path, ^ ` { } |
 * and in the query '. Escapes stay as written. Null for a value that is no scheme://authority URL.
 */
internal fun canonicalUrl(value: String): String? {
    val parts = URL_PARTS.matchEntire(value) ?: return null
    val scheme = parts.groupValues[1].lowercase()
    val path = removeDotSegments(parts.groupValues[3].replace('\\', '/').ifEmpty { "/" })
        .split('/').joinToString("/") { encodeUrlPart(it, PATH_ENCODED) }
    val query = parts.groups[4]?.let { "?" + encodeUrlPart(it.value, QUERY_ENCODED) }.orEmpty()
    val fragment = parts.groups[5]?.let { "#" + encodeUrlPart(it.value, "", unicode = true) }.orEmpty()
    return "$scheme://${canonicalAuthority(parts.groupValues[2], scheme)}$path$query$fragment"
}

private fun canonicalAuthority(authority: String, scheme: String): String {
    val at = authority.lastIndexOf('@')
    val hostAndPort = authority.substring(at + 1)
    val portColon = if (hostAndPort.startsWith('[')) {
        hostAndPort.indexOf("]:").let { if (it < 0) -1 else it + 1 }
    } else {
        hostAndPort.lastIndexOf(':')
    }
    val host = (if (portColon < 0) hostAndPort else hostAndPort.substring(0, portColon)).lowercase()
    val port = if (portColon < 0) "" else hostAndPort.substring(portColon + 1)
    val defaultPort = when (scheme) { "http" -> "80"; "https" -> "443"; else -> null }
    return authority.substring(0, at + 1) + host + if (port.isEmpty() || port == defaultPort) "" else ":$port"
}

/** [part] with controls, [encoded] characters and, unless [unicode], non-ASCII percent-encoded as UTF-8. */
private fun encodeUrlPart(part: String, encoded: String, unicode: Boolean = false): String {
    fun needs(char: Char) = char < ' ' || char == '\u007F' || (!unicode && char > '\u007F') || char in encoded
    if (part.none(::needs)) return part
    return buildString {
        var i = 0
        while (i < part.length) {
            val char = part[i]
            if (!needs(char)) {
                append(char)
                i++
                continue
            }
            // A character outside the BMP is a surrogate pair, encoded as one code point.
            val pair = char.isHighSurrogate() && i + 1 < part.length && part[i + 1].isLowSurrogate()
            val end = if (pair) i + 2 else i + 1
            for (byte in part.substring(i, end).encodeToByteArray()) {
                val code = byte.toInt() and 0xFF
                append('%').append(HEX[code shr 4]).append(HEX[code and 15])
            }
            i = end
        }
    }
}

private val URL_PARTS = Regex("([A-Za-z][A-Za-z0-9+.-]*)://([^/\\\\?#]*)([^?#]*)(?:\\?([^#]*))?(?:#([\\s\\S]*))?")
private const val PATH_ENCODED = " \"<>^`{}|"
private const val QUERY_ENCODED = " \"'<>"
private const val HEX = "0123456789ABCDEF"

private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

/** Applies the "." and ".." segments of [reference]'s path; its query is left as it is. */
private fun removeDotSegments(reference: String): String {
    val query = reference.indexOfAny(charArrayOf('?', '#')).let { if (it < 0) reference.length else it }
    val output = ArrayDeque<String>()
    val segments = reference.substring(0, query).split('/')
    segments.forEachIndexed { index, segment ->
        // An escaped dot (%2e) is a dot here too, as OkHttp reads it.
        when (segment.replace("%2e", ".", ignoreCase = true)) {
            "." -> if (index == segments.lastIndex) output.addLast("")
            ".." -> {
                if (output.size > 1) output.removeLast()
                if (index == segments.lastIndex) output.addLast("")
            }
            else -> output.addLast(segment)
        }
    }
    return output.joinToString("/").let { if (it.startsWith("/")) it else "/$it" } + reference.substring(query)
}
