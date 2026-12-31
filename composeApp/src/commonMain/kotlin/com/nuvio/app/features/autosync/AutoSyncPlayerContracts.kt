package com.nuvio.app.features.autosync

internal data class AutoSyncSubtitleCandidate(
    val url: String,
    val language: String,
    val name: String? = null,
    val headers: Map<String, String> = emptyMap(),
)

enum class AutoSyncOverride { DISABLED, AUDIO }

/**
 * Optional AutoSync capability layered beside PlayerEngineController.
 * Other platforms do not need to implement it.
 */
internal interface AutoSyncPlayerController {
    fun cancelForManualSubtitleDelay()
    fun setAutoSyncContent(contentType: String?, videoId: String?, filename: String? = null) {}
    fun setAutoSyncSubtitleCandidates(candidates: List<AutoSyncSubtitleCandidate>)
    fun setSubtitleUriWithAutoSync(url: String)
    fun setSubtitleUriWithSelectedAutoSync(url: String)

    /** A selection restored from an earlier episode: keep it if it fits, else search others. */
    fun setSubtitleUriWithRestoredAutoSync(url: String)
    fun setAutoSyncAppliedListener(
        listener: ((subtitleUrl: String, delayMs: Int) -> Unit)?,
    )
    fun setAutoSyncOverrides(overrides: Map<String, AutoSyncOverride>) {}
    fun canSyncToAudio(url: String): Boolean = false
}
