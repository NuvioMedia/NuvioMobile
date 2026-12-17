package com.nuvio.app.features.home

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HomeCatalogAddonsOrderTest {
    private val owners = mapOf(
        "a1" to "A",
        "a2" to "A",
        "a3" to "A",
        "b1" to "B",
        "b2" to "B",
        "c1" to "C",
    )
    private val addonKeys = listOf("a1", "a2", "a3", "b1", "b2", "c1")

    @Test
    fun withoutASavedOrderCatalogsFollowTheAddonsAndCollectionsGoLast() {
        assertEquals(
            addonKeys + listOf("collection_x"),
            followAddonsOrderKeys(addonKeys, listOf("collection_x"), emptyList(), owners::get),
        )
    }

    @Test
    fun aCustomCatalogOrderIsReplacedByTheAddonOrder() {
        assertEquals(
            addonKeys,
            followAddonsOrderKeys(
                addonKeys = addonKeys,
                collectionKeys = emptyList(),
                referenceOrderKeys = listOf("c1", "b2", "a1", "b1", "a3", "a2"),
                ownerOf = owners::get,
            ),
        )
    }

    @Test
    fun aCollectionKeepsItsPlaceBetweenAddons() {
        assertEquals(
            listOf("a1", "a2", "a3", "collection_x", "b1", "b2", "c1"),
            followAddonsOrderKeys(
                addonKeys = addonKeys,
                collectionKeys = listOf("collection_x"),
                referenceOrderKeys = listOf("a1", "a2", "a3", "collection_x", "b1", "b2", "c1"),
                ownerOf = owners::get,
            ),
        )
    }

    @Test
    fun aCollectionInsideAnAddonMovesToTheEndOfThatAddon() {
        assertEquals(
            listOf("a1", "a2", "a3", "collection_x", "b1", "b2", "c1"),
            followAddonsOrderKeys(
                addonKeys = addonKeys,
                collectionKeys = listOf("collection_x"),
                referenceOrderKeys = listOf("a1", "collection_x", "a2", "a3", "b1", "b2", "c1"),
                ownerOf = owners::get,
            ),
        )
    }

    @Test
    fun aCollectionAtTheTopStaysAtTheTop() {
        assertEquals(
            listOf("collection_x") + addonKeys,
            followAddonsOrderKeys(
                addonKeys = addonKeys,
                collectionKeys = listOf("collection_x"),
                referenceOrderKeys = listOf("collection_x", "b1", "a1"),
                ownerOf = owners::get,
            ),
        )
    }

    @Test
    fun aCollectionMovesOverAWholeAddon() {
        val order = listOf("a1", "a2", "a3", "collection_x", "b1", "b2", "c1")

        assertEquals(
            listOf("a1", "a2", "a3", "b1", "b2", "collection_x", "c1"),
            moveCollectionAcrossAddonBlock(order, "collection_x", 1, setOf("collection_x"), emptySet(), owners::get),
        )
        assertEquals(
            listOf("collection_x", "a1", "a2", "a3", "b1", "b2", "c1"),
            moveCollectionAcrossAddonBlock(order, "collection_x", -1, setOf("collection_x"), emptySet(), owners::get),
        )
    }

    @Test
    fun aCollectionDraggedOntoAnAddonPassesTheWholeAddon() {
        val order = listOf("collection_x", "a1", "a2", "a3", "b1")
        val expected = listOf("a1", "a2", "a3", "collection_x", "b1")

        assertEquals(
            expected,
            dragCollectionOverAddonBlock(order, "collection_x", "a1", setOf("collection_x"), emptySet(), owners::get),
        )
        assertEquals(
            listOf("collection_x", "a1", "a2", "a3", "b1"),
            dragCollectionOverAddonBlock(expected, "collection_x", "a3", setOf("collection_x"), emptySet(), owners::get),
        )
    }

    @Test
    fun aDraggedCollectionPassesASingleCatalogAddonAtOnce() {
        assertEquals(
            listOf("a1", "a2", "a3", "b1", "b2", "c1", "collection_x"),
            dragCollectionOverAddonBlock(
                listOf("a1", "a2", "a3", "b1", "b2", "collection_x", "c1"),
                "collection_x",
                "c1",
                setOf("collection_x"),
                emptySet(),
                owners::get,
            ),
        )
    }

    @Test
    fun twoDraggedCollectionsSwapPlaces() {
        assertEquals(
            listOf("a1", "collection_y", "collection_x", "b1"),
            dragCollectionOverAddonBlock(
                listOf("a1", "collection_x", "collection_y", "b1"),
                "collection_x",
                "collection_y",
                setOf("collection_x", "collection_y"),
                emptySet(),
                owners::get,
            ),
        )
    }

    @Test
    fun aCatalogOrAPinnedCollectionDoesNotMove() {
        val order = listOf("collection_p", "a1", "a2", "collection_x", "b1")
        val collections = setOf("collection_p", "collection_x")

        assertNull(moveCollectionAcrossAddonBlock(order, "a1", 1, collections, setOf("collection_p"), owners::get))
        assertNull(moveCollectionAcrossAddonBlock(order, "collection_p", 1, collections, setOf("collection_p"), owners::get))
        assertNull(
            moveCollectionAcrossAddonBlock(
                listOf("collection_x", "a1"),
                "collection_x",
                -1,
                collections,
                emptySet(),
                owners::get,
            ),
        )
    }
}
