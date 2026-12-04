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

/** Do not let a decoder override disguise an HDR or unknown source as SDR. */
internal fun supportsMpvManualSdrTuning(decoderTransfer: String?, effectiveTransfer: String?): Boolean =
    supportsMpvManualSdrTuning(decoderTransfer) && supportsMpvManualSdrTuning(effectiveTransfer)

/** All operations run on the owning MPV dispatcher. Never lose a failed rollback's baseline. */
internal class MpvPictureTuningSession(
    private val read: () -> MpvPictureTuning?,
    private val write: (MpvPictureTuning) -> Boolean,
) {
    private var baseline: MpvPictureTuning? = null
    private var recoveryRequired = false

    fun restore(): Boolean {
        val original = baseline ?: return true
        if (!write(original)) {
            recoveryRequired = true
            return false
        }
        baseline = null
        recoveryRequired = false
        return true
    }

    fun current(): MpvPictureTuning? =
        if (recoveryRequired) null else read()

    fun apply(requested: MpvPictureTuning): MpvPictureTuning? {
        val previous = current() ?: return null
        val bounded = requested.bounded()
        if (previous == bounded) return previous
        if (baseline == null) baseline = previous
        if (write(bounded)) return bounded
        if (!write(previous)) recoveryRequired = true
        return null
    }
}

/** Retry a renderer-init failure only before playback; never treat network/decoder errors as GPU faults. */
internal fun shouldFallbackMpvVideoOutput(
    renderer: String, fileError: String?, hasStartedPlayback: Boolean, alreadyAttempted: Boolean,
    activeEntryId: Int?, failedEntryId: Int?,
): Boolean = renderer == "gpu-next" && !hasStartedPlayback && !alreadyAttempted &&
    activeEntryId != null && activeEntryId == failedEntryId &&
    fileError?.trim()?.equals("video output initialization failed", ignoreCase = true) == true
