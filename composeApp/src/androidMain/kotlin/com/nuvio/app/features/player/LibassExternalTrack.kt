package com.nuvio.app.features.player

/**
 * Whether libass can draw an external add-on ASS/SSA track right now. The overlay draws it in
 * OVERLAY mode or tunneled playback; in VIDEO_EFFECT mode only an attached video effect does, and
 * that is only attached after a player rebuild for a Media3 ASS track. Without either, the track
 * would load into libass with nothing drawing it.
 */
internal fun canRenderLibassExternalTrack(
    libassRenderMode: String,
    tunnelingEnabled: Boolean,
    hasActiveAssVideoEffect: Boolean,
): Boolean = libassRenderMode == "OVERLAY" || tunnelingEnabled || hasActiveAssVideoEffect
