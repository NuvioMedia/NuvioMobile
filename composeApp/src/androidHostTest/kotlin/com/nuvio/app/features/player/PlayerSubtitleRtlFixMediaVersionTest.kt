package com.nuvio.app.features.player

import androidx.media3.common.MediaLibraryInfo
import org.junit.Assert.assertEquals
import org.junit.Test

/** Fails on Media3 bump so SubtitlePainter BiDi interaction (1.9.0+ BidiUtils.wrapText) is re-checked. */
class PlayerSubtitleRtlFixMediaVersionTest {

    @Test
    fun media3VersionIsReviewedForBidiBehaviour() {
        assertEquals(
            "Media3 version changed: re-verify SubtitlePainter / BidiUtils.wrapText interaction with PlayerSubtitleRtlFix.",
            "1.8.0",
            MediaLibraryInfo.VERSION
        )
    }
}
