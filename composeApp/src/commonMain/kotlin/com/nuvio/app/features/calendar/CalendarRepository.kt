package com.nuvio.app.features.calendar

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.time.EpisodeReleaseDatePlatform
import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.WatchProgressSource
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingEnrichmentCache
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesRepository
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

internal const val CALENDAR_FETCH_CONCURRENCY = 3
internal const val CALENDAR_FETCH_BATCH_SIZE = 6
private const val TARGETS_SHARE_TIMEOUT_MS = 5_000L
private const val SOURCE_WAIT_MS = 15_000L
private const val REFRESH_DEBOUNCE_MS = 500L

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
object CalendarRepository {
    private data class Loaded(val profileId: Int, val snapshot: CalendarSnapshot)
    private data class SyncScope(val profileId: Int, val account: Boolean)
    private data class PendingRefresh(val all: Boolean = false, val ids: Set<String> = emptySet())

    private val log = Logger.withTag("Calendar")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val loadMutex = Mutex()
    private val loaded = MutableStateFlow<Loaded?>(null)
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val pendingRefresh = MutableStateFlow(PendingRefresh())
    private val fetchPermits = Semaphore(CALENDAR_FETCH_CONCURRENCY)
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()
    private val _completedRefreshes = MutableStateFlow(0)
    val completedRefreshes: StateFlow<Int> = _completedRefreshes.asStateFlow()

    private val syncScope: Flow<SyncScope> = combine(
        AuthRepository.state,
        ProfileRepository.state.map { it.activeProfile?.profileIndex ?: ProfileRepository.activeProfileId },
    ) { auth, profileId ->
        when (auth) {
            AuthState.Loading -> null
            AuthState.Unauthenticated -> SyncScope(profileId, account = false)
            is AuthState.Authenticated -> SyncScope(profileId, account = !auth.isAnonymous)
        }
    }.filterNotNull().distinctUntilChanged()

    private data class PremiereWatchedRef(
        val contentId: String,
        val normalizedTitle: String,
        val releaseStartYear: Int? = null,
    )

    private data class PremiereProgressSnapshot(
        val source: WatchProgressSource,
        val hasLoadedRemoteProgress: Boolean,
        val hiddenContentIds: Set<String>,
        val refs: Set<PremiereWatchedRef>,
    )

    val premiereTargets: Flow<List<CalendarTarget>> = combine(
        LibraryRepository.uiState.map { it.items }.distinctUntilChanged(),
        WatchProgressRepository.uiState
            .map { state ->
                PremiereProgressSnapshot(
                    source = state.source,
                    hasLoadedRemoteProgress = state.hasLoadedRemoteProgress,
                    hiddenContentIds = state.hiddenContentIds,
                    refs = state.entries.asSequence()
                        .filter { entry ->
                            entry.parentMetaType.isEpisodicPremiereType() &&
                                entry.seasonNumber != 0 &&
                                (entry.isEffectivelyCompleted ||
                                    entry.lastPositionMs > 0L ||
                                    (entry.normalizedProgressPercent?.let { it > 0f } == true))
                        }
                        .mapTo(HashSet()) { entry ->
                            PremiereWatchedRef(
                                contentId = entry.parentMetaId,
                                normalizedTitle = normalizePremiereTitle(entry.title),
                            )
                        },
                )
            }
            .distinctUntilChanged(),
        WatchedRepository.uiState
            .map { state ->
                state.items.asSequence()
                    .filter { item -> item.type.isEpisodicPremiereType() && item.season != 0 }
                    .mapTo(HashSet()) { item ->
                        PremiereWatchedRef(
                            contentId = item.id,
                            normalizedTitle = normalizePremiereTitle(item.name),
                            releaseStartYear = releaseStartYear(item.releaseInfo),
                        )
                    }
            }
            .distinctUntilChanged(),
    ) { library, progressSnapshot, watchedRefs ->
        val progressRefs = progressSnapshot.refs
        val currentYear = CurrentDateProvider.todayIsoDate().take(4).toIntOrNull() ?: 0
        val siblings = WatchProgressRepository.showIdSiblings()
        val progressContentIds = HashSet<String>(progressRefs.size)
        val watchedContentIds = HashSet<String>(watchedRefs.size)
        val watchedIdsByTitle = HashMap<String, MutableList<Set<String>>>()
        fun collect(refs: Set<PremiereWatchedRef>, targetIds: MutableSet<String>) {
            for (ref in refs) {
                val ids = validSiblingIds(ref.contentId, siblings)
                targetIds += ids
                val eligibleForTitleFallback = ref.normalizedTitle.isNotEmpty() &&
                    (ref.releaseStartYear == null || ref.releaseStartYear >= currentYear - 1)
                if (eligibleForTitleFallback) {
                    watchedIdsByTitle.getOrPut(ref.normalizedTitle) { ArrayList() }.add(ids)
                }
            }
        }
        collect(progressRefs, progressContentIds)
        collect(watchedRefs, watchedContentIds)
        calendarPremiereCandidates(
            library = library,
            progressContentIds = progressContentIds,
            watchedContentIds = watchedContentIds,
            siblings = siblings,
            isDropped = WatchProgressRepository::isDroppedShow,
            currentYear = currentYear,
            watchedIdsByTitle = watchedIdsByTitle,
        )
    }.distinctUntilChanged()
        .shareIn(scope, SharingStarted.WhileSubscribed(TARGETS_SHARE_TIMEOUT_MS), replay = 1)

    private val snapshots: Flow<CalendarSnapshot> = syncScope.flatMapLatest { current ->
        flow {
            ensureLoaded(current.profileId)
            emitAll(loaded.mapNotNull { state -> state?.takeIf { it.profileId == current.profileId }?.snapshot })
        }
    }

    private val upcomingIds: Flow<Set<String>> = combine(
        snapshots.map { snapshot ->
            val nowMs = EpisodeReleaseDatePlatform.nowEpochMs()
            snapshot.series.asSequence()
                .filter { series ->
                    series.episodes.any { episode -> (parseEpisodeReleaseEpochMs(episode.released) ?: 0L) > nowMs }
                }
                .mapTo(HashSet()) { it.contentId }
        },
        combine(
            syncScope,
            WatchProgressRepository.activeSourceState,
            ContinueWatchingEnrichmentCache.generation,
            ContinueWatchingEnrichmentCache.savedVersion,
        ) { current, source, _, _ ->
            ContinueWatchingEnrichmentCache.getNextUpSnapshot(current.profileId, source).asSequence()
                .filterNot { it.hasAired }
                .mapTo(HashSet()) { it.contentId }
        },
    ) { stored, continueWatching -> stored + continueWatching }
        .distinctUntilChanged()

    val targets: Flow<List<CalendarTarget>> = combine(
        LibraryRepository.uiState.map { it.items }.distinctUntilChanged(),
        WatchProgressRepository.uiState.map { it.entries }.distinctUntilChanged(),
        WatchedRepository.uiState.map { it.items }.distinctUntilChanged(),
        premiereTargets,
        upcomingIds,
    ) { library, progress, watched, premieres, upcoming ->
        val siblings = WatchProgressRepository.showIdSiblings()
        val followed = calendarTargets(
            library,
            progress,
            EpisodeReleaseDatePlatform.nowEpochMs(),
            WatchProgressRepository::isDroppedShow,
            watched,
            siblings,
            upcoming,
        )
        val followedIds = followed.flatMapTo(HashSet()) { validSiblingIds(it.contentId, siblings) }
        followed + premieres.filter { premiere ->
            validSiblingIds(premiere.contentId, siblings).none { it in followedIds }
        }
    }.distinctUntilChanged()
        .shareIn(scope, SharingStarted.WhileSubscribed(TARGETS_SHARE_TIMEOUT_MS), replay = 1)

    val series: Flow<List<CalendarSeries>> = combine(snapshots, targets) { snapshot, targets ->
        val byId = snapshot.series.associateBy { it.contentId }
        targets.mapNotNull { byId[it.contentId] }
    }.distinctUntilChanged()

    val premieres: Flow<List<CalendarSeries>> = combine(snapshots, premiereTargets) { snapshot, candidates ->
        val byId = snapshot.series.associateBy { it.contentId }
        candidates.mapNotNull { byId[it.contentId] }
    }.distinctUntilChanged()

    val premiereRefreshIds: Flow<Set<String>> = combine(snapshots, premiereTargets) { snapshot, candidates ->
        val byId = snapshot.series.associateBy { it.contentId }
        val nowMs = EpisodeReleaseDatePlatform.nowEpochMs()
        candidates.asSequence()
            .filter { target ->
                needsPremiereCheck(byId[target.contentId], nowMs) &&
                    isCalendarDue(byId[target.contentId], snapshot.retries[target.contentId]?.retryAt, nowMs)
            }
            .mapTo(HashSet()) { it.contentId }
    }.distinctUntilChanged()

    private val artwork: Flow<CalendarArtwork> = ContinueWatchingPreferencesRepository.uiState
        .map { CalendarArtwork(blurUnwatchedEpisodes = it.blurNextUp, useEpisodeThumbnails = it.useEpisodeThumbnails) }
        .distinctUntilChanged()

    private val watched: Flow<CalendarWatched> = combine(
        WatchedRepository.uiState.map { it.watchedKeys }.distinctUntilChanged(),
        WatchProgressRepository.uiState.map { it.entries }.distinctUntilChanged(),
    ) { watchedKeys, entries -> CalendarWatched(watchedKeys, completedCalendarEpisodes(entries)) }

    val uiState: StateFlow<CalendarUiState> = combine(
        series,
        isRefreshing,
        completedRefreshes,
        artwork,
        watched,
    ) { series, refreshing, completed, artwork, watched ->
        buildCalendarUiState(series, calendarToday(), refreshing, completed > 0, artwork, watched::contains)
    }.distinctUntilChanged()
        .stateIn(
            scope,
            SharingStarted.WhileSubscribed(TARGETS_SHARE_TIMEOUT_MS),
            buildCalendarUiState(emptyList(), calendarToday(), isRefreshing = false, hasRefreshed = false),
        )

    init {
        scope.launch {
            for (request in requests) {
                val pending = pendingRefresh.getAndUpdate { PendingRefresh() }
                val only = if (pending.all) null else pending.ids
                if (only != null && only.isEmpty()) continue
                try {
                    runRefresh(only)
                } catch (error: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    log.w { "Calendar refresh cancelled: ${error.message}" }
                } catch (error: Exception) {
                    log.w { "Calendar refresh failed: ${error.message}" }
                } finally {
                    _isRefreshing.value = false
                    _completedRefreshes.value += 1
                }
            }
        }
    }

    fun ensureSourcesLoaded() {
        LibraryRepository.ensureLoaded()
        WatchProgressRepository.ensureLoaded()
        WatchedRepository.ensureLoaded()
        ContinueWatchingPreferencesRepository.ensureLoaded()
    }

    fun viewMode(): CalendarViewMode =
        CalendarViewMode.entries.firstOrNull { it.name == CalendarStorage.loadViewMode() } ?: CalendarViewMode.MONTH

    fun setViewMode(mode: CalendarViewMode) {
        CalendarStorage.saveViewMode(mode.name)
    }

    fun refresh() {
        pendingRefresh.update { it.copy(all = true) }
        requests.trySend(Unit)
    }

    fun refresh(only: Set<String>) {
        if (only.isEmpty()) return
        pendingRefresh.update { it.copy(ids = it.ids + only) }
        requests.trySend(Unit)
    }

    suspend fun refreshOnTargetChanges() {
        targets
            .map { list -> list.mapTo(HashSet()) { it.contentId } }
            .distinctUntilChanged()
            .debounce(REFRESH_DEBOUNCE_MS)
            .collect { refresh() }
    }

    fun clearLocalState() {
        loaded.value = null
    }

    suspend fun expireAll() {
        val current = withTimeoutOrNull(SOURCE_WAIT_MS) { syncScope.first() } ?: return
        val snapshot = ensureLoaded(current.profileId)
        save(
            current.profileId,
            snapshot.copy(series = snapshot.series.map { it.copy(nextRefreshAt = 0L) }, retries = emptyMap()),
        )
    }

    private suspend fun runRefresh(only: Set<String>?) {
        val current = withTimeoutOrNull(SOURCE_WAIT_MS) { syncScope.first() } ?: return
        var snapshot = ensureLoaded(current.profileId)
        if (only != null) {
            val scoped = withTimeoutOrNull(SOURCE_WAIT_MS) { targets.first() }
                ?.filter { it.contentId in only }
                ?: return
            val byId = snapshot.series.associateBy { it.contentId }
            val nowMs = EpisodeReleaseDatePlatform.nowEpochMs()
            if (scoped.none { isCalendarDue(byId[it.contentId], snapshot.retries[it.contentId]?.retryAt, nowMs) }) return
        }
        _isRefreshing.value = true
        if (current.account) snapshot = pullRemote(current, snapshot)

        val tracked = withTimeoutOrNull(SOURCE_WAIT_MS) { targets.first() } ?: return
        val startedAt = EpisodeReleaseDatePlatform.nowEpochMs()
        val byId = snapshot.series.associateBy { it.contentId }
        val due = tracked.filter { target ->
            (only == null || target.contentId in only) &&
                isCalendarDue(byId[target.contentId], snapshot.retries[target.contentId]?.retryAt, startedAt)
        }

        for (batch in due.chunked(CALENDAR_FETCH_BATCH_SIZE)) {
            if (syncScope.first() != current) return
            val results = coroutineScope {
                batch.map { target ->
                    async { fetchPermits.withPermit { target to fetchEpisodeSchedule(target) } }
                }.awaitAll()
            }
            snapshot = snapshot.withResults(results, EpisodeReleaseDatePlatform.nowEpochMs())
            save(current.profileId, snapshot)
        }

        if (current.account && snapshot.pending.isNotEmpty()) snapshot = pushPending(current, snapshot)
        val trackedIds = tracked.mapTo(HashSet()) { it.contentId }
        save(current.profileId, snapshot.pruned(trackedIds, EpisodeReleaseDatePlatform.nowEpochMs()))
    }

    private suspend fun pullRemote(current: SyncScope, snapshot: CalendarSnapshot): CalendarSnapshot {
        val rows = try {
            CalendarSync.pull(current.profileId, calendarPullSince(snapshot.cursor))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            onSyncFailure("pull", error)
            return snapshot
        }
        val merged = snapshot.withRemote(rows)
        save(current.profileId, merged)
        return merged
    }

    private suspend fun pushPending(current: SyncScope, snapshot: CalendarSnapshot): CalendarSnapshot {
        val rows = snapshot.series.filter { it.contentId in snapshot.pending }
        return try {
            CalendarSync.push(current.profileId, rows)
            snapshot.copy(pending = emptySet()).also { save(current.profileId, it) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            onSyncFailure("push", error)
            snapshot
        }
    }

    private suspend fun onSyncFailure(action: String, error: Exception) {
        log.w { "Calendar $action failed: ${error.message}" }
        AuthRepository.signOutIfSessionInvalid(error, "Calendar")
    }

    private suspend fun ensureLoaded(profileId: Int): CalendarSnapshot = loadMutex.withLock {
        loaded.value?.takeIf { it.profileId == profileId }?.snapshot
            ?: readSnapshot(profileId).also { loaded.value = Loaded(profileId, it) }
    }

    private fun readSnapshot(profileId: Int): CalendarSnapshot {
        val payload = CalendarStorage.loadPayload(profileId) ?: return CalendarSnapshot()
        return try {
            json.decodeFromString(CalendarSnapshot.serializer(), payload)
        } catch (error: Exception) {
            log.w { "Calendar snapshot unreadable: ${error.message}" }
            CalendarSnapshot()
        }
    }

    private suspend fun save(profileId: Int, snapshot: CalendarSnapshot) {
        val changed = loadMutex.withLock {
            val previous = loaded.value
            if (previous == null || previous.profileId != profileId || previous.snapshot == snapshot) {
                false
            } else {
                loaded.value = Loaded(profileId, snapshot)
                true
            }
        }
        if (changed) CalendarStorage.savePayload(profileId, json.encodeToString(CalendarSnapshot.serializer(), snapshot))
    }
}
