package com.nuvio.app.features.player

enum class DolbyVisionMode {
    AUTO, HDR10_BASE_LAYER, DV81_LIBDOVI, HDR10_PLUS, STRIP_DV, OFF;

    companion object {
        fun fromStored(value: String?, legacyHevc: Boolean): DolbyVisionMode =
            entries.firstOrNull { it.name == value }
                ?: if (legacyHevc) HDR10_BASE_LAYER else AUTO
    }
}

data class DolbyVisionSettings(
    val mode: DolbyVisionMode = DolbyVisionMode.AUTO,
    val convertProfile5: Boolean = false,
    val preserveMapping: Boolean = false,
    val conversionMode: Int = -1,
    val stripHdr10Plus: Boolean = false,
    val zeroLevel5: Boolean = false,
) {
    // Like TV, keep the two switches but discard the advanced override when leaving DV8.1.
    internal fun withMode(selected: DolbyVisionMode) = copy(
        mode = selected,
        conversionMode = if (mode == selected && selected == DolbyVisionMode.DV81_LIBDOVI) conversionMode else -1,
    )
}

// Keep the original per-profile preference names so upgrades retain this device's choices.
// Older mobile builds also wrote these keys to the profile settings blob.
internal object DolbyVisionKeys {
    const val LEGACY_HEVC = "map_dv7_to_hevc"
    const val MODE = "dv7_handling_mode"
    const val PROFILE5 = "experimental_dv5_to_dv81_enabled"
    const val MAPPING = "experimental_dv7_to_dv81_preserve_mapping_enabled"
    const val CONVERSION = "dv7_libdovi_mode_override"
    const val STRIP_HDR10_PLUS = "strip_hdr10plus_sei"
    const val ZERO_LEVEL_5 = "zero_dovi_level5"

    val all = setOf(LEGACY_HEVC, MODE, PROFILE5, MAPPING, CONVERSION, STRIP_HDR10_PLUS, ZERO_LEVEL_5)
}
