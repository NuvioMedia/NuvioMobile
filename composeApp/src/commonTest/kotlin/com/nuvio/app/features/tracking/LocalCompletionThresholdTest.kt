package com.nuvio.app.features.tracking

import com.nuvio.app.features.watching.domain.isProgressComplete
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalCompletionThresholdTest {

    @Test
    fun `a source without a bar keeps the app's own`() {
        assertNull(localCompletionThresholdFor(null))
        assertNull(localCompletionThresholdFor(Double.NaN))
    }

    @Test
    fun `a source bar at or under the app's own keeps the app's own`() {
        assertNull(localCompletionThresholdFor(80.0))
        assertNull(localCompletionThresholdFor(90.0))
    }

    @Test
    fun `a higher source threshold raises the local threshold up to the full scale`() {
        assertEquals(0.96, localCompletionThresholdFor(96.0)!!, 0.0001)
        assertEquals(1.0, localCompletionThresholdFor(100.0)!!, 0.0)
        assertEquals(1.0, localCompletionThresholdFor(140.0)!!, 0.0)
    }

    @Test
    fun `a stop between the two bars stays in progress`() {
        val threshold = localCompletionThresholdFor(96.0)

        assertFalse(complete(position = 5_520_000L, threshold = threshold))
        assertTrue(complete(position = 5_760_000L, threshold = threshold))
        assertTrue(complete(position = 5_520_000L, threshold = null))
    }

    private fun complete(position: Long, threshold: Double?): Boolean = isProgressComplete(
        positionMs = position,
        durationMs = 6_000_000L,
        isEnded = false,
        completionFraction = threshold,
    )
}
