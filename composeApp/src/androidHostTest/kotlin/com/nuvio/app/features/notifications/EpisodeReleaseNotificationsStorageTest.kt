package com.nuvio.app.features.notifications

import android.app.Application
import android.content.Context
import com.nuvio.app.core.storage.PlatformLocalAccountDataCleaner
import com.nuvio.app.core.storage.ProfileScopedKey
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EpisodeReleaseNotificationsStorageTest {
    private lateinit var preferences: android.content.SharedPreferences

    @BeforeTest
    fun initialize() {
        val context = RuntimeEnvironment.getApplication()
        preferences = context.getSharedPreferences("nuvio_episode_release_notifications", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        EpisodeReleaseNotificationsStorage.initialize(context)
        PlatformLocalAccountDataCleaner.initialize(context)
    }

    @Test
    fun deviceSettingsPersistIndependentlyOfProfileKeys() {
        val devicePayload = """{"version":1,"enabled":true,"profileScope":{"type":"selected","profileIds":[2]}}"""
        EpisodeReleaseNotificationsStorage.saveDeviceSettingsPayload(devicePayload)

        preferences.edit()
            .putString(ProfileScopedKey.of("episode_release_notifications_payload", 1), """{"enabled":true}""")
            .putString(ProfileScopedKey.of("episode_release_notifications_payload", 2), """{"enabled":false}""")
            .commit()

        assertEquals(devicePayload, EpisodeReleaseNotificationsStorage.loadDeviceSettingsPayload())
        assertEquals("""{"enabled":true}""", EpisodeReleaseNotificationsStorage.loadLegacyProfilePayload(1))
        assertEquals("""{"enabled":false}""", EpisodeReleaseNotificationsStorage.loadLegacyProfilePayload(2))
        assertNull(EpisodeReleaseNotificationsStorage.loadLegacyProfilePayload(3))
    }

    @Test
    fun wipeClearsDeviceSettingsAndLegacyProfilePayloads() {
        EpisodeReleaseNotificationsStorage.saveDeviceSettingsPayload(
            """{"version":1,"enabled":true,"profileScope":{"type":"all"}}""",
        )
        preferences.edit()
            .putString(ProfileScopedKey.of("episode_release_notifications_payload", 1), """{"enabled":true}""")
            .commit()

        PlatformLocalAccountDataCleaner.wipe()

        assertNull(EpisodeReleaseNotificationsStorage.loadDeviceSettingsPayload())
        assertNull(EpisodeReleaseNotificationsStorage.loadLegacyProfilePayload(1))
    }
}
