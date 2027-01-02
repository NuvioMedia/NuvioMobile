package com.nuvio.app.features.player

internal const val SMART_EMBEDDED_URI_PREFIX = "nuvio-embedded://"
private const val SMART_EMBEDDED_LABEL_HEADER = "X-Nuvio-Embedded-Label"

internal data class EmbeddedReferenceTarget(
    val trackIndex: Int,
    val language: String?,
    val label: String?,
)

internal data class SmartReferenceChoice(
    val id: String,
    val display: String,
    val language: String,
    val track: SmartText,
    val isEmbedded: Boolean,
    val isLocal: Boolean,
)

internal fun SmartText.isEmbeddedReference(): Boolean =
    url.startsWith(SMART_EMBEDDED_URI_PREFIX)

internal fun SmartText.embeddedTarget(): EmbeddedReferenceTarget? {
    if (!isEmbeddedReference()) return null
    val index = url.removePrefix(SMART_EMBEDDED_URI_PREFIX).toIntOrNull() ?: return null
    val label = headers[SMART_EMBEDDED_LABEL_HEADER]?.takeIf { it.isNotBlank() }
    return EmbeddedReferenceTarget(
        trackIndex = index,
        language = language?.takeIf { it.isNotBlank() },
        label = label,
    )
}

internal fun smartEmbeddedTrack(
    trackIndex: Int,
    language: String?,
    label: String?,
): SmartText = SmartText(
    url = "$SMART_EMBEDDED_URI_PREFIX$trackIndex",
    headers = if (!label.isNullOrBlank()) mapOf(SMART_EMBEDDED_LABEL_HEADER to label) else emptyMap(),
    language = language?.takeIf { it.isNotBlank() },
)

/**
 * Single source of truth for ordering and presenting subtitle synchronization references.
 *
 * Ranking follows temporal reliability rather than the user's viewing language:
 * 1. Container-embedded (built-in) tracks — work's original language first, then English, then
 *    other non-forced tracks, then forced tracks.
 * 2. Local / device subtitle files.
 * 3. Addon subtitle tracks (original language first, then English, then remaining).
 */
internal object SyncReferenceRegistry {

    internal fun rankEmbeddedLanguage(
        language: String?,
        originalLanguage: String?,
        isForced: Boolean = false,
    ): Int {
        val lang = language?.trim().orEmpty()
        val orig = originalLanguage?.trim().orEmpty()
        val base = when {
            orig.isNotBlank() && languageMatchesPreference(lang, orig) -> 0
            languageMatchesPreference(lang, "en") -> 1
            lang.isNotBlank() -> 2
            else -> 3
        }
        return if (isForced) base + 10 else base
    }

    internal fun buildChoices(
        embeddedTracks: List<SubtitleTrack>,
        addonSubtitles: List<AddonSubtitle>,
        deviceSubtitles: List<AddonSubtitle>,
        localRefs: List<AddonSubtitle>,
        selectedUrl: String?,
        originalLanguage: String?,
        smartTrackOf: (AddonSubtitle) -> SmartText,
        embeddedBadge: String,
    ): List<SmartReferenceChoice> {
        val orig = originalLanguage?.trim().orEmpty()

        val builtInChoices = embeddedTracks
            .filter { track ->
                // Exclude sidecar/device tracks surfaced in SubtitleTrack (those carry a localFileKey).
                track.localFileKey.isNullOrBlank()
            }
            .sortedWith(
                compareBy<SubtitleTrack> { rankEmbeddedLanguage(it.language, orig, it.isForced) }
                    .thenBy { it.formatBadge == SubtitleFormatBadge.PGS || it.formatBadge == SubtitleFormatBadge.VOBSUB || it.formatBadge == SubtitleFormatBadge.DVB }
                    .thenBy { it.index },
            )
            .map { track ->
                val lang = track.language?.trim().orEmpty()
                val title = track.label.trim().ifBlank { lang.ifBlank { "#${track.index + 1}" } }
                val badge = listOfNotNull(embeddedBadge, track.formatBadge?.label).joinToString(" · ")
                val display = "$badge · $title"
                SmartReferenceChoice(
                    id = "embedded-${track.index}",
                    display = display,
                    language = lang,
                    track = smartEmbeddedTrack(track.index, lang, track.label),
                    isEmbedded = true,
                    isLocal = false,
                )
            }

        val externalChoices = (addonSubtitles + deviceSubtitles + localRefs)
            .filter { it.url != selectedUrl }
            .distinctBy { it.url }
            .sortedWith(
                compareByDescending<AddonSubtitle> {
                    orig.isNotBlank() && languageMatchesPreference(it.language, orig)
                }.thenByDescending {
                    languageMatchesPreference(it.language, "en")
                }.thenByDescending {
                    it.url.isLocalSubtitleUri()
                },
            )
            .map { sub ->
                SmartReferenceChoice(
                    id = sub.url,
                    display = listOf(sub.display, sub.language).filter { it.isNotBlank() }.joinToString(" · "),
                    language = sub.language,
                    track = smartTrackOf(sub),
                    isEmbedded = false,
                    isLocal = sub.url.isLocalSubtitleUri(),
                )
            }

        return builtInChoices + externalChoices
    }
}
