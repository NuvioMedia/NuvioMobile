package com.nuvio.app.features.home

import com.nuvio.app.features.catalog.CatalogTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class HomeCatalogLoaderTest {
    private val requests = (1..6).map { id ->
        HomeCatalogDefinition(
            key = "addon:movie:$id",
            defaultTitle = "Row $id",
            catalogName = "Row $id",
            addonName = "Addon",
            manifestUrl = "https://example.com/manifest.json",
            type = "movie",
            catalogId = id.toString(),
            supportsPagination = false,
            descriptorSignature = "v1",
        )
    }
    private val settings = HomeCatalogSettingsSnapshot(
        heroEnabled = true,
        showCatalogType = false,
        hideUnreleasedContent = false,
        preferences = requests.associate { request ->
            request.key to HomeCatalogPreference(
                customTitle = "",
                enabled = true,
                heroSourceEnabled = request.catalogId == "4",
                order = request.catalogId.toInt(),
            )
        },
    )

    @Test
    fun slowCatalogDoesNotBlockTheFirstRowOrTheNextRequest() = runTest {
        val slow = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        val updates = mutableListOf<HomeCatalogUpdate>()
        var active = 0
        var peak = 0
        val job = launch {
            loadHomeCatalogs(requests, emptyMap(), settings, fetch = { request ->
                started += request.catalogId
                peak = maxOf(peak, ++active)
                if (request.catalogId == "4") slow.await() else delay(20)
                active--
                request.section()
            }, publish = { updates.add(it) })
        }

        runCurrent()
        assertEquals(listOf("1", "2", "3", "4"), started)
        advanceTimeBy(40)
        assertEquals(requests.map { it.catalogId }, started)
        assertTrue(updates.first().sections.isNotEmpty())
        advanceTimeBy(200)
        assertEquals(5, updates.last().sections.size)
        assertTrue(updates.all { it.isLoading && !it.heroSourcesResolved })
        assertEquals(4, peak)
        slow.complete(Unit)
        job.join()
        assertFalse(updates.last().isLoading)
        assertTrue(updates.last().heroSourcesResolved)
        assertEquals(6, updates.last().sections.size)
        assertEquals(5, updates[updates.lastIndex - 1].sections.size)
    }

    @Test
    fun aFullGroupOfFastRowsDoesNotWaitForAnotherCatalogOrATimer() = runTest {
        val updates = mutableListOf<HomeCatalogUpdate>()
        val job = launch {
            loadHomeCatalogs(requests, emptyMap(), settings, fetch = { request ->
                delay(10)
                request.section()
            }, publish = { updates.add(it) })
        }

        advanceTimeBy(11)
        assertEquals(4, updates.single().sections.size)
        assertTrue(updates.single().isLoading)
        job.join()
        assertEquals(6, updates.last().sections.size)
        assertFalse(updates.last().isLoading)
    }

    @Test
    fun emptyAndFailedResponsesCannotHoldBackLaterRowsOrEraseCachedData() = runTest {
        val slow = CompletableDeferred<Unit>()
        val updates = mutableListOf<HomeCatalogUpdate>()
        val cached = requests[3].section()
        val job = launch {
            loadHomeCatalogs(requests, mapOf(requests[3].cacheKey to cached), settings, fetch = { request ->
                when (request.catalogId) {
                    "1" -> request.section().copy(items = emptyList())
                    "2" -> {
                        slow.await()
                        error("higher priority")
                    }
                    "4" -> error("first to fail")
                    else -> {
                        delay(25)
                        request.section()
                    }
                }
            }, publish = { updates.add(it) })
        }
        advanceTimeBy(300)
        val partial = updates.last()
        assertTrue(partial.isLoading)
        assertTrue(partial.heroSourcesResolved)
        assertEquals(cached, partial.sections[requests[3].cacheKey])
        assertEquals(requests[5].section(), partial.sections[requests[5].cacheKey])
        slow.complete(Unit)
        job.join()
        assertEquals("higher priority", updates.last().errorMessage)
        assertFalse(updates.last().isLoading)
    }

    @Test
    fun firstUsableRowKeepsTheShortDeadlineAfterFailedAndEmptyResponses() = runTest {
        val updates = mutableListOf<HomeCatalogUpdate>()
        val slow = CompletableDeferred<Unit>()
        val job = launch {
            loadHomeCatalogs(requests.take(4), emptyMap(), settings, fetch = { request ->
                when (request.catalogId) {
                    "1" -> error("no response")
                    "2" -> request.section().copy(items = emptyList())
                    "3" -> {
                        delay(50)
                        request.section()
                    }
                    else -> {
                        slow.await()
                        request.section()
                    }
                }
            }, publish = { update ->
                updates.add(update)
                update.sections.values.any { it.items.isNotEmpty() }
            })
        }
        advanceTimeBy(75)
        assertEquals(requests[2].section(), updates.last().sections[requests[2].cacheKey])
        assertTrue(updates.last().isLoading)
        slow.complete(Unit)
        job.join()
    }

    @Test
    fun cancellationStopsOutstandingRequestsAndPendingPublication() = runTest {
        val updates = mutableListOf<HomeCatalogUpdate>()
        val stopped = mutableListOf<String>()
        val job = launch {
            loadHomeCatalogs(requests, emptyMap(), settings, fetch = { request ->
                if (request.catalogId.toInt() <= 2) request.section() else {
                    try {
                        awaitCancellation()
                    } finally {
                        stopped += request.catalogId
                    }
                }
            }, publish = { updates.add(it) })
        }
        runCurrent()
        job.cancelAndJoin()
        advanceTimeBy(500)
        assertEquals(listOf("3", "4", "5", "6"), stopped.sorted())
        assertTrue(updates.isEmpty())
    }

    @Test
    fun aSingleCatalogFinishesWithoutAnExtraLoadingUpdate() = runTest {
        val updates = mutableListOf<HomeCatalogUpdate>()
        loadHomeCatalogs(requests.take(1), emptyMap(), settings, fetch = { it.section() }, publish = { updates.add(it) })
        assertFalse(updates.single().isLoading)
        assertTrue(updates.single().heroSourcesResolved)
    }

    private fun HomeCatalogDefinition.section() = HomeCatalogSection(
        key = key,
        title = defaultTitle,
        subtitle = addonName,
        addonName = addonName,
        target = CatalogTarget.Addon(manifestUrl, type, catalogId, supportsPagination = false),
        items = listOf(MetaPreview(id = catalogId, type = type, name = defaultTitle)),
    )
}
