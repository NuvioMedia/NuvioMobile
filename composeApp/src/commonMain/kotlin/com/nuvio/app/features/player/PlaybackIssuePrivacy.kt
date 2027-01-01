package com.nuvio.app.features.player

import com.nuvio.app.features.profiles.ProfilePinCrypto
import io.ktor.http.Url
import io.ktor.http.encodedPath

private val reportUrl = Regex("""(?:[a-z][a-z0-9+.-]*://|magnet:\?|data:|https?%3a%2f%2f)\S+""", RegexOption.IGNORE_CASE)
private val reportCredential = Regex(
    """\b((?:proxy-)?authorization|(?:set-)?cookie|(?:x-)?api[_-]?key|(?:access[_-]?|refresh[_-]?|auth[_-]?|x-plex-)?token|password|signature|sig|clearkeys?)\b["']?\s*[:=]\s*[^\r\n]+""",
    RegexOption.IGNORE_CASE,
)
private val reportBearer = Regex("""\bbearer\s+\S+""", RegexOption.IGNORE_CASE)
private val reportSpace = Regex("""\s+""")
private val headerName = Regex("""[a-zA-Z0-9!#$%&'*+.^_`|~-]{1,80}""")

/** Applied to free-form text including engine events, never to a raw stream URL or a header value. */
internal fun String?.reportText(limit: Int): String? =
    this?.trim()?.takeIf { it.isNotEmpty() }
        ?.replace(reportUrl, "[redacted-url]")
        ?.replace(reportCredential, "$1=[redacted]")
        ?.replace(reportBearer, "Bearer [redacted]")
        ?.replace(reportSpace, " ")
        ?.take(limit)

internal fun Collection<String>.reportHeaderNames(): List<String> =
    map { it.trim().lowercase() }.filter { headerName.matches(it) }.distinct().sorted().take(40)

internal fun playbackIssueStream(
    source: String,
    mimeType: String? = null,
    streamName: String? = null,
    addonName: String? = null,
    videoHash: String? = null,
    videoSize: Long? = null,
    requestHeaderNames: Collection<String> = emptyList(),
    responseHeaderNames: Collection<String> = emptyList(),
): PlaybackIssueStreamDto {
    val scheme = source.substringBefore(':', "").lowercase()
        .takeIf { it.length in 1..24 && it.all { c -> c.isLetterOrDigit() || c in "+-." } }
    // Ktor defaults a relative path to localhost. Don't invent a host for a file, magnet or missing URL.
    val url = if (scheme in listOf("http", "https", "rtsp", "rtmp") &&
        source.substringAfter("://", "").substringBefore('/').isNotBlank()
    ) runCatching { Url(source) }.getOrNull() else null
    val host = url?.host?.takeIf { it.isNotBlank() && it.none { c -> c in "@/\\?#" || c.isWhitespace() } }
    val port = url?.specifiedPort?.takeIf { it > 0 }
    val withoutQuery = if (url != null && host != null) {
        "$scheme://$host${port?.let { ":$it" }.orEmpty()}${url.encodedPath}"
    } else null
    val extension = source.substringBefore('?').substringBefore('#').substringAfterLast('/')
        .substringAfterLast('.', "").lowercase().takeIf { it.length in 1..10 && it.all(Char::isLetterOrDigit) }
    return PlaybackIssueStreamDto(
        host = host?.take(160),
        scheme = scheme,
        port = port,
        urlHash = source.takeIf { it.isNotBlank() }?.let(ProfilePinCrypto::sha256Hex),
        urlWithoutQueryHash = withoutQuery?.let(ProfilePinCrypto::sha256Hex),
        fileExtension = extension,
        mimeType = mimeType.reportText(120),
        streamName = streamName.reportText(160),
        addonName = addonName.reportText(120),
        videoHash = videoHash.reportText(160),
        videoSize = videoSize?.takeIf { it > 0 },
        requestHeaderNames = requestHeaderNames.reportHeaderNames(),
        responseHeaderNames = responseHeaderNames.reportHeaderNames(),
    )
}
