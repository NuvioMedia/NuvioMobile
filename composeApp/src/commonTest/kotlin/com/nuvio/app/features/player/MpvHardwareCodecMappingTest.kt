package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

class MpvHardwareCodecMappingTest {
    @Test
    fun mapsAllVideoCodecsSupportedByMpvrxToMpvCodecIds() {
        val codecIds = MpvHardwareCodecMapping.codecIdsFor(
            setOf(
                "video/avc",
                "video/hevc",
                "video/av01",
                "video/x-vnd.on2.vp9",
                "video/x-vnd.on2.vp8",
                "video/mpeg2",
                "video/mp4v-es",
                "video/wvc1",
                "video/3gpp",
            ),
        )

        assertEquals(
            listOf("h264", "hevc", "av1", "vp9", "vp8", "mpeg2video", "mpeg4", "vc1", "h263"),
            codecIds,
        )
    }
}
