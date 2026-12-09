package com.nuvio.app.features.player

internal fun anime4kShaderFileNames(
    mode: AndroidAnime4kMode,
    quality: AndroidAnime4kQuality,
    darken: Boolean,
    thin: Boolean,
    deblur: Boolean,
): List<String> {
    if (mode == AndroidAnime4kMode.Off) return emptyList()

    val suffix = when (quality) {
        AndroidAnime4kQuality.Fast -> "S"
        AndroidAnime4kQuality.Balanced -> "M"
        AndroidAnime4kQuality.High -> "L"
    }
    val restore = "Anime4K_Restore_CNN_$suffix.glsl"
    val softRestore = "Anime4K_Restore_CNN_Soft_$suffix.glsl"
    val upscale = "Anime4K_Upscale_CNN_x2_$suffix.glsl"
    val denoise = "Anime4K_Upscale_Denoise_CNN_x2_$suffix.glsl"
    val autoDownscale = "Anime4K_AutoDownscalePre_x2.glsl"
    val chain = mutableListOf("Anime4K_Clamp_Highlights.glsl")
    when (mode) {
        AndroidAnime4kMode.Off -> Unit
        AndroidAnime4kMode.A -> chain.addAll(listOf(restore, upscale, autoDownscale, upscale))
        AndroidAnime4kMode.B -> chain.addAll(listOf(softRestore, upscale, autoDownscale, upscale))
        AndroidAnime4kMode.C -> chain.addAll(listOf(denoise, autoDownscale, upscale))
        AndroidAnime4kMode.APlus -> chain.addAll(listOf(restore, upscale, autoDownscale, restore, upscale))
        AndroidAnime4kMode.BPlus -> chain.addAll(listOf(softRestore, upscale, autoDownscale, softRestore, upscale))
        AndroidAnime4kMode.CPlus -> chain.addAll(listOf(denoise, autoDownscale, restore, upscale))
        AndroidAnime4kMode.ArtCNN -> chain.add("Ani4Kv2_ArtCNN_C4F32_i2_CMP.glsl")
    }
    if (deblur) chain.add("Anime4K_Deblur_DoG.glsl")
    if (darken) {
        chain.add(
            if (quality == AndroidAnime4kQuality.Fast) {
                "Anime4K_Darken_Fast.glsl"
            } else {
                "Anime4K_Darken_HQ.glsl"
            },
        )
    }
    if (thin) {
        chain.add(
            if (quality == AndroidAnime4kQuality.Fast) {
                "Anime4K_Thin_Fast.glsl"
            } else {
                "Anime4K_Thin_HQ.glsl"
            },
        )
    }
    return chain
}
