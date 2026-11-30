package com.nuvio.app.core.network

internal object SupabaseEndpointConfig {
    private val primaryBaseUrl: String
        get() = ServerConfigurationRepository.active.value.backendUrl.normalizedBaseUrl()
    private val fallbackBaseUrl: String
        get() = ServerConfigurationRepository.active.value.fallbackBackendUrl.orEmpty().normalizedBaseUrl()

    val hasFallback: Boolean
        get() = isSecureBackendBase(primaryBaseUrl) && isSecureBackendBase(fallbackBaseUrl) &&
            !fallbackBaseUrl.equals(primaryBaseUrl, ignoreCase = true)

    fun restEndpointUrls(): List<String> =
        endpointUrls("/rest/v1/")

    fun realtimeUrl(backendUrl: String): String {
        val base = backendUrl.normalizedBaseUrl()
        val socketBase = when {
            base.startsWith("https://", ignoreCase = true) -> "wss://" + base.substring("https://".length)
            base.startsWith("http://", ignoreCase = true) -> "ws://" + base.substring("http://".length)
            else -> base
        }
        return "$socketBase/realtime/v1?nuvio_realtime=1"
    }

    fun fallbackUrlFor(requestUrl: String): String? {
        if (!hasFallback || primaryBaseUrl.isBlank()) return null
        return secureBackendFallbackUrl(primaryBaseUrl, fallbackBaseUrl, requestUrl)
    }

    fun shouldRetryWithFallback(requestUrl: String, cause: Throwable): Boolean {
        return fallbackUrlFor(requestUrl) != null && cause.isOriginFailure()
    }

    fun shouldRetryWithFallback(requestUrl: String, statusCode: Int): Boolean {
        return fallbackUrlFor(requestUrl) != null && statusCode.isOriginFailureStatus()
    }

    private fun endpointUrls(path: String): List<String> =
        buildList {
            if (primaryBaseUrl.isNotBlank()) add(primaryBaseUrl + path)
            if (hasFallback) add(fallbackBaseUrl + path)
        }

    private fun String.normalizedBaseUrl(): String =
        trim().trimEnd('/')

    private fun Int.isOriginFailureStatus(): Boolean =
        this in 520..526 || this == 502 || this == 503 || this == 504

    private fun Throwable.isOriginFailure(): Boolean {
        val text = generateSequence(this) { it.cause }
            .joinToString(separator = " ") { error ->
                listOfNotNull(error::class.simpleName, error.message).joinToString(separator = " ")
            }
            .lowercase()

        return originFailureMarkers.any(text::contains)
    }

    private val originFailureMarkers = listOf(
        "ssl",
        "tls",
        "certificate",
        "certpath",
        "handshake",
        "timeout",
        "timed out",
        "connection reset",
        "failed to connect",
        "unable to resolve host",
        "network is unreachable",
        "closed",
    )
}

// Only explicitly configured TLS backends can receive a replay of a backend request.
// A raw prefix without a path boundary can also match another host or sibling path.
internal fun isSecureBackendBase(value: String): Boolean {
    if (!value.startsWith("https://", ignoreCase = true)) return false
    if (value.any { it.isWhitespace() || it == '\\' || it == '?' || it == '#' }) return false
    val authority = value.substringAfter("://").substringBefore('/')
    if ('@' in authority) return false
    val parsed = runCatching { io.ktor.http.Url(value) }.getOrNull() ?: return false
    return parsed.protocol.name == "https" && parsed.host.isNotBlank()
}

internal fun secureBackendFallbackUrl(primary: String, fallback: String, requestUrl: String): String? {
    if (!isSecureBackendBase(primary) || !isSecureBackendBase(fallback)) return null
    if (primary.equals(fallback, ignoreCase = true)) return null
    val request = requestUrl.trim()
    if (!request.startsWith(primary)) return null
    val suffix = request.substring(primary.length)
    if (suffix.isNotEmpty() && suffix[0] != '/' && suffix[0] != '?') return null
    if (suffix.startsWith("//") || suffix.any { it == '\\' || it == '#' || it.isWhitespace() }) return null
    return fallback + suffix
}
