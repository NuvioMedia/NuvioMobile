package com.nuvio.app.features.details.components

import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DetailEpisodeResumeFormatTest {
    private fun progressEntry(
        lastPositionMs: Long,
        durationMs: Long,
        isCompleted: Boolean = false,
    ) = WatchProgressEntry(
        contentType = "series",
        parentMetaId = "tt123456",
        parentMetaType = "series",
        videoId = "tt123456:1:4",
        title = "Sample Series",
        lastPositionMs = lastPositionMs,
        durationMs = durationMs,
        lastUpdatedEpochMs = 1_000L,
        isCompleted = isCompleted,
    )

    @Test
    fun formatsMinutesAndHoursTimestamps() {
        assertEquals("0:00", formatEpisodeResumeTimestamp(-500L))
        assertEquals("4:05", formatEpisodeResumeTimestamp(245_000L))
        assertEquals("1:02:09", formatEpisodeResumeTimestamp(3_729_000L))
    }

    @Test
    fun formatsRemainingTimeLabels() {
        assertEquals("45s left", formatEpisodeRemainingLabel(45_000L))
        assertEquals("20m left", formatEpisodeRemainingLabel(1_200_000L))
        assertEquals("1h 15m left", formatEpisodeRemainingLabel(4_500_000L))
    }

    @Test
    fun returnsFormattedProgressOrNullWhenUnstartedOrCompleted() {
        assertNull(formatEpisodeResumeProgress(progressEntry(lastPositionMs = 0L, durationMs = 1_440_000L)))
        assertNull(
            formatEpisodeResumeProgress(
                progressEntry(lastPositionMs = 240_000L, durationMs = 1_440_000L, isCompleted = true),
            ),
        )
        assertEquals(
            "4:00",
            formatEpisodeResumeProgress(progressEntry(lastPositionMs = 240_000L, durationMs = 0L)),
        )
        assertEquals(
            "4:00 / 24:00 · 20m left",
            formatEpisodeResumeProgress(progressEntry(lastPositionMs = 240_000L, durationMs = 1_440_000L)),
        )
    }
}
