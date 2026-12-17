package com.nuvio.app.features.player

import androidx.compose.runtime.Composable

/** Stable episode identity, independent of download filename, provider URL and player engine. */
internal data class PersonalSubtitleKey(
    val profileId: Int,
    val workId: String,
    val season: Int,
    val episode: Int,
) {
    val storageKey: String get() = "$profileId|" + workId.length + "|$workId|$season|$episode"
    val fileTarget: LocalSubtitleTarget get() = LocalSubtitleTarget(profileId, workId, "season:$season:episode:$episode")
}

internal data class PersonalSubtitleSeason(
    val profileId: Int,
    val workId: String,
    val season: Int,
    val episodes: Set<Int>,
) {
    fun key(episode: Int) = PersonalSubtitleKey(profileId, workId, season, episode)
}

internal data class PersonalSubtitleRecord(
    val url: String,
    val fileName: String,
    val language: String,
) {
    fun toAddonSubtitle(label: String) = AddonSubtitle(
        id = "device:personal:$url",
        url = url,
        language = language,
        display = fileName,
        addonName = label,
    )
}

internal val AddonSubtitle.isPersonalSubtitle: Boolean get() = id.startsWith("device:personal:")

internal expect object PersonalSubtitleStorage {
    val supported: Boolean
    fun hasSeason(key: PersonalSubtitleKey): Boolean
    suspend fun load(key: PersonalSubtitleKey): PersonalSubtitleRecord?
    fun isSuppressed(key: PersonalSubtitleKey): Boolean
    fun setSuppressed(key: PersonalSubtitleKey, value: Boolean)
}

@Composable
internal expect fun rememberSeasonSubtitlePicker(
    season: PersonalSubtitleSeason?,
    onImported: (Map<Int, PersonalSubtitleRecord>) -> Unit,
    onSeasonDeleted: () -> Unit,
): (() -> Unit)?
