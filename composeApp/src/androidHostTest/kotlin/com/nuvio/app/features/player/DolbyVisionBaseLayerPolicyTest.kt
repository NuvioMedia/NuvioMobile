package com.nuvio.app.features.player

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class DolbyVisionBaseLayerPolicyTest(
    private val dvDisplay: Boolean,
    private val native: Boolean,
    private val profile8: Boolean,
    private val bridge: Boolean,
    private val expected: DolbyVisionMode,
) {
    @Test
    fun autoUsesOnlyProfilesSupportedByTheCurrentDisplayAndDecoder() {
        assertEquals(expected, DolbyVisionBaseLayerPolicy.choose(dvDisplay, native, profile8, bridge))
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "displayDV={0}, DV7={1}, DV8={2}, libdovi={3} -> {4}")
        fun cases(): List<Array<Any>> = buildList {
            val both = listOf(false, true)
            for (dv8 in both) for (bridge in both) {
                add(arrayOf(false, false, dv8, bridge, DolbyVisionMode.HDR10_BASE_LAYER))
                add(arrayOf(false, true, dv8, bridge, DolbyVisionMode.HDR10_BASE_LAYER))
                add(arrayOf(true, true, dv8, bridge, DolbyVisionMode.OFF))
            }
            add(arrayOf(true, false, false, false, DolbyVisionMode.HDR10_BASE_LAYER))
            add(arrayOf(true, false, false, true, DolbyVisionMode.HDR10_BASE_LAYER))
            add(arrayOf(true, false, true, false, DolbyVisionMode.HDR10_BASE_LAYER))
            add(arrayOf(true, false, true, true, DolbyVisionMode.DV81_LIBDOVI))
        }
    }
}
