package com.nuvio.app.features.home

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

private const val MAX_CONCURRENT_CATALOGS = 4
private const val FIRST_ROWS_WINDOW_MS = 16L
private const val CATALOG_PUBLISH_WINDOW_MS = 100L

internal data class HomeCatalogUpdate(
    val sections: Map<String, HomeCatalogSection>,
    val errorMessage: String?,
    val heroSourcesResolved: Boolean,
    val isLoading: Boolean,
)

/** [publish] returns whether Home has a visible catalog after applying the user's filters. */
internal suspend fun loadHomeCatalogs(
    requests: List<HomeCatalogDefinition>,
    cachedSections: Map<String, HomeCatalogSection>,
    settings: HomeCatalogSettingsSnapshot,
    fetch: suspend (HomeCatalogDefinition) -> HomeCatalogSection,
    publish: (HomeCatalogUpdate) -> Boolean,
) = coroutineScope {
    val sections = cachedSections.toMutableMap()
    val pendingHeroes = requests.filter { request ->
        settings.heroEnabled && settings.preferences[request.key]?.heroSourceEnabled != false
    }.mapTo(mutableSetOf(), HomeCatalogDefinition::cacheKey)
    val pending = mutableMapOf<Int, Deferred<Result<HomeCatalogSection>>>()
    var nextIndex = 0
    var errorIndex = Int.MAX_VALUE
    var errorMessage: String? = null

    fun startNext() {
        if (nextIndex == requests.size) return
        val index = nextIndex++
        pending[index] = async { runCatching { fetch(requests[index]) } }
    }

    suspend fun collectNext() {
        val (index, result) = select<Pair<Int, Result<HomeCatalogSection>>> {
            pending.forEach { (index, task) -> task.onAwait { index to it } }
        }
        pending.remove(index)
        startNext()

        val key = requests[index].cacheKey
        pendingHeroes.remove(key)
        result.onSuccess { sections[key] = it }
        // Keep cached rows on failure and choose the first error in catalog order.
        val message = result.exceptionOrNull()?.message
        if (message != null && index < errorIndex) {
            errorIndex = index
            errorMessage = message
        }
    }

    repeat(MAX_CONCURRENT_CATALOGS) { startNext() }
    var hasVisibleRows = false
    while (pending.isNotEmpty()) {
        collectNext()
        // Group the first replies for up to one frame, ending early when a full
        // group is ready. Later updates use a longer window that never resets.
        if (pending.isNotEmpty()) {
            val window = if (hasVisibleRows) CATALOG_PUBLISH_WINDOW_MS else FIRST_ROWS_WINDOW_MS
            withTimeoutOrNull(window) {
                var collected = 1
                while (pending.isNotEmpty() && (hasVisibleRows || collected < MAX_CONCURRENT_CATALOGS)) {
                    collectNext()
                    collected++
                }
            }
        }
        ensureActive()
        hasVisibleRows = publish(
            HomeCatalogUpdate(
                sections = sections.toMap(),
                errorMessage = errorMessage,
                heroSourcesResolved = pendingHeroes.isEmpty(),
                isLoading = pending.isNotEmpty(),
            ),
        )
    }
}
