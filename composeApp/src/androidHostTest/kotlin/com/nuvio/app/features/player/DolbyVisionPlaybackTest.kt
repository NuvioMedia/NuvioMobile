package com.nuvio.app.features.player

import android.app.Application
import android.content.Context
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.core.sync.decodeSyncBoolean
import com.nuvio.app.core.sync.encodeSyncBoolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DolbyVisionPlaybackTest {
    private val manual = DolbyVisionSettings(mode = DolbyVisionMode.DV81_LIBDOVI)

    private fun resolve(
        codecs: String = "dvhe.07.06",
        settings: DolbyVisionSettings = DolbyVisionSettings(),
        retry: DvRetry = DvRetry.INITIAL,
        available: Boolean = true,
        auto: DolbyVisionMode = DolbyVisionMode.DV81_LIBDOVI,
        mime: String = MimeTypes.VIDEO_DOLBY_VISION,
    ) = DvPlan.resolve(mime, codecs, settings, retry, { available }, { auto })

    @Test
    fun oldPreferenceOnlyAppliesInTheAbsenceOfAnExplicitMode() {
        assertEquals(DolbyVisionMode.AUTO, DolbyVisionMode.fromStored(null, false))
        assertEquals(DolbyVisionMode.HDR10_BASE_LAYER, DolbyVisionMode.fromStored(null, true))
        assertEquals(DolbyVisionMode.OFF, DolbyVisionMode.fromStored("OFF", true))
        assertEquals(DolbyVisionMode.AUTO, DolbyVisionMode.fromStored("bogus", false))
    }

    @Test
    fun migratesLegacyProfileAndKeepsLevel5DeviceLocalOnSync() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("nuvio_player_settings", Context.MODE_PRIVATE)
        val other = ProfileScopedKey.of("dv7_handling_mode", 99)
        prefs.edit().clear().putBoolean(ProfileScopedKey.of("map_dv7_to_hevc"), true)
            .putString(other, "OFF").commit()
        PlayerSettingsStorage.initialize(context)
        assertEquals(DolbyVisionMode.HDR10_BASE_LAYER, PlayerSettingsStorage.loadDolbyVision().mode)
        val selected = manual.copy(convertProfile5 = true, preserveMapping = true, conversionMode = 4,
            stripHdr10Plus = true, zeroLevel5 = true)
        PlayerSettingsStorage.saveDolbyVision(selected)
        assertEquals(selected, PlayerSettingsStorage.loadDolbyVision())
        val payload = PlayerSettingsStorage.exportToSyncPayload()
        assertFalse("zero_dovi_level5" in payload)
        assertEquals(false, payload.decodeSyncBoolean("map_dv7_to_hevc"))
        PlayerSettingsStorage.saveDolbyVision(DolbyVisionSettings())
        PlayerSettingsStorage.replaceFromSyncPayload(payload)
        assertEquals(selected.copy(zeroLevel5 = false), PlayerSettingsStorage.loadDolbyVision())
        PlayerSettingsStorage.saveDolbyVision(selected)
        PlayerSettingsStorage.replaceFromSyncPayload(buildJsonObject {
            put("map_dv7_to_hevc", encodeSyncBoolean(true))
        })
        assertEquals(DolbyVisionSettings(mode = DolbyVisionMode.HDR10_BASE_LAYER, zeroLevel5 = true),
            PlayerSettingsStorage.loadDolbyVision())
        assertEquals("OFF", prefs.getString(other, null))
    }

    @Test
    fun mapsFormatAndKeepsCodecPrefixLevelAndDimensions() {
        val source = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvh1.07.09").setWidth(3840).build()
        val converted = resolve("dvh1.07.09").decoderFormat(source)
        assertEquals("dvh1.08.09", converted.codecs)
        assertEquals(3840, converted.width)
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, converted.sampleMimeType)
        val stripped = resolve(auto = DolbyVisionMode.HDR10_BASE_LAYER).decoderFormat(source)
        assertEquals(MimeTypes.VIDEO_H265, stripped.sampleMimeType)
        assertNull(stripped.codecs)
        assertSame(source, resolve(auto = DolbyVisionMode.OFF).decoderFormat(source))
    }

    @Test
    fun profile5NeverUsesTheHevcBaseLayer() {
        for (mode in DolbyVisionMode.entries) {
            val plan = resolve("dvhe.05.06", DolbyVisionSettings(mode, convertProfile5 = true))
            assertFalse(plan.strip)
            assertEquals(if (mode == DolbyVisionMode.DV81_LIBDOVI) 2 else -1, plan.mode)
            assertNull(nextDvRetry(plan, DvRetry.INITIAL))
        }
        assertFalse(resolve("dvhe.05.06", manual).converting)
        assertEquals(2, resolve("dvhe.05.06", manual.copy(convertProfile5 = true, conversionMode = 4)).mode)
    }

    @Test
    fun nativeAvailabilityAndOverrides() {
        assertEquals(2, resolve().mode)
        assertEquals(2, resolve(settings = manual).mode)
        assertEquals(4, resolve(settings = manual.copy(preserveMapping = true)).mode)
        for (mode in 0..4) {
            assertEquals(mode, resolve(settings = manual.copy(conversionMode = mode)).mode)
            assertEquals(2, resolve(settings = DolbyVisionSettings(conversionMode = mode)).mode)
        }
        val unavailable = resolve(settings = manual, available = false)
        assertTrue(unavailable.strip)
        assertFalse(unavailable.converting)
        assertEquals(0, unavailable.flags)
    }

    @Test
    fun mode2RetryIsBoundedAndForcedModeIsRespected() {
        val plan = resolve(settings = manual)
        assertEquals(DvRetry.MEL, nextDvRetry(plan, DvRetry.INITIAL))
        val mel = resolve(settings = manual, retry = DvRetry.MEL)
        assertEquals(1, mel.mode)
        assertEquals(DvRetry.BASE_LAYER, nextDvRetry(mel, DvRetry.MEL))
        val fallback = resolve(settings = manual, retry = DvRetry.BASE_LAYER)
        assertTrue(fallback.strip)
        assertNull(nextDvRetry(fallback, DvRetry.BASE_LAYER))
        assertEquals(DvRetry.BASE_LAYER, nextDvRetry(resolve(), DvRetry.INITIAL))
        val forced = resolve(settings = manual.copy(conversionMode = 2))
        assertEquals(DvRetry.BASE_LAYER, nextDvRetry(forced, DvRetry.INITIAL))
    }

    @Test
    fun metadataOptionsDontCauseNonHevcOrProfile8Conversion() {
        val settings = manual.copy(stripHdr10Plus = true, zeroLevel5 = true)
        assertEquals(0, resolve("dvav.09.06", settings).flags)
        assertEquals(0, resolve("avc1.64002a", settings, mime = MimeTypes.VIDEO_H264).flags)
        assertEquals(DoviBridge.AV1 or DoviBridge.STRIP_HDR10_PLUS, resolve("dav1.10.06", settings).flags)
        val dv8 = resolve("dvhe.08.06", settings)
        assertFalse(dv8.converting)
        assertEquals(DoviBridge.ZERO_L5 or DoviBridge.STRIP_HDR10_PLUS, dv8.flags)
        assertTrue(resolve("dvhe.08.06", settings.copy(mode = DolbyVisionMode.STRIP_DV)).strip)
        assertFalse(resolve("dvhe.08.06", settings.copy(mode = DolbyVisionMode.HDR10_BASE_LAYER)).strip)
    }
}
