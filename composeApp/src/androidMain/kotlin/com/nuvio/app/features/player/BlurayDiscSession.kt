package com.nuvio.app.features.player

import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The Blu-ray disc behind a stream ExoPlayer plays: the feature playlist a clip belongs to, the
 * disc's titles and which one plays, or the playlist of a disc folder. One per stream; it outlives
 * the player rebuilds of that stream.
 */
internal class BlurayDiscSession(
    private val sourceUrl: String,
    private val headers: Map<String, String>,
) {
    private val _state = MutableStateFlow(PlayerDiscState())
    val state: StateFlow<PlayerDiscState> = _state.asStateFlow()

    private var resolved = false
    private var layoutProbed = false
    private var titlePlaylists: Map<String, BlurayPlaylistResolver.RemoteLayout.Playlist> = emptyMap()
    private var featureTitle: String? = null
    private var featurePlaylist: BlurayPlaylistResolver.RemoteLayout.Playlist? = null
    private var languagesJob: Job? = null

    /**
     * What plays in place of the stream alone, clip by clip: the feature the clip belongs to, another
     * title of its disc, a disc folder's feature, or the stream itself once a probe found it to be a
     * Blu-ray clip under another name. Null when the stream plays as it is.
     */
    @Volatile
    var playlist: BlurayPlaylistResolver.RemoteLayout.Playlist? = null
        private set

    val isPlayingExtra: Boolean get() = _state.value.isPlayingExtra

    /**
     * Once per stream, before its first start: a Blu-ray folder on the device plays its feature; a
     * clip served over HTTP from a disc folder may be one part of its feature, which then plays, and
     * the disc's titles are offered. Checked within a few seconds; the clip plays alone otherwise.
     */
    suspend fun resolve() {
        if (resolved) return
        resolved = true
        val local = withContext(Dispatchers.IO) { BlurayPlaylistResolver.resolve(sourceUrl) }
        if (local != null) {
            Log.i(TAG, "Blu-ray folder: playing ${local.playlistFile.name}, ${local.segments.size} clips")
            playlist = BlurayPlaylistResolver.RemoteLayout.Playlist(
                name = local.playlistFile.name,
                segmentUrls = local.segments.map { Uri.fromFile(it).toString() },
                durationsMs = local.durationsMs,
            )
            return
        }
        if (!isDiscClipUrl(sourceUrl)) return
        val disc = cachedProbe(sourceUrl) ?: withTimeoutOrNull(CLIP_PLAYLIST_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                ProbeResult(
                    BlurayPlaylistResolver.probeDisc(sourceUrl, headers, PlayerPlaybackNetworking.playbackHttpClient),
                )
            }
        }?.also { cacheProbe(sourceUrl, it) }
        val probe = disc?.probe ?: return
        showTitles(probe)
        probe.feature?.let { feature ->
            Log.i(TAG, "Blu-ray clip is part of playlist ${feature.name}; playing its ${feature.segmentUrls.size} clips")
            featurePlaylist = feature
            playlist = feature
        }
    }

    /**
     * After a stream failed to parse: a Blu-ray clip under another name, or a web listing of a disc
     * folder, whose feature then plays. Probed only once and only then, so streams that play never
     * pay for it. Returns whether a retry should play what it found.
     */
    suspend fun probeAfterFailure(): Boolean {
        if (layoutProbed || playlist != null || BlurayPlaylistResolver.isLikelyBdavM2tsUrl(sourceUrl)) return false
        layoutProbed = true
        val layout = withContext(Dispatchers.IO) {
            BlurayPlaylistResolver.probeHttp(sourceUrl, headers, PlayerPlaybackNetworking.playbackHttpClient)
        } ?: return false
        Log.i(TAG, "Stream probe found Blu-ray ${layout::class.simpleName}")
        playlist = when (layout) {
            BlurayPlaylistResolver.RemoteLayout.BdavClip ->
                BlurayPlaylistResolver.RemoteLayout.Playlist(name = "", segmentUrls = listOf(sourceUrl))
            is BlurayPlaylistResolver.RemoteLayout.Playlist -> layout
        }
        return true
    }

    /** The titles are offered when there is more than one and the clip plays as one of them, the feature. */
    private fun showTitles(disc: BlurayPlaylistResolver.DiscProbe) {
        if (disc.titles.size < 2) return
        val feature = disc.currentTitle?.takeIf { name -> disc.titles.any { it.name == name } } ?: return
        titlePlaylists = disc.titles.associateBy { it.name }
        featureTitle = feature
        _state.value = PlayerDiscState(
            titles = disc.titles.map { title ->
                DiscTitle(
                    name = title.name,
                    durationMs = title.durationsMs.sum(),
                    clipCount = title.segmentUrls.size,
                    isFeature = title.name == feature,
                )
            },
            currentTitle = feature,
        )
    }

    /**
     * Makes [name] the title that plays. Returns where it starts: an extra from its start, the
     * feature from where it was left ([positionMs] when the feature is what plays now). Null when
     * [name] is not a title of the disc or already plays.
     */
    fun select(name: String, positionMs: Long): Long? {
        val target = titlePlaylists[name] ?: return null
        val current = _state.value
        if (name == current.currentTitle) return null
        val featurePositionMs = if (current.isPlayingExtra) current.featurePositionMs else positionMs.coerceAtLeast(0L)
        // The feature plays as the clip did; a title that is the clip alone needs no playlist.
        playlist = if (name == featureTitle) featurePlaylist else target.takeUnless { isSourceClipAlone(it) }
        _state.update { it.copy(currentTitle = name, featurePositionMs = featurePositionMs) }
        Log.i(TAG, "Disc title $name: ${target.segmentUrls.size} clips")
        return if (name == featureTitle) featurePositionMs else 0L
    }

    /**
     * An extra that failed or ended gives way to the feature, where it was left, as on a disc player.
     * Returns where the feature starts, or null when no extra plays.
     */
    fun returnToFeature(failed: Boolean): Long? {
        if (!isPlayingExtra) return null
        val feature = featureTitle ?: return null
        Log.i(TAG, "Disc title ${_state.value.currentTitle} ${if (failed) "failed" else "ended"}, returning to $feature")
        val start = select(feature, 0L) ?: return null
        if (failed) _state.update { it.copy(failedTitles = it.failedTitles + 1) }
        return start
    }

    /** Each title's languages, from its first clip's CLPI, once the titles are first shown. */
    fun loadTitleLanguages(scope: CoroutineScope) {
        if (languagesJob != null || titlePlaylists.isEmpty()) return
        languagesJob = scope.launch {
            val byClip = HashMap<String, Pair<List<String>, List<String>>>()
            for (title in _state.value.titles) {
                val playlist = titlePlaylists[title.name] ?: continue
                val clip = playlist.segmentUrls.firstOrNull() ?: continue
                val (audio, subtitles) = byClip[clip] ?: withContext(Dispatchers.IO) {
                    BlurayPlaylistResolver.titleLanguages(playlist, headers, PlayerPlaybackNetworking.playbackHttpClient)
                }.also { byClip[clip] = it }
                _state.update { state ->
                    state.copy(
                        titles = state.titles.map {
                            if (it.name == title.name) it.copy(audioLanguages = audio, subtitleLanguages = subtitles) else it
                        },
                    )
                }
            }
        }
    }

    private fun isSourceClipAlone(playlist: BlurayPlaylistResolver.RemoteLayout.Playlist): Boolean {
        val clip = playlist.segmentUrls.singleOrNull() ?: return false
        return clip == sourceUrl || (clip.toHttpUrlOrNull() ?: return false) == sourceUrl.toHttpUrlOrNull()
    }

    private class ProbeResult(val probe: BlurayPlaylistResolver.DiscProbe?)

    companion object {
        private const val TAG = "BlurayDisc"
        private const val CLIP_PLAYLIST_TIMEOUT_MS = 8_000L
        private const val MAX_CACHED_PROBES = 8

        // A switch to libmpv and back, or a new player for the same stream, reads the disc only once.
        private val probes = object : LinkedHashMap<String, ProbeResult>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ProbeResult>?) =
                size > MAX_CACHED_PROBES
        }

        private fun cachedProbe(url: String): ProbeResult? = synchronized(probes) { probes[url] }

        private fun cacheProbe(url: String, result: ProbeResult) = synchronized(probes) { probes[url] = result }

        /** A clip of a disc folder served over HTTP, `.../BDMV/STREAM/<clip>.m2ts`. */
        fun isDiscClipUrl(url: String): Boolean =
            (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) &&
                BlurayPlaylistResolver.isLikelyBdavM2tsUrl(url) &&
                url.contains("/BDMV/STREAM/", ignoreCase = true)
    }
}
