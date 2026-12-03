package com.nuvio.app.features.home

internal fun followAddonsOrderKeys(
    addonKeys: List<String>,
    collectionKeys: List<String>,
    referenceOrderKeys: List<String>,
    ownerOf: (String) -> String?,
): List<String> {
    val collectionKeySet = collectionKeys.toSet()
    if (referenceOrderKeys.isEmpty()) {
        return addonKeys + collectionKeys
    }
    val addonIndex = addonKeys.withIndex().associate { (index, key) -> key to index }
    val result = mutableListOf<String>()
    val added = HashSet<String>()
    var addonPointer = 0

    for (key in referenceOrderKeys) {
        if (key in collectionKeySet) {
            if (added.add(key)) result.add(key)
            continue
        }
        val targetIndex = addonIndex[key] ?: continue
        while (addonPointer <= targetIndex) {
            val addonKey = addonKeys[addonPointer]
            if (added.add(addonKey)) result.add(addonKey)
            addonPointer++
        }
    }
    while (addonPointer < addonKeys.size) {
        val addonKey = addonKeys[addonPointer]
        if (added.add(addonKey)) result.add(addonKey)
        addonPointer++
    }
    for (key in collectionKeys) {
        if (added.add(key)) result.add(key)
    }
    return moveCollectionsToAddonBoundaries(result, collectionKeySet, ownerOf)
}

internal fun moveCollectionAcrossAddonBlock(
    order: List<String>,
    key: String,
    direction: Int,
    collectionKeys: Set<String>,
    pinnedKeys: Set<String>,
    ownerOf: (String) -> String?,
): List<String>? {
    if (key !in collectionKeys || key in pinnedKeys || direction == 0) return null
    val currentIndex = order.indexOf(key)
    if (currentIndex == -1) return null
    val step = if (direction < 0) -1 else 1

    var scanIndex = currentIndex + step
    while (scanIndex in order.indices && order[scanIndex] in collectionKeys) {
        scanIndex += step
    }
    if (scanIndex !in order.indices) return null
    val targetOwner = ownerOf(order[scanIndex]) ?: return null
    while (scanIndex + step in order.indices &&
        order[scanIndex + step] !in collectionKeys &&
        ownerOf(order[scanIndex + step]) == targetOwner
    ) {
        scanIndex += step
    }

    if (scanIndex == currentIndex || order[scanIndex] in pinnedKeys) return null
    return order.toMutableList().apply {
        removeAt(currentIndex)
        add(scanIndex, key)
    }
}

internal fun dragCollectionOverAddonBlock(
    order: List<String>,
    key: String,
    targetKey: String,
    collectionKeys: Set<String>,
    pinnedKeys: Set<String>,
    ownerOf: (String) -> String?,
): List<String>? {
    if (key !in collectionKeys || key in pinnedKeys || targetKey in pinnedKeys) return null
    val fromIndex = order.indexOf(key)
    val targetIndex = order.indexOf(targetKey)
    if (fromIndex == -1 || targetIndex == -1 || fromIndex == targetIndex) return null
    if (targetKey in collectionKeys) {
        return order.toMutableList().apply { add(targetIndex, removeAt(fromIndex)) }
    }
    return moveCollectionAcrossAddonBlock(
        order = order,
        key = key,
        direction = if (targetIndex > fromIndex) 1 else -1,
        collectionKeys = collectionKeys,
        pinnedKeys = pinnedKeys,
        ownerOf = ownerOf,
    )
}

private fun moveCollectionsToAddonBoundaries(
    order: List<String>,
    collectionKeys: Set<String>,
    ownerOf: (String) -> String?,
): List<String> {
    val result = order.toMutableList()
    var changed = true
    while (changed) {
        changed = false
        var index = 0
        while (index < result.size) {
            val key = result[index]
            if (key !in collectionKeys) {
                index++
                continue
            }
            val previousOwner = nearestCatalogOwner(result, index, -1, collectionKeys, ownerOf)
            val nextOwner = nearestCatalogOwner(result, index, 1, collectionKeys, ownerOf)
            if (previousOwner != null && previousOwner == nextOwner) {
                result.removeAt(index)
                var insertAt = index
                while (insertAt < result.size &&
                    result[insertAt] !in collectionKeys &&
                    ownerOf(result[insertAt]) == previousOwner
                ) {
                    insertAt++
                }
                result.add(insertAt, key)
                if (insertAt != index) changed = true
            }
            index++
        }
    }
    return result
}

private fun nearestCatalogOwner(
    order: List<String>,
    index: Int,
    step: Int,
    collectionKeys: Set<String>,
    ownerOf: (String) -> String?,
): String? {
    var scanIndex = index + step
    while (scanIndex in order.indices) {
        val key = order[scanIndex]
        if (key !in collectionKeys) return ownerOf(key)
        scanIndex += step
    }
    return null
}
