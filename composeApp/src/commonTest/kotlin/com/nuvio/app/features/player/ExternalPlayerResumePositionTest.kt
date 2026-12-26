package com.nuvio.app.features.player

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ExternalPlayerResumePositionTest {
    @Test
    fun percentOnlyProgressBecomesAPosition() {
        assertEquals(3_600_000L, externalPlayerResumePositionMs(0L, 0.5f, 7_200_000L))
    }

    @Test
    fun savedPositionWinsOverTheFraction() {
        assertEquals(90_000L, externalPlayerResumePositionMs(90_000L, 0.5f, 7_200_000L))
    }

    @Test
    fun startsAtZeroWithoutAFractionOrADuration() {
        assertEquals(0L, externalPlayerResumePositionMs(0L, null, 7_200_000L))
        assertEquals(0L, externalPlayerResumePositionMs(0L, 0f, 7_200_000L))
        assertEquals(0L, externalPlayerResumePositionMs(0L, 0.5f, null))
        assertEquals(0L, externalPlayerResumePositionMs(0L, 0.5f, 0L))
    }

    @Test
    fun doesNotStartAtTheEndOfTheVideo() {
        listOf(1f, 1.5f, Float.POSITIVE_INFINITY, Float.NaN).forEach { fraction ->
            assertEquals(0L, externalPlayerResumePositionMs(0L, fraction, 7_200_000L))
        }
    }

    @Test
    fun runtimeComesFromTheEpisodeThenTheTitle() {
        val meta = MetaDetails(
            id = "tt1",
            type = "series",
            name = "Series",
            runtime = "45 min",
            videos = listOf(
                MetaVideo(id = "tt1:1:1", title = "One", season = 1, episode = 1, runtime = 62),
                MetaVideo(id = "tt1:1:2", title = "Two", season = 1, episode = 2),
            ),
        )
        assertEquals(62 * 60_000L, meta.playbackRuntimeMs(1, 1))
        assertEquals(45 * 60_000L, meta.playbackRuntimeMs(1, 2))
        assertEquals(45 * 60_000L, meta.playbackRuntimeMs(null, null))
        assertNull(meta.copy(runtime = null).playbackRuntimeMs(1, 2))
    }
}
