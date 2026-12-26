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
    private var loadedProfileId: Int? = null
    @Volatile
    private var deviceSettings = StoredDeviceNotificationSettingsPayload()
    @Volatile
    private var pendingLegacyCleanup = false
    private val scheduledRequestsByProfile = mutableMapOf<Int, List<EpisodeReleaseNotificationRequest>>()

    init {
        scope.launch {
            _uiState
                .map { it.isEnabled && it.isActiveProfileIncluded }
                .distinctUntilChanged()
                .collectLatest { shouldScheduleActiveProfile ->
                    if (!shouldScheduleActiveProfile) return@collectLatest
                    coroutineScope {
                        launch { CalendarRepository.refreshOnTargetChanges() }
                        CalendarRepository.completedRefreshes.collect { refreshScheduledNotifications() }
                    }
                }
        }
    }

    fun ensureLoaded() {
        val activeProfileId = ProfileRepository.activeProfileId
        if (hasLoaded && loadedProfileId == activeProfileId) return
        loadFromDisk(activeProfileId)
        scope.launch {
            syncAuthorizationState(refreshIfEnabled = true)
        }
    }

    fun onProfileChanged(profileId: Int) {
        loadFromDisk(profileId)
        scope.launch {
            syncAuthorizationState(refreshIfEnabled = true)
        }
    }

    fun onProfilesUpdated(validProfileIds: Set<Int>) {
        if (validProfileIds.isEmpty()) return
        val activeProfileId = ProfileRepository.activeProfileId
        if (!hasLoaded || loadedProfileId != activeProfileId) {
            loadFromDisk(activeProfileId)
        }

        val reconciled = reconcileDeviceNotificationSettingsForProfiles(
            settings = deviceSettings,
            validProfileIds = validProfileIds,
            fallbackProfileId = activeProfileId,
        )
        if (reconciled == deviceSettings) return

        deviceSettings = reconciled
        persistDeviceSettings()
        _uiState.value = _uiState.value.copy(
            isEnabled = reconciled.enabled,
            profileScope = reconciled.profileScope,
            isActiveProfileIncluded = reconciled.profileScope.includes(activeProfileId),
        )
        scope.launch {
            refreshScheduledNotifications(forcePrune = true)
        }
    }

    fun onProfileDeleted(
        deletedProfileId: Int,
        remainingProfileIds: Set<Int>,
    ) {
        scope.launch {
            refreshMutex.withLock {
                scheduledRequestsByProfile.remove(deletedProfileId)
                runCatching {
                    EpisodeReleaseNotificationPlatform.clearScheduledEpisodeReleaseNotificationsForProfile(deletedProfileId)
                }.onFailure { error ->
                    log.w { "Failed to clear scheduled notifications for deleted profile $deletedProfileId: ${error.message}" }
                }
            }
        }
        onProfilesUpdated(remainingProfileIds)
    }

    fun clearLocalState() {
        hasLoaded = false
        loadedProfileId = null
        deviceSettings = StoredDeviceNotificationSettingsPayload()
        pendingLegacyCleanup = false
        _uiState.value = EpisodeReleaseNotificationsUiState()
        scope.launch {
            refreshMutex.withLock {
                clearAllScheduledNotificationsLocked()
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        ensureLoaded()
        scope.launch {
            val activeProfileId = ProfileRepository.activeProfileId
            if (!enabled) {
                deviceSettings = deviceSettings.copy(enabled = false)
                persistDeviceSettings()
                refreshMutex.withLock {
                    clearAllScheduledNotificationsLocked()
                }
                _uiState.value = _uiState.value.copy(
                    isEnabled = false,
                    isLoading = false,
                    errorMessage = null,
                    profileScope = deviceSettings.profileScope,
                    isActiveProfileIncluded = deviceSettings.profileScope.includes(activeProfileId),
                )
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
                deviceSettings = deviceSettings.copy(enabled = false)
                persistDeviceSettings()
                _uiState.value = _uiState.value.copy(
                    isEnabled = false,
                    isLoading = false,
                    permissionGranted = false,
                    errorMessage = getString(Res.string.settings_notifications_permission_disabled),
                )
                return@launch
            }

            val currentScope = deviceSettings.profileScope
            val nextScope = if (
                currentScope is NotificationProfileScope.SelectedProfiles &&
                currentScope.profileIds.isEmpty()
            ) {
                NotificationProfileScope.SelectedProfiles(setOf(activeProfileId))
            } else {
                currentScope
            }

            deviceSettings = deviceSettings.copy(
                enabled = true,
                profileScope = nextScope,
            )
            persistDeviceSettings()
            _uiState.value = _uiState.value.copy(
                isEnabled = true,
                isLoading = false,
                permissionGranted = true,
                errorMessage = null,
                profileScope = nextScope,
                isActiveProfileIncluded = nextScope.includes(activeProfileId),
            )
            refreshScheduledNotifications(forcePrune = true)
        }
    }

    fun setProfileScope(profileScope: NotificationProfileScope) {
        ensureLoaded()
        val activeProfileId = ProfileRepository.activeProfileId
        deviceSettings = deviceSettings.copy(profileScope = profileScope)
        persistDeviceSettings()
        _uiState.value = _uiState.value.copy(
            profileScope = profileScope,
            isActiveProfileIncluded = profileScope.includes(activeProfileId),
        )
        scope.launch {
            refreshScheduledNotifications(forcePrune = true)
        }
    }

    fun refreshAsync() {
        ensureLoaded()
        scope.launch {
            refreshScheduledNotifications()
        }
    }

    private fun loadFromDisk(profileId: Int) {
        val rawDevicePayload = EpisodeReleaseNotificationsStorage.loadDeviceSettingsPayload()
            .orEmpty()
            .trim()
        val decodedDevice = rawDevicePayload.takeIf { it.isNotEmpty() }
            ?.let { rawPayload ->
                runCatching {
                    json.decodeFromString<StoredDeviceNotificationSettingsPayload>(rawPayload)
                }.onFailure { error ->
                    log.w { "Failed to decode device notification settings payload: ${error.message}" }
                }.getOrNull()
            }

        if (decodedDevice != null) {
            deviceSettings = decodedDevice
        } else {
            val legacyRaw = EpisodeReleaseNotificationsStorage.loadLegacyProfilePayload(profileId)
                .orEmpty()
                .trim()
            val legacy = legacyRaw.takeIf { it.isNotEmpty() }
                ?.let { rawPayload ->
                    runCatching {
                        json.decodeFromString<StoredEpisodeReleaseNotificationsPayload>(rawPayload)
                    }.onFailure { error ->
                        log.w { "Failed to decode legacy episode release notifications payload: ${error.message}" }
                    }.getOrNull()
                }
            deviceSettings = migrateLegacyDeviceNotificationSettings(
                legacyActiveProfileEnabled = legacy?.enabled == true,
                activeProfileId = profileId,
            )
            pendingLegacyCleanup = true
            persistDeviceSettings()
        }

        loadedProfileId = profileId
        hasLoaded = true
        _uiState.value = _uiState.value.copy(
            isEnabled = deviceSettings.enabled,
            isLoading = false,
            errorMessage = null,
            profileScope = deviceSettings.profileScope,
            isActiveProfileIncluded = deviceSettings.profileScope.includes(profileId),
        )
    }

    private fun persistDeviceSettings() {
        EpisodeReleaseNotificationsStorage.saveDeviceSettingsPayload(
            json.encodeToString(deviceSettings),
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
                deviceSettings.enabled && !granted -> runBlocking { getString(Res.string.settings_notifications_permission_disabled) }
                else -> _uiState.value.errorMessage
            },
        )

        if (refreshIfEnabled && (deviceSettings.enabled || pendingLegacyCleanup)) {
            refreshScheduledNotifications()
        }
    }

    private suspend fun refreshScheduledNotifications(forcePrune: Boolean = false) {
        refreshMutex.withLock {
            val targetProfileId = ProfileRepository.activeProfileId
            if (!hasLoaded || loadedProfileId != targetProfileId) {
                loadFromDisk(targetProfileId)
            }

            val permissionGranted = runCatching { EpisodeReleaseNotificationPlatform.notificationsAuthorized() }
                .onFailure { error ->
                    log.w { "Failed to refresh episode release notification permission: ${error.message}" }
                }
                .getOrDefault(false)

            if (!deviceSettings.enabled || !permissionGranted) {
                clearAllScheduledNotificationsLocked()
                pendingLegacyCleanup = false
                _uiState.value = _uiState.value.copy(
                    isEnabled = deviceSettings.enabled,
                    isLoading = false,
                    permissionGranted = permissionGranted,
                    profileScope = deviceSettings.profileScope,
                    isActiveProfileIncluded = deviceSettings.profileScope.includes(targetProfileId),
                    errorMessage = if (deviceSettings.enabled && !permissionGranted) {
                        runBlocking { getString(Res.string.settings_notifications_permission_disabled) }
                    } else {
                        null
                    },
                )
                return
            }

            val knownProfileIds = ProfileRepository.state.value.profiles.map { it.profileIndex }.toSet()
            val allowedProfileIds = deviceSettings.profileScope.allowedProfileIds(knownProfileIds)
            if (forcePrune || pendingLegacyCleanup) {
                runCatching {
                    EpisodeReleaseNotificationPlatform.pruneScheduledEpisodeReleaseNotifications(allowedProfileIds)
                }.onFailure { error ->
                    log.w { "Failed to prune scheduled episode release notifications: ${error.message}" }
                }
                scheduledRequestsByProfile.keys.retainAll(allowedProfileIds)
                pendingLegacyCleanup = false
            }

            if (!deviceSettings.profileScope.includes(targetProfileId)) {
                _uiState.value = _uiState.value.copy(
                    isEnabled = deviceSettings.enabled,
                    isLoading = false,
                    permissionGranted = true,
                    profileScope = deviceSettings.profileScope,
                    isActiveProfileIncluded = false,
                    errorMessage = null,
                )
                return
            }

            CalendarRepository.ensureSourcesLoaded()
            val series = withTimeoutOrNull(calendarWaitMs) { CalendarRepository.series.first() } ?: return
            if (
                ProfileRepository.activeProfileId != targetProfileId ||
                !deviceSettings.enabled ||
                !deviceSettings.profileScope.includes(targetProfileId)
            ) {
                return
            }

            val requests = buildUpcomingRequests(
                profileId = targetProfileId,
                series = series,
            )
            if (requests != scheduledRequestsByProfile[targetProfileId]) {
                runCatching {
                    EpisodeReleaseNotificationPlatform.scheduleEpisodeReleaseNotificationsForProfile(
                        profileId = targetProfileId,
                        requests = requests,
                    )
                }.onFailure { error ->
                    log.e(error) { "Failed to schedule episode release notifications for profile $targetProfileId" }
                }.onSuccess {
                    scheduledRequestsByProfile[targetProfileId] = requests
                }
            }

            _uiState.value = _uiState.value.copy(
                isEnabled = deviceSettings.enabled,
                isLoading = false,
                permissionGranted = true,
                profileScope = deviceSettings.profileScope,
                isActiveProfileIncluded = true,
                errorMessage = null,
            )
        }
    }

    private suspend fun clearAllScheduledNotificationsLocked() {
        scheduledRequestsByProfile.clear()
        runCatching { EpisodeReleaseNotificationPlatform.clearAllScheduledEpisodeReleaseNotifications() }
            .onFailure { error ->
                log.w { "Failed to clear scheduled episode release notifications: ${error.message}" }
            }
    }

    private fun buildUpcomingRequests(
        profileId: Int,
        series: List<CalendarSeries>,
    ): List<EpisodeReleaseNotificationRequest> {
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
