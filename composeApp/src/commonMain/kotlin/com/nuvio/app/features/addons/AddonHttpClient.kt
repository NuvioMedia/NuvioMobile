package com.nuvio.app.features.addons

internal suspend fun fetchAddonResponseText(
    url: String,
    forceRefresh: Boolean = false,
): String {
    val headers = buildMap {
        put("User-Agent", AddonUserAgentSettingsRepository.userAgent())
        if (forceRefresh) put("Cache-Control", "no-cache")
    }
    return httpGetTextWithHeaders(
        url = url,
        headers = headers,
    )
}
