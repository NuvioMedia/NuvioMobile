package com.nuvio.app.features.notifications

import com.nuvio.app.features.profiles.MAX_PROFILES
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EpisodeReleaseNotificationsPolicyTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `all profiles scope round trips and allows known profiles`() {
        val original = StoredDeviceNotificationSettingsPayload(
            version = 1,
            enabled = true,
            profileScope = NotificationProfileScope.AllProfiles,
        )

        val decoded = json.decodeFromString<StoredDeviceNotificationSettingsPayload>(
            json.encodeToString(original),
        )

        assertEquals(original, decoded)
        assertTrue(decoded.profileScope.includes(1))
        assertTrue(decoded.profileScope.includes(3))
        assertEquals(setOf(1, 2, 4), decoded.profileScope.allowedProfileIds(setOf(1, 2, 4)))
        assertEquals((1..MAX_PROFILES).toSet(), decoded.profileScope.allowedProfileIds(emptySet()))
    }

    @Test
    fun `selected profiles scope round trips for single and multiple ids`() {
        val single = StoredDeviceNotificationSettingsPayload(
            version = 1,
            enabled = true,
            profileScope = NotificationProfileScope.SelectedProfiles(setOf(2)),
        )
        val decodedSingle = json.decodeFromString<StoredDeviceNotificationSettingsPayload>(
            json.encodeToString(single),
        )
        assertEquals(single, decodedSingle)
        assertFalse(decodedSingle.profileScope.includes(1))
        assertTrue(decodedSingle.profileScope.includes(2))
        assertEquals(setOf(2), decodedSingle.profileScope.allowedProfileIds(setOf(1, 2, 3)))

        val multiple = StoredDeviceNotificationSettingsPayload(
            version = 1,
            enabled = true,
            profileScope = NotificationProfileScope.SelectedProfiles(setOf(1, 3)),
        )
        val decodedMultiple = json.decodeFromString<StoredDeviceNotificationSettingsPayload>(
            json.encodeToString(multiple),
        )
        assertEquals(multiple, decodedMultiple)
        assertTrue(decodedMultiple.profileScope.includes(1))
        assertFalse(decodedMultiple.profileScope.includes(2))
        assertTrue(decodedMultiple.profileScope.includes(3))
        assertEquals(setOf(1), decodedMultiple.profileScope.allowedProfileIds(setOf(1, 2)))
    }

    @Test
    fun `notification id helpers parse scheduled profile ids and reject test or malformed ids`() {
        val profileOneId = buildEpisodeReleaseNotificationId(
            profileId = 1,
            contentType = "series",
            contentId = "tt1234567",
            episodeId = "tt1234567:1:2",
            releaseDateIso = "2026-12-20",
        )
        val profileFourId = buildEpisodeReleaseNotificationId(
            profileId = 4,
            contentType = "series",
            contentId = "tt7654321",
            episodeId = "tt7654321:2:1",
            releaseDateIso = "2026-12-25",
        )

        assertTrue(isScheduledEpisodeReleaseNotificationId(profileOneId))
        assertEquals(1, parseProfileIdFromEpisodeReleaseNotificationId(profileOneId))
        assertTrue(isScheduledEpisodeReleaseNotificationId(profileFourId))
        assertEquals(4, parseProfileIdFromEpisodeReleaseNotificationId(profileFourId))

        assertFalse(isScheduledEpisodeReleaseNotificationId("episode-release-test-2-1700000000"))
        assertNull(parseProfileIdFromEpisodeReleaseNotificationId("episode-release-test-2-1700000000"))
        assertFalse(isScheduledEpisodeReleaseNotificationId("downloads-123"))
        assertNull(parseProfileIdFromEpisodeReleaseNotificationId("episode-release-0-1-2-2026-12-20"))
        assertNull(parseProfileIdFromEpisodeReleaseNotificationId("episode-release-abc-1-2-2026-12-20"))
        assertNull(parseProfileIdFromEpisodeReleaseNotificationId("episode-release-"))
    }

    @Test
    fun `legacy migration binds device settings to active profile`() {
        val enabledMigration = migrateLegacyDeviceNotificationSettings(
            legacyActiveProfileEnabled = true,
            activeProfileId = 2,
        )
        assertEquals(
            StoredDeviceNotificationSettingsPayload(
                version = 1,
                enabled = true,
                profileScope = NotificationProfileScope.SelectedProfiles(setOf(2)),
            ),
            enabledMigration,
        )

        val disabledMigration = migrateLegacyDeviceNotificationSettings(
            legacyActiveProfileEnabled = false,
            activeProfileId = 3,
        )
        assertEquals(
            StoredDeviceNotificationSettingsPayload(
                version = 1,
                enabled = false,
                profileScope = NotificationProfileScope.SelectedProfiles(setOf(3)),
            ),
            disabledMigration,
        )
    }

    @Test
    fun `reconcile disables alerts when sole selected profile is deleted`() {
        val settings = StoredDeviceNotificationSettingsPayload(
            version = 1,
            enabled = true,
            profileScope = NotificationProfileScope.SelectedProfiles(setOf(2)),
        )

        val reconciled = reconcileDeviceNotificationSettingsForProfiles(
            settings = settings,
            validProfileIds = setOf(1, 3),
            fallbackProfileId = 3,
        )

        assertEquals(
            StoredDeviceNotificationSettingsPayload(
                version = 1,
                enabled = false,
                profileScope = NotificationProfileScope.SelectedProfiles(setOf(3)),
            ),
            reconciled,
        )
    }

    @Test
    fun `reconcile keeps remaining selected profiles when one of multiple is deleted`() {
        val settings = StoredDeviceNotificationSettingsPayload(
            version = 1,
            enabled = true,
            profileScope = NotificationProfileScope.SelectedProfiles(setOf(1, 2)),
        )

        val reconciled = reconcileDeviceNotificationSettingsForProfiles(
            settings = settings,
            validProfileIds = setOf(1, 3),
            fallbackProfileId = 3,
        )

        assertEquals(
            StoredDeviceNotificationSettingsPayload(
                version = 1,
                enabled = true,
                profileScope = NotificationProfileScope.SelectedProfiles(setOf(1)),
            ),
            reconciled,
        )
    }

    @Test
    fun `reconcile keeps all profiles and ignores empty valid profile list`() {
        val allSettings = StoredDeviceNotificationSettingsPayload(
            version = 1,
            enabled = true,
            profileScope = NotificationProfileScope.AllProfiles,
        )
        assertEquals(
            allSettings,
            reconcileDeviceNotificationSettingsForProfiles(
                settings = allSettings,
                validProfileIds = setOf(1),
                fallbackProfileId = 1,
            ),
        )

        val selectedSettings = StoredDeviceNotificationSettingsPayload(
            version = 1,
            enabled = true,
            profileScope = NotificationProfileScope.SelectedProfiles(setOf(2)),
        )
        assertEquals(
            selectedSettings,
            reconcileDeviceNotificationSettingsForProfiles(
                settings = selectedSettings,
                validProfileIds = emptySet(),
                fallbackProfileId = 1,
            ),
        )
    }
}
