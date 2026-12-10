package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlayerGestureTuningTest {
    private val film = 2 * 3_600_000L
    private val episode = 20 * 60_000L

    @Test
    fun shortSwipesSeekOnlyAFewSeconds() {
        assertEquals(3_000L, horizontalSeekOffsetMs(dx = 240f, width = 2400f, durationMs = film))
        assertEquals(-3_000L, horizontalSeekOffsetMs(dx = -240f, width = 2400f, durationMs = film))
        assertTrue(horizontalSeekOffsetMs(dx = 1200f, width = 2400f, durationMs = film) in 35_000L..45_000L)
    }

    @Test
    fun fullWidthSwipeKeepsTheOldReach() {
        assertEquals(120_000L, horizontalSeekOffsetMs(dx = 2400f, width = 2400f, durationMs = film))
        assertEquals(60_000L, horizontalSeekOffsetMs(dx = 2400f, width = 2400f, durationMs = episode))
        assertEquals(0L, horizontalSeekOffsetMs(dx = 0f, width = 2400f, durationMs = film))
        assertEquals(0L, horizontalSeekOffsetMs(dx = 100f, width = 0f, durationMs = film))
    }

    @Test
    fun seekGrowsWithTheSwipe() {
        var last = 0L
        for (dx in 0..2400 step 60) {
            val offset = horizontalSeekOffsetMs(dx.toFloat(), 2400f, film)
            assertTrue(offset >= last)
            last = offset
        }
    }

    @Test
    fun pinchZoomIsDampedAndNeverBelowTheOriginal() {
        val zoomed = pinchVideoZoomScale(initialScale = 1f, ratio = 2f)
        assertTrue(zoomed > 1.4f && zoomed < 2f)
        assertEquals(VideoZoomMin, pinchVideoZoomScale(initialScale = 1f, ratio = 0.5f))
        assertEquals(VideoZoomMax, pinchVideoZoomScale(initialScale = 3f, ratio = 4f))
    }

    @Test
    fun pinchNearTheOriginalSnapsBackToIt() {
        assertEquals(VideoZoomMin, pinchVideoZoomScale(initialScale = 1f, ratio = 1.1f))
        assertEquals(VideoZoomMin, pinchVideoZoomScale(initialScale = 1.5f, ratio = 0.55f))
    }
}
