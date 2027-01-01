package com.nuvio.app.features.player

import android.content.pm.ApplicationInfo
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.view.Display
import com.nuvio.app.core.build.AppVersionConfig

internal actual fun playbackIssueDevice(): PlaybackIssuePlatformInfo {
    val context = PlayerSettingsStorage.applicationContext()
    @Suppress("DEPRECATION")
    val hdrTypes = runCatching {
        val display = context?.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        if (Build.VERSION.SDK_INT >= 34) display?.mode?.supportedHdrTypes
        else display?.hdrCapabilities?.supportedHdrTypes
    }.getOrNull()
    return PlaybackIssuePlatformInfo(
        app = PlaybackIssueAppDto(
            applicationId = context?.packageName ?: "com.nuvio.app",
            versionName = AppVersionConfig.VERSION_NAME,
            versionCode = AppVersionConfig.VERSION_CODE.toLong(),
            debugBuild = ((context?.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
        ),
        device = PlaybackIssueDeviceDto(
            manufacturer = Build.MANUFACTURER.orEmpty().take(80),
            brand = Build.BRAND.orEmpty().take(80),
            model = Build.MODEL.orEmpty().take(120),
            product = Build.PRODUCT.orEmpty().take(120),
            androidRelease = Build.VERSION.RELEASE.orEmpty().take(40),
            sdkInt = Build.VERSION.SDK_INT,
            supportedAbis = Build.SUPPORTED_ABIS.orEmpty().map { it.take(40) },
        ),
        hdrCapsKnown = hdrTypes != null,
        displayDv = hdrTypes?.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) == true,
        displayHdr10 = hdrTypes?.contains(Display.HdrCapabilities.HDR_TYPE_HDR10) == true,
        displayHdr10Plus = Build.VERSION.SDK_INT >= 29 &&
            hdrTypes?.contains(Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS) == true,
        codecDv7Supported = supportsDolbyVisionProfile7(),
    )
}

private fun supportsDolbyVisionProfile7(): Boolean {
    val codecs = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }.getOrNull()
        ?: return false
    return codecs.any { codec ->
        // One broken vendor codec should not hide the capabilities of the remaining decoders.
        runCatching {
            if (codec.isEncoder) return@runCatching false
            val type = codec.supportedTypes.firstOrNull { it.equals(MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION, true) }
                ?: return@runCatching false
            codec.getCapabilitiesForType(type).profileLevels.any {
                it.profile == CodecProfileLevel.DolbyVisionProfileDvheDtb
            }
        }.getOrDefault(false)
    }
}
