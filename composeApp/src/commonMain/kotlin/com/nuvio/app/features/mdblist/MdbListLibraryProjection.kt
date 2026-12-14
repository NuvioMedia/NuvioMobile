package com.nuvio.app.features.mdblist

import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.library.LibraryMembershipLookup

internal class MdbListLibraryProjection(snapshot: MdbListLibrarySnapshot) {
    val entries: List<LibraryItem>
    private val identities = mutableMapOf<Pair<MdbListItemType, String>, String>()
    private val entriesByIdentity: Map<String, LibraryItem>
    private val memberships = mutableMapOf<Pair<MdbListItemType, String>, Set<String>>()

    init {
        val index = MdbListMediaIndex(MdbListSyncSnapshot(0))
        snapshot.itemsByList.values.flatten().forEach { index.add(it.type, it.media) }
        val combined = linkedMapOf<String, LibraryItem>()
        snapshot.itemsByList.forEach { (listKey, items) ->
            items.forEachIndexed { position, item ->
                val media = index.resolve(item.type, item.media.ids)
                val key = "${item.type}:${media.ids.key}"
                val previous = combined[key]
                val listKeys = previous?.listKeys.orEmpty() + listKey
                // Items arrive in the list's saved MDBList order, which is the provider order.
                val ranks = previous?.listRanks.orEmpty() + (listKey to position)
                combined[key] = LibraryItem(
                    id = media.ids.contentId,
                    type = if (item.type == MdbListItemType.MOVIE) "movie" else "series",
                    name = media.title ?: media.ids.contentId,
                    poster = media.poster,
                    banner = media.backdrop,
                    logo = null,
                    description = previous?.description ?: item.description,
                    releaseInfo = media.year?.toString(),
                    imdbRating = null,
                    genres = (previous?.genres.orEmpty() + item.genres).distinct(),
                    addonBaseUrl = null,
                    listKeys = listKeys,
                    listRanks = ranks,
                    savedAtEpochMs = maxOf(previous?.savedAtEpochMs ?: 0, item.listedAt),
                    imdbId = media.ids.imdb,
                    tmdbId = media.ids.tmdb?.takeIf { it <= Int.MAX_VALUE }?.toInt(),
                    traktId = media.ids.trakt?.takeIf { it <= Int.MAX_VALUE }?.toInt(),
                    trackingProviderId = "mdblist",
                    trackingProviderItemId = media.ids.mdblist,
                    trackingSourceUrl = media.sourceUrl(item.type)
                )
                media.ids.aliases().forEach { alias ->
                    memberships[item.type to alias] = listKeys
                    identities[item.type to alias] = key
                }
            }
        }
        entriesByIdentity = combined
        entries = combined.values.toList()
    }

    fun find(id: String, type: String? = null): LibraryItem? {
        val types = if (type == null) listOf(MdbListItemType.MOVIE, MdbListItemType.SHOW)
            else listOfNotNull(mdbListLibraryType(type))
        return types.firstNotNullOfOrNull { mediaType -> identities[mediaType to id]?.let(entriesByIdentity::get) }
    }

    fun membership(id: String, type: String): Set<String> = memberships[mdbListLibraryType(type) to id].orEmpty()
}

internal fun MdbListLibrarySnapshot.savedMembershipLookup(): LibraryMembershipLookup {
    val projection = MdbListLibraryProjection(visible())
    val savedListKeys = lists.mapTo(mutableSetOf(MDBLIST_WATCHLIST_KEY)) { it.key }
    return LibraryMembershipLookup { itemId, itemType ->
        projection.membership(itemId, itemType).any { it in savedListKeys }
    }
}
