package com.nuvio.app.features.player

internal expect object SpatialAudioPlatform {
    fun getSystemDolbyStatus(): SystemDolbyDecoderStatus
    fun defaultUseSystemDolbyDecoders(): Boolean
    fun resetDolbyDecoderFailure()
    fun markDolbyProbeStarted(decoderName: String?)
    fun markDolbyProbeSucceeded()
    fun recordDolbyDecoderFailure(reason: String)
    fun checkPreviousCrashOnStartup()
}
