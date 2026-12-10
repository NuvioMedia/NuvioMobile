package com.nuvio.app.features.player

/** A title of a Blu-ray disc: one of its playlists. */
data class DiscTitle(
    val name: String,
    val durationMs: Long,
    val clipCount: Int,
    val isFeature: Boolean,
    val audioLanguages: List<String> = emptyList(),
    val subtitleLanguages: List<String> = emptyList(),
)

/**
 * The titles of the disc a Blu-ray clip belongs to, when ExoPlayer plays one clip of a disc with
 * more than one title. The clip plays as the feature; any other title is an extra.
 */
data class PlayerDiscState(
    val titles: List<DiscTitle> = emptyList(),
    val currentTitle: String? = null,
    /** Where the feature was left while an extra plays. */
    val featurePositionMs: Long = 0L,
    /** Counts the extras that failed and gave way to the feature, so the player can say so. */
    val failedTitles: Int = 0,
) {
    /** The disc button shows only when there is another title to choose. */
    val offersTitles: Boolean get() = titles.size > 1

    /** Another title than the feature: not the item, so it saves no progress and sends no scrobbles. */
    val isPlayingExtra: Boolean
        get() = currentTitle != null && titles.any { it.name == currentTitle && !it.isFeature }
}
