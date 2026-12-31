package com.nuvio.app.features.player

import com.nuvio.app.features.streams.StreamSubtitle

internal fun String.isLocalSubtitleUri(): Boolean {
    val trimmed = trim()
    val scheme = trimmed.substringBefore(':', missingDelimiterValue = "")
        .lowercase()
    return when {
        scheme == "file" || scheme == "content" || scheme == "android.resource" -> true
        ':' !in trimmed && trimmed.startsWith("/") -> true
        else -> false
    }
}

internal fun StreamSubtitle.toAddonSubtitle(): AddonSubtitle = AddonSubtitle(
    id = url,
    url = url,
    language = language,
    display = name?.takeIf { it.isNotBlank() } ?: language,
    addonName = name,
)

internal fun mergeStreamAndAddonSubtitles(
    addonSubtitles: List<AddonSubtitle>,
    streamSubtitles: List<StreamSubtitle>,
): List<AddonSubtitle> {
    val remoteStreamSubtitles = streamSubtitles.filterNot { it.url.isLocalSubtitleUri() }
    if (remoteStreamSubtitles.isEmpty()) return addonSubtitles
    return (remoteStreamSubtitles.map { it.toAddonSubtitle() } + addonSubtitles)
        .distinctBy { "${it.id}|${it.url}" }
}

// Never put the device path in a player track ID or guess between same-language files.
internal fun startupFileKey(url: String): String = "nuvio_local_" + url.hashCode().toUInt().toString(16)

internal fun SubtitleTrack.localSyncFile(files: List<StreamSubtitle>): StreamSubtitle? {
    val local = files.filter { it.url.isLocalSubtitleUri() }
    if (localFileKey != null) return local.singleOrNull { startupFileKey(it.url) == localFileKey }
    return local.singleOrNull { id == it.url }
        ?: local.singleOrNull { label.isNotBlank() && label == (it.name ?: it.language) }
}
