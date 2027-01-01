package com.nuvio.app.features.player

import com.nuvio.app.core.build.AppVersionConfig
import platform.Foundation.NSBundle
import platform.UIKit.UIDevice
import kotlin.native.Platform

@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
internal actual fun playbackIssueDevice(): PlaybackIssuePlatformInfo {
    val device = UIDevice.currentDevice
    return PlaybackIssuePlatformInfo(
        app = PlaybackIssueAppDto(
            applicationId = NSBundle.mainBundle.bundleIdentifier.orEmpty(),
            versionName = AppVersionConfig.VERSION_NAME,
            versionCode = AppVersionConfig.VERSION_CODE.toLong(),
            debugBuild = Platform.isDebugBinary,
        ),
        device = PlaybackIssueDeviceDto(
            manufacturer = "Apple",
            brand = "Apple",
            model = device.model,
            product = "${device.systemName()} ${device.systemVersion}",
            androidRelease = "",
            sdkInt = 0,
            supportedAbis = listOf(Platform.cpuArchitecture.name.lowercase()),
        ),
    )
}
