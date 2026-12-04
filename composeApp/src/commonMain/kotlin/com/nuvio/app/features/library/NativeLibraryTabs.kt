package com.nuvio.app.features.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.nuvio.app.features.home.rememberLibraryContinueWatchingItems
import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.tracking.parseTrackingExternalIds
import com.nuvio.app.features.tracking.trackingMediaKind
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.watchedItemKey
import com.nuvio.app.features.watched.watchedItemTypeAliases
import com.nuvio.app.features.watchprogress.WatchProgressRepository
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

internal fun nativeLibraryKey(type: String, id: String): String {
    val canonicalType = watchedItemTypeAliases(type).first()
    val contentId = id.trim()
    val canonicalId = if (canonicalType == "series") WatchProgressRepository.nextUpSeedContentId(contentId) else contentId
    return libraryDisplayItemKey(canonicalType, canonicalId)
}

internal fun ContinueWatchingItem.libraryKey(): String = nativeLibraryKey(parentMetaType, parentMetaId)

private fun ContinueWatchingItem.toLibraryItem(): LibraryItem {
    val ids = parseTrackingExternalIds(parentMetaId)
    return LibraryItem(
        id = parentMetaId,
        type = parentMetaType,
        name = title,
        poster = rawPosterUrl ?: poster,
        banner = rawBackgroundUrl ?: background,
        logo = logo,
        rawPosterUrl = rawPosterUrl,
        imdbId = ids.imdb,
        tmdbId = ids.tmdb?.toInt(),
        mediaCategory = if (trackingMediaKind(parentMetaType, ids) == TrackingMediaKind.ANIME) "anime" else null,
        savedAtEpochMs = 0L,
    )
}

private fun LibraryItem.nativeKey() = nativeLibraryKey(type, id)

internal fun LibraryItem.identityKeys() = nativeAliases + listOfNotNull(
    nativeKey(),
    imdbId?.let { nativeLibraryKey(type, it) },
    tmdbId?.let { nativeLibraryKey(type, "tmdb:$it") },
)

/** Connected components of verified, type-qualified identifiers. Storage rows retain their own keys. */
internal fun Collection<LibraryItem>.nativeTitleGroups(): List<List<LibraryItem>> {
    val rows = toList()
    val parents = IntArray(rows.size) { it }
    fun root(index: Int): Int {
        var current = index
        while (parents[current] != current) {
            parents[current] = parents[parents[current]]
            current = parents[current]
        }
        return current
    }
    val owner = mutableMapOf<String, Int>()
    rows.forEachIndexed { index, item ->
        for (key in item.identityKeys()) {
            val previous = owner[key]
            if (previous == null) owner[key] = index else parents[root(index)] = root(previous)
        }
    }
    return rows.indices.groupBy(::root).values.map { indices -> indices.map(rows::get) }
}

internal fun Collection<LibraryItem>.matchingNativeRows(seed: LibraryItem): List<LibraryItem> =
    (this + seed).nativeTitleGroups().first { members -> members.any { it === seed } }.dropLast(1)

internal val nativeRepresentativeOrder = compareByDescending<LibraryItem> {
    it.nativeStatus == NativeLibraryStatus.ON_HOLD || it.nativeStatus == NativeLibraryStatus.DROPPED
}.thenByDescending { it.nativeStatus != null }
    .thenByDescending { it.savedAtEpochMs }
    .thenBy { it.type }
    .thenBy { it.id }

internal fun LibraryUiState.nativeTitleProjection(): LibraryUiState {
    val groups = items.nativeTitleGroups()
    if (groups.size == items.size) return this
    val titles = groups.map { group ->
        if (group.size == 1) group.single() else {
            val ordered = group.sortedWith(nativeRepresentativeOrder)
            ordered.reduce(LibraryItem::withMissingMetadata)
                .copy(nativeAliases = group.flatMap { it.identityKeys() }.toSet())
        }
    }
    return copy(items = titles, sections = titles.groupBy(LibraryItem::type).map { (type, entries) ->
        LibrarySection(type, type.toLibraryDisplayTitle(), entries)
    })
}

internal fun WatchedUiState.titleHistory() = items.asSequence()
    .filter { it.season == null && it.episode == null }
    .associateBy { nativeLibraryKey(it.type, it.id) }

internal fun LibraryItem.watchedRecord(history: Map<String, WatchedItem>) =
    identityKeys().firstNotNullOfOrNull(history::get)

internal fun WatchedUiState.nativeWatchedKeys(saved: List<LibraryItem>, history: Map<String, WatchedItem>): Set<String> =
    watchedKeys + saved.mapNotNull { item ->
        item.watchedRecord(history)?.let { watchedItemKey(item.type, item.id) }
    }

internal fun List<LibrarySection>.withCompletedHistory(history: Map<String, WatchedItem>): List<LibrarySection> {
    val known = flatMap { it.items }.flatMap { it.identityKeys() }.toMutableSet()
    val additional = history.values.filter { known.add(nativeLibraryKey(it.type, it.id)) }
        .groupBy(WatchedItem::type)
    if (additional.isEmpty()) return this
    val sections = associateByTo(linkedMapOf(), LibrarySection::type)
    for ((type, records) in additional) {
        val items = records.map { record ->
            LibraryItem(
                id = record.id,
                type = type,
                name = record.name,
                poster = record.poster,
                releaseInfo = record.releaseInfo,
                trackingProviderId = record.trackingProviderId,
                trackingProviderItemId = record.trackingProviderItemId,
                trackingSourceUrl = record.trackingSourceUrl,
                savedAtEpochMs = record.markedAtEpochMs,
            )
        }
        val existing = sections[type]
        sections[type] = existing?.copy(items = existing.items + items) ?: LibrarySection(type, type.toLibraryDisplayTitle(), items)
    }
    return sections.values.toList()
}

private fun resolveNativeLibraryTab(
    item: LibraryItem,
    continueWatching: Map<String, ContinueWatchingItem>,
    latestActivity: Map<String, Long>,
    isWatched: (LibraryItem) -> Boolean,
): NativeLibraryTab {
    if (isWatched(item)) return NativeLibraryTab.COMPLETED

    val key = item.nativeKey()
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
        val savedItems = sections.flatMap(LibrarySection::items).associateBy { it.nativeKey() }
        return continueWatching.entries.mapIndexedNotNull { index, (key, progress) ->
            val item = savedItems[key] ?: progress.toLibraryItem()
            if (resolveNativeLibraryTab(item, continueWatching, latestActivity, isWatched) != tab) {
                null
            } else {
                item.copy(playbackOrder = index)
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
    val savedKeys = remember(items, progress.entries) {
        buildMap {
            items.forEach { item -> item.identityKeys().forEach { put(it, item.nativeKey()) } }
        }
    }
    val continuingByKey = remember(continuing, savedKeys) {
        buildMap {
            continuing.forEach { item ->
                val key = savedKeys[item.libraryKey()] ?: item.libraryKey()
                if (key !in this) put(key, item)
            }
        }
    }
    val latestActivity = if (items.any { it.nativeStatus == NativeLibraryStatus.PLAN_TO_WATCH }) {
        remember(progress.entries, watched.items, savedKeys) {
            buildMap<String, Long> {
                fun record(type: String, id: String, time: Long) {
                    val activityKey = nativeLibraryKey(type, id)
                    val key = savedKeys[activityKey] ?: activityKey
                    put(key, maxOf(get(key) ?: 0L, time))
                }
                progress.entries.forEach { record(it.parentMetaType, it.parentMetaId, it.lastUpdatedEpochMs) }
                watched.items.forEach { record(it.type, it.id, it.markedAtEpochMs) }
            }
        }
    } else emptyMap()
    return continuingByKey to latestActivity
}
