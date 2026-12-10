package com.nuvio.app.features.library

import com.nuvio.app.features.tracking.TrackingLibraryTab
import com.nuvio.app.features.tracking.TrackingLibraryTabKind
import com.nuvio.app.features.tracking.TrackingListStatus
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.library_status_completed
import nuvio.composeapp.generated.resources.library_status_dropped
import nuvio.composeapp.generated.resources.library_status_on_hold
import nuvio.composeapp.generated.resources.library_status_plan_to_watch
import nuvio.composeapp.generated.resources.library_status_watching
import org.jetbrains.compose.resources.StringResource

internal const val LOCAL_LIBRARY_ALL_KEY = "local:all"
private const val LOCAL_LIBRARY_STATUS_GROUP = "local:status"

internal val LibrarySeriesTypes = setOf("series", "tv", "show", "tvshow", "anime")

private val SeriesOnlyStatuses = setOf(TrackingListStatus.WATCHING, TrackingListStatus.ON_HOLD)

internal val TrackingListStatus.titleResource: StringResource
    get() = when (this) {
        TrackingListStatus.WATCHING -> Res.string.library_status_watching
        TrackingListStatus.PLAN_TO_WATCH -> Res.string.library_status_plan_to_watch
        TrackingListStatus.ON_HOLD -> Res.string.library_status_on_hold
        TrackingListStatus.COMPLETED -> Res.string.library_status_completed
        TrackingListStatus.DROPPED -> Res.string.library_status_dropped
    }

internal fun TrackingListStatus.localizedTitle(): String =
    localizedStringOrDefault(
        resource = titleResource,
        fallback = when (this) {
            TrackingListStatus.WATCHING -> "Watching"
            TrackingListStatus.PLAN_TO_WATCH -> "Plan to Watch"
            TrackingListStatus.ON_HOLD -> "On Hold"
            TrackingListStatus.COMPLETED -> "Completed"
            TrackingListStatus.DROPPED -> "Dropped"
        },
    )

internal fun localLibraryStatusKey(status: TrackingListStatus): String =
    "$LOCAL_LIBRARY_STATUS_GROUP:${status.wireValue}"

internal fun isLocalLibraryStatusKey(key: String): Boolean =
    TrackingListStatus.entries.any { status -> localLibraryStatusKey(status) == key }

internal fun localLibraryStatusTabs(): List<TrackingLibraryTab> =
    TrackingListStatus.entries.map { status ->
        TrackingLibraryTab(
            key = localLibraryStatusKey(status),
            title = status.localizedTitle(),
            providerId = null,
            kind = if (status == TrackingListStatus.PLAN_TO_WATCH) {
                TrackingLibraryTabKind.WATCHLIST
            } else {
                TrackingLibraryTabKind.STATUS
            },
            selectionGroup = LOCAL_LIBRARY_STATUS_GROUP,
            supportedContentTypes = LibrarySeriesTypes.takeIf { status in SeriesOnlyStatuses },
        )
    }

internal fun localLibraryMembership(status: TrackingListStatus?): Map<String, Boolean> =
    TrackingListStatus.entries.associateTo(linkedMapOf()) { entry ->
        localLibraryStatusKey(entry) to (entry == status)
    }

internal fun selectedLocalLibraryStatus(membership: Map<String, Boolean>): TrackingListStatus? =
    TrackingListStatus.entries.firstOrNull { status -> membership[localLibraryStatusKey(status)] == true }

internal fun localLibraryStatusSections(items: List<LibraryItem>): List<LibrarySection> =
    TrackingListStatus.entries.mapNotNull { status ->
        items.filter { item -> item.effectiveStatus == status }
            .takeIf { statusItems -> statusItems.isNotEmpty() }
            ?.let { statusItems ->
                LibrarySection(
                    type = localLibraryStatusKey(status),
                    displayTitle = status.localizedTitle(),
                    items = statusItems,
                )
            }
    }
