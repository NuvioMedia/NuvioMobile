package com.nuvio.app.features.collection

import co.touchlab.kermit.Logger
import com.nuvio.app.core.i18n.localizedMediaTypeLabel
import com.nuvio.app.core.poster.CustomPosterScreen
import com.nuvio.app.core.poster.CustomPosterUrlRepository
import com.nuvio.app.core.poster.withCustomPosterUrls
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.catalog.CATALOG_PAGE_SIZE
import com.nuvio.app.features.catalog.CatalogPage
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.catalog.fetchCatalogPage
import com.nuvio.app.features.catalog.mergeCatalogItems
import com.nuvio.app.features.catalog.nextCatalogPaginationState
import com.nuvio.app.features.catalog.supportsPagination
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.filterReleasedItems
import com.nuvio.app.features.home.stableKey
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.tmdb.normalizeTmdbLanguage
import com.nuvio.app.features.trakt.TraktPublicListSourceResolver
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.collections_folder_addon_not_found
import nuvio.composeapp.generated.resources.collections_folder_trakt_movie_list
import nuvio.composeapp.generated.resources.collections_folder_trakt_series_list
import nuvio.composeapp.generated.resources.collections_tab_all
import nuvio.composeapp.generated.resources.home_catalog_default_title
import org.jetbrains.compose.resources.getString
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

data class FolderTab(
    val label: String,
    val typeLabel: String = "",
    val source: CollectionSource? = null,
    val sourceKey: String? = null,
    val manifestUrl: String? = null,
    val type: String = "",
    val catalogId: String = "",
    val genre: String? = null,
    val supportsPagination: Boolean = false,
    val items: List<MetaPreview> = emptyList(),
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    val nextSkip: Int? = null,
    val consecutiveDuplicatePages: Int = 0,
    val error: String? = null,
    val isAllTab: Boolean = false,
) {
    val canLoadMore: Boolean
        get() = supportsPagination && nextSkip != null
}

data class FolderDetailUiState(
    val folder: CollectionFolder? = null,
    val collectionTitle: String = "",
    val viewMode: FolderViewMode = FolderViewMode.TABBED_GRID,
    val tabs: List<FolderTab> = emptyList(),
    val selectedTabIndex: Int = 0,
    val isLoading: Boolean = true,
    val showAllTab: Boolean = true,
) {
    val selectedTab: FolderTab?
        get() = tabs.getOrNull(selectedTabIndex)

    val selectedTabCanLoadMore: Boolean
        get() {
            val currentTab = selectedTab ?: return false
            return if (currentTab.isAllTab) {
                tabs.any { !it.isAllTab && it.canLoadMore }
            } else {
                currentTab.canLoadMore
            }
        }

    val selectedTabIsLoadingMore: Boolean
        get() {
            val currentTab = selectedTab ?: return false
            return if (currentTab.isAllTab) {
                tabs.any { !it.isAllTab && it.isLoadingMore }
            } else {
                currentTab.isLoadingMore
            }
        }
}

internal data class FolderDetailCacheKey(
    val collectionId: String,
    val folderId: String,
)

internal data class FolderDetailCacheFingerprint(
    val collectionTitle: String,
    val viewMode: FolderViewMode,
    val showAllTab: Boolean,
    val folder: CollectionFolder,
    val showCatalogType: Boolean,
    val hideUnreleasedContent: Boolean,
    val todayIsoDate: String?,
    val tmdbLanguage: String?,
    val tmdbApiKey: String?,
    val posterPattern: String,
    val addonSourceSignatures: List<String>,
)

internal data class CachedFolderDetail(
    val fingerprint: FolderDetailCacheFingerprint,
    val tabs: List<FolderTab>,
    val savedAt: TimeMark,
)

internal class FolderDetailSnapshotCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val ttl: Duration = DEFAULT_TTL,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val lock = SynchronizedObject()
    private val entries = linkedMapOf<FolderDetailCacheKey, CachedFolderDetail>()

    fun put(
        key: FolderDetailCacheKey,
        fingerprint: FolderDetailCacheFingerprint,
        tabs: List<FolderTab>,
    ) {
        val sanitizedTabs = sanitizeTabsForCache(tabs) ?: return
        synchronized(lock) {
            entries.remove(key)
            entries[key] = CachedFolderDetail(
                fingerprint = fingerprint,
                tabs = sanitizedTabs,
                savedAt = timeSource.markNow(),
            )
            while (entries.size > maxEntries) {
                val eldestKey = entries.keys.firstOrNull() ?: break
                entries.remove(eldestKey)
            }
        }
    }

    fun get(
        key: FolderDetailCacheKey,
        fingerprint: FolderDetailCacheFingerprint,
    ): CachedFolderDetail? = synchronized(lock) {
        val entry = entries[key] ?: return@synchronized null
        if (entry.savedAt.elapsedNow() > ttl || entry.fingerprint != fingerprint) {
            entries.remove(key)
            return@synchronized null
        }
        // Refresh LRU order on hit.
        entries.remove(key)
        entries[key] = entry
        entry
    }

    fun removeCollection(collectionId: String) {
        synchronized(lock) {
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().key.collectionId == collectionId) {
                    iterator.remove()
                }
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 10
        val DEFAULT_TTL: Duration = 10.minutes
    }
}

internal fun sanitizeTabsForCache(tabs: List<FolderTab>): List<FolderTab>? {
    val hasCompletedSourceTab = tabs.any { !it.isAllTab && !it.isLoading && it.error == null }
    if (!hasCompletedSourceTab) return null
    return tabs.map { it.copy(isLoadingMore = false) }
}

internal fun pendingReloadTabIndices(tabs: List<FolderTab>): List<Int> =
    tabs.mapIndexedNotNull { index, tab ->
        if (tab.isAllTab) return@mapIndexedNotNull null
        val canLoad = tab.source?.isTmdb == true || tab.source?.isTrakt == true || tab.manifestUrl != null
        val needsLoad = tab.isLoading || (tab.error != null && canLoad)
        index.takeIf { needsLoad && canLoad }
    }

object FolderDetailRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("FolderDetailRepository")

    private val _uiState = MutableStateFlow(FolderDetailUiState())
    val uiState: StateFlow<FolderDetailUiState> = _uiState.asStateFlow()

    private val snapshotCache = FolderDetailSnapshotCache()
    private val loadJobs = mutableMapOf<Int, Job>()
    private var activeCollectionId: String? = null
    private var activeFolderId: String? = null
    private var activeFingerprint: FolderDetailCacheFingerprint? = null
    private val activeLoadGeneration = atomic(0L)

    fun initialize(collectionId: String, folderId: String) {
        val collection = CollectionRepository.getCollection(collectionId)
        val folder = collection?.folders?.find { it.id == folderId }
        val homeSettings = HomeCatalogSettingsRepository.snapshot()
        val showCatalogType = homeSettings.showCatalogType
        val addons = AddonRepository.uiState.value.addons
        val fingerprint = if (collection != null && folder != null) {
            buildCacheFingerprint(
                collection = collection,
                folder = folder,
                showCatalogType = showCatalogType,
                hideUnreleasedContent = homeSettings.hideUnreleasedContent,
                addons = addons,
            )
        } else {
            null
        }

        val current = _uiState.value
        if (
            fingerprint != null &&
            activeCollectionId == collectionId &&
            activeFolderId == folderId &&
            activeFingerprint == fingerprint &&
            current.folder?.id == folderId &&
            current.tabs.isNotEmpty()
        ) {
            return
        }

        clear()
        activeCollectionId = collectionId
        activeFolderId = folderId
        activeFingerprint = fingerprint
        val generation = activeLoadGeneration.incrementAndGet()

        if (collection == null || folder == null || fingerprint == null) {
            _uiState.value = FolderDetailUiState(isLoading = false)
            return
        }

        val sources = folder.resolvedSources
        val showAll = collection.showAllTab && sources.size > 1
        val cacheKey = FolderDetailCacheKey(collectionId = collectionId, folderId = folderId)
        val cached = snapshotCache.get(cacheKey, fingerprint)
        if (cached != null) {
            val pendingIndices = pendingReloadTabIndices(cached.tabs)
            _uiState.value = FolderDetailUiState(
                folder = folder,
                collectionTitle = collection.title,
                viewMode = collection.folderViewMode,
                tabs = cached.tabs,
                selectedTabIndex = 0,
                isLoading = pendingIndices.isNotEmpty(),
                showAllTab = showAll,
            )
            pendingIndices.forEach { tabIndex ->
                loadTabPage(tabIndex, reset = true, generation = generation)
            }
            return
        }

        val tabs = buildList {
            if (showAll) {
                add(
                    FolderTab(
                        label = runBlocking { getString(Res.string.collections_tab_all) },
                        isAllTab = true,
                        isLoading = true,
                    ),
                )
            }
            sources.forEachIndexed { sourceIndex, source ->
                if (source.isTmdb) {
                    val mediaType = TmdbCollectionMediaType.fromString(source.mediaType)
                    val type = if (mediaType == TmdbCollectionMediaType.TV) "series" else "movie"
                    add(
                        FolderTab(
                            label = source.title?.takeIf { it.isNotBlank() } ?: "TMDB",
                            typeLabel = "TMDB",
                            source = source,
                            sourceKey = source.catalogRouteKey(),
                            type = type,
                            catalogId = tmdbCatalogId(source),
                            supportsPagination = source.tmdbSourceType !in setOf(
                                TmdbCollectionSourceType.COLLECTION.name,
                                TmdbCollectionSourceType.PERSON.name,
                                TmdbCollectionSourceType.DIRECTOR.name,
                            ),
                            isLoading = true,
                        ),
                    )
                } else if (source.isTrakt) {
                    val mediaType = TmdbCollectionMediaType.fromString(source.mediaType)
                    val type = if (mediaType == TmdbCollectionMediaType.TV) "series" else "movie"
                    val typeLabel = runBlocking {
                        getString(
                            if (mediaType == TmdbCollectionMediaType.TV) {
                                Res.string.collections_folder_trakt_series_list
                            } else {
                                Res.string.collections_folder_trakt_movie_list
                            },
                        )
                    }
                    add(
                        FolderTab(
                            label = source.title?.takeIf { it.isNotBlank() } ?: "Trakt",
                            typeLabel = typeLabel,
                            source = source,
                            sourceKey = source.catalogRouteKey(),
                            type = type,
                            catalogId = traktCatalogId(source),
                            supportsPagination = true,
                            isLoading = true,
                        ),
                    )
                } else {
                    val catalogSource = source.addonCatalogSource() ?: return@forEachIndexed
                    val resolvedCatalog = addons.findCollectionCatalog(catalogSource)
                    val addon = resolvedCatalog?.addon
                    val catalog = resolvedCatalog?.catalog
                    val typeLabel = localizedMediaTypeLabel(catalogSource.type)
                    add(
                        FolderTab(
                            label = folderCatalogTabLabel(
                                catalogName = catalog?.name ?: catalogSource.catalogId,
                                typeLabel = typeLabel,
                                genre = catalogSource.genre,
                                showCatalogType = showCatalogType,
                                withType = { name, type ->
                                    runBlocking { getString(Res.string.home_catalog_default_title, name, type) }
                                },
                            ),
                            typeLabel = typeLabel,
                            source = source,
                            sourceKey = source.catalogRouteKey(),
                            manifestUrl = addon?.manifestUrl,
                            type = catalogSource.type,
                            catalogId = catalogSource.catalogId,
                            genre = catalogSource.genre,
                            supportsPagination = catalog?.supportsPagination() == true,
                            isLoading = true,
                        ),
                    )
                }
            }
        }

        _uiState.value = FolderDetailUiState(
            folder = folder,
            collectionTitle = collection.title,
            viewMode = collection.folderViewMode,
            tabs = tabs,
            selectedTabIndex = 0,
            isLoading = true,
            showAllTab = showAll,
        )

        // Load catalog data for each source
        sources.forEachIndexed { sourceIndex, source ->
            val tabIndex = if (showAll) sourceIndex + 1 else sourceIndex
            val catalogSource = source.addonCatalogSource()
            val resolvedCatalog = catalogSource?.let { addons.findCollectionCatalog(it) }
            if (!source.isTmdb && !source.isTrakt && resolvedCatalog == null) {
                updateTab(tabIndex, generation) {
                    it.copy(
                        isLoading = false,
                        error = runBlocking {
                            getString(Res.string.collections_folder_addon_not_found, catalogSource?.addonId.orEmpty())
                        },
                    )
                }
                return@forEachIndexed
            }

            loadTabPage(tabIndex, reset = true, generation = generation)
        }

        // If no sources, mark as done
        if (sources.isEmpty()) {
            _uiState.value = _uiState.value.copy(isLoading = false)
        }
    }

    fun selectTab(index: Int) {
        _uiState.update { it.copy(selectedTabIndex = index) }
    }

    fun clear() {
        snapshotActiveFolder()
        activeLoadGeneration.incrementAndGet()
        loadJobs.values.forEach { it.cancel() }
        loadJobs.clear()
        activeCollectionId = null
        activeFolderId = null
        activeFingerprint = null
        _uiState.value = FolderDetailUiState()
    }

    fun clearCache() {
        snapshotCache.clear()
        activeLoadGeneration.incrementAndGet()
        loadJobs.values.forEach { it.cancel() }
        loadJobs.clear()
        activeCollectionId = null
        activeFolderId = null
        activeFingerprint = null
        _uiState.value = FolderDetailUiState()
    }

    fun invalidateCollection(collectionId: String) {
        snapshotCache.removeCollection(collectionId)
    }

    fun loadMoreSelectedTab() {
        val current = _uiState.value
        val selectedTab = current.selectedTab ?: return
        val generation = activeLoadGeneration.value
        if (selectedTab.isAllTab) {
            current.tabs.forEachIndexed { index, tab ->
                if (!tab.isAllTab && tab.canLoadMore && !tab.isLoading && !tab.isLoadingMore) {
                    loadTabPage(index, reset = false, generation = generation)
                }
            }
            return
        }

        if (selectedTab.canLoadMore && !selectedTab.isLoading && !selectedTab.isLoadingMore) {
            loadTabPage(current.selectedTabIndex, reset = false, generation = generation)
        }
    }

    private fun snapshotActiveFolder() {
        val collectionId = activeCollectionId ?: return
        val folderId = activeFolderId ?: return
        val fingerprint = activeFingerprint ?: return
        val tabs = _uiState.value.tabs
        if (tabs.isEmpty()) return
        snapshotCache.put(
            key = FolderDetailCacheKey(collectionId = collectionId, folderId = folderId),
            fingerprint = fingerprint,
            tabs = tabs,
        )
    }

    private fun buildCacheFingerprint(
        collection: Collection,
        folder: CollectionFolder,
        showCatalogType: Boolean,
        hideUnreleasedContent: Boolean,
        addons: List<ManagedAddon>,
    ): FolderDetailCacheFingerprint {
        val sources = folder.resolvedSources
        val hasTmdbSource = sources.any { it.isTmdb }
        val tmdbLanguage = if (hasTmdbSource) {
            normalizeTmdbLanguage(TmdbSettingsRepository.snapshot().language)
        } else {
            null
        }
        val tmdbApiKey = if (hasTmdbSource) {
            TmdbSettingsRepository.effectiveApiKey()
        } else {
            null
        }
        val posterPattern = CustomPosterUrlRepository.let { repo ->
            repo.ensureLoaded()
            repo.patternForScreen(CustomPosterScreen.COLLECTIONS)
        }
        val addonSourceSignatures = sources.mapNotNull { source ->
            val catalogSource = source.addonCatalogSource() ?: return@mapNotNull null
            val resolved = addons.findCollectionCatalog(catalogSource)
            "${resolved?.addon?.manifestUrl.orEmpty()}|${resolved?.catalog?.name.orEmpty()}|${resolved?.catalog?.supportsPagination() == true}"
        }
        return FolderDetailCacheFingerprint(
            collectionTitle = collection.title,
            viewMode = collection.folderViewMode,
            showAllTab = collection.showAllTab && sources.size > 1,
            folder = folder,
            showCatalogType = showCatalogType,
            hideUnreleasedContent = hideUnreleasedContent,
            todayIsoDate = if (hideUnreleasedContent) CurrentDateProvider.todayIsoDate() else null,
            tmdbLanguage = tmdbLanguage,
            tmdbApiKey = tmdbApiKey,
            posterPattern = posterPattern,
            addonSourceSignatures = addonSourceSignatures,
        )
    }

    private fun updateTab(index: Int, generation: Long, transform: (FolderTab) -> FolderTab) {
        if (generation != activeLoadGeneration.value) return
        _uiState.update { current ->
            if (generation != activeLoadGeneration.value) return@update current
            val updatedTabs = current.tabs.toMutableList()
            if (index !in updatedTabs.indices) return@update current
            updatedTabs[index] = transform(updatedTabs[index])

            val allDone = updatedTabs.none { !it.isAllTab && it.isLoading }
            current.copy(
                tabs = updatedTabs,
                isLoading = !allDone,
            )
        }
    }

    private fun loadTabPage(index: Int, reset: Boolean, generation: Long) {
        val currentTab = _uiState.value.tabs.getOrNull(index) ?: return
        val requestedSkip = if (reset) 0 else currentTab.nextSkip ?: return
        val currentSource = currentTab.source
        if (
            currentSource?.isTmdb != true &&
            currentSource?.isTrakt != true &&
            currentTab.manifestUrl == null
        ) return

        updateTab(index, generation) { tab ->
            if (reset) {
                tab.copy(
                    items = emptyList(),
                    isLoading = true,
                    isLoadingMore = false,
                    nextSkip = null,
                    consecutiveDuplicatePages = 0,
                    error = null,
                )
            } else {
                tab.copy(
                    isLoadingMore = true,
                    error = null,
                )
            }
        }

        loadJobs.remove(index)?.cancel()
        val job = scope.launch {
            runCatching {
                val source = currentTab.source
                when {
                    source?.isTmdb == true -> TmdbCollectionSourceResolver.resolve(
                        source = source,
                        page = if (reset) 1 else requestedSkip,
                    )

                    source?.isTrakt == true -> TraktPublicListSourceResolver.resolve(
                        source = source,
                        page = if (reset) 1 else requestedSkip,
                    )

                    else -> fetchCatalogPage(
                        manifestUrl = requireNotNull(currentTab.manifestUrl),
                        type = currentTab.type,
                        catalogId = currentTab.catalogId,
                        genre = currentTab.genre,
                        skip = requestedSkip.takeIf { it > 0 },
                    )
                }.withUnreleasedFilter()
            }.onSuccess { page ->
                if (generation != activeLoadGeneration.value) return@onSuccess
                val posterPattern = CustomPosterUrlRepository.let { repo ->
                    repo.ensureLoaded()
                    repo.patternForScreen(CustomPosterScreen.COLLECTIONS)
                }
                // A cancelled load must not touch the tabs, which can belong to another folder by now.
                ensureActive()
                updateTab(index, generation) { tab ->
                    val mergedItems = if (reset) {
                        page.items
                    } else {
                        mergeCatalogItems(tab.items, page.items)
                    }.withCustomPosterUrls(posterPattern)
                    val supportsPagination = tab.supportsPagination || page.rawItemCount >= CATALOG_PAGE_SIZE
                    val loadedNewItems = reset || mergedItems.size > tab.items.size
                    val paginationState = nextCatalogPaginationState(
                        supportsPagination = supportsPagination,
                        requestedSkip = requestedSkip,
                        page = page,
                        loadedNewItems = loadedNewItems,
                        consecutiveDuplicatePages = if (reset) 0 else tab.consecutiveDuplicatePages,
                    )
                    tab.copy(
                        items = mergedItems,
                        supportsPagination = supportsPagination,
                        isLoading = false,
                        isLoadingMore = false,
                        nextSkip = paginationState.nextSkip,
                        consecutiveDuplicatePages = paginationState.consecutiveDuplicatePages,
                        error = null,
                    )
                }
                rebuildAllTab(generation)
            }.onFailure { error ->
                ensureActive()
                if (generation != activeLoadGeneration.value) return@onFailure
                log.e(error) { "Failed to load source ${currentTab.catalogId}" }
                updateTab(index, generation) { tab ->
                    tab.copy(
                        isLoading = false,
                        isLoadingMore = false,
                        // Keeping the page would make the grid request it again at once, without end.
                        nextSkip = null,
                        error = error.message,
                    )
                }
                rebuildAllTab(generation)
            }
        }
        loadJobs[index] = job
    }

    // Several sources can finish at once, so this must not write back tabs it read earlier.
    private fun rebuildAllTab(generation: Long) = _uiState.update {
        if (generation == activeLoadGeneration.value) it.withRebuiltAllTab() else it
    }

    private fun FolderDetailUiState.withRebuiltAllTab(): FolderDetailUiState {
        if (!showAllTab) return this
        val sourceTabs = tabs.filter { !it.isAllTab }

        // Round-robin merge
        val merged = mutableListOf<MetaPreview>()
        val seenKeys = mutableSetOf<String>()
        val iterators = sourceTabs.map { it.items.iterator() }
        var hasMore = true
        while (hasMore) {
            hasMore = false
            for (iterator in iterators) {
                if (iterator.hasNext()) {
                    val item = iterator.next()
                    if (seenKeys.add(item.stableKey())) {
                        merged.add(item)
                    }
                    hasMore = true
                }
            }
        }

        val updatedTabs = tabs.toMutableList()
        val allTabIndex = updatedTabs.indexOfFirst { it.isAllTab }
        if (allTabIndex >= 0) {
            val hasInitialLoads = sourceTabs.any { it.isLoading }
            val hasLoadMore = sourceTabs.any { it.isLoadingMore }
            val errorMessage = sourceTabs.firstOrNull { it.error != null }?.error
            updatedTabs[allTabIndex] = updatedTabs[allTabIndex].copy(
                items = merged,
                isLoading = hasInitialLoads,
                isLoadingMore = hasLoadMore,
                error = errorMessage.takeIf { merged.isEmpty() },
            )
        }
        return copy(tabs = updatedTabs)
    }

    fun getCatalogSectionsForRows(): List<HomeCatalogSection> {
        val current = _uiState.value
        val folder = current.folder ?: return emptyList()
        val collectionId = activeCollectionId ?: return emptyList()

        return current.tabs.filter { !it.isAllTab && it.items.isNotEmpty() }.mapNotNull { tab ->
            val directSource = tab.source?.let { it.isTmdb || it.isTrakt } == true
            val target = if (directSource) {
                val sourceKey = tab.sourceKey ?: return@mapNotNull null
                CatalogTarget.CollectionSource(
                    collectionId = collectionId,
                    folderId = folder.id,
                    sourceKey = sourceKey,
                    contentType = tab.type,
                    supportsPagination = tab.supportsPagination,
                )
            } else {
                val manifestUrl = tab.manifestUrl ?: return@mapNotNull null
                CatalogTarget.Addon(
                    manifestUrl = manifestUrl,
                    contentType = tab.type,
                    catalogId = tab.catalogId,
                    genre = tab.genre,
                    supportsPagination = tab.supportsPagination,
                )
            }
            HomeCatalogSection(
                key = "folder_${folder.id}_${tab.label}",
                title = tab.label,
                subtitle = tab.typeLabel,
                addonName = "",
                target = target,
                items = tab.items,
                availableItemCount = tab.items.size,
                hasMore = tab.canLoadMore,
            )
        }
    }
}

private fun Boolean?.orFalse(): Boolean = this == true

private fun CatalogPage.withUnreleasedFilter(): CatalogPage {
    if (!HomeCatalogSettingsRepository.snapshot().hideUnreleasedContent) return this
    val filteredItems = items.filterReleasedItems(CurrentDateProvider.todayIsoDate())
    return if (filteredItems.size == items.size) this else copy(items = filteredItems)
}

private fun tmdbCatalogId(source: CollectionSource): String =
    buildString {
        append("tmdb_")
        append(source.tmdbSourceType?.lowercase().orEmpty())
        source.tmdbId?.let {
            append("_")
            append(it)
        }
        append("_")
        append(source.mediaType?.lowercase().orEmpty())
    }

private fun traktCatalogId(source: CollectionSource): String =
    listOf(
        "trakt",
        "list",
        source.traktListId?.toString().orEmpty(),
        source.mediaType?.lowercase().orEmpty(),
        TraktListSort.normalize(source.sortBy),
        TraktSortHow.normalize(source.sortHow),
    ).joinToString("_")

/**
 * A folder tab's label: the catalog name and its genre, followed by the type when "Show catalog
 * type" is on. [withType] formats it like a home row title ("Popular · Drama - Movies"), as NuvioTV
 * does in folders.
 */
internal fun folderCatalogTabLabel(
    catalogName: String,
    typeLabel: String,
    genre: String?,
    showCatalogType: Boolean,
    withType: (name: String, type: String) -> String,
): String {
    val name = if (genre != null) "$catalogName · $genre" else catalogName
    return if (showCatalogType && typeLabel.isNotBlank()) withType(name, typeLabel) else name
}
