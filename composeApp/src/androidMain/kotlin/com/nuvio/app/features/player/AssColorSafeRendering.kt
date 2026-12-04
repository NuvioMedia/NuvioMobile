package com.nuvio.app.features.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.annotation.OptIn

/** Frame effects are allowed only for explicitly identified SDR video.
 * A DV codec can still carry SDR-looking metadata; exclude it independently.
 */
@OptIn(UnstableApi::class)
internal fun Format.canUseAssVideoEffects(): Boolean {
    if (sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION) return false
    val codec = codecs.orEmpty().lowercase()
    if (listOf("dvhe", "dvh1", "dvav", "dva1", "dav1").any(codec::contains)) return false
    return colorInfo?.colorTransfer == C.COLOR_TRANSFER_SDR
}

/** Inspect the display actually hosting playback, not a default or external display guessed by ID. */
internal fun logHdrDisplayCapabilities(view: android.view.View?, engine: String) {
    val caps = runCatching { view?.display?.hdrCapabilities }.getOrNull() ?: return
    val supported = caps.supportedHdrTypes
    val peak = caps.desiredMaxLuminance.takeIf { it.isFinite() && it > 0f }
    android.util.Log.i("NuvioPlayerDiag", "hdr_display engine=$engine hdr10=${android.view.Display.HdrCapabilities.HDR_TYPE_HDR10 in supported} " +
        "hlg=${android.view.Display.HdrCapabilities.HDR_TYPE_HLG in supported} dv=${android.view.Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION in supported} " +
        "reportedPeakNits=${peak ?: "unknown"}")
}
