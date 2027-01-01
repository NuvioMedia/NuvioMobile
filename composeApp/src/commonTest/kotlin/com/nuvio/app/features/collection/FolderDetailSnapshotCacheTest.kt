package com.nuvio.app.features.collection

import com.nuvio.app.features.home.MetaPreview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class FolderDetailSnapshotCacheTest {

    @Test
    fun returnsCachedSnapshotWhenFingerprintMatchesWithinTtl() {
        val timeSource = TestTimeSource()
        val cache = FolderDetailSnapshotCache(maxEntries = 4, ttl = 10.minutes, timeSource = timeSource)
        val key = FolderDetailCacheKey("col-1", "folder-1")
        val fingerprint = sampleFingerprint()
        val tabs = listOf(completedTmdbTab("Popular"))

        cache.put(key, fingerprint, tabs)
        timeSource += 5.minutes

        val restored = cache.get(key, fingerprint)
        assertNotNull(restored)
        assertEquals(1, restored.tabs.size)
        assertEquals("Popular", restored.tabs.single().label)
        assertEquals(listOf("tmdb:1"), restored.tabs.single().items.map { it.id })
    }

    @Test
    fun expiresSnapshotAfterTtlElapses() {
        val timeSource = TestTimeSource()
        val cache = FolderDetailSnapshotCache(maxEntries = 4, ttl = 10.minutes, timeSource = timeSource)
        val key = FolderDetailCacheKey("col-1", "folder-1")
        val fingerprint = sampleFingerprint()

        cache.put(key, fingerprint, listOf(completedTmdbTab("Popular")))
        timeSource += 10.minutes + 1.seconds

        assertNull(cache.get(key, fingerprint))
    }

    @Test
    fun invalidatesSnapshotWhenFingerprintChanges() {
        val timeSource = TestTimeSource()
        val cache = FolderDetailSnapshotCache(maxEntries = 4, ttl = 10.minutes, timeSource = timeSource)
        val key = FolderDetailCacheKey("col-1", "folder-1")
        val fingerprint = sampleFingerprint(tmdbLanguage = "en-US", hideUnreleasedContent = false)

        cache.put(key, fingerprint, listOf(completedTmdbTab("Popular")))

        assertNull(cache.get(key, fingerprint.copy(tmdbLanguage = "es-ES")))
        cache.put(key, fingerprint, listOf(completedTmdbTab("Popular")))
        assertNull(cache.get(key, fingerprint.copy(hideUnreleasedContent = true, todayIsoDate = "2026-12-13")))
        cache.put(key, fingerprint, listOf(completedTmdbTab("Popular")))
        assertNull(cache.get(key, fingerprint.copy(posterPattern = "https://rpdb.example/{id}")))
    }

    @Test
    fun evictsLeastRecentlyUsedFolderWhenOverCapacity() {
        val timeSource = TestTimeSource()
        val cache = FolderDetailSnapshotCache(maxEntries = 2, ttl = 10.minutes, timeSource = timeSource)
        val keyA = FolderDetailCacheKey("col-1", "folder-a")
        val keyB = FolderDetailCacheKey("col-1", "folder-b")
        val keyC = FolderDetailCacheKey("col-1", "folder-c")
        val fpA = sampleFingerprint(folderId = "folder-a")
        val fpB = sampleFingerprint(folderId = "folder-b")
        val fpC = sampleFingerprint(folderId = "folder-c")

        cache.put(keyA, fpA, listOf(completedTmdbTab("A")))
        cache.put(keyB, fpB, listOf(completedTmdbTab("B")))
        // Touch A so B becomes least recently used.
        assertNotNull(cache.get(keyA, fpA))

        cache.put(keyC, fpC, listOf(completedTmdbTab("C")))

        assertNotNull(cache.get(keyA, fpA))
        assertNull(cache.get(keyB, fpB))
        assertNotNull(cache.get(keyC, fpC))
    }

    @Test
    fun skipsCachingWhenNoSourceTabFinishedWithoutError() {
        val timeSource = TestTimeSource()
        val cache = FolderDetailSnapshotCache(maxEntries = 4, ttl = 10.minutes, timeSource = timeSource)
        val key = FolderDetailCacheKey("col-1", "folder-1")
        val fingerprint = sampleFingerprint()

        val allStillLoading = listOf(
            FolderTab(label = "All", isAllTab = true, isLoading = true),
            FolderTab(label = "Tab 1", source = tmdbSource(), isLoading = true),
            FolderTab(label = "Tab 2", source = tmdbSource(), isLoading = false, error = "timeout"),
        )
        cache.put(key, fingerprint, allStillLoading)

        assertNull(cache.get(key, fingerprint))
    }

    @Test
    fun preservesPartialCompletedTabsAndMarksUnfinishedOrErroredTabsForReload() {
        val timeSource = TestTimeSource()
        val cache = FolderDetailSnapshotCache(maxEntries = 4, ttl = 10.minutes, timeSource = timeSource)
        val key = FolderDetailCacheKey("col-1", "folder-1")
        val fingerprint = sampleFingerprint()

        val tabs = listOf(
            FolderTab(label = "All", isAllTab = true, isLoading = true, isLoadingMore = true),
            completedTmdbTab("Loaded").copy(isLoadingMore = true),
            FolderTab(label = "Still Loading", source = tmdbSource(), isLoading = true),
            FolderTab(label = "Failed", source = tmdbSource(), isLoading = false, error = "HTTP 500"),
            FolderTab(label = "Missing Addon", source = CollectionSource(provider = "addon", addonId = "missing"), manifestUrl = null, isLoading = false, error = "Addon not found"),
        )
        cache.put(key, fingerprint, tabs)

        val restored = assertNotNull(cache.get(key, fingerprint))
        assertEquals(listOf(false, false, false, false, false), restored.tabs.map { it.isLoadingMore })
        assertEquals(listOf(2, 3), pendingReloadTabIndices(restored.tabs))
    }

    @Test
    fun removeCollectionEvictsOnlyMatchingCollectionEntries() {
        val timeSource = TestTimeSource()
        val cache = FolderDetailSnapshotCache(maxEntries = 4, ttl = 10.minutes, timeSource = timeSource)
        val key1 = FolderDetailCacheKey("col-1", "f-1")
        val key2 = FolderDetailCacheKey("col-2", "f-2")
        val fp1 = sampleFingerprint(folderId = "f-1")
        val fp2 = sampleFingerprint(folderId = "f-2")

        cache.put(key1, fp1, listOf(completedTmdbTab("One")))
        cache.put(key2, fp2, listOf(completedTmdbTab("Two")))
        cache.removeCollection("col-1")

        assertNull(cache.get(key1, fp1))
        assertNotNull(cache.get(key2, fp2))
    }

    private fun tmdbSource() = CollectionSource(
        provider = "tmdb",
        tmdbSourceType = TmdbCollectionSourceType.DISCOVER.name,
        title = "Popular",
        mediaType = TmdbCollectionMediaType.MOVIE.name,
    )

    private fun completedTmdbTab(label: String) = FolderTab(
        label = label,
        typeLabel = "TMDB",
        source = tmdbSource(),
        type = "movie",
        catalogId = "tmdb_discover_movie",
        items = listOf(MetaPreview(id = "tmdb:1", type = "movie", name = "Sample")),
        isLoading = false,
    )

    private fun sampleFingerprint(
        folderId: String = "folder-1",
        tmdbLanguage: String? = "en-US",
        hideUnreleasedContent: Boolean = false,
    ) = FolderDetailCacheFingerprint(
        collectionTitle = "Streaming Services",
        viewMode = FolderViewMode.FOLLOW_LAYOUT,
        showAllTab = true,
        folder = CollectionFolder(id = folderId, title = "Netflix", sources = listOf(tmdbSource())),
        showCatalogType = true,
        hideUnreleasedContent = hideUnreleasedContent,
        todayIsoDate = if (hideUnreleasedContent) "2026-12-13" else null,
        tmdbLanguage = tmdbLanguage,
        tmdbApiKey = "test-key",
        posterPattern = "",
        addonSourceSignatures = emptyList(),
    )
}
