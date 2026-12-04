package com.nuvio.app.features.library

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.PosterShape
import com.nuvio.app.features.tracking.TrackingAttributedItem
import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.tracking.parseTrackingExternalIds
import com.nuvio.app.features.tracking.trackingMediaKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
data class LibraryItem(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val banner: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val releaseInfo: String? = null,
    val imdbRating: String? = null,
    val genres: List<String> = emptyList(),
    val posterShape: PosterShape = PosterShape.Poster,
    val addonBaseUrl: String? = null,
    val listKeys: Set<String> = emptySet(),
    val traktRank: Int? = null,
    val listRanks: Map<String, Int> = emptyMap(),
    val imdbId: String? = null,
    val tmdbId: Int? = null,
    val traktId: Int? = null,
    /** Original media category from the tracking provider (e.g. "anime").
     *  Used for UI filtering while [type] stays as "movie"/"series" for meta addon compatibility. */
    val mediaCategory: String? = null,
    val rawPosterUrl: String? = null,
    val landscapePoster: String? = null,
    override val trackingProviderId: String? = null,
    override val trackingProviderItemId: String? = null,
    override val trackingSourceUrl: String? = null,
    val savedAtEpochMs: Long,
    val nativeStatus: NativeLibraryStatus? = null,
    @Transient val playbackOrder: Int? = null,
    @Transient val nativeAliases: Set<String> = emptySet(),
) : TrackingAttributedItem {
    override val trackingContentId: String
        get() = id
}

@Serializable
enum class NativeLibraryStatus {
    PLAN_TO_WATCH,
    ON_HOLD,
    DROPPED;

    companion object {
        fun fromWireValue(value: String?): NativeLibraryStatus? =
            entries.firstOrNull { it.name.equals(value?.trim()?.replace(' ', '_'), ignoreCase = true) }
    }
}

data class LibrarySection(
    val type: String,
    val displayTitle: String,
    val items: List<LibraryItem>,
)

internal fun librarySectionItemKey(sectionType: String, item: LibraryItem): String =
    "$sectionType|${item.type}|${item.id}"

enum class LibrarySourceMode {
    LOCAL,
    TRAKT,
    SIMKL,
    MDBLIST,
}

data class LibraryUiState(
    val sourceMode: LibrarySourceMode = LibrarySourceMode.LOCAL,
    val items: List<LibraryItem> = emptyList(),
    val sections: List<LibrarySection> = emptyList(),
    val isLoaded: Boolean = false,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val hasPendingStatusSync: Boolean = false,
)

fun MetaDetails.toLibraryItem(savedAtEpochMs: Long): LibraryItem {
    val ids = parseTrackingExternalIds(id)
    return LibraryItem(
        id = id,
        type = type,
        name = name,
        poster = poster,
        banner = background,
        logo = logo,
        description = description,
        releaseInfo = releaseInfo,
        imdbRating = imdbRating,
        genres = genres,
        posterShape = PosterShape.Poster,
        imdbId = imdbId ?: ids.imdb,
        tmdbId = ids.tmdb?.toInt(),
        mediaCategory = if (trackingMediaKind(type, ids) == TrackingMediaKind.ANIME) "anime" else null,
        rawPosterUrl = poster,
        savedAtEpochMs = savedAtEpochMs,
    )
}

internal fun List<LibrarySection>.withLibraryMetadata(metadata: Map<Pair<String, String>, LibraryItem>) =
    if (metadata.isEmpty()) this else map { section ->
        section.copy(items = section.items.map { item ->
            metadata[item.type to item.id]?.let(item::withMissingMetadata) ?: item
        })
    }

internal fun LibraryItem.withMissingMetadata(parent: LibraryItem): LibraryItem {
    fun String?.orMetadata(value: String?) = takeUnless { it.isNullOrBlank() } ?: value
    val useParentTitle = name.isBlank() || name == id || (playbackOrder != null && savedAtEpochMs == 0L)
    return copy(
        name = parent.name.takeIf { useParentTitle && it.isNotBlank() && it != parent.id } ?: name,
        poster = poster.orMetadata(parent.poster),
        banner = banner.orMetadata(parent.banner),
        logo = logo.orMetadata(parent.logo),
        description = description.orMetadata(parent.description),
        releaseInfo = releaseInfo.orMetadata(parent.releaseInfo),
        imdbRating = imdbRating.orMetadata(parent.imdbRating),
        genres = genres.ifEmpty { parent.genres },
        imdbId = imdbId.orMetadata(parent.imdbId),
        tmdbId = tmdbId ?: parent.tmdbId,
        traktId = traktId ?: parent.traktId,
        mediaCategory = mediaCategory.orMetadata(parent.mediaCategory),
        rawPosterUrl = rawPosterUrl.orMetadata(parent.rawPosterUrl),
        landscapePoster = landscapePoster.orMetadata(parent.landscapePoster),
        addonBaseUrl = addonBaseUrl.orMetadata(parent.addonBaseUrl),
    )
}

fun MetaPreview.toLibraryItem(savedAtEpochMs: Long): LibraryItem =
    LibraryItem(
        id = id,
        type = type,
        name = name,
        poster = poster,
        banner = banner,
        logo = logo,
        description = description,
        releaseInfo = releaseInfo,
        imdbRating = imdbRating,
        genres = genres,
        posterShape = posterShape,
        rawPosterUrl = rawPosterUrl,
        landscapePoster = landscapePoster,
        imdbId = id.takeIf { it.startsWith("tt") },
        savedAtEpochMs = savedAtEpochMs,
    )

fun LibraryItem.toMetaPreview(): MetaPreview =
    MetaPreview(
        id = id,
        type = type,
        name = name,
        poster = poster,
        banner = banner,
        logo = logo,
        posterShape = posterShape,
        description = description,
        releaseInfo = releaseInfo,
        imdbRating = imdbRating,
        genres = genres,
        rawPosterUrl = rawPosterUrl,
        landscapePoster = landscapePoster,
    )
