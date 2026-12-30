package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import com.nuvio.app.features.downloads.DownloadItem

@Composable
internal expect fun rememberTvCastOpener(): ((List<DownloadItem>) -> Unit)?

@Composable
internal expect fun rememberTvReceiverLauncher(): (() -> Unit)?
