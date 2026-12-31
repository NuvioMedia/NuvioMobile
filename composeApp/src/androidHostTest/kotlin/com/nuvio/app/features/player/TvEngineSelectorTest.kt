package com.nuvio.app.features.player

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TvEngineSelectorTest {
    @Test fun exoBufferAccountsForTheDeviceHeap() {
        val mib = 1024L * 1024
        assertEquals((32 * mib).toInt(), tvExoBufferTargetBytes(96 * mib))
        assertEquals((128 * mib).toInt(), tvExoBufferTargetBytes(384 * mib))
        assertEquals((192 * mib).toInt(), tvExoBufferTargetBytes(768 * mib))
    }

    @Test fun handoffRequiresMatchingPlaybackAndOnlyConfirmsOnce() {
        TvHandoff.begin("movie") { 45000L }
        assertNull(TvHandoff.confirm("other"))
        assertEquals(45000L, TvHandoff.confirm("movie"))
        assertNull(TvHandoff.confirm("movie"))
        TvHandoff.begin("movie") { 9000L }
        TvHandoff.cancel()
        assertNull(TvHandoff.confirm("movie"))
    }

    @Test fun preserveHdrAndOnlyPromoteKnownSdrAss() {
        val ass = TvEmbeddedTextOption(0, "Arabic", "ar", "text/x-ssa")
        val hdr = TvVideoTelemetry(dolbyVision = true, hdr = true)
        assertTrue(hdr.mediaProfile(ass, false, false).hasDolbyVision)
        assertTrue(!hdr.mediaProfile(ass, false, false).hasComplexAss)
        assertTrue(!TvVideoTelemetry().mediaProfile(ass, false, false).hasComplexAss)
        assertTrue(TvVideoTelemetry(verifiedSdr = true).mediaProfile(ass, false, false).hasComplexAss)
    }

    private val dvTv = TvDeviceCapabilities(
        supportsDolbyVision = true,
        supportsHdr10 = true,
        supportsExoVideo = true,
        supportsMpvVideo = true,
    )
    private val hdrOnlyTv = TvDeviceCapabilities(
        supportsDolbyVision = false,
        supportsHdr10 = true,
        supportsExoVideo = true,
        supportsMpvVideo = true,
    )

    @Test
    fun manualPreferenceOverridesAutomaticEngineSelection() {
        val hdrAssMedia = TvMediaProfile(hasDolbyVision = true, isHdr = true, hasComplexAss = true)
        assertEquals(TvEngineType.EXO, TvEngineSelector.selectEngine(hdrAssMedia, dvTv, TvEnginePreference.EXO))
        assertEquals(TvEngineType.MPV, TvEngineSelector.selectEngine(hdrAssMedia, dvTv, TvEnginePreference.MPV))
    }

    @Test
    fun profileSevenPrefersExoInAutoAndRespectsManualOverride() {
        val profile = TvVideoTelemetry(codecs = "dvhe.07.06").mediaProfile(null, false, false)
        assertEquals(7, profile.dolbyVisionProfile)
        assertEquals(TvEngineType.EXO, TvEngineSelector.selectEngine(profile, dvTv, TvEnginePreference.AUTO))
        assertEquals(TvEngineType.MPV, TvEngineSelector.selectEngine(profile, dvTv, TvEnginePreference.MPV))
        assertEquals(TvEngineType.EXO, TvEngineSelector.selectEngine(profile, hdrOnlyTv, TvEnginePreference.AUTO))
        assertEquals(TvEngineType.MPV, TvEngineSelector.selectEngine(profile.copy(failedOnExo = true), dvTv, TvEnginePreference.AUTO))
        assertEquals(TvEngineType.MPV, TvEngineSelector.selectEngine(profile.copy(dolbyVisionProfile = 8), dvTv, TvEnginePreference.MPV))
    }

    @Test
    fun prefersExoForDolbyVisionAndHdrEvenWithAss() {
        val dvMedia = TvMediaProfile(hasDolbyVision = true, isHdr = true, hasComplexAss = true)
        assertEquals(TvEngineType.EXO, TvEngineSelector.selectEngine(dvMedia, dvTv, TvEnginePreference.AUTO))

        val hdrMedia = TvMediaProfile(hasDolbyVision = false, isHdr = true, hasComplexAss = true)
        assertEquals(TvEngineType.EXO, TvEngineSelector.selectEngine(hdrMedia, hdrOnlyTv, TvEnginePreference.AUTO))
    }

    @Test
    fun selectsMpvForSdrComplexAssAndFailsOverCleanly() {
        val sdrAnime = TvMediaProfile(hasDolbyVision = false, isHdr = false, hasComplexAss = true)
        assertEquals(TvEngineType.MPV, TvEngineSelector.selectEngine(sdrAnime, dvTv, TvEnginePreference.AUTO))

        val exoFailed = TvMediaProfile(isHdr = true, failedOnExo = true, failedOnMpv = false)
        assertEquals(TvEngineType.MPV, TvEngineSelector.selectEngine(exoFailed, dvTv, TvEnginePreference.AUTO))

        val bothFailed = TvMediaProfile(failedOnExo = true, failedOnMpv = true)
        assertNull(TvEngineSelector.selectEngine(bothFailed, dvTv, TvEnginePreference.AUTO))
    }

    @Test
    fun adaptiveBufferAndMpvOptionsEnforceTlsAndBounds() {
        val remuxBuf = calculateTvBufferBytes(
            bitrateBps = 80_000_000L,
            preset = TvMpvPreset.REMUX,
            availableMemBytes = 3L * 1024L * 1024L * 1024L,
        )
        // 80 decimal Mbit/s for 24 seconds = 240 MB (about 229 MiB).
        assertEquals(240_000_000L, remuxBuf)
        assertEquals(256L * 1024L * 1024L, calculateTvBufferBytes(160_000_000L, TvMpvPreset.REMUX, 3L shl 30))

        val lowMemBuf = calculateTvBufferBytes(
            bitrateBps = 80_000_000L,
            preset = TvMpvPreset.REMUX,
            availableMemBytes = 256L * 1024L * 1024L,
        )
        assertTrue(lowMemBuf in (32L * 1024L * 1024L)..(64L * 1024L * 1024L))

        val opts = buildTvMpvOptions(
            settings = TvMpvSettings.forPreset(TvMpvPreset.COMPAT),
            bufferBytes = remuxBuf,
            caFilePath = "/data/user/0/app/files/cacert.pem",
        )
        assertEquals("no", opts["hwdec"])
        assertEquals("yes", opts["tls-verify"])
        assertEquals("/data/user/0/app/files/cacert.pem", opts["tls-ca-file"])
        assertEquals("0", opts["osd-level"])
    }

    @Test
    fun extendedActionsAndExpandedSubtitleStateRoundTrip() {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        val seekAction = TvAction(TvCommand.SEEK_TO, episode = 7, value = 123_456L)
        val switchAction = TvAction(TvCommand.SWITCH_ENGINE, index = TvEnginePreference.MPV.mode, episode = TvMpvPreset.REMUX.code)
        val fontAction = TvAction(TvCommand.BUILTIN_FONT, index = 6, episode = 2)
        seekAction.write(out)
        switchAction.write(out)
        fontAction.write(out)

        val state = TvSubtitleState(
            sizePercent = 104,
            positionPercent = 12,
            brightnessPercent = 70,
            delayMs = 200,
            outlineLevel = 2,
            boxPercent = 25,
            shadowLevel = 1,
            fontIndex = 6,
            toneIndex = 1,
            captionsEnabled = true,
            selectedSubtitleTrack = 1,
            engineCode = TvEngineType.MPV.code,
            engineMode = TvEnginePreference.MPV.mode,
            mpvPreset = TvMpvPreset.REMUX.code,
            needsCustomFont = true,
            bufferedMs = 18_500L,
            subtitleNames = listOf("العربية · Synced", "English"),
            playbackReady = true,
            mediaBadges = "4K · HDR10 · 10-bit · MPV",
        )
        state.write(out)
        out.flush()

        val input = DataInputStream(bytes.toByteArray().inputStream())
        assertEquals(seekAction, TvAction.read(input))
        assertEquals(switchAction, TvAction.read(input))
        assertEquals(fontAction, TvAction.read(input))
        assertEquals(state, TvSubtitleState.read(input))
        assertEquals(0, input.available())
    }

    @Test
    fun fontFingerprintIsDeterministicAndDistinct() {
        val a = tvFontFingerprint("cairo-font-v1".encodeToByteArray())
        val b = tvFontFingerprint("cairo-font-v2".encodeToByteArray())
        assertEquals(64, a.length)
        assertEquals(a, tvFontFingerprint("cairo-font-v1".encodeToByteArray()))
        assertNotEquals(a, b)
    }
}
