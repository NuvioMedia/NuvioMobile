package com.nuvio.app.features.cast

import androidx.compose.runtime.Composable
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.cast_error_connection_lost
import nuvio.composeapp.generated.resources.cast_error_generic_message
import nuvio.composeapp.generated.resources.cast_error_invalid_source
import nuvio.composeapp.generated.resources.cast_error_no_space
import nuvio.composeapp.generated.resources.cast_error_no_wifi
import nuvio.composeapp.generated.resources.cast_error_proxy_failed
import nuvio.composeapp.generated.resources.cast_error_scan_failed
import nuvio.composeapp.generated.resources.cast_error_send_failed
import nuvio.composeapp.generated.resources.cast_error_transcode_failed
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun castFailureText(failure: CastFailure, deviceName: String? = null): String = when (failure) {
    CastFailure.InvalidSource -> stringResource(Res.string.cast_error_invalid_source)
    CastFailure.NoWifi -> stringResource(Res.string.cast_error_no_wifi)
    CastFailure.TranscodeFailed -> stringResource(Res.string.cast_error_transcode_failed)
    CastFailure.ProxyFailed -> stringResource(Res.string.cast_error_proxy_failed)
    CastFailure.NoSpace -> stringResource(Res.string.cast_error_no_space)
    CastFailure.SendFailed -> stringResource(Res.string.cast_error_send_failed, deviceName.orEmpty())
    CastFailure.ScanFailed -> stringResource(Res.string.cast_error_scan_failed)
    CastFailure.ConnectionLost -> stringResource(Res.string.cast_error_connection_lost)
    CastFailure.Unknown -> stringResource(Res.string.cast_error_generic_message)
}
