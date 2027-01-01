package com.nuvio.app.features.player

import com.nuvio.app.core.network.API_RESPONSE_MAX_BYTES
import com.nuvio.app.features.autosync.AutomaticSubtitleSync

/** A whole subtitle file, fonts included, can take longer than AutoSync's quick reference download. */
private const val PLAYER_SUBTITLE_TIMEOUT_MS = 60_000L

/**
 * Downloads an add-on subtitle for the player as text, the same way AutoSync reads it: the charset is
 * detected from the bytes, and a ZIP gives the subtitle inside (the playing [episode]'s, for a season pack).
 * The player keeps the response cap of other add-on downloads instead of AutoSync's lower one.
 */
internal suspend fun downloadAddonSubtitleText(
    url: String,
    headers: Map<String, String>,
    languageHint: String? = null,
    episode: SubtitleEpisode? = null,
): String =
    AutomaticSubtitleSync.downloadSubtitleBody(
        url = url,
        headers = headers,
        languageHint = languageHint,
        episode = episode,
        maxBytes = API_RESPONSE_MAX_BYTES,
        timeoutMs = PLAYER_SUBTITLE_TIMEOUT_MS,
    )
