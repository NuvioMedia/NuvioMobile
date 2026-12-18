@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.autosync

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Consumer
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import com.nuvio.tv.libass.media.AssHandler
import com.nuvio.tv.libass.media.parser.AssFullSubtitleParser
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal enum class LibassTrackWriteMode {
    EXTERNAL_TRACK,
    REPLACE_TRACK,
}

/**
 * External add-on ASS/SSA tracks are written with [AssHandler.setExternalTrack] even before the
 * first load lands, so a retimed copy never goes to [AssHandler.replaceTrack] while text tracks
 * are disabled.
 */
internal fun selectLibassTrackWriteMode(
    preferExternalTrack: Boolean,
    hasExternalTrack: Boolean,
): LibassTrackWriteMode =
    if (preferExternalTrack || hasExternalTrack) {
        LibassTrackWriteMode.EXTERNAL_TRACK
    } else {
        LibassTrackWriteMode.REPLACE_TRACK
    }

/**
 * AutoSync for ASS/SSA add-on subtitles that libass draws.
 *
 * libass keeps the whole subtitle file in its own track, so AutoSync cannot retime cues the way it
 * does for the sidecar renderer. Instead [AssHandler.setExternalTrack] (buffer-preserving external
 * path) or [AssHandler.replaceTrack] (media-attached path) swaps the track for a copy whose
 * Dialogue Start/End times are rewritten. Styles, fonts, positioning and effects are untouched,
 * and the media source is not reloaded.
 *
 * The retimed copy is also remembered per track id, so when Media3 loads that subtitle again (a
 * media reload, or Nuvio switching to the subtitle AutoSync picked) libass gets the synced copy
 * instead of the original. It is forgotten when AutoSync starts again or the subtitle is replaced.
 */
internal object AutoSyncLibassSubtitles {
    private val retimedByHandler =
        Collections.synchronizedMap(WeakHashMap<AssHandler, MutableMap<String, ByteArray>>())

    /** The ids libass registered external ASS/SSA tracks under, as Media3 handed them over. */
    private val trackIdsByHandler =
        Collections.synchronizedMap(WeakHashMap<AssHandler, MutableSet<String>>())

    /** Wraps libass's parser for external ASS/SSA files; every other parser is returned as is. */
    fun wrapParser(assHandler: AssHandler, format: Format, parser: SubtitleParser): SubtitleParser {
        if (parser !is AssFullSubtitleParser) return parser
        val trackId = format.id ?: return parser
        synchronized(trackIdsByHandler) {
            trackIdsByHandler.getOrPut(assHandler) { ConcurrentHashMap.newKeySet() }.add(trackId)
        }
        return RetimedAssSubtitleParser(parser) { retimedBody(assHandler, trackId) }
    }

    /**
     * Shows [retimedText] in place of the active libass add-on subtitle, on AutoSync's background
     * dispatcher. It writes through [AssHandler.setExternalTrack] when [preferExternalTrack] or
     * [AssHandler.hasExternalTrack] is true (the buffer-preserving external path), and through
     * [AssHandler.replaceTrack] otherwise, which parses the copy into a new track before the
     * renderer switches to it, so the subtitle never disappears while a large file parses.
     *
     * Returns true if the write committed, even when the coroutine is cancelled right after it, so
     * the caller can finish a write that already shows. Returns false if [shouldCommit] rejected
     * under the [assHandler] monitor, and throws if the coroutine was cancelled before the write.
     * [onCommitted] runs inside the same monitor only after the write succeeds.
     *
     * With [preRegister], the copy is remembered before the write so a Media3 load of the same
     * track that runs meanwhile serves it, and the previously remembered copy is put back if the
     * write does not commit.
     */
    suspend fun apply(
        assHandler: AssHandler,
        trackId: String,
        retimedText: String,
        preferExternalTrack: Boolean = false,
        preRegister: Boolean = !preferExternalTrack,
        shouldCommit: () -> Boolean = { true },
        onCommitted: () -> Unit = {},
    ): Boolean {
        val bytes = retimedText.toByteArray(Charsets.UTF_8)
        val libassTrackId = libassTrackId(trackId, trackIdsByHandler[assHandler].orEmpty())
        val format = Format.Builder()
            .setId(libassTrackId)
            .setSampleMimeType(MimeTypes.TEXT_SSA)
            .build()
        val previous = if (preRegister) putRetimed(assHandler, libassTrackId, bytes) else null
        var committed = false
        try {
            withContext(autoSyncCpuDispatcher) {
                synchronized(assHandler) {
                    if (!isActive || !shouldCommit()) return@withContext
                    when (selectLibassTrackWriteMode(preferExternalTrack, assHandler.hasExternalTrack())) {
                        LibassTrackWriteMode.EXTERNAL_TRACK -> assHandler.setExternalTrack(bytes)
                        LibassTrackWriteMode.REPLACE_TRACK -> assHandler.replaceTrack(format, bytes)
                    }
                    putRetimed(assHandler, libassTrackId, bytes)
                    committed = true
                    onCommitted()
                }
            }
        } catch (cancelled: CancellationException) {
            if (!committed) throw cancelled
        } finally {
            if (preRegister && !committed) restoreRetimed(assHandler, libassTrackId, bytes, previous)
        }
        return committed
    }

    private fun putRetimed(assHandler: AssHandler, libassTrackId: String, bytes: ByteArray): ByteArray? =
        synchronized(retimedByHandler) {
            retimedByHandler.getOrPut(assHandler) { ConcurrentHashMap() }.put(libassTrackId, bytes)
        }

    /** Puts [previous] back under [libassTrackId] unless something replaced [bytes] meanwhile. */
    private fun restoreRetimed(
        assHandler: AssHandler,
        libassTrackId: String,
        bytes: ByteArray,
        previous: ByteArray?,
    ) {
        synchronized(retimedByHandler) {
            val byTrack = retimedByHandler[assHandler] ?: return
            if (byTrack[libassTrackId] !== bytes) return
            if (previous == null) byTrack.remove(libassTrackId) else byTrack[libassTrackId] = previous
        }
    }

    /**
     * Remembers [retimedText] for the subtitle registered under [trackId] without loading it, for
     * a subtitle Media3 is about to load: libass then gets the synced copy from its parser.
     */
    fun remember(assHandler: AssHandler, trackId: String, retimedText: String): Pair<String, ByteArray> {
        val bytes = retimedText.toByteArray(Charsets.UTF_8)
        val libassTrackId = libassTrackId(trackId, trackIdsByHandler[assHandler].orEmpty())
        synchronized(retimedByHandler) {
            retimedByHandler.getOrPut(assHandler) { ConcurrentHashMap() }[libassTrackId] = bytes
        }
        return libassTrackId to bytes
    }

    /**
     * The id libass knows [trackId] by: the subtitle configuration id itself, or that id behind a
     * prefix Media3 added. Falls back to [trackId] before Media3 handed the track to libass.
     */
    internal fun libassTrackId(trackId: String, knownIds: Collection<String>): String =
        knownIds.firstOrNull { it == trackId }
            ?: knownIds.firstOrNull { it.endsWith(":$trackId") }
            ?: trackId

    fun clear(assHandler: AssHandler?) {
        if (assHandler == null) return
        retimedByHandler.remove(assHandler)
    }

    internal fun retimedBody(assHandler: AssHandler, trackId: String): ByteArray? =
        synchronized(retimedByHandler) { retimedByHandler[assHandler]?.get(trackId) }
}

/** Feeds libass the synced copy of a subtitle when Media3 loads it after AutoSync applied it. */
internal class RetimedAssSubtitleParser(
    private val delegate: SubtitleParser,
    private val retimedBody: () -> ByteArray?,
) : SubtitleParser {
    override fun parse(
        data: ByteArray,
        offset: Int,
        length: Int,
        outputOptions: SubtitleParser.OutputOptions,
        output: Consumer<CuesWithTiming>,
    ) {
        val retimed = retimedBody()
        if (retimed == null) {
            delegate.parse(data, offset, length, outputOptions, output)
        } else {
            delegate.parse(retimed, 0, retimed.size, outputOptions, output)
        }
    }

    override fun reset() = delegate.reset()

    override fun getCueReplacementBehavior(): Int = delegate.cueReplacementBehavior
}
