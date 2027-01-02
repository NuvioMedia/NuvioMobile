package com.nuvio.app.features.player

import androidx.compose.runtime.Composable

@Composable
internal actual fun rememberLocalSubtitlePicker(
    target: LocalSubtitleTarget,
    onResult: (Result<PickedLocalSubtitle>) -> Unit,
): (() -> Unit)? = null

internal actual object DeviceSubtitleStorage {
    actual fun ownsUrl(target: LocalSubtitleTarget, url: String): Boolean = false
    actual suspend fun validate(target: LocalSubtitleTarget, url: String): Boolean = false
    actual suspend fun resolvePreferredSubtitle(target: LocalSubtitleTarget): PickedLocalSubtitle? = null
    actual fun removeProfile(profileId: Int) = Unit
}

@Composable
internal actual fun PlayerScreenRuntime.rememberSubtitleImprover(): (() -> Unit)? = null

@Composable
internal actual fun rememberSubtitleLibrary(player: PlayerScreenRuntime?): (() -> Unit)? = null

@androidx.compose.runtime.Composable
internal actual fun EditorReturnHost(profile: Int) = Unit

@Composable
internal actual fun rememberPlayerSmartSyncContent(
    player: PlayerScreenRuntime,
): (@Composable () -> Unit)? = null

@Composable
internal actual fun DownloadAutoSyncSettingRow() = Unit

@Composable
internal actual fun rememberTvCastOpener(): ((List<com.nuvio.app.features.downloads.DownloadItem>) -> Unit)? = null

@Composable
internal actual fun rememberTvSeasonCastOpener(): ((List<com.nuvio.app.features.downloads.DownloadItem>, Int) -> Unit)? = null

@Composable
internal actual fun rememberTvCastStreamOpener(): ((TvCastStreamRequest) -> Unit)? = null

@Composable
internal actual fun rememberTvReceiverLauncher(): (() -> Unit)? = null
