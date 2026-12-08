package com.nuvio.app.features.settings

import com.nuvio.app.features.membership.CosmeticEntitlement

internal enum class AppIconOption(
    val key: String,
    val platformName: String?,
    val entitlement: CosmeticEntitlement? = null,
) {
    ORIGINAL(
        key = "original",
        platformName = null,
    ),
    GOLD(
        key = "gold",
        platformName = "AppIconGold",
        entitlement = CosmeticEntitlement.GOLD_THEME,
    ),
    ARCTIC_BLUE(
        key = "arctic_blue",
        platformName = "AppIconArcticBlue",
    ),
    EMERALD(
        key = "emerald",
        platformName = "AppIconEmerald",
    ),
    ROSE_GOLD(
        key = "rose_gold",
        platformName = "AppIconRoseGold",
    ),
    COPPER(
        key = "copper",
        platformName = "AppIconCopper",
    ),
    GRAPHITE(
        key = "graphite",
        platformName = "AppIconGraphite",
    ),
    ;

    companion object {
        fun fromPlatformName(name: String?): AppIconOption =
            entries.firstOrNull { it.platformName == name } ?: ORIGINAL
    }
}
