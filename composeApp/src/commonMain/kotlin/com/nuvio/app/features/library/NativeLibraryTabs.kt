package com.nuvio.app.features.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.nuvio.app.features.home.rememberLibraryContinueWatchingItems
import com.nuvio.app.features.watched.WatchedUiState
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.library_status_completed
import nuvio.composeapp.generated.resources.library_status_dropped
import nuvio.composeapp.generated.resources.library_status_on_hold
import nuvio.composeapp.generated.resources.library_status_plan_to_watch
import nuvio.composeapp.generated.resources.library_status_watching
import org.jetbrains.compose.resources.StringResource

enum class NativeLibraryTab(internal val label: StringResource) {
    PLANNED(Res.string.library_status_plan_to_watch),
    WATCHING(Res.string.library_status_watching),
    COMPLETED(Res.string.library_status_completed),
    ON_HOLD(Res.string.library_status_on_hold),
    DROPPED(Res.string.library_status_dropped);

    internal val rowKey get() = "native:status:$name"

    companion object {
        internal fun fromRowKey(key: String?) = entries.find { it.rowKey == key }
    }
}

data class NativeLibraryViewAll(
    val tab: NativeLibraryTab,
    val type: String?,
    val genre: String?,
    val year: String?,
)

internal fun NativeLibraryStatus.tab(): NativeLibraryTab = when (this) {
    NativeLibraryStatus.PLAN_TO_WATCH -> NativeLibraryTab.PLANNED
    NativeLibraryStatus.ON_HOLD -> NativeLibraryTab.ON_HOLD
    NativeLibraryStatus.DROPPED -> NativeLibraryTab.DROPPED
}

internal fun nativeMoveDestinations(tab: NativeLibraryTab, status: NativeLibraryStatus?): List<NativeLibraryStatus> {
    if (tab == NativeLibraryTab.WATCHING) return NativeLibraryStatus.entries
    val current = status ?: NativeLibraryStatus.PLAN_TO_WATCH
    return if (current.tab() == tab) NativeLibraryStatus.entries.filter { it != current } else emptyList()
}

internal fun ContinueWatchingItem.libraryKey(): String = libraryDisplayItemKey(parentMetaType, parentMetaId)

private fun resolveNativeLibraryTab(
    item: LibraryItem,
    continueWatching: Map<String, ContinueWatchingItem>,
    latestActivity: Map<String, Long>,
    isWatched: (LibraryItem) -> Boolean,
): NativeLibraryTab {
    if (isWatched(item)) return NativeLibraryTab.COMPLETED

    val key = libraryDisplayItemKey(item)
    val explicitTab = item.nativeStatus?.tab()
    if (explicitTab == NativeLibraryTab.ON_HOLD || explicitTab == NativeLibraryTab.DROPPED) {
        return explicitTab
    }

    val explicitlyPlanned = item.nativeStatus == NativeLibraryStatus.PLAN_TO_WATCH &&
        item.savedAtEpochMs > (latestActivity[key] ?: 0L)
    return if (explicitlyPlanned || key !in continueWatching) {
        NativeLibraryTab.PLANNED
    } else {
        NativeLibraryTab.WATCHING
    }
}

internal fun buildNativeLibraryRows(
    sections: List<LibrarySection>,
    continuing: Map<String, ContinueWatchingItem>,
    latestActivity: Map<String, Long>,
    isWatched: (LibraryItem) -> Boolean,
): List<LibrarySection> {
    val savedByTab = sections.flatMap(LibrarySection::items).groupBy {
        resolveNativeLibraryTab(it, continuing, latestActivity, isWatched)
    }
    val watching = buildNativeLibrarySections(sections, NativeLibraryTab.WATCHING, continuing, latestActivity, isWatched)
        .flatMap(LibrarySection::items)
    return listOf(NativeLibraryTab.WATCHING, NativeLibraryTab.PLANNED, NativeLibraryTab.COMPLETED,
        NativeLibraryTab.ON_HOLD, NativeLibraryTab.DROPPED).mapNotNull { tab ->
        val items = if (tab == NativeLibraryTab.WATCHING) watching else savedByTab[tab].orEmpty()
        if (items.isEmpty()) null else LibrarySection(tab.rowKey, tab.name, items)
    }
}

internal fun buildNativeLibrarySections(
    sections: List<LibrarySection>,
    tab: NativeLibraryTab,
    continueWatching: Map<String, ContinueWatchingItem>,
    latestActivity: Map<String, Long> = emptyMap(),
    isWatched: (LibraryItem) -> Boolean,
): List<LibrarySection> {
    if (tab == NativeLibraryTab.WATCHING) {
        val savedItems = sections.flatMap(LibrarySection::items).associateBy(::libraryDisplayItemKey)
        return continueWatching.values.mapIndexedNotNull { index, progress ->
            val sortTimestamp = continueWatching.size.toLong() - index
            val item = savedItems[progress.libraryKey()] ?: LibraryItem(
                id = progress.parentMetaId,
                type = progress.parentMetaType,
                name = progress.title,
                poster = progress.rawPosterUrl ?: progress.poster,
                banner = progress.rawBackgroundUrl ?: progress.background,
                logo = progress.logo,
                savedAtEpochMs = sortTimestamp,
            )
            if (resolveNativeLibraryTab(item, continueWatching, latestActivity, isWatched) != tab) {
                null
            } else {
                item.copy(savedAtEpochMs = sortTimestamp)
            }
        }.groupBy(LibraryItem::type).map { (type, items) ->
            LibrarySection(type, type.toLibraryDisplayTitle(), items)
        }
    }

    return sections.mapNotNull { section ->
        val items = section.items.filter { item ->
            resolveNativeLibraryTab(item, continueWatching, latestActivity, isWatched) == tab
        }
        section.copy(items = items).takeIf { items.isNotEmpty() }
    }
}

@Composable
internal fun rememberNativeLibraryPlayback(
    tab: NativeLibraryTab?,
    items: List<LibraryItem>,
    watched: WatchedUiState,
): Pair<Map<String, ContinueWatchingItem>, Map<String, Long>> {
    if (tab != NativeLibraryTab.PLANNED && tab != NativeLibraryTab.WATCHING) return emptyMap<String, ContinueWatchingItem>() to emptyMap()

    val (continuing, progress) = rememberLibraryContinueWatchingItems(watched)
    val continuingByKey = remember(continuing) {
        buildMap {
            continuing.forEach { item ->
                val key = item.libraryKey()
                if (key !in this) put(key, item)
            }
        }
    }
    val latestActivity = if (items.any { it.nativeStatus == NativeLibraryStatus.PLAN_TO_WATCH }) {
        remember(progress.entries, watched.items) {
            buildMap<String, Long> {
                fun record(type: String, id: String, time: Long) {
                    val key = libraryDisplayItemKey(type, id)
                    put(key, maxOf(get(key) ?: 0L, time))
                }
                progress.entries.forEach { record(it.parentMetaType, it.parentMetaId, it.lastUpdatedEpochMs) }
                watched.items.forEach { record(it.type, it.id, it.markedAtEpochMs) }
            }
        }
    } else emptyMap()
    return continuingByKey to latestActivity
}
