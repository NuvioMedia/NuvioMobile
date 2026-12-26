package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackgroundPauseTrackerTest {
    private val tracker = BackgroundPauseTracker()

    @Test
    fun `the first start applies the player screen's state`() {
        assertTrue(tracker.appliesStateOnStart)
    }

    @Test
    fun `a pause made by leaving the app is undone on return`() {
        tracker.onStop(pausedPlayback = true)

        assertTrue(tracker.appliesStateOnStart)
    }

    @Test
    fun `playback that went on in the background keeps its own state on every return`() {
        tracker.onStop(pausedPlayback = false)
        assertFalse(tracker.appliesStateOnStart)

        tracker.onStop(pausedPlayback = false)
        assertFalse(tracker.appliesStateOnStart)
    }

    @Test
    fun `a later pause made by leaving the app is undone again`() {
        tracker.onStop(pausedPlayback = false)
        tracker.onStop(pausedPlayback = true)

        assertTrue(tracker.appliesStateOnStart)
    }
}
