package com.nuvio.app.features.trakt

import co.touchlab.kermit.Logger
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TrackingProgressProvider
import com.nuvio.app.features.tracking.TrackingProgressSnapshot
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesRepository
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressSourceTraktHistory
import com.nuvio.app.features.watchprogress.WatchProgressSourceTraktPlayback
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId
import com.nuvio.app.features.watchprogress.shouldUseAsCompletedSeedForContinueWatching
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

object TraktTrackingProgressProvider : TrackingProgressProvider {
    private val log = Logger.withTag("TraktProgressPort")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = SynchronizedObject()
    private val addonEpisodes = mutableMapOf<String, AddonEpisode>()
    private val resolving = mutableSetOf<String>()
    private val removals = mutableMapOf<String, Long>()
    private val mappingSemaphore = Semaphore(MAPPING_CONCURRENCY)
    private val version = MutableStateFlow(0L)

    override val providerId: TrackingProviderId = TrackingProviderId.TRAKT
    override val changes: Flow<Unit> = combine(
        TraktSyncRepository.state,
        TraktSyncRepository.projection,
        version,
    ) { _, _, _ -> Unit }
    override val ownsCompletedHistoryProjection: Boolean = true
    override fun showIdSiblings() = TraktSyncRepository.projection.value.showIdSiblings

    override fun continueWatchingCutoffEpochMs(daysCap: Int, nowEpochMs: Long): Long? {
        val normalizedDaysCap = normalizeTraktContinueWatchingDaysCap(daysCap)
        if (normalizedDaysCap == TRAKT_CONTINUE_WATCHING_DAYS_CAP_ALL) return null
        return nowEpochMs - normalizedDaysCap.toLong() * MILLIS_PER_DAY
    }

    override fun shouldUseAsNextUpSeed(entry: WatchProgressEntry, nowEpochMs: Long): Boolean {
        if (!entry.shouldUseAsCompletedSeedForContinueWatching()) return false
        if (entry.source != WatchProgressSourceTraktPlayback) return true

        val explicitPercent = entry.normalizedProgressPercent ?: return false
        if (explicitPercent < TRAKT_PLAYBACK_NEXT_UP_SEED_PERCENT_THRESHOLD) return false

        val ageMs = nowEpochMs - entry.lastUpdatedEpochMs
        return ageMs in 0..OPTIMISTIC_NEXT_UP_SEED_WINDOW_MS
    }

    override suspend fun prepareNextUpProgressEntries(
        entries: List<WatchProgressEntry>,
        contentId: String,
    ): List<WatchProgressEntry> = entries.map { entry ->
        if (entry.parentMetaId != contentId) {
            entry
        } else {
            val season = entry.seasonNumber
            val episode = entry.episodeNumber
            val mapping = if (season != null && episode != null) {
                addonEpisode(entry.parentMetaId, season, episode, entry.episodeTitle)
            } else {
                null
            }
            mapping?.let(entry::inAddonNumbering) ?: entry
        }
    }

    override fun ensureLoaded() {
        TraktSyncRepository.ensureLoaded()
        TraktSyncRepository.refreshAsync(TrackingRefreshIntent.AUTOMATIC)
    }

    override fun onProfileChanged() {
        synchronized(lock) {
            addonEpisodes.clear()
            resolving.clear()
            removals.clear()
        }
        TraktWatchedEpisodeMappings.clear()
        version.update { it + 1 }
    }

    override fun clearLocalState() = onProfileChanged()

    override fun onActivated() {
        TraktSyncRepository.ensureLoaded()
        TraktSyncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
    }

    override suspend fun refresh(force: Boolean, sourceChanged: Boolean) {
        TraktSyncRepository.refresh(
            if (force || sourceChanged) TrackingRefreshIntent.USER_INITIATED else TrackingRefreshIntent.AUTOMATIC,
        )
    }

    override fun snapshot(): TrackingProgressSnapshot {
        val state = TraktSyncRepository.state.value
        val projection = TraktSyncRepository.projection.value
        ContinueWatchingPreferencesRepository.ensureLoaded()
        val useFurthest = ContinueWatchingPreferencesRepository.uiState.value.upNextFromFurthestEpisode
        val now = TraktPlatformClock.nowEpochMs()
        var historyCount = 0
        val progress = projection.progress.filter { entry ->
            if (entry.source != WatchProgressSourceTraktHistory) return@filter true
            historyCount += 1
            historyCount <= MAX_RECENT_HISTORY_SHOWS
        }
        val inProgress = progress.filter { !it.isCompleted && it.seasonNumber != null && it.episodeNumber != null }
        resolveInBackground(inProgress)
        TraktWatchedEpisodeMappings.resolveAsync(inProgress.map(WatchProgressEntry::parentMetaId))
        val entries = (progress.map(::withKnownAddonEpisode) + projection.nextUp(useFurthest))
            .filterNot { entry -> isRemoved(entry, now) }
        return TrackingProgressSnapshot(
            entries = entries,
            hasLoadedRemoteProgress = state.hasLoaded && state.snapshot.isInitialized,
            errorMessage = state.errorMessage,
        )
    }

    override suspend fun removeProgress(entries: Collection<WatchProgressEntry>) {
        entries
            .filter { entry -> isTraktCompatibleId(entry.parentMetaId) }
            .distinctBy { entry -> Triple(entry.parentMetaId, entry.seasonNumber, entry.episodeNumber) }
            .forEach { entry ->
                try {
                    TraktHistoryService.removePlayback(
                        contentId = entry.parentMetaId,
                        season = entry.seasonNumber,
                        episode = entry.episodeNumber,
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    log.e(error) { "Failed to remove Trakt progress for ${entry.parentMetaId}" }
                }
            }
    }

    override fun applyOptimisticRemoval(entries: Collection<WatchProgressEntry>) {
        val expiresAt = TraktPlatformClock.nowEpochMs() + OPTIMISTIC_REMOVAL_TTL_MS
        synchronized(lock) {
            entries.forEach { entry ->
                removals[removalKey(entry.parentMetaId, entry.seasonNumber, entry.episodeNumber)] = expiresAt
            }
        }
        version.update { it + 1 }
    }

    override fun normalizeParentContentId(parentContentId: String, videoId: String?): String =
        resolveEffectiveContentId(parentContentId, videoId)

    override suspend fun refreshEpisodeProgress(contentId: String, forceRefresh: Boolean) {
        TraktSyncRepository.refresh(
            if (forceRefresh) TrackingRefreshIntent.USER_INITIATED else TrackingRefreshIntent.AUTOMATIC,
        )
        TraktWatchedEpisodeMappings.resolve(contentId)
    }

    override fun isHiddenFromProgress(contentId: String): Boolean =
        TraktSyncRepository.projection.value.isHidden(contentId)

    private fun isRemoved(entry: WatchProgressEntry, now: Long): Boolean = synchronized(lock) {
        if (removals.isEmpty()) return@synchronized false
        removals.entries.removeAll { it.value <= now }
        if (entry.source != WatchProgressSourceTraktPlayback) return@synchronized false
        removalKey(entry.parentMetaId, entry.seasonNumber, entry.episodeNumber) in removals ||
            removalKey(entry.parentMetaId, null, null) in removals
    }

    private fun removalKey(contentId: String, season: Int?, episode: Int?): String =
        "${traktCanonicalContentId(contentId)}|${season ?: -1}|${episode ?: -1}"

    private fun withKnownAddonEpisode(entry: WatchProgressEntry): WatchProgressEntry {
        if (entry.isCompleted) return entry
        val season = entry.seasonNumber ?: return entry
        val episode = entry.episodeNumber ?: return entry
        val addon = synchronized(lock) { addonEpisodes[addonEpisodeKey(entry.parentMetaId, season, episode)] }
            ?.entry ?: return entry
        return entry.inAddonNumbering(addon)
    }

    private fun resolveInBackground(entries: List<WatchProgressEntry>) {
        val pending = synchronized(lock) {
            entries.filter { entry ->
                val key = addonEpisodeKey(entry.parentMetaId, entry.seasonNumber!!, entry.episodeNumber!!)
                key !in addonEpisodes && resolving.add(key)
            }
        }
        if (pending.isEmpty()) return
        scope.launch {
            var changed = false
            pending.forEach { entry ->
                val key = addonEpisodeKey(entry.parentMetaId, entry.seasonNumber!!, entry.episodeNumber!!)
                try {
                    val mapped = mappingSemaphore.withPermit {
                        addonEpisode(entry.parentMetaId, entry.seasonNumber, entry.episodeNumber, entry.episodeTitle)
                    }
                    if (mapped != null) changed = true
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                } finally {
                    synchronized(lock) { resolving.remove(key) }
                }
            }
            if (changed) version.update { it + 1 }
        }
    }

    private suspend fun addonEpisode(
        contentId: String,
        season: Int,
        episode: Int,
        episodeTitle: String?,
    ): EpisodeMappingEntry? {
        val key = addonEpisodeKey(contentId, season, episode)
        synchronized(lock) { addonEpisodes[key] }?.let { return it.entry }
        val resolution = try {
            TraktEpisodeMappingService.resolveAddonEpisode(
                contentId = contentId,
                contentType = "series",
                season = season,
                episode = episode,
                episodeTitle = episodeTitle,
            )
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return null
        }
        val entry = when (resolution) {
            AddonEpisodeResolution.Unavailable -> return null
            AddonEpisodeResolution.Unchanged -> null
            is AddonEpisodeResolution.Mapped -> resolution.entry
        }
        synchronized(lock) { addonEpisodes[key] = AddonEpisode(entry) }
        return entry
    }

    private fun addonEpisodeKey(contentId: String, season: Int, episode: Int): String =
        "${ProfileRepository.activeProfileId}|${contentId.trim()}|$season|$episode"

    private class AddonEpisode(val entry: EpisodeMappingEntry?)
}

private fun WatchProgressEntry.inAddonNumbering(addon: EpisodeMappingEntry): WatchProgressEntry =
    copy(
        seasonNumber = addon.season,
        episodeNumber = addon.episode,
        videoId = addon.videoId?.takeIf(String::isNotBlank) ?: buildPlaybackVideoId(
            parentMetaId = parentMetaId,
            seasonNumber = addon.season,
            episodeNumber = addon.episode,
            fallbackVideoId = videoId,
        ),
        episodeTitle = addon.title ?: episodeTitle,
    )

private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1_000L
private const val OPTIMISTIC_NEXT_UP_SEED_WINDOW_MS = 3L * 60L * 1_000L
private const val OPTIMISTIC_REMOVAL_TTL_MS = 3L * 60L * 1_000L
private const val TRAKT_PLAYBACK_NEXT_UP_SEED_PERCENT_THRESHOLD = 95f
private const val MAX_RECENT_HISTORY_SHOWS = 300
private const val MAPPING_CONCURRENCY = 4
