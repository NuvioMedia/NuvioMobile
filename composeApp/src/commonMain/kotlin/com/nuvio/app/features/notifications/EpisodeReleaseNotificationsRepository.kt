package com.nuvio.app.features.notifications

import co.touchlab.kermit.Logger
import com.nuvio.app.core.deeplink.buildMetaDeepLinkUrl
import com.nuvio.app.features.calendar.CalendarRepository
import com.nuvio.app.features.calendar.CalendarSeries
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import kotlinx.serialization.json.Json

object EpisodeReleaseNotificationsRepository {
    private const val calendarWaitMs = 15_000L

    private val log = Logger.withTag("EpisodeReleaseNotifications")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val refreshMutex = Mutex()

    private val _uiState = MutableStateFlow(EpisodeReleaseNotificationsUiState())
    val uiState: StateFlow<EpisodeReleaseNotificationsUiState> = _uiState.asStateFlow()

    @Volatile
    private var hasLoaded = false
    @Volatile
    private var scheduledRequests: List<EpisodeReleaseNotificationRequest>? = null

    init {
        scope.launch {
            _uiState.map { it.isEnabled }.distinctUntilChanged().collectLatest { enabled ->
                if (!enabled) return@collectLatest
                coroutineScope {
                    launch { CalendarRepository.refreshOnTargetChanges() }
                    CalendarRepository.completedRefreshes.collect { refreshScheduledNotifications() }
                }
            }
        }
    }

    fun ensureLoaded() {
        if (hasLoaded) return
        loadFromDisk()
        scope.launch {
            syncAuthorizationState(refreshIfEnabled = true)
        }
    }

    fun onProfileChanged() {
        loadFromDisk()
        scope.launch {
            syncAuthorizationState(refreshIfEnabled = true)
        }
    }

    fun clearLocalState() {
        hasLoaded = false
        _uiState.value = EpisodeReleaseNotificationsUiState()
        scope.launch {
            clearScheduledNotifications()
        }
    }

    internal fun applyFromSyncEnabled(enabled: Boolean) {
        ensureLoaded()
        if (_uiState.value.isEnabled == enabled) return

        _uiState.value = _uiState.value.copy(
            isEnabled = enabled,
            isLoading = false,
            errorMessage = null,
        )
        persist()

        scope.launch {
            refreshScheduledNotifications()
        }
    }

    fun setEnabled(enabled: Boolean) {
        ensureLoaded()
        scope.launch {
            if (!enabled) {
                clearScheduledNotifications()
                _uiState.value = _uiState.value.copy(
                    isEnabled = false,
                    isLoading = false,
                    errorMessage = null,
                )
                persist()
                return@launch
            }

            _uiState.value = _uiState.value.copy(
                isLoading = true,
                errorMessage = null,
            )

            val granted = runCatching { EpisodeReleaseNotificationPlatform.requestAuthorization() }
                .onFailure { error ->
                    log.e(error) { "Failed to request episode release notification permission" }
                }
                .getOrDefault(false)

            if (!granted) {
                _uiState.value = _uiState.value.copy(
                    isEnabled = false,
                    isLoading = false,
                    permissionGranted = false,
                    errorMessage = getString(Res.string.settings_notifications_permission_disabled),
                )
                persist()
                return@launch
            }

            _uiState.value = _uiState.value.copy(
                isEnabled = true,
                isLoading = false,
                permissionGranted = true,
                errorMessage = null,
            )
            persist()
            refreshScheduledNotifications()
        }
    }

    fun refreshAsync() {
        ensureLoaded()
        scope.launch {
            refreshScheduledNotifications()
        }
    }

    private fun loadFromDisk() {
        hasLoaded = true
        scheduledRequests = null

        val payload = EpisodeReleaseNotificationsStorage.loadPayload().orEmpty().trim()
        val stored = payload.takeIf { it.isNotEmpty() }
            ?.let { rawPayload ->
                runCatching {
                    json.decodeFromString<StoredEpisodeReleaseNotificationsPayload>(rawPayload)
                }.onFailure { error ->
                    log.w { "Failed to decode episode release notifications payload: ${error.message}" }
                }.getOrNull()
            }

        _uiState.value = EpisodeReleaseNotificationsUiState(
            isEnabled = stored?.enabled ?: false,
            permissionGranted = false,
            errorMessage = null,
        )
    }

    private fun persist() {
        EpisodeReleaseNotificationsStorage.savePayload(
            json.encodeToString(
                StoredEpisodeReleaseNotificationsPayload(enabled = _uiState.value.isEnabled),
            ),
        )
    }

    private suspend fun syncAuthorizationState(refreshIfEnabled: Boolean) {
        val granted = runCatching { EpisodeReleaseNotificationPlatform.notificationsAuthorized() }
            .onFailure { error ->
                log.w { "Failed to read episode release notification permission: ${error.message}" }
            }
            .getOrDefault(false)

        _uiState.value = _uiState.value.copy(
            permissionGranted = granted,
            errorMessage = when {
                _uiState.value.isEnabled && !granted -> runBlocking { getString(Res.string.settings_notifications_permission_disabled) }
                else -> _uiState.value.errorMessage
            },
        )

        if (refreshIfEnabled && _uiState.value.isEnabled) {
            refreshScheduledNotifications()
        }
    }

    private suspend fun refreshScheduledNotifications() {
        refreshMutex.withLock {
            val permissionGranted = runCatching { EpisodeReleaseNotificationPlatform.notificationsAuthorized() }
                .onFailure { error ->
                    log.w { "Failed to refresh episode release notification permission: ${error.message}" }
                }
                .getOrDefault(false)

            if (!_uiState.value.isEnabled || !permissionGranted) {
                clearScheduledNotifications()
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    permissionGranted = permissionGranted,
                    errorMessage = if (_uiState.value.isEnabled && !permissionGranted) {
                        runBlocking { getString(Res.string.settings_notifications_permission_disabled) }
                    } else {
                        null
                    },
                )
                return
            }

            CalendarRepository.ensureSourcesLoaded()
            val series = withTimeoutOrNull(calendarWaitMs) { CalendarRepository.series.first() } ?: return
            val requests = buildUpcomingRequests(series)
            if (requests != scheduledRequests) {
                scheduledRequests = runCatching { EpisodeReleaseNotificationPlatform.scheduleEpisodeReleaseNotifications(requests) }
                    .onFailure { error ->
                        log.e(error) { "Failed to schedule episode release notifications" }
                    }
                    .map { requests }
                    .getOrNull()
            }

            _uiState.value = _uiState.value.copy(
                isLoading = false,
                permissionGranted = true,
                errorMessage = null,
            )
        }
    }

    private suspend fun clearScheduledNotifications() {
        scheduledRequests = null
        runCatching { EpisodeReleaseNotificationPlatform.clearScheduledEpisodeReleaseNotifications() }
            .onFailure { error ->
                log.w { "Failed to clear scheduled episode release notifications: ${error.message}" }
            }
    }

    private fun buildUpcomingRequests(series: List<CalendarSeries>): List<EpisodeReleaseNotificationRequest> {
        val profileId = ProfileRepository.activeProfileId
        val todayIsoDate = CurrentDateProvider.todayIsoDate()
        return series.flatMap { show ->
            show.episodes.mapNotNull { episode ->
                val releaseDate = releaseDateIso(episode.released)
                    ?.takeIf { it >= todayIsoDate }
                    ?: return@mapNotNull null

                EpisodeReleaseNotificationRequest(
                    requestId = buildEpisodeReleaseNotificationId(
                        profileId = profileId,
                        contentType = show.contentType,
                        contentId = show.contentId,
                        episodeId = episode.videoId,
                        releaseDateIso = releaseDate,
                    ),
                    notificationTitle = show.name.ifBlank { show.contentId },
                    notificationBody = buildEpisodeReleaseNotificationBody(
                        seasonNumber = episode.season,
                        episodeNumber = episode.episode,
                        episodeTitle = episode.title,
                    ),
                    releaseDateIso = releaseDate,
                    deepLinkUrl = buildMetaDeepLinkUrl(
                        type = show.contentType,
                        id = show.contentId,
                    ),
                    backdropUrl = show.background ?: episode.thumbnail ?: show.poster,
                )
            }
        }.sortedBy { it.releaseDateIso }
    }
}
