package com.nuvio.app.features.notifications

import com.nuvio.app.core.time.parseEpisodeReleaseLocalDate
import com.nuvio.app.features.profiles.MAX_PROFILES
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_player_episode_code_episode_only
import nuvio.composeapp.generated.resources.compose_player_episode_code_full
import nuvio.composeapp.generated.resources.notifications_episode_release_body_code
import nuvio.composeapp.generated.resources.notifications_episode_release_body_code_title
import nuvio.composeapp.generated.resources.notifications_episode_release_body_generic
import nuvio.composeapp.generated.resources.notifications_episode_release_body_title
import org.jetbrains.compose.resources.getString
import kotlin.math.abs

@Serializable
sealed interface NotificationProfileScope {
    @Serializable
    @SerialName("all")
    data object AllProfiles : NotificationProfileScope

    @Serializable
    @SerialName("selected")
    data class SelectedProfiles(
        val profileIds: Set<Int>,
    ) : NotificationProfileScope

    fun includes(profileId: Int): Boolean = when (this) {
        AllProfiles -> true
        is SelectedProfiles -> profileId in profileIds
    }

    fun allowedProfileIds(knownProfileIds: Set<Int>): Set<Int> = when (this) {
        AllProfiles -> if (knownProfileIds.isNotEmpty()) knownProfileIds else (1..MAX_PROFILES).toSet()
        is SelectedProfiles -> if (knownProfileIds.isNotEmpty()) profileIds.intersect(knownProfileIds) else profileIds
    }
}

data class EpisodeReleaseNotificationsUiState(
    val isEnabled: Boolean = false,
    val isLoading: Boolean = false,
    val permissionGranted: Boolean = false,
    val errorMessage: String? = null,
    val profileScope: NotificationProfileScope = NotificationProfileScope.AllProfiles,
    val isActiveProfileIncluded: Boolean = true,
)

@Serializable
internal data class StoredDeviceNotificationSettingsPayload(
    val version: Int = 1,
    val enabled: Boolean = false,
    val profileScope: NotificationProfileScope = NotificationProfileScope.AllProfiles,
)

@Serializable
internal data class StoredEpisodeReleaseNotificationsPayload(
    val enabled: Boolean = false,
)

internal data class EpisodeReleaseNotificationRequest(
    val requestId: String,
    val notificationTitle: String,
    val notificationBody: String,
    val releaseDateIso: String,
    val deepLinkUrl: String,
    val backdropUrl: String? = null,
)

internal const val EpisodeReleaseNotificationHour = 9
internal const val EpisodeReleaseNotificationMinute = 0
internal const val EpisodeReleaseNotificationIdPrefix = "episode-release-"
internal const val EpisodeReleaseTestNotificationIdPrefix = "episode-release-test-"

internal fun buildTrackedShowKey(
    type: String,
    id: String,
): String = "${normalizeSeriesType(type)}:${id.trim()}"

internal fun normalizeSeriesType(type: String): String = when (type.trim().lowercase()) {
    "tv", "show", "series", "tvshow" -> "series"
    else -> type.trim().lowercase()
}

internal fun isSeriesLibraryType(type: String): Boolean = normalizeSeriesType(type) == "series"

internal fun releaseDateIso(rawValue: String?): String? {
    return parseEpisodeReleaseLocalDate(rawValue)
}

internal fun buildEpisodeReleaseNotificationId(
    profileId: Int,
    contentType: String,
    contentId: String,
    episodeId: String,
    releaseDateIso: String,
): String {
    val contentHash = abs(buildTrackedShowKey(contentType, contentId).hashCode())
    val episodeHash = abs(episodeId.trim().ifBlank { releaseDateIso }.hashCode())
    return "$EpisodeReleaseNotificationIdPrefix$profileId-$contentHash-$episodeHash-$releaseDateIso"
}

internal fun isScheduledEpisodeReleaseNotificationId(requestId: String): Boolean =
    requestId.startsWith(EpisodeReleaseNotificationIdPrefix) &&
        !requestId.startsWith(EpisodeReleaseTestNotificationIdPrefix)

internal fun parseProfileIdFromEpisodeReleaseNotificationId(requestId: String): Int? {
    if (!isScheduledEpisodeReleaseNotificationId(requestId)) return null
    val suffix = requestId.removePrefix(EpisodeReleaseNotificationIdPrefix)
    val profileIdSegment = suffix.substringBefore('-', missingDelimiterValue = "")
    return profileIdSegment.toIntOrNull()?.takeIf { it > 0 }
}

internal fun migrateLegacyDeviceNotificationSettings(
    legacyActiveProfileEnabled: Boolean,
    activeProfileId: Int,
): StoredDeviceNotificationSettingsPayload =
    StoredDeviceNotificationSettingsPayload(
        version = 1,
        enabled = legacyActiveProfileEnabled,
        profileScope = NotificationProfileScope.SelectedProfiles(setOf(activeProfileId)),
    )

internal fun reconcileDeviceNotificationSettingsForProfiles(
    settings: StoredDeviceNotificationSettingsPayload,
    validProfileIds: Set<Int>,
    fallbackProfileId: Int,
): StoredDeviceNotificationSettingsPayload {
    if (validProfileIds.isEmpty()) return settings
    val scope = settings.profileScope
    if (scope !is NotificationProfileScope.SelectedProfiles) return settings

    val remaining = scope.profileIds.intersect(validProfileIds)
    return when {
        remaining == scope.profileIds && remaining.isNotEmpty() -> settings
        remaining.isNotEmpty() -> settings.copy(
            profileScope = NotificationProfileScope.SelectedProfiles(remaining),
        )
        else -> {
            val safeFallback = fallbackProfileId.takeIf { it in validProfileIds } ?: validProfileIds.min()
            settings.copy(
                enabled = false,
                profileScope = NotificationProfileScope.SelectedProfiles(setOf(safeFallback)),
            )
        }
    }
}

internal fun buildEpisodeReleaseNotificationBody(
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
): String = runBlocking {
    val code = when {
        seasonNumber != null && episodeNumber != null ->
            getString(Res.string.compose_player_episode_code_full, seasonNumber, episodeNumber)
        episodeNumber != null ->
            getString(Res.string.compose_player_episode_code_episode_only, episodeNumber)
        else -> ""
    }
    val title = episodeTitle?.trim().takeUnless { it.isNullOrBlank() }

    when {
        code.isNotBlank() && title != null ->
            getString(Res.string.notifications_episode_release_body_code_title, code, title)
        code.isNotBlank() ->
            getString(Res.string.notifications_episode_release_body_code, code)
        title != null ->
            getString(Res.string.notifications_episode_release_body_title, title)
        else ->
            getString(Res.string.notifications_episode_release_body_generic)
    }
}
