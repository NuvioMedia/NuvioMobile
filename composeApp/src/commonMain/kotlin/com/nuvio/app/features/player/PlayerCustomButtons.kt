/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.nuvio.app.features.player

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.random.Random

@Serializable
internal enum class MpvCustomButtonLanguage {
    Lua,
    JavaScript,
}

@Serializable
internal enum class MpvCustomButtonSide {
    Left,
    Right,
}

@Serializable
internal data class MpvCustomButton(
    val id: String,
    val title: String,
    val script: String = "",
    val longPressScript: String = "",
    val startupScript: String = "",
    val language: MpvCustomButtonLanguage = MpvCustomButtonLanguage.Lua,
    val portraitSide: MpvCustomButtonSide = MpvCustomButtonSide.Right,
    val landscapeSide: MpvCustomButtonSide = MpvCustomButtonSide.Right,
    val enabled: Boolean = true,
    val shortcutKeyCode: Long? = null,
)

internal object MpvCustomButtonCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun decode(value: String): List<MpvCustomButton> =
        if (value.isBlank()) emptyList() else json.decodeFromString(value)

    fun encode(buttons: List<MpvCustomButton>): String = json.encodeToString(buttons)
}

internal fun newMpvCustomButtonId(): String = Random.nextLong().toULong().toString(16)

internal fun MpvCustomButton.mpvIdentifier(): String =
    buildString {
        append("button_")
        id.forEach { char -> append(if (char.isLetterOrDigit() || char == '_') char else '_') }
    }

internal fun MpvCustomButton.sideFor(landscape: Boolean): MpvCustomButtonSide =
    if (landscape) landscapeSide else portraitSide
