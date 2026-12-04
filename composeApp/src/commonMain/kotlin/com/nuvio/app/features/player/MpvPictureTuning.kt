package com.nuvio.app.features.player

/** Manual picture controls, separate from device brightness and subtitle appearance. */
data class MpvPictureTuning(
    val brightness: Int = 0,
    val contrast: Int = 0,
    val gamma: Int = 0,
    val shadowBoost: MpvShadowBoost = MpvShadowBoost.Off,
) {
    fun bounded() = MpvPictureTuning(
        brightness.coerceIn(-50, 50),
        contrast.coerceIn(-50, 50),
        gamma.coerceIn(-50, 50),
        shadowBoost,
    )
}

/** A source generation prevents a delayed UI action from modifying the next video. */
data class MpvPictureState(
    val generation: Long,
    val tuning: MpvPictureTuning,
    val shadowBoostAvailable: Boolean = false,
)

/** Experimental SDR-only output shader. HDR transfer handling requires independent device evidence. */
enum class MpvShadowBoost(internal val strength: String) {
    Off("0.0"), Low("0.12"), Medium("0.22"), High("0.35"),
}

internal fun MpvShadowBoost.shaderSource(): String {
    require(this != MpvShadowBoost.Off)
    return """
        //!HOOK OUTPUT
        //!BIND HOOKED
        //!DESC Nuvio Plus SDR Shadow Boost

        vec4 hook() {
            vec4 col = HOOKED_tex(HOOKED_pos);
            float luma = dot(col.rgb, vec3(0.2126, 0.7152, 0.0722));
            float mask = smoothstep(0.0, 0.015, luma) * (1.0 - smoothstep(0.02, 0.35, luma));
            col.rgb = mix(col.rgb, clamp(col.rgb * (1.0 + $strength * mask), 0.0, 1.0), step(0.000001, mask));
            return col;
        }
    """.trimIndent() + "\n"
}

internal fun supportsMpvShadowBoost(transfer: String?, renderer: String?, shaderList: String?, ownedPath: String?): Boolean =
    supportsMpvManualSdrTuning(transfer) && renderer in setOf("gpu", "gpu-next") &&
        shaderList != null && (shaderList.isEmpty() || (ownedPath != null && shaderList == ownedPath))

internal fun supportsMpvManualSdrTuning(transfer: String?): Boolean =
    transfer?.trim()?.lowercase() in setOf("bt.1886", "srgb", "gamma2.2", "gamma2.8", "bt.709")
