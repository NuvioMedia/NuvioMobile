package com.nuvio.app.features.player

import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_post_processing_preset_anime
import nuvio.composeapp.generated.resources.player_post_processing_preset_bloom
import nuvio.composeapp.generated.resources.player_post_processing_preset_cartoon
import nuvio.composeapp.generated.resources.player_post_processing_preset_cel_shaded
import nuvio.composeapp.generated.resources.player_post_processing_preset_cinematic
import nuvio.composeapp.generated.resources.player_post_processing_preset_clean
import nuvio.composeapp.generated.resources.player_post_processing_preset_dreamy
import nuvio.composeapp.generated.resources.player_post_processing_preset_film
import nuvio.composeapp.generated.resources.player_post_processing_preset_natural
import nuvio.composeapp.generated.resources.player_post_processing_preset_none
import nuvio.composeapp.generated.resources.player_post_processing_preset_retro
import nuvio.composeapp.generated.resources.player_post_processing_preset_scanlines
import nuvio.composeapp.generated.resources.player_post_processing_preset_vivid
import nuvio.composeapp.generated.resources.player_post_processing_preset_white_balance
import org.jetbrains.compose.resources.StringResource

enum class MpvPostProcessingPreset(val label: StringResource) {
    None(Res.string.player_post_processing_preset_none),
    Natural(Res.string.player_post_processing_preset_natural),
    Vivid(Res.string.player_post_processing_preset_vivid),
    Anime(Res.string.player_post_processing_preset_anime),
    Clean(Res.string.player_post_processing_preset_clean),
    CelShaded(Res.string.player_post_processing_preset_cel_shaded),
    Cartoon(Res.string.player_post_processing_preset_cartoon),
    Cinematic(Res.string.player_post_processing_preset_cinematic),
    Dreamy(Res.string.player_post_processing_preset_dreamy),
    Retro(Res.string.player_post_processing_preset_retro),
    Bloom(Res.string.player_post_processing_preset_bloom),
    Scanlines(Res.string.player_post_processing_preset_scanlines),
    WhiteBalance(Res.string.player_post_processing_preset_white_balance),
    Film(Res.string.player_post_processing_preset_film),
}

data class MpvVideoProcessingSettings(
    val preset: MpvPostProcessingPreset = MpvPostProcessingPreset.None,
    val brightness: Int = 0,
    val contrast: Int = 0,
    val saturation: Int = 0,
    val gamma: Int = 0,
    val hue: Int = 0,
    val sharpness: Int = 0,
    val effectStrength: Int = 100,
) {
    fun encode(): String = listOf(
        preset.name,
        brightness,
        contrast,
        saturation,
        gamma,
        hue,
        sharpness,
        effectStrength,
    ).joinToString(",")

    companion object {
        fun decode(value: String?): MpvVideoProcessingSettings {
            if (value.isNullOrBlank()) return MpvVideoProcessingSettings()
            val parts = value.split(',')
            val preset = parts.getOrNull(0)?.let { name ->
                MpvPostProcessingPreset.entries.firstOrNull { it.name == name }
            } ?: MpvPostProcessingPreset.None
            fun adjustment(index: Int) = parts.getOrNull(index)?.toIntOrNull()?.coerceIn(-100, 100) ?: 0
            return MpvVideoProcessingSettings(
                preset = preset,
                brightness = adjustment(1),
                contrast = adjustment(2),
                saturation = adjustment(3),
                gamma = adjustment(4),
                hue = adjustment(5),
                sharpness = adjustment(6),
                effectStrength = parts.getOrNull(7)?.toIntOrNull()?.coerceIn(0, 100) ?: 100,
            )
        }
    }
}

fun MpvPostProcessingPreset.settings(): MpvVideoProcessingSettings = when (this) {
    MpvPostProcessingPreset.None -> MpvVideoProcessingSettings(preset = this)
    MpvPostProcessingPreset.Natural -> MpvVideoProcessingSettings(this, contrast = 4, saturation = 6, sharpness = 8)
    MpvPostProcessingPreset.Vivid -> MpvVideoProcessingSettings(this, contrast = 12, saturation = 20, sharpness = 12)
    MpvPostProcessingPreset.Anime -> MpvVideoProcessingSettings(this, contrast = 8, saturation = 10, gamma = 2, sharpness = 18)
    MpvPostProcessingPreset.Clean -> MpvVideoProcessingSettings(this, contrast = -3, saturation = -4, sharpness = 12)
    MpvPostProcessingPreset.CelShaded -> MpvVideoProcessingSettings(this, contrast = 22, saturation = 18, sharpness = 20)
    MpvPostProcessingPreset.Cartoon -> MpvVideoProcessingSettings(this, contrast = 12, saturation = 12, sharpness = 15)
    MpvPostProcessingPreset.Cinematic -> MpvVideoProcessingSettings(this, brightness = -2, contrast = 10, saturation = -10, sharpness = 4)
    MpvPostProcessingPreset.Dreamy -> MpvVideoProcessingSettings(this, brightness = 4, contrast = -8, saturation = 8, gamma = 4, sharpness = -5)
    MpvPostProcessingPreset.Retro -> MpvVideoProcessingSettings(this, brightness = -2, contrast = -4, saturation = -18, gamma = -3, hue = 3, sharpness = -8)
    MpvPostProcessingPreset.Bloom -> MpvVideoProcessingSettings(this, brightness = 3, contrast = -3, saturation = 8, gamma = 5, sharpness = -5)
    MpvPostProcessingPreset.Scanlines -> MpvVideoProcessingSettings(this, contrast = 8, saturation = -4, sharpness = 4)
    MpvPostProcessingPreset.WhiteBalance -> MpvVideoProcessingSettings(this, brightness = 1, contrast = 2, saturation = -2, gamma = 1)
    MpvPostProcessingPreset.Film -> MpvVideoProcessingSettings(this, contrast = 5, saturation = -12, hue = 2, sharpness = -3)
}
