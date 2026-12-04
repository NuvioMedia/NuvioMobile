package com.nuvio.app.features.home

import com.nuvio.app.features.tracking.RewatchRunPosition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class RewatchRunDismissalsTest {

    @Test
    fun `a live run overrides a saved dismissal of its title`() {
        val dismissed = setOf(SHOW, "imdb:$SHOW", OTHER_SHOW)

        val result = withoutLiveRewatchDismissals(
            dismissed = dismissed,
            runs = listOf(
                RewatchRunPosition(
                    contentId = SHOW,
                    matchKeys = listOf("imdb:$SHOW"),
                    seasonNumber = 1,
                    episodeNumber = 2,
                    markedAtEpochMs = 1_000L,
                ),
            ),
        )

        assertEquals(setOf(OTHER_SHOW), result)
    }

    @Test
    fun `no runs leave the saved dismissals alone`() {
        val dismissed = setOf(SHOW, OTHER_SHOW)

        assertSame(dismissed, withoutLiveRewatchDismissals(dismissed, emptyList()))
    }

    private companion object {
        const val SHOW = "tt0000001"
        const val OTHER_SHOW = "tt0000002"
    }
}
