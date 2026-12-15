package com.nuvio.app.features.mdblist

import android.app.Application
import android.content.Context
import com.nuvio.app.core.sync.decodeSyncString
import com.nuvio.app.core.sync.encodeSyncString
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MdbListSettingsRepositoryTest {
    @BeforeTest
    fun initialize() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("nuvio_mdblist_settings", Context.MODE_PRIVATE).edit().clear().commit()
        MdbListSettingsStorage.initialize(context)
        MdbListSettingsRepository.onProfileChanged()
    }

    @AfterTest
    fun clearState() {
        initialize()
    }

    @Test
    fun enabledPreferenceSurvivesReloadWithoutAPersonalKey() {
        MdbListSettingsRepository.setEnabled(true)
        MdbListSettingsRepository.onProfileChanged()

        val settings = MdbListSettingsRepository.snapshot()
        assertTrue(settings.enabled)
        assertEquals("", settings.apiKey)
        assertFalse(settings.hasCredentials)
    }

    @Test
    fun clearingAnOverrideDoesNotDisableRatings() {
        MdbListSettingsRepository.setEnabled(true)
        MdbListSettingsRepository.setApiKey(" separate-key ")
        MdbListSettingsRepository.onProfileChanged()
        assertEquals("separate-key", MdbListSettingsRepository.snapshot().apiKey)

        MdbListSettingsRepository.setApiKey(" ")
        MdbListSettingsRepository.onProfileChanged()

        assertTrue(MdbListSettingsRepository.snapshot().enabled)
        assertEquals("", MdbListSettingsRepository.snapshot().apiKey)
        assertEquals(true, MdbListSettingsStorage.loadEnabled())
        assertEquals("", MdbListSettingsStorage.loadApiKey())
    }

    @Test
    fun movingRatingProviderPersistsOrderAcrossReload() {
        val moved = MdbListSettingsRepository.moveRatingProvider(
            fromProviderId = MdbListMetadataService.PROVIDER_AUDIENCE,
            toProviderId = MdbListMetadataService.PROVIDER_IMDB,
        )

        assertTrue(moved)
        assertEquals(MdbListMetadataService.PROVIDER_AUDIENCE, MdbListSettingsRepository.snapshot().ratingOrder.first())

        MdbListSettingsRepository.onProfileChanged()
        assertEquals(MdbListMetadataService.PROVIDER_AUDIENCE, MdbListSettingsRepository.snapshot().ratingOrder.first())
        assertEquals(
            MdbListSettingsRepository.snapshot().ratingOrder.joinToString(","),
            MdbListSettingsStorage.loadRatingOrder(),
        )
    }

    @Test
    fun ratingOrderSyncsUsingTvCompatibleKey() {
        val tvOrder = "audience,imdb,metacritic,tomatoes,tmdb,trakt,letterboxd,mal"
        val payload = buildJsonObject {
            put("mdblist_rating_order", encodeSyncString(tvOrder))
        }

        MdbListSettingsStorage.replaceFromSyncPayload(payload)
        MdbListSettingsRepository.onProfileChanged()

        assertEquals(
            listOf("audience", "imdb", "metacritic", "tomatoes", "tmdb", "trakt", "letterboxd", "mal"),
            MdbListSettingsRepository.snapshot().ratingOrder,
        )
        assertEquals(
            tvOrder,
            MdbListSettingsStorage.exportToSyncPayload().decodeSyncString("mdblist_rating_order"),
        )
    }
}
