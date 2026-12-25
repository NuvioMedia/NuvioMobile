package com.nuvio.app.features.player

import com.nuvio.app.core.sync.decodeSyncBoolean
import com.nuvio.app.core.sync.decodeSyncInt
import com.nuvio.app.core.sync.decodeSyncString
import com.nuvio.app.core.sync.encodeSyncBoolean
import com.nuvio.app.core.sync.encodeSyncInt
import com.nuvio.app.core.sync.encodeSyncString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder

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

// Both platforms sync the same profile settings. L5 stays on the device with the affected display.
internal object DolbyVisionSync {
    const val LEGACY_HEVC = "map_dv7_to_hevc"
    const val MODE = "dv7_handling_mode"
    const val PROFILE5 = "experimental_dv5_to_dv81_enabled"
    const val MAPPING = "experimental_dv7_to_dv81_preserve_mapping_enabled"
    const val CONVERSION = "dv7_libdovi_mode_override"
    const val STRIP_HDR10_PLUS = "strip_hdr10plus_sei"

    fun export(target: JsonObjectBuilder, settings: DolbyVisionSettings) {
        target.put(LEGACY_HEVC, encodeSyncBoolean(settings.mode == DolbyVisionMode.HDR10_BASE_LAYER))
        target.put(MODE, encodeSyncString(settings.mode.name))
        target.put(PROFILE5, encodeSyncBoolean(settings.convertProfile5))
        target.put(MAPPING, encodeSyncBoolean(settings.preserveMapping))
        target.put(CONVERSION, encodeSyncInt(settings.conversionMode))
        target.put(STRIP_HDR10_PLUS, encodeSyncBoolean(settings.stripHdr10Plus))
    }

    fun read(payload: JsonObject): DolbyVisionSettings? {
        if (MODE !in payload && LEGACY_HEVC !in payload) return null
        return DolbyVisionSettings(
            mode = DolbyVisionMode.fromStored(payload.decodeSyncString(MODE), payload.decodeSyncBoolean(LEGACY_HEVC) == true),
            convertProfile5 = payload.decodeSyncBoolean(PROFILE5) == true,
            preserveMapping = payload.decodeSyncBoolean(MAPPING) == true,
            conversionMode = payload.decodeSyncInt(CONVERSION)?.takeIf { it in 0..4 } ?: -1,
            stripHdr10Plus = payload.decodeSyncBoolean(STRIP_HDR10_PLUS) == true,
        )
    }
}
