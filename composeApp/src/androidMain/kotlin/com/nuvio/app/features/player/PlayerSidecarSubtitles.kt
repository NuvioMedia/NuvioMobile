@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.player

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.ui.SubtitleView
import com.nuvio.app.R
import com.nuvio.app.features.addons.httpGetTextWithHeaders
import com.nuvio.app.features.autosync.AutoSyncSyncedSubtitle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

private const val SIDECAR_TAG = "NuvioSidecar"
private val sidecarParserFactory = DefaultSubtitleParserFactory()
private val mainHandler = Handler(Looper.getMainLooper())
private const val SIDECAR_RENDER_INTERVAL_MS = 100L
private const val EMPTY_CUE_SIGNATURE = 0x4E5556494FL // "NUVIO"

internal class SidecarSubtitleController(
    private val scope: CoroutineScope,
    private val getPlayer: () -> Player?,
    private val getSubtitleDelayMs: () -> Int = { 0 },
    private val getAudioDelayUs: () -> Long = { 0L },
    private val shouldStripSdh: () -> Boolean = { false },
    private val presentCues: (List<Cue>) -> List<Cue> = { it },
) {
    private var sidecarSubtitleJob: Job? = null
    @Volatile
    private var libassSubtitleJob: Job? = null

    /** URL of the add-on ASS/SSA subtitle loaded into libass's external track, if any. */
    @Volatile
    var activeLibassExternalSubtitleKey: String? = null
        private set
    private var sidecarGenerationCounter = 0L
    private var activeSidecarGeneration = 0L
    var activeSidecarSubtitleKey: String? = null
        private set
    var sidecarTimedCues: List<CuesWithTiming> = emptyList()
        private set
    var subtitleMimeType: String? = null
        private set
    private var lastSidecarCueSignature: Long? = null
    private var exoSubtitleViewRef: WeakReference<SubtitleView>? = null

    // Moving cursor over the (chronologically sorted) cue list so the 10 Hz render loop only
    // touches the cues around the current position instead of rescanning the whole list.
    private val sidecarCursorLock = Any()
    private var sidecarCursorCues: List<CuesWithTiming>? = null
    private var sidecarCursorSorted = true
    private var sidecarCursorNextIndex = 0
    private var sidecarCursorPositionUs = -1L
    private val sidecarCursorActive = ArrayList<CuesWithTiming>(4)

    fun isSidecarActive(): Boolean = activeSidecarSubtitleKey != null

    /** Identifies one attachment of [url]; changes whenever the sidecar restarts or stops. */
    internal fun currentGenerationFor(url: String): Long? =
        activeSidecarGeneration.takeIf { activeSidecarSubtitleKey == url && it != 0L }

    fun canAttachAddonSubtitleViaSidecar(url: String, useLibass: Boolean): Boolean {
        val mime = PlayerSubtitleUtils.mimeTypeFromUrl(url)
        if (mime == MimeTypes.TEXT_SSA && useLibass) {
            return false
        }
        val format = Format.Builder().setSampleMimeType(mime).build()
        return sidecarParserFactory.supportsFormat(format)
    }

    fun canAttachAddonSubtitleViaLibass(
        url: String,
        useLibass: Boolean,
        canRenderExternalTrack: Boolean,
    ): Boolean {
        if (!useLibass || !canRenderExternalTrack) return false
        if (PlayerSubtitleUtils.mimeTypeFromUrl(url) != MimeTypes.TEXT_SSA) return false
        return (getPlayer() as? ExoPlayer)?.getAssHandlerCompat() != null
    }

    fun isLibassExternalActive(url: String): Boolean = activeLibassExternalSubtitleKey == url

    /** Whether a raw external ASS/SSA download is still running. */
    fun isLibassLoadPending(): Boolean = libassSubtitleJob?.isActive == true

    fun startLibassAddonSubtitle(url: String, headers: Map<String, String> = emptyMap()): Boolean {
        val player = getPlayer() as? ExoPlayer ?: return false
        val assHandler = player.getAssHandlerCompat() ?: return false
        libassSubtitleJob?.cancel()
        activeLibassExternalSubtitleKey = url
        val loadJob = scope.launch(Dispatchers.Main.immediate, start = CoroutineStart.LAZY) {
            val thisJob = coroutineContext[Job]
            fun isCurrent() =
                isActive &&
                    libassSubtitleJob === thisJob &&
                    activeLibassExternalSubtitleKey == url &&
                    getPlayer() === player
            try {
                val rawBody = withContext(Dispatchers.IO) {
                    httpGetTextWithHeaders(url = url, headers = headers)
                }
                if (!isCurrent()) return@launch
                val appliedSize = withContext(Dispatchers.Default) {
                    val bytes = rawBody.toByteArray(Charsets.UTF_8)
                    synchronized(assHandler) {
                        // Selecting a subtitle clears the external track first, so a track that
                        // already exists for this key was written by AutoSync and is newer.
                        if (!isCurrent() || assHandler.hasExternalTrack()) return@withContext null
                        assHandler.setExternalTrack(bytes)
                    }
                    bytes.size
                }
                if (appliedSize != null) {
                    Log.d(SIDECAR_TAG, "Libass addon subtitle ready bytes=$appliedSize (buffer preserved)")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isCurrent()) return@launch
                Log.w(SIDECAR_TAG, "Libass addon subtitle failed: ${e.message} (buffer preserved; no media reload)")
            }
        }
        libassSubtitleJob = loadJob
        loadJob.start()
        return true
    }

    /** Stops the raw external ASS/SSA load without touching the track libass already shows. */
    fun cancelLibassAddonSubtitleLoad() {
        libassSubtitleJob?.cancel()
        libassSubtitleJob = null
    }

    fun stopLibassAddonSubtitle() {
        cancelLibassAddonSubtitleLoad()
        // Cleared before taking the AssHandler monitor, so an AutoSync write still waiting for it
        // sees no active key and backs off.
        activeLibassExternalSubtitleKey = null
        (getPlayer() as? ExoPlayer)?.getAssHandlerCompat()?.clearExternalTrack()
    }

    fun bindSubtitleView(subtitleView: SubtitleView?) {
        exoSubtitleViewRef = subtitleView?.let { WeakReference(it) }
        if (subtitleView == null && activeSidecarSubtitleKey != null) {
            return
        }
        if (activeSidecarSubtitleKey != null && sidecarTimedCues.isNotEmpty()) {
            renderSidecarCuesAtCurrentPosition()
        }
    }

    fun stopSidecarAddonSubtitle(clearView: Boolean = true) {
        sidecarSubtitleJob?.cancel()
        sidecarSubtitleJob = null
        stopLibassAddonSubtitle()
        activeSidecarSubtitleKey = null
        subtitleMimeType = null
        activeSidecarGeneration = 0L
        AutoSyncSyncedSubtitle.clear() // AutoSync hook
        sidecarTimedCues = emptyList()
        resetSidecarCursor()
        if (clearView) {
            postToSubtitleView { view ->
                view.setTag(R.id.player_view_sidecar_generation_tag, null)
                view.setCues(presentCues(emptyList()))
            }
        }
    }

    fun startSidecarAddonSubtitle(
        url: String,
        headers: Map<String, String> = emptyMap(),
        useLibass: Boolean = false,
        rawBodyLoader: (suspend () -> String)? = null,
    ): Boolean {
        if (!canAttachAddonSubtitleViaSidecar(url, useLibass)) return false
        // The sidecar takes over the add-on subtitle: an external libass track would stay on
        // screen next to it (libass ignores disabled text tracks while one is set).
        stopLibassAddonSubtitle()

        val subtitleKey = url
        val urlMimeHint = PlayerSubtitleUtils.mimeTypeFromUrl(url)
        subtitleMimeType = urlMimeHint

        sidecarSubtitleJob?.cancel()
        val generation = ++sidecarGenerationCounter
        activeSidecarGeneration = generation
        AutoSyncSyncedSubtitle.clear() // AutoSync hook
        activeSidecarSubtitleKey = subtitleKey
        sidecarTimedCues = emptyList()
        resetSidecarCursor()
        postToSubtitleView { view ->
            view.setTag(R.id.player_view_sidecar_generation_tag, generation)
            view.setCues(presentCues(emptyList()))
        }
        val loadJob = scope.launch(Dispatchers.Main.immediate, start = CoroutineStart.LAZY) {
            val thisJob = coroutineContext[Job]
            fun isCurrent() =
                isActive &&
                    sidecarSubtitleJob === thisJob &&
                    activeSidecarSubtitleKey == subtitleKey &&
                    activeSidecarGeneration == generation
            try {
                val rawBody = rawBodyLoader?.invoke() ?: withContext(Dispatchers.IO) {
                    httpGetTextWithHeaders(url = url, headers = headers)
                }
                if (!isCurrent()) return@launch

                val resolvedMime = PlayerSubtitleUtils.sniffSubtitleMimeType(rawBody, url)
                val parseResult = withContext(Dispatchers.Default) {
                    parseSidecarTimedCuesRobust(rawBody, url)
                }
                if (!isCurrent()) return@launch

                if (parseResult.cues.isEmpty()) {
                    Log.w(
                        SIDECAR_TAG,
                        "Sidecar subtitle parse empty for url=$url urlMime=$urlMimeHint sniffed=$resolvedMime (buffer preserved; no media reload)"
                    )
                    activeSidecarSubtitleKey = null
                    activeSidecarGeneration = 0L
                    sidecarTimedCues = emptyList()
                    postToSubtitleView { view ->
                        view.setTag(R.id.player_view_sidecar_generation_tag, null)
                        view.setCues(presentCues(emptyList()))
                    }
                    return@launch
                }

                sidecarTimedCues = parseResult.cues
                subtitleMimeType = parseResult.effectiveMime
                Log.d(
                    SIDECAR_TAG,
                    "Sidecar subtitle ready url=$url cues=${parseResult.cues.size} mime=${parseResult.effectiveMime} source=${parseResult.source} (buffer preserved)"
                )

                while (isActive && isCurrent()) {
                    renderSidecarCuesAtCurrentPosition()
                    delay(SIDECAR_RENDER_INTERVAL_MS)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isCurrent()) return@launch
                Log.w(
                    SIDECAR_TAG,
                    "Sidecar subtitle failed url=$url: ${e.message} (buffer preserved; no media reload)"
                )
                activeSidecarSubtitleKey = null
                activeSidecarGeneration = 0L
                sidecarTimedCues = emptyList()
                postToSubtitleView { view ->
                    view.setTag(R.id.player_view_sidecar_generation_tag, null)
                    view.setCues(presentCues(emptyList()))
                }
            }
        }
        sidecarSubtitleJob = loadJob
        loadJob.start()
        return true
    }

    fun renderSidecarCuesAtCurrentPosition() {
        val cues = sidecarTimedCues
        if (cues.isEmpty() || activeSidecarSubtitleKey == null) return
        val player = getPlayer() ?: return
        val delayUs = getSubtitleDelayMs().toLong() * 1_000L
        val positionUs = (player.currentPosition.coerceAtLeast(0L) * 1_000L + getAudioDelayUs() - delayUs)
            .coerceAtLeast(0L)
        // Null means "the active cue set did not change": nothing to allocate, nothing to post.
        val active = activeSidecarCuesOrNull(cues, positionUs) ?: return
        // Only what is shown: AutoSync and audio sync still need the full cues for timing.
        val shown = if (shouldStripSdh()) active.mapNotNull(::stripSidecarCueSdh) else active
        val currentKey = activeSidecarSubtitleKey ?: return
        val currentGeneration = activeSidecarGeneration.takeIf { it != 0L } ?: return
        postToSubtitleView { view ->
            if (
                activeSidecarSubtitleKey == currentKey &&
                activeSidecarGeneration == currentGeneration &&
                view.getTag(R.id.player_view_sidecar_generation_tag) == currentGeneration
            ) {
                view.setCues(presentCues(shown))
            }
        }
    }

    /**
     * Resolves the cues that are active at [positionUs] using a moving cursor over the cue list,
     * so the render loop cost stays constant instead of growing with the number of cues.
     *
     * Returns the cue list to post, or null when the active cue set is unchanged since the last
     * call (no allocation, no post). The returned list is only built when it actually changes.
     */
    private fun activeSidecarCuesOrNull(
        cues: List<CuesWithTiming>,
        positionUs: Long,
    ): List<Cue>? {
        synchronized(sidecarCursorLock) {
            if (sidecarCursorCues !== cues) {
                sidecarCursorCues = cues
                sidecarCursorSorted = isChronologicallySorted(cues)
                sidecarCursorNextIndex = 0
                sidecarCursorPositionUs = -1L
                sidecarCursorActive.clear()
            }
            val activeEntries = if (sidecarCursorSorted) {
                advanceSidecarCursor(cues, positionUs)
            } else {
                legacyActiveSidecarEntries(cues, positionUs)
            }
            val signature = activeCueSignature(activeEntries)
            if (signature == lastSidecarCueSignature) return null
            lastSidecarCueSignature = signature
            return flattenSidecarCues(activeEntries)
        }
    }

    /**
     * Moves the cursor to [positionUs]: starts every cue that already began, forgets every cue
     * that already ended. A position that moved backwards (seek, subtitle delay change) restarts
     * the scan from the beginning.
     */
    private fun advanceSidecarCursor(
        cues: List<CuesWithTiming>,
        positionUs: Long,
    ): List<CuesWithTiming> {
        if (positionUs < sidecarCursorPositionUs) {
            sidecarCursorNextIndex = 0
            sidecarCursorActive.clear()
        }
        sidecarCursorPositionUs = positionUs

        var index = sidecarCursorNextIndex
        while (index < cues.size && cues[index].startTimeUs <= positionUs) {
            sidecarCursorActive.add(cues[index])
            index++
        }
        sidecarCursorNextIndex = index

        var write = 0
        for (read in sidecarCursorActive.indices) {
            val entry = sidecarCursorActive[read]
            if (sidecarEntryEndUs(entry) > positionUs) {
                sidecarCursorActive[write] = entry
                write++
            }
        }
        while (sidecarCursorActive.size > write) {
            sidecarCursorActive.removeAt(sidecarCursorActive.size - 1)
        }
        return sidecarCursorActive
    }

    /** Drops the cursor state so the next render rescans the cue list from the start. */
    private fun resetSidecarCursor() {
        synchronized(sidecarCursorLock) {
            sidecarCursorCues = null
            sidecarCursorNextIndex = 0
            sidecarCursorPositionUs = -1L
            sidecarCursorActive.clear()
            lastSidecarCueSignature = null
        }
    }

    /**
     * Replaces the cues of the attached subtitle with already-parsed [cues], switching the
     * attachment to [newUrl], only if [expectedCurrentUrl] (and [expectedGeneration]) is still
     * the active attachment. Keeps the buffer and avoids re-downloading or re-parsing.
     */
    internal fun commitPreparedSidecarSubtitle(
        expectedCurrentUrl: String,
        newUrl: String,
        cues: List<CuesWithTiming>,
        expectedGeneration: Long? = null,
        replaceActiveJobOnSameUrl: Boolean = false,
    ): Boolean {
        if (cues.isEmpty() || activeSidecarSubtitleKey != expectedCurrentUrl) return false
        if (expectedGeneration != null && activeSidecarGeneration != expectedGeneration) return false

        val urlChanged = newUrl != expectedCurrentUrl
        if (urlChanged) {
            sidecarSubtitleJob?.cancel()
            activeSidecarSubtitleKey = newUrl
            subtitleMimeType = PlayerSubtitleUtils.mimeTypeFromUrl(newUrl)
            activeSidecarGeneration = ++sidecarGenerationCounter
        } else if (replaceActiveJobOnSameUrl) {
            // Stop any in-flight original download/parse job so it cannot overwrite synced cues,
            // while keeping activeSidecarGeneration unchanged for audio sync compatibility.
            sidecarSubtitleJob?.cancel()
        }

        val committedGeneration = activeSidecarGeneration
        sidecarTimedCues = cues
        resetSidecarCursor()
        postToSubtitleView { view ->
            view.setTag(R.id.player_view_sidecar_generation_tag, committedGeneration)
        }
        renderSidecarCuesAtCurrentPosition()

        if (urlChanged || replaceActiveJobOnSameUrl) {
            sidecarSubtitleJob = scope.launch(Dispatchers.Main.immediate) {
                while (
                    isActive &&
                    activeSidecarSubtitleKey == newUrl &&
                    activeSidecarGeneration == committedGeneration
                ) {
                    renderSidecarCuesAtCurrentPosition()
                    delay(SIDECAR_RENDER_INTERVAL_MS)
                }
            }
        }
        return true
    }

    internal fun startPreparedSidecarSubtitle(
        newUrl: String,
        cues: List<CuesWithTiming>,
    ): Boolean {
        if (cues.isEmpty()) return false
        // The sidecar takes over the add-on subtitle: an external libass track would stay on
        // screen next to it (libass ignores disabled text tracks while one is set).
        stopLibassAddonSubtitle()
        sidecarSubtitleJob?.cancel()
        val generation = ++sidecarGenerationCounter
        activeSidecarGeneration = generation
        activeSidecarSubtitleKey = newUrl
        subtitleMimeType = PlayerSubtitleUtils.mimeTypeFromUrl(newUrl)
        sidecarTimedCues = cues
        resetSidecarCursor()
        postToSubtitleView { view ->
            view.setTag(R.id.player_view_sidecar_generation_tag, generation)
        }
        renderSidecarCuesAtCurrentPosition()
        sidecarSubtitleJob = scope.launch(Dispatchers.Main.immediate) {
            while (
                isActive &&
                activeSidecarSubtitleKey == newUrl &&
                activeSidecarGeneration == generation
            ) {
                renderSidecarCuesAtCurrentPosition()
                delay(SIDECAR_RENDER_INTERVAL_MS)
            }
        }
        return true
    }

    private fun postToSubtitleView(block: (SubtitleView) -> Unit) {
        val view = exoSubtitleViewRef?.get() ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block(view)
        } else {
            mainHandler.post {
                exoSubtitleViewRef?.get()?.let(block)
            }
        }
    }
}

internal data class SidecarParseResult(
    val cues: List<CuesWithTiming>,
    val effectiveMime: String,
    val source: String
)

internal fun parseSidecarTimedCuesRobust(rawText: String, sourceUrl: String): SidecarParseResult {
    val cleaned = rawText.replace("\uFEFF", "")
    val candidates = PlayerSubtitleUtils.sidecarMimeCandidates(cleaned, sourceUrl)
    for (mime in candidates) {
        val parsed = parseSidecarTimedCuesWithMime(cleaned, mime)
        if (parsed.isNotEmpty()) {
            val fixed = PlayerSubtitleRtlFix.fixTimedCues(parsed)
            val normalized = if (mime == MimeTypes.TEXT_VTT) normalizeTimedCuePositions(fixed) else fixed
            return SidecarParseResult(
                normalized,
                mime,
                source = "media3"
            )
        }
    }

    val sniffedMime = PlayerSubtitleUtils.sniffSubtitleMimeType(cleaned, sourceUrl)
    val lenient = if (sniffedMime == MimeTypes.TEXT_SSA || sniffedMime == MimeTypes.APPLICATION_TTML) {
        emptyList()
    } else {
        parseSidecarTimedCuesLenient(cleaned, sourceUrl)
    }
    if (lenient.isNotEmpty()) {
        val fixed = PlayerSubtitleRtlFix.fixTimedCues(lenient)
        val normalized = if (sniffedMime == MimeTypes.TEXT_VTT) normalizeTimedCuePositions(fixed) else fixed
        return SidecarParseResult(
            normalized,
            sniffedMime,
            source = "lenient"
        )
    }

    return SidecarParseResult(
        cues = emptyList(),
        effectiveMime = candidates.firstOrNull() ?: MimeTypes.APPLICATION_SUBRIP,
        source = "none"
    )
}

private fun normalizeTimedCuePositions(cues: List<CuesWithTiming>): List<CuesWithTiming> {
    return cues.map { entry ->
        val normalized = entry.cues.map { normalizeSidecarCuePosition(it) }
        val durationUs = when {
            entry.durationUs != C.TIME_UNSET -> entry.durationUs
            entry.endTimeUs != C.TIME_UNSET && entry.startTimeUs != C.TIME_UNSET ->
                (entry.endTimeUs - entry.startTimeUs).coerceAtLeast(1L)
            else -> C.TIME_UNSET
        }
        CuesWithTiming(normalized, entry.startTimeUs, durationUs)
    }
}

private fun parseSidecarTimedCuesWithMime(rawText: String, mimeType: String): List<CuesWithTiming> {
    val format = Format.Builder().setSampleMimeType(mimeType).build()
    if (!sidecarParserFactory.supportsFormat(format)) return emptyList()
    return try {
        val parser = sidecarParserFactory.create(format)
        val data = rawText.toByteArray(Charsets.UTF_8)
        val out = ArrayList<CuesWithTiming>(256)
        parser.parse(data, SubtitleParser.OutputOptions.allCues()) { cueGroup ->
            if (cueGroup.startTimeUs != C.TIME_UNSET) {
                out.add(cueGroup)
            }
        }
        out.sortBy { it.startTimeUs }
        out
    } catch (e: Exception) {
        Log.d(
            SIDECAR_TAG,
            "Sidecar Media3 parse failed mime=$mimeType: ${e.message}"
        )
        emptyList()
    }
}

internal fun parseSidecarTimedCuesLenient(rawText: String, sourceUrl: String): List<CuesWithTiming> {
    val syncCues = try {
        PlayerSubtitleCueParser.parseFromText(rawText, sourceUrl)
            .filter { it.text.isNotBlank() && it.startTimeMs >= 0L }
    } catch (_: Exception) {
        emptyList()
    }
    if (syncCues.isEmpty()) return emptyList()

    val out = ArrayList<CuesWithTiming>(syncCues.size)
    for (i in syncCues.indices) {
        val startUs = syncCues[i].startTimeMs * 1_000L
        val endUs = (syncCues[i].endTimeMs * 1_000L).coerceAtLeast(startUs + 1L)
        val durationUs = (endUs - startUs).coerceAtLeast(1L)
        val cue = Cue.Builder().setText(syncCues[i].text).build()
        out.add(CuesWithTiming(listOf(cue), startUs, durationUs))
    }
    return out
}

private fun legacyActiveSidecarEntries(
    cues: List<CuesWithTiming>,
    positionUs: Long
): List<CuesWithTiming> {
    val active = ArrayList<CuesWithTiming>(4)
    for (entry in cues) {
        if (entry.startTimeUs > positionUs) break
        if (positionUs < sidecarEntryEndUs(entry)) {
            active.add(entry)
        }
    }
    return active
}

private fun sidecarEntryEndUs(entry: CuesWithTiming): Long = when {
    entry.endTimeUs != C.TIME_UNSET -> entry.endTimeUs
    entry.durationUs != C.TIME_UNSET -> entry.startTimeUs + entry.durationUs
    else -> Long.MAX_VALUE
}

private fun isChronologicallySorted(cues: List<CuesWithTiming>): Boolean {
    var previous = Long.MIN_VALUE
    for (entry in cues) {
        if (entry.startTimeUs < previous) return false
        previous = entry.startTimeUs
    }
    return true
}

private fun flattenSidecarCues(entries: List<CuesWithTiming>): List<Cue> {
    var total = 0
    for (entry in entries) {
        total += entry.cues.size
    }
    if (total == 0) return emptyList()
    val out = ArrayList<Cue>(total)
    for (entry in entries) {
        out.addAll(entry.cues)
    }
    return out
}

/**
 * Identity based signature of the selected cues: cue objects are immutable, so the same objects
 * always mean the same on-screen result. Comparing identities keeps the per tick cost
 * independent of the cue text length.
 */
private fun activeCueSignature(entries: List<CuesWithTiming>): Long {
    var hash = 0L
    var count = 0
    for (entry in entries) {
        for (cue in entry.cues) {
            hash = 31L * hash + System.identityHashCode(cue)
            count++
        }
    }
    if (count == 0) return EMPTY_CUE_SIGNATURE
    return 31L * hash + count.toLong()
}

private val sidecarDirectionMarks = Regex("[\u200E\u200F\u202A-\u202E]")

/** Null when the cue was only SDH. Filters without the RTL marks added at parse time, then puts them back. */
private fun stripSidecarCueSdh(cue: Cue): Cue? {
    val plain = cue.text?.replace(sidecarDirectionMarks, "") ?: return cue
    val filtered = SubtitleSdhFilter.filter(plain) ?: return null
    if (filtered == plain) return cue
    return PlayerSubtitleRtlFix.fixCueText(cue.buildUpon().setText(filtered).build())
}

private fun normalizeSidecarCuePosition(cue: Cue): Cue {
    if (cue.bitmap != null || cue.verticalType != Cue.TYPE_UNSET || cue.line == Cue.DIMEN_UNSET) {
        return cue
    }
    return cue.buildUpon()
        .setLine(Cue.DIMEN_UNSET, Cue.TYPE_UNSET)
        .setLineAnchor(Cue.TYPE_UNSET)
        .build()
}
