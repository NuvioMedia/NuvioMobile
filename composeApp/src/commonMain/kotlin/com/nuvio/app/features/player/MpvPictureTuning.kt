package com.nuvio.app.features.player

/** Manual picture controls, separate from device brightness and subtitle appearance. */
data class MpvPictureTuning(
    val brightness: Int = 0,
    val contrast: Int = 0,
    val gamma: Int = 0,
) {
    fun bounded() = MpvPictureTuning(
        brightness.coerceIn(-50, 50),
        contrast.coerceIn(-50, 50),
        gamma.coerceIn(-50, 50),
    )
}

/** A source generation prevents a delayed UI action from modifying the next video. */
data class MpvPictureState(val generation: Long, val tuning: MpvPictureTuning)

internal fun supportsMpvManualSdrTuning(transfer: String?): Boolean =
    transfer?.trim()?.lowercase() in setOf("bt.1886", "srgb", "gamma2.2", "gamma2.8", "bt.709")
