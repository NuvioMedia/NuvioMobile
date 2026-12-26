package com.nuvio.app.features.player

import android.app.Application
import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.view.Display
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.core.sync.decodeSyncBoolean
import com.nuvio.app.core.sync.encodeSyncBoolean
import com.nuvio.app.core.sync.encodeSyncInt
import com.nuvio.app.core.sync.encodeSyncString
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.profiles.ProfileStorage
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
import org.robolectric.Shadows.shadowOf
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
    fun dolbyVisionSettingsStayLocalWhenOldOrEmptyProfilePayloadsArrive() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("nuvio_player_settings", Context.MODE_PRIVATE)
        prefs.edit().clear().putBoolean(ProfileScopedKey.of("map_dv7_to_hevc"), true).commit()
        PlayerSettingsStorage.initialize(context)
        PlayerSettingsStorage.replaceFromSyncPayload(buildJsonObject {})
        assertEquals(DolbyVisionMode.HDR10_BASE_LAYER, PlayerSettingsStorage.loadDolbyVision().mode)

        PlayerSettingsStorage.saveShowLoadingOverlay(true)
        val before = PlayerSettingsStorage.exportToSyncPayload()
        val local = manual.copy(
            convertProfile5 = true, preserveMapping = true, conversionMode = 4,
            stripHdr10Plus = true, zeroLevel5 = true,
        )
        PlayerSettingsStorage.saveDolbyVision(local)
        val payload = PlayerSettingsStorage.exportToSyncPayload()
        assertEquals(before, payload)
        assertTrue(payload.keys.intersect(DolbyVisionKeys.all).isEmpty())
        assertEquals(true, payload.decodeSyncBoolean("show_loading_overlay"))

        PlayerSettingsStorage.replaceFromSyncPayload(buildJsonObject {
            put("map_dv7_to_hevc", encodeSyncBoolean(false))
            put("dv7_handling_mode", encodeSyncString("OFF"))
            put("experimental_dv5_to_dv81_enabled", encodeSyncBoolean(false))
            put("experimental_dv7_to_dv81_preserve_mapping_enabled", encodeSyncBoolean(false))
            put("dv7_libdovi_mode_override", encodeSyncInt(0))
            put("strip_hdr10plus_sei", encodeSyncBoolean(false))
            put("zero_dovi_level5", encodeSyncBoolean(false))
            put("show_loading_overlay", encodeSyncBoolean(false))
        })
        assertEquals(local, PlayerSettingsStorage.loadDolbyVision())
        assertEquals(false, PlayerSettingsStorage.loadShowLoadingOverlay())
        PlayerSettingsStorage.replaceFromSyncPayload(buildJsonObject {})
        assertEquals(local, PlayerSettingsStorage.loadDolbyVision())
    }

    @Test
    fun switchingProfilesRestoresOnlyThatProfilesLocalDolbyVisionSettings() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("nuvio_player_settings", Context.MODE_PRIVATE).edit().clear().commit()
        PlayerSettingsStorage.initialize(context)
        ProfileStorage.initialize(context)
        val original = ProfileRepository.activeProfileId
        val first = manual.copy(convertProfile5 = true, conversionMode = 2, zeroLevel5 = true)
        val second = DolbyVisionSettings(mode = DolbyVisionMode.HDR10_PLUS)
        try {
            ProfileRepository.selectProfile(1)
            PlayerSettingsRepository.setDolbyVision(first)
            ProfileRepository.selectProfile(2)
            PlayerSettingsStorage.replaceFromSyncPayload(buildJsonObject {
                put("map_dv7_to_hevc", encodeSyncBoolean(true))
            })
            assertEquals(DolbyVisionSettings(), PlayerSettingsStorage.loadDolbyVision())
            PlayerSettingsRepository.setDolbyVision(second)
            ProfileRepository.selectProfile(1)
            assertEquals(first, PlayerSettingsRepository.uiState.value.dolbyVision)
            ProfileRepository.selectProfile(2)
            assertEquals(second, PlayerSettingsRepository.uiState.value.dolbyVision)
        } finally {
            ProfileRepository.selectProfile(original)
            PlayerSettingsRepository.clearLocalState()
        }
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
    fun profile5NeverUsesTheHevcBaseLayerOrRewritesColorMetadata() {
        for (mode in DolbyVisionMode.entries) {
            val plan = DvPlan.resolve(
                MimeTypes.VIDEO_DOLBY_VISION, "dvhe.05.06",
                DolbyVisionSettings(mode, convertProfile5 = true, conversionMode = 4),
                DvRetry.INITIAL, { true }, { error("No Profile 5 base layer") },
                supportsProfile8 = {
                    assertEquals(DolbyVisionMode.DV81_LIBDOVI, mode)
                    true
                },
            )
            assertFalse(plan.strip)
            assertFalse(plan.converting)
            assertEquals(-1, plan.mode)
            assertEquals(0, plan.flags)
            assertEquals(mode == DolbyVisionMode.DV81_LIBDOVI, plan.profile5Via8)
            if (plan.profile5Via8) {
                assertEquals(DvRetry.NATIVE_PROFILE_5, nextDvRetry(plan, DvRetry.INITIAL))
            } else {
                assertNull(nextDvRetry(plan, DvRetry.INITIAL))
            }
        }
    }

    @Test
    fun profile5UsesFullRangePqOnlyWithExplicitDv81AndCompatibleDecoder() {
        val enabled = manual.copy(convertProfile5 = true)
        for (prefix in listOf("dvhe", "dvh1")) {
            val source = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                .setCodecs("$prefix.05.06").setWidth(1920).setHeight(1080).build()
            fun plan(
                settings: DolbyVisionSettings,
                supported: Boolean = true,
                retry: DvRetry = DvRetry.INITIAL,
            ) = DvPlan.resolve(
                source.sampleMimeType, source.codecs, settings, retry, { true },
                { error("Profile 5 cannot use the base-layer policy") },
                supportsHdr10Plus = { error("Profile 5 cannot generate HDR10+") },
                supportsProfile8 = { supported },
            )
            val mapped = plan(enabled).decoderFormat(source)
            assertEquals("$prefix.08.06", mapped.codecs)
            assertEquals(MimeTypes.VIDEO_DOLBY_VISION, mapped.sampleMimeType)
            assertEquals(source.width, mapped.width)
            assertEquals(source.height, mapped.height)
            val color = checkNotNull(mapped.colorInfo)
            assertEquals(C.COLOR_SPACE_BT2020, color.colorSpace)
            assertEquals(C.COLOR_TRANSFER_ST2084, color.colorTransfer)
            assertEquals(C.COLOR_RANGE_FULL, color.colorRange)
            assertEquals(10, color.lumaBitdepth)
            assertEquals(10, color.chromaBitdepth)
            assertSame(source, plan(manual).decoderFormat(source))
            assertSame(source, plan(enabled, supported = false).decoderFormat(source))
            val retry = plan(enabled, retry = DvRetry.NATIVE_PROFILE_5)
            assertSame(source, retry.decoderFormat(source))
            assertNull(nextDvRetry(retry, DvRetry.NATIVE_PROFILE_5))
            // Switching back to Auto retains the switch value but must stop the override.
            assertSame(source, plan(enabled.copy(mode = DolbyVisionMode.AUTO)).decoderFormat(source))
        }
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

    private val plus = DolbyVisionSettings(mode = DolbyVisionMode.HDR10_PLUS)
    private val pq = ColorInfo.Builder()
        .setColorRange(C.COLOR_RANGE_LIMITED)
        .setColorSpace(C.COLOR_SPACE_BT2020)
        .setColorTransfer(C.COLOR_TRANSFER_ST2084)
        .setLumaBitdepth(10)
        .build()

    private fun plusPlan(
        codecs: String,
        color: ColorInfo? = pq,
        retry: DvRetry = DvRetry.INITIAL,
        available: Boolean = true,
        supported: Boolean = true,
        settings: DolbyVisionSettings = plus,
    ) = DvPlan.resolve(
        MimeTypes.VIDEO_DOLBY_VISION, codecs, settings, retry,
        available = { available }, autoMode = { error("Explicit mode called Auto") },
        color = color, supportsHdr10Plus = { supported },
    )

    @Test
    fun hdr10PlusChecksTheRegularDecoderWhenTunnelingIsUnavailable() {
        val context = RuntimeEnvironment.getApplication()
        val display = context.getSystemService(DisplayManager::class.java)
            .getDisplay(Display.DEFAULT_DISPLAY)
        shadowOf(display).setDisplayHdrCapabilities(
            display.displayId, 650f, 400f, 0.01f, Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS,
        )
        val source = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.07.06").setColorInfo(pq).build()
        fun decoder(profile: Int): MediaCodecInfo {
            val caps = CodecCapabilities().apply {
                profileLevels = arrayOf(CodecProfileLevel().apply { this.profile = profile })
            }
            return MediaCodecInfo.newInstance(
                "test.hevc", MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H265, caps,
                true, false, true, false, false,
            )
        }
        val hdr10Plus = decoder(CodecProfileLevel.HEVCProfileMain10HDR10Plus)
        val hdr10 = decoder(CodecProfileLevel.HEVCProfileMain10HDR10)
        fun supports(tunneled: MediaCodecInfo?, regular: MediaCodecInfo?, requestTunnel: Boolean = true): Boolean {
            val selector = MediaCodecSelector { _, _, tunnel -> listOfNotNull(if (tunnel) tunneled else regular) }
            return DolbyVisionBaseLayerPolicy.supportsHdr10Plus(context, source, requestTunnel, selector)
        }

        assertTrue(supports(null, hdr10Plus))
        assertTrue(supports(hdr10Plus, hdr10))
        assertFalse(supports(hdr10, hdr10Plus))
        assertFalse(supports(hdr10Plus, hdr10, requestTunnel = false))
        assertFalse(supports(null, hdr10))
        assertFalse(supports(null, null))
    }

    @Test
    fun hdr10PlusReplacesRpuOnlyOnSupportedPqBaseLayers() {
        for (codecs in listOf("dvhe.07.06", "dvh1.08.09")) {
            val plan = plusPlan(codecs, settings = plus.copy(stripHdr10Plus = true, zeroLevel5 = true))
            assertEquals(DoviBridge.GENERATE_HDR10_PLUS or DoviBridge.STRIP_DV, plan.flags)
            assertFalse(plan.converting)
            val source = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                .setCodecs(codecs).setColorInfo(pq).build()
            val mapped = plan.decoderFormat(source)
            assertEquals(MimeTypes.VIDEO_H265, mapped.sampleMimeType)
            assertEquals(pq, mapped.colorInfo)
            assertNull(mapped.codecs)
            assertEquals(DvRetry.BASE_LAYER, nextDvRetry(plan, DvRetry.INITIAL))
            val fallback = plusPlan(codecs, retry = DvRetry.BASE_LAYER)
            assertEquals(DoviBridge.STRIP_DV or DoviBridge.STRIP_HDR10_PLUS, fallback.flags)
            assertNull(nextDvRetry(fallback, DvRetry.BASE_LAYER))
            assertEquals(DoviBridge.STRIP_DV, plusPlan(codecs, supported = false).flags)
            assertEquals(0, plusPlan(codecs, available = false).flags)
        }
    }

    @Test
    fun hdr10PlusAvoidsUnclassifiedAndIncompatibleColorSpaces() {
        for (color in listOf(null, pq.buildUpon().setColorTransfer(C.COLOR_TRANSFER_HLG).build(),
            pq.buildUpon().setColorTransfer(C.COLOR_TRANSFER_SDR).build(),
            pq.buildUpon().setColorRange(C.COLOR_RANGE_FULL).build(),
            pq.buildUpon().setLumaBitdepth(8).build())) {
            assertFalse(plusPlan("dvhe.08.06", color).strip)
            assertFalse(plusPlan("dvhe.07.06", color).generatingHdr10Plus)
        }
        assertFalse(plusPlan("dvhe.07.06", pq.buildUpon().setColorRange(C.COLOR_RANGE_FULL).build()).strip)
        for (codec in listOf("dvhe.05.06", "dav1.10.06", "dvav.09.06")) {
            val plan = plusPlan(codec)
            assertFalse(plan.strip)
            assertFalse(plan.generatingHdr10Plus)
        }
    }

    @Test
    fun hdr10PlusModeLoadsFromLocalStorageAndRequiresPqInAuto() {
        assertEquals(DolbyVisionMode.HDR10_PLUS, DolbyVisionMode.fromStored("HDR10_PLUS", true))
        assertEquals(DoviBridge.STRIP_DV, resolve(auto = DolbyVisionMode.HDR10_BASE_LAYER).flags)
        assertFalse(resolve("dvhe.08.06").strip)
    }

    @Test
    fun autoPrefersNativeDvAndConversionBeforeConsideringHdr10Plus() {
        for (codec in listOf("dvhe.07.06", "dvh1.08.09")) {
            val native = DvPlan.resolve(
                MimeTypes.VIDEO_DOLBY_VISION, codec, DolbyVisionSettings(), DvRetry.INITIAL,
                { true }, { DolbyVisionMode.OFF }, pq, { error("Native DV has priority") },
            )
            assertFalse(native.strip)
            assertFalse(native.converting)
            assertFalse(native.generatingHdr10Plus)
        }
        val converted = DvPlan.resolve(
            MimeTypes.VIDEO_DOLBY_VISION, "dvhe.07.06", DolbyVisionSettings(), DvRetry.INITIAL,
            { true }, { DolbyVisionMode.DV81_LIBDOVI }, pq, { error("DV8.1 has priority") },
        )
        assertEquals(2, converted.mode)
        assertFalse(converted.generatingHdr10Plus)
    }

    @Test
    fun autoUsesHdr10PlusOnlyWhenTheOutputAndBaseLayerSupportIt() {
        for ((codec, profile) in listOf("dvhe.07.06" to 7, "dvh1.08.09" to 8)) {
            fun autoPlan(
                supported: Boolean = true,
                remove: Boolean = false,
                ready: Boolean = true,
                retry: DvRetry = DvRetry.INITIAL,
            ) = DvPlan.resolve(
                MimeTypes.VIDEO_DOLBY_VISION, codec, DolbyVisionSettings(stripHdr10Plus = remove), retry,
                { ready }, {
                    assertEquals(profile, it)
                    DolbyVisionMode.HDR10_BASE_LAYER
                }, pq, { supported },
            )
            val auto = autoPlan()
            assertTrue(auto.strip)
            assertEquals(DoviBridge.STRIP_DV or DoviBridge.GENERATE_HDR10_PLUS, auto.flags)
            assertEquals(DvRetry.BASE_LAYER, nextDvRetry(auto, DvRetry.INITIAL))
            val fallback = autoPlan(retry = DvRetry.BASE_LAYER)
            assertEquals(DoviBridge.STRIP_DV or DoviBridge.STRIP_HDR10_PLUS, fallback.flags)
            assertNull(nextDvRetry(fallback, DvRetry.BASE_LAYER))
            assertEquals(fallback, autoPlan(remove = true))
            assertEquals(DoviBridge.STRIP_DV, autoPlan(supported = false).flags)
            assertEquals(0, autoPlan(ready = false).flags)
        }
    }

    @Test
    fun autoUsesHevcWithoutClaimingSdrConversionWhenDisplayHasNoHdr() {
        for (codec in listOf("dvhe.07.06", "dvh1.08.09")) {
            val input = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                .setCodecs(codec).setColorInfo(pq).build()
            val plan = DvPlan.resolve(
                input.sampleMimeType, codec, DolbyVisionSettings(), DvRetry.INITIAL, { true },
                { DolbyVisionBaseLayerPolicy.choose(false, true, true, true) }, pq, { false },
            )
            val output = plan.decoderFormat(input)
            assertEquals(MimeTypes.VIDEO_H265, output.sampleMimeType)
            assertNull(output.codecs)
            assertEquals(DoviBridge.STRIP_DV, plan.flags)
            assertEquals(C.COLOR_TRANSFER_ST2084, output.colorInfo?.colorTransfer)
        }
    }

    @Test
    fun autoSkipsHdr10PlusForIncompatibleStreamsAndExplicitBaseMode() {
        val hlg = pq.buildUpon().setColorTransfer(C.COLOR_TRANSFER_HLG).build()
        val sdr = pq.buildUpon().setColorTransfer(C.COLOR_TRANSFER_SDR).build()
        for (color in listOf(null, hlg, sdr, pq.buildUpon().setColorRange(C.COLOR_RANGE_FULL).build())) {
            val plan = plusPlan("dvhe.08.06", color, settings = DolbyVisionSettings())
            assertFalse(plan.strip)
            assertFalse(plan.generatingHdr10Plus)
        }
        assertFalse(plusPlan("dvhe.05.06", settings = DolbyVisionSettings()).strip)
        val explicit = DolbyVisionSettings(mode = DolbyVisionMode.HDR10_BASE_LAYER)
        assertEquals(DoviBridge.STRIP_DV, plusPlan("dvhe.07.06", settings = explicit).flags)
    }

    @Test
    fun av1RemovalUsesAv1DecoderAndIndependentMetadataFlags() {
        val source = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dav1.10.06").setColorInfo(pq).build()
        val settings = DolbyVisionSettings(mode = DolbyVisionMode.STRIP_DV, stripHdr10Plus = true)
        val plan = plusPlan("dav1.10.06", settings = settings)
        assertEquals(DoviBridge.AV1 or DoviBridge.STRIP_DV or DoviBridge.STRIP_HDR10_PLUS, plan.flags)
        assertEquals(MimeTypes.VIDEO_AV1, plan.decoderFormat(source).sampleMimeType)
        assertNull(plan.decoderFormat(source).codecs)
        assertFalse(plusPlan("dav1.10.06", settings = settings, available = false).strip)
        val base = DolbyVisionSettings(mode = DolbyVisionMode.HDR10_BASE_LAYER)
        assertEquals(DoviBridge.AV1 or DoviBridge.STRIP_DV, plusPlan("dav1.10.06", settings = base).flags)
        assertFalse(plusPlan("dav1.10.06", null, settings = base).strip)
    }

    @Test
    fun streamInfoDistinguishesAuthoredGeneratedAndMissingHdr10Plus() {
        fun label(status: Int) = DolbyVisionMetadataFormatter.formatStreamInfoLabel(
            null, 8, null, MimeTypes.VIDEO_H265, null, C.COLOR_TRANSFER_ST2084,
            convertedToDv81 = false, playingBaseLayerFallback = true, hdr10PlusStatus = status,
        )
        assertEquals("Profile 8.1 → HDR10+", label(DoviBridge.GENERATED_HDR10_PLUS))
        assertEquals("Profile 8.1 · HDR10+", label(DoviBridge.ORIGINAL_HDR10_PLUS))
        assertEquals("Profile 8.1 → HDR10", label(0))
    }
}
