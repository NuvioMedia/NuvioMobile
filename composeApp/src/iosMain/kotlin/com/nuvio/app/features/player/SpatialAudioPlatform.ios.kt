package com.nuvio.app.features.player

internal actual object SpatialAudioPlatform {
    actual fun getSystemDolbyStatus(): SystemDolbyDecoderStatus = SystemDolbyDecoderStatus()
    actual fun defaultUseSystemDolbyDecoders(): Boolean = false
    actual fun resetDolbyDecoderFailure() = Unit
    actual fun markDolbyProbeStarted(decoderName: String?) = Unit
    actual fun markDolbyProbeSucceeded() = Unit
    actual fun recordDolbyDecoderFailure(reason: String) = Unit
    actual fun checkPreviousCrashOnStartup() = Unit
}
