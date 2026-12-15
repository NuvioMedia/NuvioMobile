package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VideoQualitySelectionTest {

    @Test
    fun `formatStandardQualityLabel matches resolution and bitrate table`() {
        data class Case(val width: Int, val height: Int, val bitrate: Int = 0, val expected: String)

        val cases = listOf(
            Case(1920, 1080, expected = "1080p"),
            Case(1920, 800, expected = "1080p"),
            Case(1280, 720, expected = "720p"),
            Case(1280, 536, expected = "720p"),
            Case(3840, 2160, expected = "4K"),
            Case(3840, 1600, expected = "4K"),
            Case(2560, 1440, expected = "1440p"),
            Case(2560, 1080, expected = "1080p"),
            Case(854, 480, expected = "480p"),
            Case(640, 360, expected = "360p"),
            Case(426, 240, expected = "240p"),
            Case(800, 0, expected = "800w"),
            Case(0, 0, bitrate = 1_500_000, expected = "1500 kbps"),
        )

        for (case in cases) {
            assertEquals(
                case.expected,
                formatStandardQualityLabel(
                    width = case.width,
                    height = case.height,
                    bitrate = case.bitrate,
                ),
                message = "Failed for ${case.width}x${case.height} bitrate=${case.bitrate}",
            )
        }
    }

    @Test
    fun `buildVideoQualityTrackList merges duplicate resolutions sorts descending and prepends Auto`() {
        val raw = listOf(
            VideoQualityTrack(index = 0, id = "v720a", label = "720p", width = 1280, height = 720, bitrate = 2_000_000),
            VideoQualityTrack(index = 1, id = "v720b", label = "720p", width = 1280, height = 720, bitrate = 3_500_000),
            VideoQualityTrack(index = 2, id = "v1080", label = "1080p", width = 1920, height = 1080, bitrate = 6_000_000),
        )

        val result = buildVideoQualityTrackList(raw, hasVideoOverride = false)

        assertEquals(3, result.size)
        assertTrue(result[0].isAuto && result[0].isSelected)
        assertEquals("v1080", result[1].id)
        assertEquals("v720b", result[2].id)
    }

    @Test
    fun `buildVideoQualityTrackList returns empty when at most one unique quality`() {
        val single = listOf(
            VideoQualityTrack(index = 0, id = "v1080a", label = "1080p", width = 1920, height = 1080, bitrate = 4_000_000),
            VideoQualityTrack(index = 1, id = "v1080b", label = "1080p", width = 1920, height = 1080, bitrate = 6_000_000),
        )
        assertEquals(emptyList(), buildVideoQualityTrackList(single, hasVideoOverride = false))
    }

    @Test
    fun `findMatchingVideoQualityTarget matches identity then index fallback then null`() {
        val target = VideoQualityTrack(index = 0, id = "v1080", label = "1080p", width = 1920, height = 1080, bitrate = 5_000_000)

        // Exact identity match even when index shifted to 2
        val shiftedCandidates = listOf(
            VideoQualityTrack(index = 0, id = "v720", label = "", width = 1280, height = 720, bitrate = 2_000_000) to "wrong-720",
            VideoQualityTrack(index = 2, id = "v1080", label = "", width = 1920, height = 1080, bitrate = 5_000_000) to "exact-1080",
        )
        assertEquals("exact-1080", findMatchingVideoQualityTarget(target, shiftedCandidates))

        // Index fallback when id changed
        val retaggedCandidates = listOf(
            VideoQualityTrack(index = 0, id = "other-id", label = "", width = 1920, height = 1080, bitrate = 5_000_000) to "fallback-idx0",
        )
        assertEquals("fallback-idx0", findMatchingVideoQualityTarget(target, retaggedCandidates))

        // No match
        val missingCandidates = listOf(
            VideoQualityTrack(index = 3, id = "other-id", label = "", width = 1280, height = 720, bitrate = 2_000_000) to "other",
        )
        assertNull(findMatchingVideoQualityTarget(target, missingCandidates))
    }

    @Test
    fun `resolveVideoQualitySelectionUpdate keeps existing selection when track selection fails`() {
        val unchanged = resolveVideoQualitySelectionUpdate(
            currentSelectedIndex = 2,
            currentIsUserExplicit = true,
            requestedIndex = 99,
            applied = false,
        )
        assertEquals(2, unchanged.selectedIndex)
        assertTrue(unchanged.isUserExplicitSelection)

        val unchangedDefault = resolveVideoQualitySelectionUpdate(
            currentSelectedIndex = -1,
            currentIsUserExplicit = false,
            requestedIndex = 99,
            applied = false,
        )
        assertEquals(-1, unchangedDefault.selectedIndex)
        assertEquals(false, unchangedDefault.isUserExplicitSelection)

        val updated = resolveVideoQualitySelectionUpdate(
            currentSelectedIndex = -1,
            currentIsUserExplicit = false,
            requestedIndex = 1,
            applied = true,
        )
        assertEquals(1, updated.selectedIndex)
        assertTrue(updated.isUserExplicitSelection)
    }

    @Test
    fun `buildVideoQualityTrackList handles hls two tracks and empty and single track`() {
        assertEquals(emptyList(), buildVideoQualityTrackList(emptyList(), hasVideoOverride = false))

        val singleTrack = listOf(
            VideoQualityTrack(index = 0, id = "v1080", label = "1080p", width = 1920, height = 1080, bitrate = 5_000_000),
        )
        assertEquals(emptyList(), buildVideoQualityTrackList(singleTrack, hasVideoOverride = false))

        val hlsTwoTracks = listOf(
            VideoQualityTrack(index = 0, id = "v480", label = "480p", width = 854, height = 480, bitrate = 1_200_000),
            VideoQualityTrack(index = 1, id = "v1080", label = "1080p", width = 1920, height = 1080, bitrate = 5_000_000),
        )
        val result = buildVideoQualityTrackList(hlsTwoTracks, hasVideoOverride = false)
        assertEquals(3, result.size)
        assertTrue(result[0].isAuto && result[0].isSelected)
        assertEquals("v1080", result[1].id)
        assertEquals("v480", result[2].id)
    }

    @Test
    fun `buildVideoQualityTrackList excludes unsupported higher track and picks highest supported`() {
        val tracksWithUnsupported4k = listOf(
            VideoQualityTrack(index = 0, id = "v480", label = "480p", width = 854, height = 480, bitrate = 1_200_000, isSupported = true),
            VideoQualityTrack(index = 1, id = "v1080", label = "1080p", width = 1920, height = 1080, bitrate = 5_000_000, isSupported = true),
            VideoQualityTrack(index = 2, id = "v4k", label = "4K", width = 3840, height = 2160, bitrate = 15_000_000, isSupported = false),
        )
        val result = buildVideoQualityTrackList(tracksWithUnsupported4k, hasVideoOverride = false)
        assertEquals(3, result.size)
        assertTrue(result[0].isAuto)
        assertEquals("v1080", result[1].id)
        assertEquals("v480", result[2].id)

        // If 4K is unsupported and only 1080p is supported, no selector is shown
        val singleSupportedLeft = listOf(
            VideoQualityTrack(index = 0, id = "v1080", label = "1080p", width = 1920, height = 1080, bitrate = 5_000_000, isSupported = true),
            VideoQualityTrack(index = 1, id = "v4k", label = "4K", width = 3840, height = 2160, bitrate = 15_000_000, isSupported = false),
        )
        assertEquals(emptyList(), buildVideoQualityTrackList(singleSupportedLeft, hasVideoOverride = false))
    }

    @Test
    fun `buildVideoQualityTrackList keeps bitrate only tracks without resolution distinct and sorted`() {
        val bitrateOnly = listOf(
            VideoQualityTrack(
                index = 0,
                id = "low",
                label = formatStandardQualityLabel(0, 0, bitrate = 800_000, index = 0),
                width = 0,
                height = 0,
                bitrate = 800_000,
            ),
            VideoQualityTrack(
                index = 1,
                id = "high",
                label = formatStandardQualityLabel(0, 0, bitrate = 2_400_000, index = 1),
                width = 0,
                height = 0,
                bitrate = 2_400_000,
            ),
        )
        val result = buildVideoQualityTrackList(bitrateOnly, hasVideoOverride = false)
        assertEquals(3, result.size)
        assertTrue(result[0].isAuto && result[0].isSelected)
        assertEquals("high", result[1].id)
        assertEquals("2400 kbps", result[1].label)
        assertEquals("low", result[2].id)
        assertEquals("800 kbps", result[2].label)
    }

    @Test
    fun `resolveDefaultVideoQualityTarget returns highest supported track or null`() {
        assertNull(resolveDefaultVideoQualityTarget(emptyList()))

        val singleTrack = buildVideoQualityTrackList(
            listOf(VideoQualityTrack(index = 0, id = "v1080", label = "1080p", width = 1920, height = 1080, bitrate = 5_000_000)),
            hasVideoOverride = false,
        )
        assertNull(resolveDefaultVideoQualityTarget(singleTrack))

        val multiWithUnsupported4k = buildVideoQualityTrackList(
            listOf(
                VideoQualityTrack(index = 0, id = "v480", label = "480p", width = 854, height = 480, bitrate = 1_200_000, isSupported = true),
                VideoQualityTrack(index = 1, id = "v1080", label = "1080p", width = 1920, height = 1080, bitrate = 5_000_000, isSupported = true),
                VideoQualityTrack(index = 2, id = "v4k", label = "4K", width = 3840, height = 2160, bitrate = 15_000_000, isSupported = false),
            ),
            hasVideoOverride = false,
        )
        assertEquals("v1080", resolveDefaultVideoQualityTarget(multiWithUnsupported4k)?.id)
    }

    @Test
    fun `applyDefaultVideoQualityIfNeeded applies highest track once and respects manual selection and retry limit`() {
        val tracks = buildVideoQualityTrackList(
            listOf(
                VideoQualityTrack(index = 0, id = "v480", label = "480p", width = 854, height = 480, bitrate = 1_200_000),
                VideoQualityTrack(index = 1, id = "v1080", label = "1080p", width = 1920, height = 1080, bitrate = 5_000_000),
            ),
            hasVideoOverride = false,
        )

        // 1. Late-arriving tracks: empty at start -> no call, then tracks arrive -> applies highest (1080p, index 1)
        var calls = 0
        val emptyStep = applyDefaultVideoQualityIfNeeded(
            tracks = emptyList(),
            currentSelectedIndex = -1,
            isUserExplicitSelection = false,
            defaultApplied = false,
            attempts = 0,
        ) { calls++; true }
        assertEquals(-1, emptyStep.selectedIndex)
        assertEquals(false, emptyStep.defaultApplied)
        assertEquals(0, calls)

        val lateApplied = applyDefaultVideoQualityIfNeeded(
            tracks = tracks,
            currentSelectedIndex = emptyStep.selectedIndex,
            isUserExplicitSelection = false,
            defaultApplied = emptyStep.defaultApplied,
            attempts = emptyStep.attempts,
        ) { idx -> calls++; idx == 1 }
        assertEquals(1, lateApplied.selectedIndex)
        assertTrue(lateApplied.defaultApplied)
        assertEquals(1, lateApplied.attempts)
        assertEquals(1, calls)

        // 2. Does not re-apply after success
        val afterSuccess = applyDefaultVideoQualityIfNeeded(
            tracks = tracks,
            currentSelectedIndex = lateApplied.selectedIndex,
            isUserExplicitSelection = false,
            defaultApplied = lateApplied.defaultApplied,
            attempts = lateApplied.attempts,
        ) { calls++; true }
        assertEquals(1, afterSuccess.selectedIndex)
        assertEquals(1, calls)

        // 3. Does not apply after manual selection (including manual Auto = -1)
        val afterManualAuto = applyDefaultVideoQualityIfNeeded(
            tracks = tracks,
            currentSelectedIndex = -1,
            isUserExplicitSelection = true,
            defaultApplied = false,
            attempts = 0,
        ) { calls++; true }
        assertEquals(-1, afterManualAuto.selectedIndex)
        assertEquals(false, afterManualAuto.defaultApplied)
        assertEquals(1, calls)

        // 4. Caps retries at 2 attempts when selectTrack fails
        var failCalls = 0
        val fail1 = applyDefaultVideoQualityIfNeeded(
            tracks = tracks,
            currentSelectedIndex = -1,
            isUserExplicitSelection = false,
            defaultApplied = false,
            attempts = 0,
        ) { failCalls++; false }
        assertEquals(-1, fail1.selectedIndex)
        assertEquals(false, fail1.defaultApplied)
        assertEquals(1, fail1.attempts)

        val fail2 = applyDefaultVideoQualityIfNeeded(
            tracks = tracks,
            currentSelectedIndex = fail1.selectedIndex,
            isUserExplicitSelection = false,
            defaultApplied = fail1.defaultApplied,
            attempts = fail1.attempts,
        ) { failCalls++; false }
        assertEquals(-1, fail2.selectedIndex)
        assertEquals(false, fail2.defaultApplied)
        assertEquals(2, fail2.attempts)

        val fail3 = applyDefaultVideoQualityIfNeeded(
            tracks = tracks,
            currentSelectedIndex = fail2.selectedIndex,
            isUserExplicitSelection = false,
            defaultApplied = fail2.defaultApplied,
            attempts = fail2.attempts,
        ) { failCalls++; true }
        assertEquals(-1, fail3.selectedIndex)
        assertEquals(2, failCalls)

        // 5. After source change (state reset to defaultApplied=false, attempts=0, explicit=false), applies again
        var sourceChangeCalls = 0
        val newSourceStep = applyDefaultVideoQualityIfNeeded(
            tracks = tracks,
            currentSelectedIndex = -1,
            isUserExplicitSelection = false,
            defaultApplied = false,
            attempts = 0,
        ) { sourceChangeCalls++; true }
        assertEquals(1, newSourceStep.selectedIndex)
        assertTrue(newSourceStep.defaultApplied)
        assertEquals(1, sourceChangeCalls)
    }
}
