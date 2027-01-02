package com.nuvio.app.features.player

import com.nuvio.app.features.autosync.AutoSyncPlayerController
import com.nuvio.app.features.autosync.isRemoteAutoSyncSubtitle

internal enum class SyncEngineRoute {
    /**
     * Online stream + remote addon subtitle in automatic mode: upstream Nuvio AutoSync /
     * AudioSyncTracker can run continuous live tracking alongside indexed embedded references.
     */
    NUVIO_LIVE_CONTINUOUS,

    /**
     * Local/downloaded media, device subtitle files, TV casting, or explicit manual reference /
     * forced mode: handled directly by SmartSync + SyncReferenceRegistry + piecewise SmartSpeech.
     */
    SMART_LOCAL_OR_MANUAL,
}

internal data class GroupedSyncReferences(
    val builtIn: List<SmartReferenceChoice>,
    val external: List<SmartReferenceChoice>,
)

/**
 * Single decision & ownership coordinator for subtitle synchronization.
 *
 * Ensures that only one sync owner mutates subtitle timing at a time and cleanly partitions
 * reference choices into Built-in (container-embedded) vs. External (device / addon) groups.
 */
internal object UnifiedSyncCoordinator {

    internal fun decideRoute(
        sourceUrl: String,
        subtitleUrl: String,
        isExplicitManualReference: Boolean,
        mode: SmartMode,
    ): SyncEngineRoute {
        if (isExplicitManualReference || mode != SmartMode.AUTO) {
            return SyncEngineRoute.SMART_LOCAL_OR_MANUAL
        }
        if (subtitleUrl.isLocalSubtitleUri() || !isRemoteAutoSyncSubtitle(sourceUrl)) {
            return SyncEngineRoute.SMART_LOCAL_OR_MANUAL
        }
        return SyncEngineRoute.NUVIO_LIVE_CONTINUOUS
    }

    /**
     * Yields upstream AutoSync ownership before SmartSync applies a retimed subtitle copy so
     * two engines never fight over the same subtitle track.
     */
    internal fun takeOwnershipFromUpstream(controller: Any?) {
        (controller as? AutoSyncPlayerController)?.cancelForManualSubtitleDelay()
    }

    internal fun groupReferences(
        choices: List<SmartReferenceChoice>,
        maxBuiltIn: Int = 12,
        maxExternal: Int = 16,
    ): GroupedSyncReferences = GroupedSyncReferences(
        builtIn = choices.filter { it.isEmbedded }.take(maxBuiltIn),
        external = choices.filterNot { it.isEmbedded }.take(maxExternal),
    )
}
