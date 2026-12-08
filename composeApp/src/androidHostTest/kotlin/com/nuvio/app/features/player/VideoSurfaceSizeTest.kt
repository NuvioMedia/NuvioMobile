package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VideoSurfaceSizeTest {

    @Test
    fun fitKeepsAspectRatioInsideContainer() {
        assertEquals(
            VideoSurfaceSize(width = 1000, height = 563),
            calculateVideoSurfaceSize(1000, 1000, 16f / 9f, PlayerResizeMode.Fit),
        )
    }

    @Test
    fun fillKeepsAspectRatioAndCoversContainer() {
        assertEquals(
            VideoSurfaceSize(width = 1778, height = 1000),
            calculateVideoSurfaceSize(1000, 1000, 16f / 9f, PlayerResizeMode.Fill),
        )
    }

    @Test
    fun zoomUsesIntermediateSurfaceSize() {
        assertEquals(
            VideoSurfaceSize(width = 1389, height = 781),
            calculateVideoSurfaceSize(1000, 1000, 16f / 9f, PlayerResizeMode.Zoom),
        )
    }
}
