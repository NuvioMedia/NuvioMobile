package com.nuvio.app.features.notifications

import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.profiles.MAX_PROFILES
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSCalendar
import platform.Foundation.NSDate
import platform.Foundation.NSDateComponents
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.timeIntervalSince1970
import platform.UserNotifications.UNNotificationAttachment
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNCalendarNotificationTrigger
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNUserNotificationCenter
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fwrite
import kotlin.coroutines.resume

@OptIn(ExperimentalForeignApi::class)
internal actual object EpisodeReleaseNotificationPlatform {
    private const val scheduledIdsKey = "episode_release_notification_scheduled_ids"
    private const val attachmentDirectoryName = "episode_release_notification_attachments"
    private val httpClient = HttpClient(Darwin) {
        install(HttpTimeout) {
            requestTimeoutMillis = 15_000
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 15_000
        }
    }

    actual suspend fun notificationsAuthorized(): Boolean = suspendCancellableCoroutine { continuation ->
        UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { settings ->
            val status = settings?.authorizationStatus
            continuation.resume(
                status == UNAuthorizationStatusAuthorized || status == UNAuthorizationStatusProvisional,
            )
        }
    }

    actual suspend fun requestAuthorization(): Boolean = suspendCancellableCoroutine { continuation ->
        UNUserNotificationCenter.currentNotificationCenter().requestAuthorizationWithOptions(
            options = UNAuthorizationOptionAlert or UNAuthorizationOptionSound or UNAuthorizationOptionBadge,
        ) { granted, _ ->
            continuation.resume(granted)
        }
    }

    actual suspend fun scheduleEpisodeReleaseNotificationsForProfile(
        profileId: Int,
        requests: List<EpisodeReleaseNotificationRequest>,
    ) {
        clearScheduledEpisodeReleaseNotificationsForProfile(profileId)

        val center = UNUserNotificationCenter.currentNotificationCenter()

        requests.forEach { request ->
            val dateComponents = buildDateComponents(request.releaseDateIso) ?: return@forEach
            val scheduledDate = NSCalendar.currentCalendar.dateFromComponents(dateComponents) ?: return@forEach
            if (scheduledDate.timeIntervalSince1970 <= NSDate().timeIntervalSince1970) return@forEach

            val content = buildNotificationContent(request)
            val trigger = UNCalendarNotificationTrigger.triggerWithDateMatchingComponents(
                dateComponents = dateComponents,
                repeats = false,
            )
            val notificationRequest = UNNotificationRequest.requestWithIdentifier(
                identifier = request.requestId,
                content = content,
                trigger = trigger,
            )
            addNotificationRequestAwaiting(center, notificationRequest)
        }
    }

    actual suspend fun clearScheduledEpisodeReleaseNotificationsForProfile(profileId: Int) {
        val matchingIds = pendingEpisodeReleaseNotificationIds()
            .filter { id -> parseProfileIdFromEpisodeReleaseNotificationId(id) == profileId }
        if (matchingIds.isNotEmpty()) {
            UNUserNotificationCenter.currentNotificationCenter()
                .removePendingNotificationRequestsWithIdentifiers(matchingIds)
        }
        NSUserDefaults.standardUserDefaults.removeObjectForKey(ProfileScopedKey.of(scheduledIdsKey, profileId))
    }

    actual suspend fun pruneScheduledEpisodeReleaseNotifications(allowedProfileIds: Set<Int>) {
        val disallowedIds = pendingEpisodeReleaseNotificationIds().filter { id ->
            val parsedProfileId = parseProfileIdFromEpisodeReleaseNotificationId(id)
            parsedProfileId == null || parsedProfileId !in allowedProfileIds
        }
        if (disallowedIds.isNotEmpty()) {
            UNUserNotificationCenter.currentNotificationCenter()
                .removePendingNotificationRequestsWithIdentifiers(disallowedIds)
        }
        val defaults = NSUserDefaults.standardUserDefaults
        (1..MAX_PROFILES).forEach { profileId ->
            if (profileId !in allowedProfileIds) {
                defaults.removeObjectForKey(ProfileScopedKey.of(scheduledIdsKey, profileId))
            }
        }
    }

    actual suspend fun clearAllScheduledEpisodeReleaseNotifications() {
        val pendingIds = pendingEpisodeReleaseNotificationIds()
        if (pendingIds.isNotEmpty()) {
            UNUserNotificationCenter.currentNotificationCenter()
                .removePendingNotificationRequestsWithIdentifiers(pendingIds)
        }
        val defaults = NSUserDefaults.standardUserDefaults
        (1..MAX_PROFILES).forEach { profileId ->
            defaults.removeObjectForKey(ProfileScopedKey.of(scheduledIdsKey, profileId))
        }
    }

    private suspend fun pendingEpisodeReleaseNotificationIds(): List<String> =
        suspendCancellableCoroutine { continuation ->
            UNUserNotificationCenter.currentNotificationCenter()
                .getPendingNotificationRequestsWithCompletionHandler { requests ->
                    val ids = requests.orEmpty()
                        .mapNotNull { (it as? UNNotificationRequest)?.identifier }
                        .filter(::isScheduledEpisodeReleaseNotificationId)
                    if (continuation.isActive) {
                        continuation.resume(ids)
                    }
                }
        }

    private suspend fun addNotificationRequestAwaiting(
        center: UNUserNotificationCenter,
        request: UNNotificationRequest,
    ) = suspendCancellableCoroutine<Unit> { continuation ->
        center.addNotificationRequest(request) { _ ->
            if (continuation.isActive) {
                continuation.resume(Unit)
            }
        }
    }

    private suspend fun buildNotificationContent(request: EpisodeReleaseNotificationRequest): UNMutableNotificationContent =
        UNMutableNotificationContent().apply {
            setTitle(request.notificationTitle)
            setBody(request.notificationBody)
            setUserInfo(mapOf("deeplink" to request.deepLinkUrl))
            attachmentFor(request)?.let { attachment ->
                setAttachments(listOf(attachment))
            }
        }

    private suspend fun attachmentFor(request: EpisodeReleaseNotificationRequest): UNNotificationAttachment? {
        val imageUrl = request.backdropUrl?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
        val localUrl = downloadBackdropToTemporaryFile(
            requestId = request.requestId,
            imageUrl = imageUrl,
        ) ?: return null

        return UNNotificationAttachment.attachmentWithIdentifier(
            request.requestId,
            localUrl,
            null as Map<Any?, *>?,
            null,
        )
    }

    private suspend fun downloadBackdropToTemporaryFile(
        requestId: String,
        imageUrl: String,
    ): NSURL? {
        val bytes: ByteArray = runCatching {
            httpClient.get(imageUrl).body<ByteArray>()
        }.getOrNull() ?: return null

        val directoryPath = NSTemporaryDirectory().trimEnd('/') + "/" + attachmentDirectoryName
        NSFileManager.defaultManager.createDirectoryAtPath(
            path = directoryPath,
            withIntermediateDirectories = true,
            attributes = null,
            error = null,
        )

        val fileExtension = imageUrl.substringAfterLast('.', "jpg")
            .substringBefore('?')
            .takeIf { extension -> extension.length in 2..5 }
            ?: "jpg"
        val filePath = "$directoryPath/$requestId.$fileExtension"
        val fileUrl = NSURL.fileURLWithPath(filePath)
        val wrote = bytes.writeToFile(filePath)
        if (!wrote) return null
        return fileUrl
    }

    private fun ByteArray.writeToFile(path: String): Boolean =
        usePinned { pinned ->
            val file = fopen(path, "wb") ?: return false
            try {
                val written = fwrite(
                    pinned.addressOf(0),
                    1.convert(),
                    size.convert(),
                    file,
                )
                written.toLong() == size.toLong()
            } finally {
                fclose(file)
            }
        }

    private fun buildDateComponents(releaseDateIso: String): NSDateComponents? {
        val parts = releaseDateIso.split('-')
        if (parts.size != 3) return null

        val year = parts[0].toLongOrNull() ?: return null
        val month = parts[1].toLongOrNull() ?: return null
        val day = parts[2].toLongOrNull() ?: return null

        return NSDateComponents().apply {
            this.year = year
            this.month = month
            this.day = day
            this.hour = EpisodeReleaseNotificationHour.toLong()
            this.minute = EpisodeReleaseNotificationMinute.toLong()
            this.second = 0
            this.calendar = NSCalendar.currentCalendar
            setTimeZone(NSCalendar.currentCalendar.timeZone)
        }
    }
}