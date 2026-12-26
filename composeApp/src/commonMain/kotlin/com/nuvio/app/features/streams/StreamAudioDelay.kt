package com.nuvio.app.features.streams

import com.nuvio.app.features.player.AUDIO_DELAY_MAX_MS
import com.nuvio.app.features.player.AUDIO_DELAY_MIN_MS
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.roundToInt

private const val STREAM_AUDIO_DELAY_LANGUAGE_MAX_LENGTH = 35

/** Normalizes `behaviorHints.audioDelayMs`: whole ms, NaN/Infinity dropped, clamped to the player's range. */
fun JsonElement?.toStreamAudioDelayMs(): Int? =
    (this as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
        ?.takeIf { it.isFinite() }
        ?.coerceIn(AUDIO_DELAY_MIN_MS.toDouble(), AUDIO_DELAY_MAX_MS.toDouble())
        ?.roundToInt()

/** Normalizes `behaviorHints.audioDelayLanguage`: trimmed language code, blank or oversized values dropped. */
fun JsonElement?.toStreamAudioDelayLanguage(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
        ?.takeIf { it.isNotEmpty() && it.length <= STREAM_AUDIO_DELAY_LANGUAGE_MAX_LENGTH }
