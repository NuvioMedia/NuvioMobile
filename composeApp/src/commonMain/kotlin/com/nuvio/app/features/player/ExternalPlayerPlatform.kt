package com.nuvio.app.features.player

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.parseRuntimeMinutes
import com.nuvio.app.features.watchprogress.WatchProgressPlaybackSession

data class ExternalPlayerApp(
    val id: String,
    val name: String,
)

data class SubtitleInput(
    val url: String,
    val name: String,
    val lang: String,
)

data class ExternalPlayerPlaybackRequest(
    val sourceUrl: String,
    val title: String,
    val streamTitle: String? = null,
    val sourceHeaders: Map<String, String> = emptyMap(),
    val resumePositionMs: Long = 0L,
    val subtitles: List<SubtitleInput>? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    // JSON array of episode/movie skip segments, passed to players that support segment skipping.
    val skipSegmentsJson: String? = null,
    val contentEndSeconds: Double? = null,
    val durationMs: Long? = null,
    val playbackSession: WatchProgressPlaybackSession? = null,
    // Runtime from the metadata, sent only when no real duration is known. It is close to the
    // length of the file but not exact, so it never stands in for durationMs; players that return
    // no duration (Infuse) use it only to tell a finished playback from a stopped one.
    val runtimeEstimateMs: Long? = null,
) {
    /**
     * Builds a display title for external players.
     * For series: "Show Name - S02E05" or "Show Name - S02E05 - Episode Title"
     * For movies: just the content name (title).
     */
    fun buildPlayerTitle(includeEpisodeTitle: Boolean = false): String {
        if (season == null || episode == null) return title
        val seasonEp = "S${season.toString().padStart(2, '0')}E${episode.toString().padStart(2, '0')}"
        return if (includeEpisodeTitle && !episodeTitle.isNullOrBlank()) {
            "$title - $seasonEp - $episodeTitle"
        } else {
            "$title - $seasonEp"
        }
    }
}

/**
 * Start position for an external player, which only accepts a time. Progress known only as a
 * fraction (Trakt) becomes a time once a duration is known; without one the video starts at 0.
 */
internal fun externalPlayerResumePositionMs(
    positionMs: Long,
    progressFraction: Float?,
    durationMs: Long?,
): Long {
    if (positionMs > 0L) return positionMs
    val fraction = progressFraction?.takeIf { it > 0f && it < 1f } ?: return 0L
    return (fraction.toDouble() * (durationMs?.takeIf { it > 0L } ?: return 0L)).toLong()
}

/** Runtime of a movie or of one episode, which falls back to the usual runtime of its series. */
internal fun MetaDetails.playbackRuntimeMs(seasonNumber: Int?, episodeNumber: Int?): Long? {
    val episodeMinutes = if (seasonNumber != null && episodeNumber != null) {
        videos.firstOrNull { it.season == seasonNumber && it.episode == episodeNumber }?.runtime
    } else {
        null
    }
    val minutes = episodeMinutes?.takeIf { it > 0 } ?: parseRuntimeMinutes(runtime)?.takeIf { it > 0 }
    return minutes?.let { it * 60_000L }
}

enum class ExternalPlayerOpenResult {
    Opened,
    NotConfigured,
    NoPlayerAvailable,
    Failed,
}

sealed interface ExternalPlayerIntentResult {
    data class Success(val intent: Any) : ExternalPlayerIntentResult
    data object NotConfigured : ExternalPlayerIntentResult
    data object Failed : ExternalPlayerIntentResult
}

internal expect object ExternalPlayerPlatform {
    fun defaultPlayerId(): String?
    fun availablePlayers(): List<ExternalPlayerApp>
    fun open(
        request: ExternalPlayerPlaybackRequest,
        playerId: String?,
    ): ExternalPlayerOpenResult
    fun buildIntent(
        request: ExternalPlayerPlaybackRequest,
        playerId: String?,
    ): ExternalPlayerIntentResult
}
