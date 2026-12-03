package com.nuvio.app.features.downloads

import kotlinx.serialization.Serializable

/**
 * Where a download is handed off to.
 *
 * [BuiltIn] is the resumable in-app downloader. Every other value is an external
 * Android app that only accepts a plain URL, so request headers are never forwarded.
 * iOS always uses [BuiltIn]; the platform bridge reports the external engines as
 * unavailable there.
 */
@Serializable
enum class DownloadEngine {
    BuiltIn,
    AbDownloadManager,
    OneDm,
    Adm,
    SystemChooser,
    ;

    val isExternal: Boolean
        get() = this != BuiltIn

    companion object {
        fun parse(raw: String?): DownloadEngine? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: when (raw?.trim()?.lowercase()) {
                    "abdm", "ab_download_manager", "abdmobile" -> AbDownloadManager
                    "1dm", "idm" -> OneDm
                    "adm" -> Adm
                    "system" -> SystemChooser
                    "internal", "app" -> BuiltIn
                    else -> null
                }

        /** Engines offered in the picker, in display order. */
        val selectable: List<DownloadEngine>
            get() = listOf(BuiltIn, AbDownloadManager, OneDm, Adm, SystemChooser)
    }
}

/**
 * True when a link is a plain progressive file that an external manager can fetch
 * on its own. Playlists (HLS/DASH) and magnets need the built-in pipeline because
 * they cannot be represented by a single URL handed to another app.
 */
internal fun isExternalManagerCompatibleUrl(rawUrl: String): Boolean {
    val normalized = rawUrl.trim().lowercase()
    if (normalized.isBlank()) return false
    if (normalized.startsWith("magnet:")) return false
    if (normalized.endsWith(".m3u8") || normalized.contains(".m3u8?")) return false
    if (normalized.endsWith(".mpd") || normalized.contains(".mpd?")) return false
    if (normalized.endsWith(".torrent") || normalized.contains(".torrent?")) return false
    return normalized.startsWith("http://") || normalized.startsWith("https://")
}

/**
 * Converts a user-entered AB Download Manager endpoint into a request base URL.
 * Accepts `host:port`, `192.168.1.20:15151`, or a full URL, and strips trailing slashes.
 */
internal fun normalizeAbdmBaseUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return ""
    val withScheme = if (
        trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) {
        trimmed
    } else {
        "http://$trimmed"
    }
    return withScheme.trimEnd('/')
}
