package com.nuvio.app.features.streams

import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.servers.ServerPlaybackTarget
import com.nuvio.app.features.usenet.UsenetRepository
import kotlinx.serialization.Serializable

@Serializable
data class StreamSubtitle(
    val url: String,
    val language: String,
    val name: String? = null,
    val headers: Map<String, String>? = null
)

enum class StreamHealthStatus {
    UNCHECKED,
    CHECKING,
    WORKING,
    BROKEN,
}

data class StreamItem(
    val name: String? = null,
    val title: String? = null,
    val description: String? = null,
    val url: String? = null,
    val infoHash: String? = null,
    val fileIdx: Int? = null,
    val externalUrl: String? = null,
    val ytId: String? = null,
    val sources: List<String> = emptyList(),
    val sourceName: String? = null,
    val addonName: String,
    val addonId: String,
    val addonLogo: String? = null,
    val streamType: String? = null,
    val behaviorHints: StreamBehaviorHints = StreamBehaviorHints(),
    val clientResolve: StreamClientResolve? = null,
    val debridCacheStatus: StreamDebridCacheStatus? = null,
    val externalSubtitles: List<StreamSubtitle> = emptyList(),
    val badges: List<StreamBadge> = emptyList(),
    val serverTarget: ServerPlaybackTarget? = null,
    /** True when [url] was produced by Nuvio's own debrid resolver, not returned by the add-on. */
    val debridResolved: Boolean = false,
    /** An NZB to play through the Usenet engine, from an addon or the built-in indexer search. */
    val nzbUrl: String? = null,
    /** The NNTP servers the engine reads [nzbUrl]'s articles from. */
    val nzbServers: List<String> = emptyList(),
    /** Selects the file of a multi-file NZB whose name contains this. */
    val fileMustInclude: String? = null,
    /** When a built-in Usenet release was posted, in epoch milliseconds, if its indexer said. */
    val publishedAt: Long? = null,
    /**
     * The season and episode a built-in Usenet release was searched by, when the episode's own
     * numbering differs (an anime catalog's); its file in a pack is chosen by these.
     */
    val usenetSeason: Int? = null,
    val usenetEpisode: Int? = null,
    val dualProviderOptions: List<StreamItem>? = null,
    val healthStatus: StreamHealthStatus = StreamHealthStatus.UNCHECKED,
) {
    val streamLabel: String
        get() = name?.takeIf { it.isNotBlank() } ?: "Stream"

    val streamSubtitle: String?
        get() = description

    val directPlaybackUrl: String?
        get() = url?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * First URL that can be handed directly to a player or HTTP consumer.
     * `magnet:` and `torrent://` URLs are filtered out. `externalUrl` is not
     * a media URL in the Stremio SDK contract and must be opened externally.
     */
    val playableDirectUrl: String?
        get() = directPlaybackUrl?.takeIf { !it.isMagnetLink() && !it.isTorrentSchemeUrl() }

    val externalOpenUrl: String?
        get() = externalUrl
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.isMagnetLink() && !it.isTorrentSchemeUrl() }

    /** An NZB the Usenet engine opens before playback; its [url] is the engine's once prepared. */
    val isUsenet: Boolean
        get() = !nzbUrl.isNullOrBlank() && url.isNullOrBlank()

    val needsUsenetPreparation: Boolean
        get() = isUsenet

    val shouldOpenExternally: Boolean
        get() = !isUsenet &&
            url.isNullOrBlank() &&
            infoHash.isNullOrBlank() &&
            clientResolve == null &&
            externalOpenUrl != null

    /**
     * YouTube video id to resolve on the device, set only when `ytId` is the
     * stream's only way to play. Streams that also carry a url, externalUrl,
     * torrent or debrid resolve keep using those.
     */
    val youTubeIdToResolve: String?
        get() = ytId
            ?.trim()
            ?.takeIf {
                it.isNotEmpty() &&
                    url.isNullOrBlank() &&
                    externalUrl.isNullOrBlank() &&
                    infoHash.isNullOrBlank() &&
                    clientResolve == null
            }

    val torrentMagnetUri: String?
        get() = listOfNotNull(url, externalUrl)
            .firstOrNull { it.isMagnetLink() }

    val torrentSchemeUri: String?
        get() = listOfNotNull(url, externalUrl)
            .firstOrNull { it.isTorrentSchemeUrl() }

    val isDirectDebridStream: Boolean
        get() = clientResolve?.isDirectDebridCandidate == true

    val isInstalledAddonStream: Boolean
        get() = addonId.startsWith("addon:") || addonId == com.nuvio.app.features.debrid.BuiltInTorrentEngine.ADDON_ID

    val isTorrentStream: Boolean
        get() = !isUsenet && !isDirectDebridStream && (
            !infoHash.isNullOrBlank() ||
            url.isMagnetLink() ||
            externalUrl.isMagnetLink() ||
            url.isTorrentSchemeUrl() ||
            externalUrl.isTorrentSchemeUrl()
        )

    val isCachedDebridTorrentStream: Boolean
        get() = isTorrentStream && debridCacheStatus?.state == StreamDebridCacheState.CACHED

    val needsLocalDebridResolve: Boolean
        get() = isTorrentStream && playableDirectUrl == null

    val p2pInfoHash: String?
        get() = infoHash.normalizedInfoHash()
            ?: clientResolve?.infoHash.normalizedInfoHash()
            ?: torrentMagnetUri.extractBtihInfoHash()
            ?: torrentSchemeUri.extractTorrentSchemeInfoHash()

    val p2pFileIdx: Int?
        get() = fileIdx ?: torrentSchemeUri.extractTorrentSchemeFileIdx()

    val p2pTrackers: List<String>
        get() = sources
            .asSequence()
            .filter { it.startsWith("tracker:") }
            .map { it.removePrefix("tracker:").trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()

    val isAddonDebridCandidate: Boolean
        get() = isInstalledAddonStream && (needsLocalDebridResolve || isDirectDebridStream)

    val hasPlayableSource: Boolean
        get() = url != null || infoHash != null || externalUrl != null || clientResolve != null || ytId != null ||
            serverTarget != null || isUsenet

    val needsServerPreparation: Boolean
        get() = serverTarget != null && playableDirectUrl == null
}

@Serializable
data class StreamBadge(
    val name: String,
    val imageURL: String = "",
    val tagColor: String = "",
    val tagStyle: String = "",
    val textColor: String = "",
    val borderColor: String = "",
)

fun normalizeStreamType(raw: String?): String? =
    raw?.trim()?.lowercase()?.takeIf { it.isNotBlank() }

private fun String?.isMagnetLink(): Boolean =
    this?.trimStart()?.startsWith("magnet:", ignoreCase = true) == true

private fun String?.isTorrentSchemeUrl(): Boolean =
    this?.trimStart()?.startsWith("torrent://", ignoreCase = true) == true

private fun String?.extractTorrentSchemeInfoHash(): String? {
    val raw = this?.trimStart()?.takeIf { it.isTorrentSchemeUrl() } ?: return null
    return raw.removeRange(0, "torrent://".length)
        .substringBefore('/')
        .substringBefore('?')
        .trim()
        .takeIf { it.isValidInfoHash() }
}

private fun String?.extractTorrentSchemeFileIdx(): Int? {
    val raw = this?.trimStart()?.takeIf { it.isTorrentSchemeUrl() } ?: return null
    val path = raw.removeRange(0, "torrent://".length).substringBefore('?')
    if ('/' !in path) return null
    return path.substringAfter('/')
        .trim()
        .takeIf { segment -> segment.isNotEmpty() && segment.all { it.isDigit() } }
        ?.toIntOrNull()
}

private fun String.isValidInfoHash(): Boolean =
    (length == 40 && all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) ||
        (length == 32 && all { it in '2'..'7' || it.lowercaseChar() in 'a'..'z' })

private fun String?.normalizedInfoHash(): String? =
    this
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

private fun String?.extractBtihInfoHash(): String? {
    val raw = this?.trim()?.takeIf { it.startsWith("magnet:", ignoreCase = true) } ?: return null
    val marker = "btih:"
    val markerIndex = raw.indexOf(marker, ignoreCase = true)
    if (markerIndex < 0) return null
    val start = markerIndex + marker.length
    val end = raw.indexOf('&', start).takeIf { it >= 0 } ?: raw.length
    return raw.substring(start, end)
        .trim()
        .takeIf { it.isNotEmpty() }
}

fun StreamItem.isSelectableForPlayback(debridEnabled: Boolean): Boolean =
    playableDirectUrl != null ||
        (isUsenet && UsenetRepository.isSupported) ||
        serverTarget != null ||
        shouldOpenExternally ||
        youTubeIdToResolve != null ||
        (AppFeaturePolicy.p2pEnabled && needsLocalDebridResolve && p2pInfoHash != null) ||
        (debridEnabled && isAddonDebridCandidate)

data class StreamBehaviorHints(
    val bingeGroup: String? = null,
    val notWebReady: Boolean = false,
    val videoHash: String? = null,
    val videoSize: Long? = null,
    val filename: String? = null,
    val proxyHeaders: StreamProxyHeaders? = null,
    // ClearKey DRM pairs as `kid:key,kid:key` (hex), see [toStreamClearKeys].
    val clearKeys: String? = null,
)

data class StreamProxyHeaders(
    val request: Map<String, String>? = null,
    val response: Map<String, String>? = null,
)

enum class StreamDebridCacheState {
    CHECKING,
    CACHED,
    NOT_CACHED,
    UNKNOWN,
}

data class StreamDebridCacheStatus(
    val providerId: String,
    val providerName: String,
    val state: StreamDebridCacheState,
    val cachedName: String? = null,
    val cachedSize: Long? = null,
)

data class StreamClientResolve(
    val type: String? = null,
    val infoHash: String? = null,
    val fileIdx: Int? = null,
    val magnetUri: String? = null,
    val sources: List<String> = emptyList(),
    val torrentName: String? = null,
    val filename: String? = null,
    val mediaType: String? = null,
    val mediaId: String? = null,
    val mediaOnlyId: String? = null,
    val title: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val service: String? = null,
    val serviceIndex: Int? = null,
    val serviceExtension: String? = null,
    val isCached: Boolean? = null,
    val stream: StreamClientResolveStream? = null,
) {
    val isDirectDebridCandidate: Boolean
        get() = type.equals("debrid", ignoreCase = true) &&
            !service.isNullOrBlank() &&
            isCached == true
}

data class StreamClientResolveStream(
    val raw: StreamClientResolveRaw? = null,
)

data class StreamClientResolveRaw(
    val torrentName: String? = null,
    val filename: String? = null,
    val size: Long? = null,
    val folderSize: Long? = null,
    val tracker: String? = null,
    val indexer: String? = null,
    val network: String? = null,
    val parsed: StreamClientResolveParsed? = null,
)

data class StreamClientResolveParsed(
    val rawTitle: String? = null,
    val parsedTitle: String? = null,
    val year: Int? = null,
    val resolution: String? = null,
    val seasons: List<Int> = emptyList(),
    val episodes: List<Int> = emptyList(),
    val quality: String? = null,
    val hdr: List<String> = emptyList(),
    val codec: String? = null,
    val audio: List<String> = emptyList(),
    val channels: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
    val group: String? = null,
    val network: String? = null,
    val edition: String? = null,
    val duration: Long? = null,
    val bitDepth: String? = null,
    val extended: Boolean? = null,
    val theatrical: Boolean? = null,
    val remastered: Boolean? = null,
    val unrated: Boolean? = null,
)

data class AddonStreamGroup(
    val addonName: String,
    val addonId: String,
    val streams: List<StreamItem>,
    val isLoading: Boolean = false,
    val error: String? = null,
)

enum class StreamsEmptyStateReason {
    NoAddonsInstalled,
    NoCompatibleAddons,
    NoStreamsFound,
    StreamFetchFailed,
}

enum class StreamQualityFilter {
    ALL,
    UHD_4K,
    FHD_PLUS,
    HD_720,
    HLS,
}

private val QUALITY_4K_RE = Regex("(?i)\\b(?:2160p?|4k|uhd)\\b")
private val QUALITY_FHD_PLUS_RE = Regex("(?i)\\b(?:2160p?|4k|uhd|1440p?|2k|1080p?|fhd)\\b|multi\\s*\\(hls\\)")
private val QUALITY_720_RE = Regex("(?i)\\b720p?\\b")

internal fun StreamItem.matchesQualityFilter(filter: StreamQualityFilter): Boolean {
    if (filter == StreamQualityFilter.ALL) return true
    val badgeText = badges.joinToString(" ") { it.name }
    val label = "${name.orEmpty()} ${title.orEmpty()} ${description.orEmpty()} $badgeText"
    return when (filter) {
        StreamQualityFilter.ALL -> true
        StreamQualityFilter.UHD_4K -> QUALITY_4K_RE.containsMatchIn(label)
        StreamQualityFilter.FHD_PLUS -> QUALITY_FHD_PLUS_RE.containsMatchIn(label)
        StreamQualityFilter.HD_720 -> QUALITY_720_RE.containsMatchIn(label)
        StreamQualityFilter.HLS -> streamType.equals("hls", ignoreCase = true) ||
            url?.contains(".m3u8", ignoreCase = true) == true ||
            badges.any { it.name.contains("hls", ignoreCase = true) }
    }
}

data class StreamsUiState(
    val requestToken: String? = null,
    val autoPlayDecided: Boolean = false,
    val groups: List<AddonStreamGroup> = emptyList(),
    val activeAddonIds: Set<String> = emptySet(),
    val selectedFilter: String? = null,
    val selectedQualityFilter: StreamQualityFilter = StreamQualityFilter.ALL,
    val isAnyLoading: Boolean = false,
    val emptyStateReason: StreamsEmptyStateReason? = null,
    val autoPlayStream: StreamItem? = null,
    val autoPlayCandidates: List<StreamItem> = emptyList(),
    val isDirectAutoPlayFlow: Boolean = false,
    val showDirectAutoPlayOverlay: Boolean = false,
    val overlayMessage: String? = null,
    val fallbackScraperCount: Int = 0,
    val isLoadingFallback: Boolean = false,
    val isCheckingHealth: Boolean = false,
) {
    val filteredGroups: List<AddonStreamGroup>
        get() {
            val byAddon = if (selectedFilter == null) groups
            else groups.filter { it.addonId == selectedFilter }
            if (selectedQualityFilter == StreamQualityFilter.ALL) return byAddon
            return byAddon.mapNotNull { group ->
                val matchedStreams = group.streams.filter { it.matchesQualityFilter(selectedQualityFilter) }
                if (matchedStreams.isNotEmpty() || group.isLoading) {
                    group.copy(streams = matchedStreams)
                } else {
                    null
                }
            }
        }

    val allStreams: List<StreamItem>
        get() = filteredGroups.flatMap { it.streams }

    val hasAnyStreams: Boolean
        get() = groups.any { it.streams.isNotEmpty() }
}
