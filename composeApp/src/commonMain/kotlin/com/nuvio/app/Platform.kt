package com.nuvio.app

import androidx.compose.runtime.Composable

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform

internal expect val isIos: Boolean

internal expect val supportsPosterNavigationMotion: Boolean

@Composable
internal expect fun isAndroidVulkanSupported(): Boolean
