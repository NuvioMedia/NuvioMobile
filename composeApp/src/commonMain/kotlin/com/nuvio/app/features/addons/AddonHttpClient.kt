package com.nuvio.app.features.addons

internal suspend fun fetchAddonResponseText(
    url: String,
    forceRefresh: Boolean = false,
): String {
    val headers = buildMap {
        AddonUserAgentSettingsRepository.userAgentOverride()?.let { put("User-Agent", it) }
        if (forceRefresh) put("Cache-Control", "no-cache")
    }
    return if (headers.isEmpty()) {
        httpGetText(url)
    } else {
        httpGetTextWithHeaders(
            url = url,
            headers = headers,
        )
    }
}
