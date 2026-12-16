package com.nuvio.app.core.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class ShimmerSegmentsTest {

    private fun assertPartitionsWidth(
        start: Float,
        bandWidth: Float,
        width: Float,
    ) {
        val segs = skeletonSegments(start = start, bandWidth = bandWidth, width = width)
        val ordered = listOfNotNull(segs.left, segs.wave, segs.right)
        assertEquals(0f, ordered.first().start, "Expected coverage to start at 0")
        assertEquals(width, ordered.last().end, "Expected coverage to end at $width")
        for (i in 0 until ordered.size - 1) {
            assertEquals(
                ordered[i].end,
                ordered[i + 1].start,
                "Expected no overlap or gap between segment $i and ${i + 1}",
            )
        }
    }

    @Test
    fun skeletonSegmentsCoverWidthWithoutGapsOrOverlapAcrossAllCases() {
        val width = 100f
        // Negative start (partial overlap on left)
        assertPartitionsWidth(start = -20f, bandWidth = 50f, width = width)
        // Negative start (completely off-screen left)
        assertPartitionsWidth(start = -60f, bandWidth = 50f, width = width)
        // Zero start
        assertPartitionsWidth(start = 0f, bandWidth = 50f, width = width)
        // Middle
        assertPartitionsWidth(start = 25f, bandWidth = 50f, width = width)
        // Start > width (completely off-screen right)
        assertPartitionsWidth(start = 120f, bandWidth = 50f, width = width)
        // bandWidth > width
        assertPartitionsWidth(start = -30f, bandWidth = 180f, width = width)
    }

    @Test
    fun skeletonSegmentsMatchExactBoundaries() {
        val segs = skeletonSegments(start = 20f, bandWidth = 30f, width = 100f)
        assertEquals(SkeletonSegment(0f, 20f), segs.left)
        assertEquals(SkeletonSegment(20f, 50f), segs.wave)
        assertEquals(SkeletonSegment(50f, 100f), segs.right)
    }
}
