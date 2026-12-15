package com.nuvio.app.features.player

internal fun buildVideoQualityTrackList(
    rawTracks: List<VideoQualityTrack>,
    hasVideoOverride: Boolean,
): List<VideoQualityTrack> {
    val deduped = rawTracks
        .filter { it.isSupported }
        .groupBy { track ->
            if (track.width > 0 && track.height > 0) "${track.width}x${track.height}"
            else "idx:${track.index}"
        }
        .values
        .map { bucket ->
            val best = bucket.maxByOrNull { it.bitrate } ?: bucket.first()
            if (bucket.any { it.isSelected }) best.copy(isSelected = true) else best
        }
    if (deduped.size <= 1) return emptyList()
    val sorted = deduped.sortedWith(
        compareByDescending<VideoQualityTrack> { it.height }
            .thenByDescending { it.width }
            .thenByDescending { it.bitrate },
    )
    return listOf(
        VideoQualityTrack(
            index = -1,
            id = "auto",
            label = "Auto",
            isSelected = !hasVideoOverride,
            isAuto = true,
        ),
    ) + sorted
}

internal fun formatStandardQualityLabel(
    width: Int,
    height: Int,
    fallbackLabel: String? = null,
    bitrate: Int = 0,
    index: Int = 0,
): String = when {
    height <= 0 && width > 0 -> "${width}w"
    height >= 2000 || (width >= 3800 && height > 1440) -> "4K"
    height >= 1400 || (width >= 2500 && height > 1080) -> "1440p"
    width >= 1900 || height >= 1000 -> "1080p"
    width >= 1260 || height >= 700 -> "720p"
    width >= 840 || height >= 460 -> "480p"
    width >= 600 || height >= 340 -> "360p"
    width >= 400 || height >= 220 -> "240p"
    height > 0 -> "${height}p"
    !fallbackLabel.isNullOrBlank() -> fallbackLabel
    bitrate > 0 -> "${bitrate / 1000} kbps"
    else -> "Track ${index + 1}"
}

internal fun <T> findMatchingVideoQualityTarget(
    target: VideoQualityTrack,
    candidates: List<Pair<VideoQualityTrack, T>>,
): T? {
    if (target.id.isNotBlank()) {
        candidates.firstOrNull { (candidate, _) ->
            candidate.id == target.id &&
                candidate.width == target.width &&
                candidate.height == target.height &&
                candidate.bitrate == target.bitrate
        }?.let { return it.second }
    }
    return candidates.firstOrNull { (candidate, _) ->
        candidate.index == target.index
    }?.second
}

internal data class VideoQualitySelectionUpdate(
    val selectedIndex: Int,
    val isUserExplicitSelection: Boolean,
)

internal fun resolveVideoQualitySelectionUpdate(
    currentSelectedIndex: Int,
    currentIsUserExplicit: Boolean,
    requestedIndex: Int,
    applied: Boolean,
): VideoQualitySelectionUpdate = if (applied) {
    VideoQualitySelectionUpdate(
        selectedIndex = requestedIndex,
        isUserExplicitSelection = true,
    )
} else {
    VideoQualitySelectionUpdate(
        selectedIndex = currentSelectedIndex,
        isUserExplicitSelection = currentIsUserExplicit,
    )
}

internal fun resolveDefaultVideoQualityTarget(
    tracks: List<VideoQualityTrack>,
): VideoQualityTrack? = if (tracks.size <= 1) {
    null
} else {
    tracks.firstOrNull { !it.isAuto }
}

internal data class DefaultVideoQualityStepResult(
    val selectedIndex: Int,
    val defaultApplied: Boolean,
    val attempts: Int,
)

internal fun applyDefaultVideoQualityIfNeeded(
    tracks: List<VideoQualityTrack>,
    currentSelectedIndex: Int,
    isUserExplicitSelection: Boolean,
    defaultApplied: Boolean,
    attempts: Int,
    maxAttempts: Int = 2,
    selectTrack: (Int) -> Boolean,
): DefaultVideoQualityStepResult {
    if (tracks.size <= 1 || isUserExplicitSelection || defaultApplied || attempts >= maxAttempts) {
        return DefaultVideoQualityStepResult(
            selectedIndex = currentSelectedIndex,
            defaultApplied = defaultApplied,
            attempts = attempts,
        )
    }
    val target = resolveDefaultVideoQualityTarget(tracks)
        ?: return DefaultVideoQualityStepResult(
            selectedIndex = currentSelectedIndex,
            defaultApplied = defaultApplied,
            attempts = attempts,
        )
    val applied = selectTrack(target.index)
    return if (applied) {
        DefaultVideoQualityStepResult(
            selectedIndex = target.index,
            defaultApplied = true,
            attempts = attempts + 1,
        )
    } else {
        DefaultVideoQualityStepResult(
            selectedIndex = currentSelectedIndex,
            defaultApplied = false,
            attempts = attempts + 1,
        )
    }
}
