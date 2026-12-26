package com.nuvio.app.features.downloads

import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.catalog.fetchCatalogPage
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val LOCAL_PROVIDER_LABEL = "Local Storage"
private const val CINEMETA_MANIFEST_URL = "https://v3-cinemeta.strem.io/manifest.json"
private const val METADATA_SEARCH_TIMEOUT_MS = 8_000L
private const val METADATA_FETCH_TIMEOUT_MS = 10_000L
private const val MIN_ACCEPTABLE_MATCH_SCORE = 60

data class LocalMediaImportSource(
    val fileName: String,
    val localFileUri: String,
    val sizeBytes: Long? = null,
    val parentFolderPath: String? = null,
    val sourceFolderUri: String? = null,
    val sidecarSubtitles: List<StreamSubtitle> = emptyList(),
)

data class LocalMediaImportResult(
    val item: DownloadItem,
    val matchedOnline: Boolean,
    val parsed: ParsedLocalMedia,
)

object LocalMediaMetadataFetcher {
    suspend fun resolveAndBuildItem(
        source: LocalMediaImportSource,
        existingId: String? = null,
    ): LocalMediaImportResult? = withContext(Dispatchers.Default) {
        val parsed = LocalMediaMetadataParser.parse(source.fileName, source.parentFolderPath)
            ?: return@withContext null
        val match = findBestMatch(parsed)
        val details = match?.let { candidate ->
            withTimeoutOrNull(METADATA_FETCH_TIMEOUT_MS) {
                runCatching { MetaDetailsRepository.fetch(type = candidate.type, id = candidate.id) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
            }
        }
        val now = DownloadsClock.nowEpochMs()
        val item = buildDownloadItem(
            source = source,
            parsed = parsed,
            match = match,
            details = details,
            nowEpochMs = now,
            id = existingId ?: buildLocalDownloadId(source.localFileUri, source.fileName),
        )
        LocalMediaImportResult(
            item = item,
            matchedOnline = match != null,
            parsed = parsed,
        )
    }

    suspend fun searchCandidates(query: String, type: String): List<MetaPreview> =
        withContext(Dispatchers.Default) {
            val normalizedQuery = query.trim()
            if (normalizedQuery.isBlank()) return@withContext emptyList()
            val results = linkedMapOf<String, MetaPreview>()
            searchEnabledAddons(query = normalizedQuery, type = type).forEach {
                results.putIfAbsent("${it.type}:${it.id}", it)
            }
            searchCinemeta(query = normalizedQuery, type = type).forEach {
                results.putIfAbsent("${it.type}:${it.id}", it)
            }
            results.values.toList()
        }

    suspend fun applyManualMatch(
        existing: DownloadItem,
        match: MetaPreview,
    ): DownloadItem = withContext(Dispatchers.Default) {
        val details = withTimeoutOrNull(METADATA_FETCH_TIMEOUT_MS) {
            runCatching { MetaDetailsRepository.fetch(type = match.type, id = match.id) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        }
        val parsed = LocalMediaMetadataParser.parse(existing.fileName)
        val seasonNumber = existing.seasonNumber ?: parsed?.seasonNumber
        val episodeNumber = existing.episodeNumber ?: parsed?.episodeNumber
        val isSeriesMatch = match.type.equals("series", ignoreCase = true) || (seasonNumber != null && episodeNumber != null)
        val matchedVideo = if (isSeriesMatch) {
            findMatchingVideo(details, seasonNumber, episodeNumber)
        } else {
            null
        }
        val resolvedType = details?.type?.takeIf { it.isNotBlank() } ?: match.type
        val resolvedMetaId = details?.id?.takeIf { it.isNotBlank() } ?: match.id
        val resolvedVideoId = when {
            matchedVideo != null && matchedVideo.id.isNotBlank() -> matchedVideo.id
            isSeriesMatch && seasonNumber != null && episodeNumber != null -> "$resolvedMetaId:$seasonNumber:$episodeNumber"
            else -> details?.defaultVideoId?.takeIf { it.isNotBlank() } ?: resolvedMetaId
        }
        existing.copy(
            contentType = resolvedType,
            parentMetaId = resolvedMetaId,
            parentMetaType = resolvedType,
            videoId = resolvedVideoId,
            title = details?.name?.takeIf { it.isNotBlank() } ?: match.name,
            logo = details?.logo ?: match.logo,
            poster = details?.poster ?: match.poster,
            background = details?.background ?: match.banner,
            seasonNumber = if (isSeriesMatch) seasonNumber else null,
            episodeNumber = if (isSeriesMatch) episodeNumber else null,
            episodeTitle = if (isSeriesMatch) {
                matchedVideo?.title?.takeIf { it.isNotBlank() } ?: existing.episodeTitle
            } else {
                null
            },
            episodeThumbnail = if (isSeriesMatch) matchedVideo?.thumbnail else null,
            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
        )
    }

    internal suspend fun findBestMatch(parsed: ParsedLocalMedia): MetaPreview? {
        val query = parsed.title.trim()
        if (query.isBlank()) return null

        val addonCandidates = searchEnabledAddons(query = query, type = parsed.contentType)
        selectBestCandidate(parsed, addonCandidates)?.let { return it }

        val cinemetaCandidates = searchCinemeta(query = query, type = parsed.contentType)
        return selectBestCandidate(parsed, cinemetaCandidates)
    }

    internal fun selectBestCandidate(
        parsed: ParsedLocalMedia,
        candidates: List<MetaPreview>,
    ): MetaPreview? {
        if (candidates.isEmpty()) return null
        val scored = candidates
            .map { candidate -> candidate to scoreMatchCandidate(parsed, candidate) }
            .maxByOrNull { (_, score) -> score }
            ?: return null
        return scored.first.takeIf { scored.second >= MIN_ACCEPTABLE_MATCH_SCORE }
    }

    internal fun scoreMatchCandidate(
        parsed: ParsedLocalMedia,
        candidate: MetaPreview,
    ): Int {
        val queryNorm = normalizeTitleForMatch(parsed.title)
        val candidateNorm = normalizeTitleForMatch(candidate.name)
        if (queryNorm.isBlank() || candidateNorm.isBlank()) return Int.MIN_VALUE

        var score = when {
            candidateNorm == queryNorm -> 100
            candidateNorm.startsWith(queryNorm) || queryNorm.startsWith(candidateNorm) -> 60
            candidateNorm.contains(queryNorm) || queryNorm.contains(candidateNorm) -> 35
            else -> 0
        }

        if (score == 0) return 0

        val candidateYear = extractYear(candidate.releaseInfo)
        val targetYear = parsed.year
        if (targetYear != null && candidateYear != null) {
            score += when {
                candidateYear == targetYear -> 40
                kotlin.math.abs(candidateYear - targetYear) == 1 -> 15
                else -> -30
            }
        }

        if (candidate.type.equals(parsed.contentType, ignoreCase = true)) {
            score += 10
        }
        if (candidate.id.startsWith("tt", ignoreCase = true)) {
            score += 5
        }
        return score
    }

    internal fun buildDownloadItem(
        source: LocalMediaImportSource,
        parsed: ParsedLocalMedia,
        match: MetaPreview?,
        details: MetaDetails?,
        nowEpochMs: Long,
        id: String,
    ): DownloadItem {
        val parentMetaType = details?.type?.takeIf { it.isNotBlank() }
            ?: match?.type?.takeIf { it.isNotBlank() }
            ?: parsed.contentType

        val fallbackMetaId = buildFallbackLocalMetaId(parsed)
        val parentMetaId = details?.id?.takeIf { it.isNotBlank() }
            ?: match?.id?.takeIf { it.isNotBlank() }
            ?: fallbackMetaId

        val matchedVideo = findMatchingVideo(
            details = details,
            seasonNumber = parsed.seasonNumber,
            episodeNumber = parsed.episodeNumber,
        )

        val videoId = when {
            matchedVideo != null && matchedVideo.id.isNotBlank() -> matchedVideo.id
            parsed.isEpisode -> "$parentMetaId:${parsed.seasonNumber}:${parsed.episodeNumber}"
            else -> details?.defaultVideoId?.takeIf { it.isNotBlank() } ?: parentMetaId
        }

        val resolvedTitle = details?.name?.takeIf { it.isNotBlank() }
            ?: match?.name?.takeIf { it.isNotBlank() }
            ?: parsed.displayTitle

        val resolvedEpisodeTitle = if (parsed.isEpisode) {
            matchedVideo?.title?.takeIf { it.isNotBlank() } ?: parsed.episodeTitle
        } else {
            null
        }

        val fileSize = source.sizeBytes?.takeIf { it > 0L }

        return DownloadItem(
            id = id,
            contentType = parentMetaType,
            parentMetaId = parentMetaId,
            parentMetaType = parentMetaType,
            videoId = videoId,
            title = resolvedTitle,
            logo = details?.logo ?: match?.logo,
            poster = details?.poster ?: match?.poster,
            background = details?.background ?: match?.banner,
            seasonNumber = parsed.seasonNumber,
            episodeNumber = parsed.episodeNumber,
            episodeTitle = resolvedEpisodeTitle,
            episodeThumbnail = matchedVideo?.thumbnail,
            streamTitle = parsed.streamTitle,
            streamSubtitle = source.fileName,
            providerName = LOCAL_PROVIDER_LABEL,
            providerAddonId = null,
            sourceUrl = source.localFileUri,
            sourceSubtitles = source.sidecarSubtitles,
            localFileUri = source.localFileUri,
            fileName = source.fileName,
            status = DownloadStatus.Completed,
            downloadedBytes = fileSize ?: 0L,
            totalBytes = fileSize,
            errorMessage = null,
            createdAtEpochMs = nowEpochMs,
            updatedAtEpochMs = nowEpochMs,
            isLocalImport = true,
            sourceFolderUri = source.sourceFolderUri,
        )
    }

    internal fun findMatchingVideo(
        details: MetaDetails?,
        seasonNumber: Int?,
        episodeNumber: Int?,
    ): MetaVideo? {
        if (details == null || seasonNumber == null || episodeNumber == null) return null
        return details.videos.firstOrNull { video ->
            video.season == seasonNumber && video.episode == episodeNumber
        }
    }

    private suspend fun searchEnabledAddons(
        query: String,
        type: String,
    ): List<MetaPreview> {
        val addons = runCatching {
            AddonRepository.initialize()
            AddonRepository.uiState.value.addons
        }.getOrDefault(emptyList())

        val candidates = mutableListOf<MetaPreview>()
        for (addon in addons) {
            if (!addon.enabled) continue
            val manifest = addon.manifest ?: continue
            val searchCatalog = manifest.catalogs.firstOrNull { catalog ->
                catalog.type.equals(type, ignoreCase = true) &&
                    catalog.extra.any { it.name == "search" } &&
                    catalog.extra.none { it.isRequired && it.name != "search" }
            } ?: continue

            val page = withTimeoutOrNull(METADATA_SEARCH_TIMEOUT_MS) {
                runCatching {
                    fetchCatalogPage(
                        manifestUrl = manifest.transportUrl,
                        type = searchCatalog.type,
                        catalogId = searchCatalog.id,
                        search = query,
                        maxItems = 10,
                    )
                }.onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
            }
            if (page != null && page.items.isNotEmpty()) {
                candidates += page.items
                // Stop early if we already found a strong exact match
                if (candidates.any { normalizeTitleForMatch(it.name) == normalizeTitleForMatch(query) }) {
                    break
                }
            }
        }
        return candidates
    }

    private suspend fun searchCinemeta(
        query: String,
        type: String,
    ): List<MetaPreview> = withTimeoutOrNull(METADATA_SEARCH_TIMEOUT_MS) {
        runCatching {
            fetchCatalogPage(
                manifestUrl = CINEMETA_MANIFEST_URL,
                type = type,
                catalogId = "top",
                search = query,
                maxItems = 10,
            ).items
        }.onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())
    } ?: emptyList()

    private fun normalizeTitleForMatch(value: String): String =
        value
            .lowercase()
            .replace(Regex("""[^a-z0-9]+"""), " ")
            .trim()

    private fun extractYear(releaseInfo: String?): Int? {
        if (releaseInfo.isNullOrBlank()) return null
        return Regex("""\b((?:19|20)\d{2})\b""").find(releaseInfo)?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun buildFallbackLocalMetaId(parsed: ParsedLocalMedia): String {
        val slug = normalizeTitleForMatch(parsed.displayTitle).replace(' ', '-')
        val yearPart = parsed.year?.let { "-$it" }.orEmpty()
        return "local:${parsed.contentType}:$slug$yearPart"
    }

    private fun buildLocalDownloadId(localFileUri: String, fileName: String): String {
        val hash = "$localFileUri|$fileName".hashCode().toUInt().toString(16)
        return "local_$hash"
    }
}
