package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

class Anime4kShaderChainTest {
    @Test
    fun allModeChainsMatchMpvRxAcrossQualityLevels() {
        val qualitySuffix = mapOf(
            AndroidAnime4kQuality.Fast to "S",
            AndroidAnime4kQuality.Balanced to "M",
            AndroidAnime4kQuality.High to "L",
        )
        val modeChains: Map<AndroidAnime4kMode, List<String>> = mapOf(
            AndroidAnime4kMode.Off to emptyList(),
            AndroidAnime4kMode.A to listOf(
                "Anime4K_Restore_CNN_{q}.glsl",
                "Anime4K_Upscale_CNN_x2_{q}.glsl",
                "Anime4K_AutoDownscalePre_x2.glsl",
                "Anime4K_Upscale_CNN_x2_{q}.glsl",
            ),
            AndroidAnime4kMode.B to listOf(
                "Anime4K_Restore_CNN_Soft_{q}.glsl",
                "Anime4K_Upscale_CNN_x2_{q}.glsl",
                "Anime4K_AutoDownscalePre_x2.glsl",
                "Anime4K_Upscale_CNN_x2_{q}.glsl",
            ),
            AndroidAnime4kMode.C to listOf(
                "Anime4K_Upscale_Denoise_CNN_x2_{q}.glsl",
                "Anime4K_AutoDownscalePre_x2.glsl",
                "Anime4K_Upscale_CNN_x2_{q}.glsl",
            ),
            AndroidAnime4kMode.APlus to listOf(
                "Anime4K_Restore_CNN_{q}.glsl",
                "Anime4K_Upscale_CNN_x2_{q}.glsl",
                "Anime4K_AutoDownscalePre_x2.glsl",
                "Anime4K_Restore_CNN_{q}.glsl",
                "Anime4K_Upscale_CNN_x2_{q}.glsl",
            ),
            AndroidAnime4kMode.BPlus to listOf(
                "Anime4K_Restore_CNN_Soft_{q}.glsl",
                "Anime4K_Upscale_CNN_x2_{q}.glsl",
                "Anime4K_AutoDownscalePre_x2.glsl",
                "Anime4K_Restore_CNN_Soft_{q}.glsl",
                "Anime4K_Upscale_CNN_x2_{q}.glsl",
            ),
            AndroidAnime4kMode.CPlus to listOf(
                "Anime4K_Upscale_Denoise_CNN_x2_{q}.glsl",
                "Anime4K_AutoDownscalePre_x2.glsl",
                "Anime4K_Restore_CNN_{q}.glsl",
                "Anime4K_Upscale_CNN_x2_{q}.glsl",
            ),
            AndroidAnime4kMode.ArtCNN to listOf("Ani4Kv2_ArtCNN_C4F32_i2_CMP.glsl"),
        )

        qualitySuffix.forEach { (quality, suffix) ->
            modeChains.forEach { (mode, expectedCore) ->
                val expected = if (mode == AndroidAnime4kMode.Off) {
                    emptyList()
                } else {
                    listOf("Anime4K_Clamp_Highlights.glsl") +
                        expectedCore.map { it.replace("{q}", suffix) } +
                        listOf(
                            "Anime4K_Deblur_DoG.glsl",
                            if (quality == AndroidAnime4kQuality.Fast) {
                                "Anime4K_Darken_Fast.glsl"
                            } else {
                                "Anime4K_Darken_HQ.glsl"
                            },
                            if (quality == AndroidAnime4kQuality.Fast) {
                                "Anime4K_Thin_Fast.glsl"
                            } else {
                                "Anime4K_Thin_HQ.glsl"
                            },
                        )
                }

                assertEquals(
                    expected,
                    anime4kShaderFileNames(mode, quality, darken = true, thin = true, deblur = true),
                )
            }
        }
    }
}
