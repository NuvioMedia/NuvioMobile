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
}
