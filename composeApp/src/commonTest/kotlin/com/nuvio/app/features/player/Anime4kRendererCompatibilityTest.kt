package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Anime4kRendererCompatibilityTest {
    @Test
    fun legacyGpuWorksWithoutVulkan() {
        assertTrue(
            isAnime4kRendererCompatible(
                videoOutput = AndroidLibmpvVideoOutput.Gpu,
                vulkanEnabled = false,
                deviceSupportsVulkan = false,
            ),
        )
    }

    @Test
    fun gpuNextRequiresEnabledAndSupportedVulkan() {
        assertTrue(
            isAnime4kRendererCompatible(
                videoOutput = AndroidLibmpvVideoOutput.GpuNext,
                vulkanEnabled = true,
                deviceSupportsVulkan = true,
            ),
        )
        assertFalse(
            isAnime4kRendererCompatible(
                videoOutput = AndroidLibmpvVideoOutput.GpuNext,
                vulkanEnabled = true,
                deviceSupportsVulkan = false,
            ),
        )
        assertFalse(
            isAnime4kRendererCompatible(
                videoOutput = AndroidLibmpvVideoOutput.GpuNext,
                vulkanEnabled = false,
                deviceSupportsVulkan = true,
            ),
        )
    }
}
