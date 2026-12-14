package com.nuvio.app.features.player

internal actual fun fixSubtitleSyncCuesForDisplay(cues: List<SubtitleSyncCue>): List<SubtitleSyncCue> =
    PlayerSubtitleRtlFix.fixSyncCues(cues)
