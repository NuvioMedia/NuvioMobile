package com.nuvio.app.features.usenet

import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.appendPathSegments

/**
 * The Newznab endpoint: [UsenetIndexer.apiUrl] with [UsenetIndexer.apiPath] appended, keeping the
 * URL's query parameters. A URL that already ends with the path is used as is, so a pasted
 * complete endpoint still works.
 */
internal fun UsenetIndexer.endpointUrl(): Url? {
    val url = httpUrlOrNull(apiUrl) ?: return null
    val path = apiPath.trim().trim('/')
    if (path.isEmpty()) return url
    val segments = path.split('/')
    if (url.segments.takeLast(segments.size) == segments) return url
    return URLBuilder(url).appendPathSegments(segments).build()
}

/** [endpointUrl] as text; the URL as entered while it is invalid or has no path to add. */
internal val UsenetIndexer.endpoint: String
    get() = if (apiPath.isBlank()) apiUrl else endpointUrl()?.toString() ?: apiUrl

/**
 * What an indexer's state is kept under: a hash of its endpoint and key, so no secret is stored
 * and an edited indexer starts fresh.
 */
internal fun UsenetIndexer.stateKey(): String = UsenetText.sha256Hex("$endpoint\n$apiKey")

internal fun UsenetProvider.validate() {
    require(name.isNotBlank() && host.isNotBlank()) { "Name and server host are required" }
    require(port in 1..65535 && connections in 1..4096) { "Invalid port or connection limit" }
    require(priority in USENET_PRIORITIES) { "Invalid priority" }
    require(!host.contains(Regex("[\\s/@?#]"))) { "Enter a server host without a URL or port" }
    require(!username.contains(':') && !(username + password).contains(Regex("[\\r\\n\\u0000]"))) {
        "Invalid provider credentials"
    }
    require(isValidHost(host)) { "Enter a valid server host" }
}

internal fun UsenetIndexer.validate() {
    val url = endpointUrl()
    require(name.isNotBlank() && url != null) { "A name and valid HTTP(S) API URL are required" }
    require(priority in USENET_PRIORITIES) { "Invalid priority" }
    require(fetchResultsLimit == null || fetchResultsLimit in 0..UsenetSourceConfiguration.MAX_INDEXER_RESULTS) {
        "Invalid fetch limit"
    }
    require(!apiPath.contains(Regex("[?#\\\\\\s]")) && apiPath.split('/').none { it == "." || it == ".." }) {
        "Enter an API path such as /api"
    }
    require(url.user.isNullOrEmpty() && url.password.isNullOrEmpty() && !apiUrl.contains('#')) {
        "Use an API URL without user credentials or a fragment"
    }
    require(isValidUserAgent(searchUserAgent.trim()) && isValidUserAgent(downloadUserAgent.trim())) {
        "Invalid User-Agent"
    }
    require(UsenetIndexer.isValidCategories(movieCategories) && UsenetIndexer.isValidCategories(tvCategories)) {
        "Enter category numbers separated by commas"
    }
    require(timeoutSeconds == null || timeoutSeconds in UsenetIndexer.TIMEOUT_RANGE) { "Invalid timeout" }
}

internal fun UsenetSourceConfiguration.validate() {
    ranking.validate()
    require(providers.size <= 64 && indexers.size <= 20) { "Too many providers or indexers" }
    require((addonsAbove?.size ?: 0) <= 500) { "Too many addons above built-in Usenet" }
    require(providers.map { it.id }.distinct().size == providers.size)
    require(indexers.map { it.id }.distinct().size == indexers.size)
    providers.forEach { it.validate() }
    indexers.forEach { it.validate() }
    require(providers.filter { it.enabled }.sumOf { it.connections } <= 4096) { "Total connections exceed 4096" }
    require(minResolution in listOf(0, 480, 720, 1080, 2160))
    require(
        maxSizeGb in 0..1000 && maxAgeDays in 0..10000 &&
            (maxResults == UsenetSourceConfiguration.UNLIMITED_RESULTS ||
                maxResults in 1..UsenetSourceConfiguration.MAX_LISTED_RESULTS) &&
            indexerResultsLimit in UsenetSourceConfiguration.AUTO_INDEXER_RESULTS..UsenetSourceConfiguration.MAX_INDEXER_RESULTS,
    )
}
