package com.nuvio.app.features.plugins

import com.nuvio.app.features.plugins.cloudstream.ExternalExtensionLoader
import com.nuvio.app.features.plugins.cloudstream.ExternalExtensionRunner
import com.nuvio.app.features.plugins.cloudstream.ExternalRepoParser
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow

internal actual suspend fun tryFetchExternalRepository(
    manifestUrl: String,
    previousScrapers: Map<String, PluginScraper>,
): Pair<PluginRepositoryItem, List<PluginScraper>>? {
    val parsed = ExternalRepoParser.parseRepoUrl(manifestUrl) ?: return null
    val scrapers = coroutineScope {
        parsed.plugins.mapNotNull { entry ->
            if (entry.status <= 0) return@mapNotNull null
            async {
                val scraperId = "${manifestUrl.lowercase()}:${entry.internalName}"
                ExternalExtensionLoader.downloadExtension(scraperId, entry.url, entry.version)
                val previous = previousScrapers[scraperId]
                val types = entry.tvTypes?.map { normalizePluginType(it) }?.distinct()?.ifEmpty { listOf("movie", "tv") }
                    ?: listOf("movie", "tv")
                PluginScraper(
                    id = scraperId,
                    repositoryUrl = manifestUrl,
                    name = entry.name,
                    description = entry.description.orEmpty(),
                    version = entry.version.toString(),
                    filename = entry.url,
                    supportedTypes = types,
                    enabled = previous?.enabled ?: true,
                    manifestEnabled = true,
                    hasSettings = false,
                    logo = entry.iconUrl,
                    contentLanguage = listOfNotNull(entry.language?.takeIf { it.isNotBlank() }),
                    formats = null,
                    code = "",
                    type = PluginRepositoryType.EXTERNAL_DEX,
                )
            }
        }.awaitAll()
    }
    val item = PluginRepositoryItem(
        manifestUrl = manifestUrl,
        name = parsed.name,
        description = parsed.description,
        version = null,
        scraperCount = scrapers.size,
        lastUpdated = currentEpochMillis(),
        type = PluginRepositoryType.EXTERNAL_DEX,
    )
    return item to scrapers
}

internal actual suspend fun executeExternalDexScraper(
    scraper: PluginScraper,
    tmdbId: String,
    mediaType: String,
    season: Int?,
    episode: Int?,
): List<PluginRuntimeResult> =
    ExternalExtensionRunner.execute(scraper.id, tmdbId, mediaType, season, episode)

internal actual suspend fun testExternalDexScraper(
    scraper: PluginScraper,
    tmdbId: String,
    mediaType: String,
    season: Int?,
    episode: Int?,
    diagnostics: TestDiagnostics,
): List<PluginRuntimeResult> =
    ExternalExtensionRunner.executeWithDiagnostics(scraper.id, tmdbId, mediaType, season, episode, diagnostics)

internal actual fun preloadExternalDexExtractors(scrapers: List<PluginScraper>) {
    val dexIds = scrapers
        .filter { scraper ->
            scraper.type == PluginRepositoryType.EXTERNAL_DEX &&
                (!scraper.isDevSideload() || (com.nuvio.app.core.build.AppVersionConfig.DEV_SIDELOAD_ENABLED && scraper.enabled))
        }
        .map { it.id }
    if (dexIds.isNotEmpty()) {
        ExternalExtensionLoader.ensureExtractorsLoaded(dexIds)
    }
}

internal actual fun observePendingExternalExtensionHashes(): StateFlow<Map<String, String>> =
    ExternalExtensionLoader.pendingHashMismatchesFlow

internal actual fun pendingExternalExtensionHashFor(scraperId: String): String? =
    ExternalExtensionLoader.pendingHashChangeFor(scraperId)

internal actual suspend fun acceptPendingExternalExtensionHash(scraper: PluginScraper): Boolean {
    ExternalExtensionLoader.acceptPendingHashChange(scraper.id)
    return ExternalExtensionLoader.downloadExtension(
        scraperId = scraper.id,
        downloadUrl = scraper.filename,
        expectedVersion = scraper.version.toIntOrNull(),
    ) != null
}
