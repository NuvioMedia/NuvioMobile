package com.nuvio.app.features.notifications

internal expect object EpisodeReleaseNotificationPlatform {
    suspend fun notificationsAuthorized(): Boolean
    suspend fun requestAuthorization(): Boolean
    suspend fun scheduleEpisodeReleaseNotificationsForProfile(
        profileId: Int,
        requests: List<EpisodeReleaseNotificationRequest>,
    )
    suspend fun clearScheduledEpisodeReleaseNotificationsForProfile(profileId: Int)
    suspend fun pruneScheduledEpisodeReleaseNotifications(allowedProfileIds: Set<Int>)
    suspend fun clearAllScheduledEpisodeReleaseNotifications()
}