package com.nuvio.app.features.cast

/** Stable failure categories so UI text can stay fully localized. */
enum class CastFailure {
    InvalidSource,
    NoWifi,
    TranscodeFailed,
    ProxyFailed,
    SendFailed,
    ScanFailed,
    ConnectionLost,
    Unknown,
}

class CastPlatformException(
    val failure: CastFailure,
    cause: Throwable? = null,
) : Exception(cause)
