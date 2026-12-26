package com.nuvio.app.features.autosync

/** Shared builders for progressive sync policy and session tests. */
internal object AutoSyncProgressiveTestFixtures {
    /** Cues every 4 s lasting 2 s, so [0, 2) is spoken and [2, 4) is a gap in each period. */
    fun spacedCues(
        count: Int = 600,
        offsetMs: Long = 0L,
        firstStartMs: Long = 0L,
    ): List<AutoSyncRetimedCue> = List(count) { index ->
        val start = firstStartMs + index * 4_000L
        AutoSyncRetimedCue(
            originalStartTimeMs = start,
            originalEndTimeMs = start + 2_000L,
            startTimeMs = start + offsetMs,
            endTimeMs = start + 2_000L + offsetMs,
        )
    }

    /** Back-to-back cues with no gap anywhere: continuous dialogue. */
    fun continuousCues(count: Int = 600): List<AutoSyncRetimedCue> = List(count) { index ->
        val start = index * 4_000L
        AutoSyncRetimedCue(start, start + 4_000L, start, start + 4_000L)
    }

    fun timeline(
        cues: List<AutoSyncRetimedCue> = spacedCues(),
        confident: Boolean = true,
        scale: Double = 1.0,
        interceptMs: Double = 0.0,
        edits: List<AutoSyncTimingEdit> = emptyList(),
        referenceCoverage: Double = 0.95,
    ) = AutoSyncTimelineRetimeResult(
        cues = cues,
        groups = emptyList(),
        targetCoverage = 0.95,
        referenceCoverage = referenceCoverage,
        skippedTargetCues = 0,
        skippedReferenceCues = 0,
        longestTargetSkipRun = 0,
        averageGroupCost = 0.1,
        oneToOneGroups = 0,
        oneToTwoGroups = 0,
        twoToOneGroups = 0,
        oneToThreeGroups = 0,
        threeToOneGroups = 0,
        twoToTwoGroups = 0,
        confident = confident,
        alignmentSource = "activity-correlation",
        alignmentScale = scale,
        alignmentInterceptMs = interceptMs,
        edits = edits,
    )

    fun proposal(
        url: String,
        revision: Long,
        quality: Double = 0.80,
        runId: Long = 1L,
        headers: Map<String, String> = emptyMap(),
        body: String = "body-$url",
        partial: Boolean = false,
        sampled: Boolean = false,
        spanRatio: Double = if (partial) 0.45 else 1.0,
        residualMs: Double = 200.0,
        interceptMs: Double = 1_500.0,
        confident: Boolean = true,
        referenceCoverage: Double = 0.95,
        cues: List<AutoSyncRetimedCue> = if (partial) {
            spacedCues(count = 270, offsetMs = interceptMs.toLong())
        } else {
            spacedCues(offsetMs = interceptMs.toLong())
        },
        reused: Boolean = false,
    ) = AutoSyncProgressiveProposal(
        runId = runId,
        revision = revision,
        candidateKey = AutoSyncSubtitleKey.of(url, headers),
        subtitleUrl = url,
        subtitleHeaders = headers,
        subtitleLanguage = "eng",
        subtitleName = url,
        subtitleBody = body,
        bodyDigest = AutoSyncContentDigest.ofBody(body),
        timeline = timeline(
            cues = cues,
            confident = confident,
            interceptMs = interceptMs,
            referenceCoverage = referenceCoverage,
        ),
        sampledReference = sampled,
        partial = partial,
        spanRatio = spanRatio,
        qualityScore = quality,
        medianResidualMs = residualMs,
        targetCoverage = 0.95,
        referenceCoverage = referenceCoverage,
        reused = reused,
    )
}
