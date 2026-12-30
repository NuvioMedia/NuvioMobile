package com.nuvio.app.features.player

import android.app.Application
import android.content.Context
import com.nuvio.app.core.sync.encodeSyncInt
import com.nuvio.app.core.sync.encodeSyncString
import com.nuvio.app.core.sync.preservingDeviceLocalPlayerSettings
import kotlinx.serialization.json.buildJsonObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

// Simulates a tablet receiving the profile blob pushed by a phone (#1807).
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SubtitleSizeDeviceLocalSyncTest {
    @BeforeTest
    fun initialize() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("nuvio_player_settings", Context.MODE_PRIVATE).edit().clear().commit()
        PlayerSettingsStorage.initialize(context)
        PlayerSettingsRepository.clearLocalState()
    }

    @AfterTest
    fun clear() { PlayerSettingsRepository.clearLocalState() }

    @Test
    fun phoneBlobKeepsTabletSubtitleSizeAndOffsetButSyncsColor() {
        PlayerSettingsRepository.setSubtitleStyle(SubtitleStyleState.DEFAULT.copy(fontSizeSp = 32, bottomOffset = 60))
        val phoneBlob = buildJsonObject {
            put("subtitle_text_color", encodeSyncString("#FFFF00"))
            put("subtitle_font_size_sp", encodeSyncInt(18))
            put("subtitle_bottom_offset", encodeSyncInt(20))
        }

        PlayerSettingsStorage.replaceFromSyncPayload(
            preservingDeviceLocalPlayerSettings(phoneBlob, PlayerSettingsStorage.exportToSyncPayload()),
        )
        PlayerSettingsRepository.onProfileChanged()

        val style = PlayerSettingsRepository.uiState.value.subtitleStyle
        assertEquals(32, style.fontSizeSp)
        assertEquals(60, style.bottomOffset)
        assertEquals("#FFFF00", PlayerSettingsStorage.loadSubtitleTextColor())
    }
}
