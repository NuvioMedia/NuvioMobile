package com.nuvio.app.features.streams

import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.plugins.PluginRepositoryItem
import com.nuvio.app.features.plugins.PluginRuntimeResult
import com.nuvio.app.features.plugins.PluginScraper
import com.nuvio.app.features.plugins.isDevSideload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.streams_plugin_repository_fallback
import org.jetbrains.compose.resources.getString

internal data class InstalledStreamAddonTarget(
    val addonName: String,
    val addonId: String,
    val manifest: AddonManifest,
    /** The installed addon's URL, which places built-in Usenet among the addons. */
    val manifestUrl: String = "",
)

internal fun ManagedAddon.streamAddonInstanceId(manifestId: String): String =
    "addon:$manifestId:$manifestUrl"

internal data class PluginProviderGroup(
    val addonId: String,
    val addonName: String,
    val scrapers: List<PluginScraper>,
)

/** Thread-safe stream list protected by a [Mutex] for concurrent producer/reader access. */
internal class SynchronizedStreamList {
    private val mutex = Mutex()
    private val items = mutableListOf<StreamItem>()

    suspend fun addAll(streams: List<StreamItem>) {
        if (streams.isEmpty()) return
        mutex.withLock {
            items += streams
        }
    }

    suspend fun isEmpty(): Boolean = mutex.withLock {
        items.isEmpty()
    }

    suspend fun snapshot(): List<StreamItem> = mutex.withLock {
        items.toList()
    }
}

internal fun PluginScraper.versionTag(): String? {
    val ver = version.trim().removePrefix("v").removePrefix("V")
    val devPrefix = if (isDevSideload()) "dev" else null
    return when {
        devPrefix != null && ver.isNotBlank() -> "$devPrefix • v$ver"
        devPrefix != null -> devPrefix
        ver.isNotBlank() -> "v$ver"
        else -> null
    }
}

internal fun buildScraperVersionLabelsByAddonId(scrapers: List<PluginScraper>): Map<String, String> =
    buildMap {
        scrapers.forEach { scraper ->
            val tag = scraper.versionTag() ?: return@forEach
            put("plugin:${scraper.id}", tag)
        }
    }

internal fun buildScraperVersionLabelsByRepoSource(scrapers: List<PluginScraper>): Map<Pair<String, String>, String> =
    buildMap {
        scrapers.forEach { scraper ->
            val tag = scraper.versionTag() ?: return@forEach
            put("plugin-repo:${scraper.repositoryUrl.lowercase()}" to scraper.name, tag)
        }
    }

internal sealed interface StreamLoadCompletion {
    data class Addon(val group: AddonStreamGroup) : StreamLoadCompletion
    data class PluginScraper(
        val addonId: String,
        val streams: List<StreamItem>,
        val error: String?,
    ) : StreamLoadCompletion
}

internal fun List<PluginScraper>.toPluginProviderGroups(
    repositories: List<PluginRepositoryItem>,
    groupByRepository: Boolean,
): List<PluginProviderGroup> {
    if (!groupByRepository) {
        return map { scraper ->
            PluginProviderGroup(
                addonId = "plugin:${scraper.id}",
                addonName = scraper.name,
                scrapers = listOf(scraper),
            )
        }
    }

    val repoNameByUrl = repositories.associate { it.manifestUrl to it.name }
    return groupBy { it.repositoryUrl }
        .map { (repositoryUrl, scrapers) ->
            PluginProviderGroup(
                addonId = "plugin-repo:${repositoryUrl.lowercase()}",
                addonName = repoNameByUrl[repositoryUrl].orEmpty().ifBlank { repositoryUrl.fallbackRepositoryLabel() },
                scrapers = scrapers.sortedBy { it.name.lowercase() },
            )
        }
        .sortedBy { it.addonName.lowercase() }
}

internal fun List<AddonStreamGroup>.toEmptyStateReason(anyLoading: Boolean): StreamsEmptyStateReason? {
    if (anyLoading || any { it.streams.isNotEmpty() }) {
        return null
    }

    return if (isNotEmpty() && all { !it.error.isNullOrBlank() }) {
        StreamsEmptyStateReason.StreamFetchFailed
    } else {
        StreamsEmptyStateReason.NoStreamsFound
    }
}

internal suspend fun <T> runCatchingUnlessCancelled(block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        Result.failure(error)
    }

internal fun PluginRuntimeResult.toStreamItem(
    scraper: PluginScraper,
    addonName: String = scraper.name,
    addonId: String = "plugin:${scraper.id}",
    includeScraperNameInSubtitle: Boolean = false,
): StreamItem {
    val subtitleParts = listOfNotNull(
        scraper.name.takeIf { includeScraperNameInSubtitle && it.isNotBlank() },
        quality?.takeIf { it.isNotBlank() },
        size?.takeIf { it.isNotBlank() },
        language?.takeIf { it.isNotBlank() },
    )
    val requestHeaders = headers
        .orEmpty()
        .mapNotNull { (key, value) ->
            val headerName = key.trim()
            val headerValue = value.trim()
            if (headerName.isBlank() || headerValue.isBlank() || headerName.equals("Range", ignoreCase = true)) {
                null
            } else {
                headerName to headerValue
            }
        }
        .toMap()

    return StreamItem(
        name = name ?: title,
        description = subtitleParts.joinToString(" • ").ifBlank { null },
        url = url,
        infoHash = infoHash,
        sourceName = scraper.name,
        addonName = addonName,
        addonId = addonId,
        streamType = normalizeStreamType(type),
        behaviorHints = if (requestHeaders.isEmpty()) {
            StreamBehaviorHints(clearKeys = clearKeys)
        } else {
            StreamBehaviorHints(
                notWebReady = true,
                proxyHeaders = StreamProxyHeaders(request = requestHeaders),
                clearKeys = clearKeys,
            )
        },
        externalSubtitles = subtitles?.map {
            StreamSubtitle(
                url = it.url,
                language = it.language,
                name = it.name,
                headers = it.headers
            )
        } ?: emptyList()
    )
}

private val STREAM_RES_UHD_RE = Regex("""(?i)\b(2160p|4k|uhd)\b""")
private val STREAM_RES_FHD_RE = Regex("""(?i)\b1080p\b""")
private val STREAM_RES_HD_RE = Regex("""(?i)\b720p\b""")
private val STREAM_SIZE_RE = Regex("""(?i)(\d+(?:\.\d+)?)\s*(tb|tib|gb|gib|mb|mib)""")

private fun StreamItem.displayResolutionRank(): Int {
    val text = "${name.orEmpty()} ${title.orEmpty()} ${description.orEmpty()}"
    return when {
        STREAM_RES_UHD_RE.containsMatchIn(text) -> 4
        STREAM_RES_FHD_RE.containsMatchIn(text) -> 3
        STREAM_RES_HD_RE.containsMatchIn(text) -> 2
        else -> 1
    }
}

private fun StreamItem.displaySizeBytes(): Long {
    behaviorHints.videoSize?.takeIf { it > 0L }?.let { return it }
    val text = "${name.orEmpty()} ${title.orEmpty()} ${description.orEmpty()}"
    val m = STREAM_SIZE_RE.find(text) ?: return 0L
    val value = m.groupValues[1].toDoubleOrNull() ?: return 0L
    val unit = m.groupValues[2].lowercase()
    val mult = when {
        unit.startsWith("t") -> 1024.0 * 1024.0 * 1024.0 * 1024.0
        unit.startsWith("g") -> 1024.0 * 1024.0 * 1024.0
        else -> 1024.0 * 1024.0
    }
    return (value * mult).toLong()
}

internal fun List<StreamItem>.sortedForGroupedDisplay(): List<StreamItem> =
    sortedWith(
        compareByDescending<StreamItem> { it.displayResolutionRank() }
            .thenByDescending { it.displaySizeBytes() }
            .thenBy { it.sourceName.orEmpty().lowercase() }
            .thenBy { it.streamLabel.lowercase() },
    )

private fun String.fallbackRepositoryLabel(): String {
    val withoutQuery = substringBefore("?")
    val withoutManifest = withoutQuery.removeSuffix("/manifest.json")
    val host = withoutManifest.substringAfter("://", withoutManifest).substringBefore('/')
    return host.ifBlank {
        withoutManifest.substringAfterLast('/').ifBlank {
            runBlocking { getString(Res.string.streams_plugin_repository_fallback) }
        }
    }
}
