package com.nuvio.app.features.watching.sync

import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import com.nuvio.app.features.tracking.TrackingWatchedProvider
import com.nuvio.app.features.trakt.TraktHistoryService
import com.nuvio.app.features.trakt.TraktSyncRepository
import com.nuvio.app.features.watched.WatchedItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

object TraktWatchedSyncAdapter : TrackingWatchedProvider {
    override val providerId: TrackingProviderId = TrackingProviderId.TRAKT

    override suspend fun pull(
        profileId: Int,
        pageSize: Int,
    ): List<WatchedItem> {
        if (profileId != ProfileRepository.activeProfileId) return emptyList()
        TraktSyncRepository.refresh(TrackingRefreshIntent.AUTOMATIC)
        val state = TraktSyncRepository.state.value
        if (!state.snapshot.isInitialized && state.errorMessage != null) error(state.errorMessage)
        return TraktSyncRepository.projection.value.watchedItems
    }

    override suspend fun pullExtraWatchedKeys(profileId: Int): Set<String> =
        if (profileId == ProfileRepository.activeProfileId) {
            TraktSyncRepository.projection.value.extraWatchedKeys
        } else {
            emptySet()
        }

    override fun observeExtraWatchedKeys(profileId: Int): Flow<Set<String>> =
        TraktSyncRepository.projection
            .map { projection ->
                if (profileId == ProfileRepository.activeProfileId) projection.extraWatchedKeys else emptySet()
            }
            .distinctUntilChanged()

    override suspend fun push(
        profileId: Int,
        items: Collection<WatchedItem>,
    ) {
        if (items.isEmpty() || profileId != ProfileRepository.activeProfileId) return
        TraktHistoryService.addToHistory(items.filter(WatchedItem::shouldSyncToTraktHistory))
    }

    override suspend fun delete(
        profileId: Int,
        items: Collection<WatchedItem>,
    ) {
        if (items.isEmpty() || profileId != ProfileRepository.activeProfileId) return
        TraktHistoryService.removeFromHistory(items.filter(WatchedItem::shouldSyncToTraktHistory))
    }
}

internal fun WatchedItem.shouldSyncToTraktHistory(): Boolean {
    val normalizedType = type.trim().lowercase()
    return normalizedType == "movie" ||
        normalizedType == "film" ||
        (season != null && episode != null)
}
