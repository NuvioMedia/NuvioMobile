package com.nuvio.app.features.player

import androidx.compose.runtime.Composable

internal actual object PersonalSubtitleStorage {
    actual val supported: Boolean get() = false
    actual fun hasSeason(key: PersonalSubtitleKey): Boolean = false
    actual suspend fun load(key: PersonalSubtitleKey): PersonalSubtitleRecord? = null
    actual fun isSuppressed(key: PersonalSubtitleKey): Boolean = false
    actual fun setSuppressed(key: PersonalSubtitleKey, value: Boolean) = Unit
}

@Composable
internal actual fun rememberSeasonSubtitlePicker(
    season: PersonalSubtitleSeason?,
    onImported: (Map<Int, PersonalSubtitleRecord>) -> Unit,
    onSeasonDeleted: () -> Unit,
): (() -> Unit)? = null
