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
