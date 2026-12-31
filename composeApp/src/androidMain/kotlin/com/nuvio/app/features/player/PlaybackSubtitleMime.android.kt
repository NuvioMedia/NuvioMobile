package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import com.nuvio.app.features.streams.StreamSubtitle

internal fun startupSubtitleConfigurations(
    subtitles: List<StreamSubtitle>,
): List<MediaItem.SubtitleConfiguration> =
    subtitles.mapNotNull { subtitle ->
        if (!subtitle.url.isLocalSubtitleUri()) return@mapNotNull null
        MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitle.url))
            .setId(startupFileKey(subtitle.url))
            .setMimeType(PlayerSubtitleUtils.mimeTypeFromUrl(subtitle.url))
            .setLanguage(subtitle.language)
            .setLabel(subtitle.name ?: subtitle.language)
            .setRoleFlags(C.ROLE_FLAG_SUBTITLE)
            .build()
    }

// Only the transient picker track belongs to this switch. The other configurations are the
// video's downloaded tracks. Keep their order, including files with identical language/labels.
internal fun MediaItem.withPickerSubtitle(picked: MediaItem.SubtitleConfiguration?): MediaItem {
    val current = localConfiguration?.subtitleConfigurations ?: return this
    val retained = current.filterNot { it.id?.let(::isSideloadedAddonSubtitleTrack) == true }
    if (picked == null && retained.size == current.size) return this // Sidecar: no media reload.
    // libass expects the explicitly attached subtitle in the first merged subtitle source.
    return buildUpon().setSubtitleConfigurations(listOfNotNull(picked) + retained).build()
}
