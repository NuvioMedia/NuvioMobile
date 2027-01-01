package com.nuvio.app.features.player

/**
 * Decides whether returning to the app applies the player screen's play state.
 *
 * It should only undo a pause that leaving the app made. Otherwise playback went on in the background,
 * where the media notification can pause or start it without the player screen knowing.
 */
internal class BackgroundPauseTracker {
    /** True at first, because the first start has to apply the initial state. */
    var appliesStateOnStart = true
        private set

    fun onStop(pausedPlayback: Boolean) {
        appliesStateOnStart = pausedPlayback
    }
}
