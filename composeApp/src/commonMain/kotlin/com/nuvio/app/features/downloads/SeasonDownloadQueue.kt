package com.nuvio.app.features.downloads

import com.nuvio.app.core.sync.AppForegroundMonitor
import com.nuvio.app.core.sync.AppVisibility
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DebridStreamPresentation
import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.player.isNetworkOffline
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.streams.InstalledStreamAddonTarget
import com.nuvio.app.features.streams.StreamDebridCacheState
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamLoadCompletion
import com.nuvio.app.features.streams.StreamSearchSessions
import com.nuvio.app.features.streams.StreamSearchTargets
import com.nuvio.app.features.streams.streamAddonInstanceId
import com.nuvio.app.features.streams.supportsStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

@Serializable
enum class SeasonQueueEntryState {
    /** Waiting for its turn. */
    Waiting,

    /** Looking for a source that matches the one picked for the first episode. */
    Searching,

    /** Handed to the downloader; leaves the queue once that download finishes, fails or is deleted. */
    Downloading,

    /** No matching source was found; the user downloads it manually or retries. */
    NeedsChoice,

    /**
     * Its download is paused ([SeasonQueueEntry.pausedBy] says by what). It keeps its place and its
     * partial file, is never retried by itself, and does not hold the queue: the next episodes go on.
     */
    Paused,

    /**
     * A paused episode the user resumed while another of the profile's episodes was downloading. It
     * keeps its place and continues (same download, same partial file) when its turn comes, so two
     * queue downloads never run at once.
     */
    Resuming,
}

/** What paused a queue episode; "resume all" and "resume season" resume only their own. */
@Serializable
enum class SeasonPauseScope { Episode, Season, All }

/** A season in one profile's queue. */
@Serializable
data class SeasonKey(val profileId: Int, val parentMetaId: String, val seasonNumber: Int)

/**
 * Pauses that hold more than one episode, kept per profile and stored next to the queue (older builds
 * ignore them).
 */
@Serializable
data class SeasonQueueHolds(
    /** Profiles where "pause all" holds every new start until "resume all". */
    val allPausedProfiles: Set<Int> = emptySet(),
    val pausedSeasons: Set<SeasonKey> = emptySet(),
    /** Per profile: downloads outside the queue that "pause all" paused, for "resume all". */
    val pausedByAll: Map<Int, Set<String>> = emptyMap(),
) {
    fun allPaused(profileId: Int): Boolean = profileId in allPausedProfiles
    fun seasonPaused(entry: SeasonQueueEntry): Boolean = entry.seasonKey() in pausedSeasons

    /** The holds without those of [profileId] (a deleted profile); the other profiles' are kept. */
    fun withoutProfile(profileId: Int): SeasonQueueHolds = copy(
        allPausedProfiles = allPausedProfiles - profileId,
        pausedSeasons = pausedSeasons.filterNot { it.profileId == profileId }.toSet(),
        pausedByAll = pausedByAll - profileId,
    )
}

internal fun SeasonQueueEntry.seasonKey(): SeasonKey = SeasonKey(profileId ?: -1, parentMetaId, seasonNumber)

/**
 * The queue's decisions, kept free of the repositories it reads so they can be tested on their own.
 */
internal object SeasonQueuePolicy {
    /** The queue without the episodes of [profileId] (a deleted profile), the others in their order. */
    fun withoutProfile(entries: List<SeasonQueueEntry>, profileId: Int): List<SeasonQueueEntry> =
        entries.filterNot { it.profileId == profileId }

    /**
     * Brings the queue in line with the downloads. An episode handed to the downloader stays while its
     * download runs (Downloading) or is paused (Paused), and leaves the queue once it is finished,
     * failed or deleted. A search that is no longer running goes back to Waiting.
     */
    fun settle(
        entries: List<SeasonQueueEntry>,
        profileId: Int,
        statusOf: (downloadId: String) -> DownloadStatus?,
        searching: Set<String>,
    ): List<SeasonQueueEntry> = entries.mapNotNull { entry ->
        when (entry.state) {
            // Only the active profile's downloads are loaded: another profile's episodes keep their
            // state untouched until that profile is active again.
            SeasonQueueEntryState.Downloading, SeasonQueueEntryState.Paused, SeasonQueueEntryState.Resuming ->
                if (entry.profileId != profileId) entry else when (entry.downloadId?.let(statusOf)) {
                    DownloadStatus.Downloading ->
                        entry.copy(state = SeasonQueueEntryState.Downloading, pausedBy = SeasonPauseScope.Episode)
                    // Paused outside the queue (the app or the notification): the user paused this episode.
                    // A pause the queue made itself (season, all) or a waiting resume keeps its own state.
                    DownloadStatus.Paused -> if (entry.state == SeasonQueueEntryState.Downloading) {
                        entry.copy(state = SeasonQueueEntryState.Paused, pausedBy = SeasonPauseScope.Episode)
                    } else entry
                    else -> null
                }
            SeasonQueueEntryState.Searching ->
                if (entry.id in searching) entry else entry.copy(state = SeasonQueueEntryState.Waiting)
            else -> entry
        }
    }

    /**
     * True while one of the profile's episodes is searched or downloading: its next one waits. A paused
     * episode does not hold the queue. Every profile has its own queue order; another profile's
     * episodes never hold or start it.
     */
    fun busy(entries: List<SeasonQueueEntry>, profileId: Int, searching: Set<String>): Boolean =
        entries.any { entry ->
            entry.profileId == profileId && (entry.id in searching || entry.state == SeasonQueueEntryState.Downloading)
        }

    /**
     * The profile's next episode, in queue order: one waiting for a source, or a paused one the user
     * resumed. Nothing while "pause all" holds the profile; nothing from a paused season. Paused
     * episodes and ones without a source are skipped.
     */
    fun next(
        entries: List<SeasonQueueEntry>,
        profileId: Int,
        holds: SeasonQueueHolds = SeasonQueueHolds(),
    ): SeasonQueueEntry? {
        if (holds.allPaused(profileId)) return null
        return entries.firstOrNull {
            it.profileId == profileId &&
                (it.state == SeasonQueueEntryState.Waiting || it.state == SeasonQueueEntryState.Resuming) &&
                !holds.seasonPaused(it)
        }
    }

    /**
     * True when resuming [downloadId] (a paused queue episode) now would run a second queue download
     * next to one already searched or downloading: it then waits for its turn ([SeasonQueueEntryState.Resuming]).
     */
    fun holdsResume(entries: List<SeasonQueueEntry>, profileId: Int, downloadId: String, searching: Set<String>): Boolean {
        val entry = entries.firstOrNull {
            it.profileId == profileId && it.downloadId == downloadId &&
                (it.state == SeasonQueueEntryState.Paused || it.state == SeasonQueueEntryState.Resuming)
        } ?: return false
        return busy(entries.filterNot { it.id == entry.id }, profileId, searching)
    }

    /** "Pause" for every episode matched by [inScope]: running and waiting-to-resume ones are paused by [scope]. */
    fun pause(entries: List<SeasonQueueEntry>, scope: SeasonPauseScope, inScope: (SeasonQueueEntry) -> Boolean) =
        entries.map {
            if (inScope(it) && (it.state == SeasonQueueEntryState.Downloading || it.state == SeasonQueueEntryState.Resuming)) {
                it.copy(state = SeasonQueueEntryState.Paused, pausedBy = scope)
            } else it
        }

    /** Undoes [pause] for [scope] only: those episodes wait to resume in their place. */
    fun resume(entries: List<SeasonQueueEntry>, scope: SeasonPauseScope, inScope: (SeasonQueueEntry) -> Boolean) =
        entries.map {
            if (inScope(it) && it.state == SeasonQueueEntryState.Paused && it.pausedBy == scope) {
                it.copy(state = SeasonQueueEntryState.Resuming)
            } else it
        }

    /** The episodes shown to the profile (its own only). */
    fun visible(entries: List<SeasonQueueEntry>, profileId: Int): List<SeasonQueueEntry> =
        entries.filter { it.profileId == profileId }

    /** Queues saved before build 13 have no profile: they belong to the profile active when loaded. */
    fun migrate(entries: List<SeasonQueueEntry>, activeProfileId: Int): List<SeasonQueueEntry> =
        entries.map { if (it.profileId == null) it.copy(profileId = activeProfileId) else it }
}

/** The source the user picked for the first episode; later episodes look for the same release. */
@Serializable
data class SeasonQueueReference(
    val addonId: String,
    val addonName: String,
    val bingeGroup: String? = null,
    val text: String,
)

@Serializable
data class SeasonQueueEntry(
    val id: String,
    val contentType: String,
    val parentMetaId: String,
    val parentMetaType: String,
    val title: String,
    val logo: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val videoId: String,
    val seasonNumber: Int,
    val episodeNumber: Int,
    val episodeTitle: String? = null,
    val episodeThumbnail: String? = null,
    val reference: SeasonQueueReference,
    val state: SeasonQueueEntryState = SeasonQueueEntryState.Waiting,
    val downloadId: String? = null,
    /** What paused it, when [state] is Paused (an older queue's paused episode was paused by the user). */
    val pausedBy: SeasonPauseScope = SeasonPauseScope.Episode,
    /**
     * The profile whose downloads this episode goes to (downloads are kept per profile). Null only in
     * queues saved before build 13; those are given the profile active when they are loaded.
     */
    val profileId: Int? = null,
)

/** What a "download season" request did. */
sealed interface SeasonStartResult {
    /** [count] episodes were added (the chosen one included). */
    data class Queued(val count: Int) : SeasonStartResult

    /** Every episode is already downloaded or queued, or the episode list could not be loaded. */
    data object NothingToAdd : SeasonStartResult

    /** The profile changed while the episode list loaded: nothing was added to any profile. */
    data object ProfileChanged : SeasonStartResult
}

enum class SeasonDownloadScope {
    /** The chosen episode and every later one in the season. */
    RestOfSeason,

    /** Every episode of the season. */
    WholeSeason,
}


/**
 * Downloads a season one episode at a time. Each episode's source is looked up right before its
 * turn (so debrid links are fresh), using the add-on, binge group and release details of the
 * source picked for the first episode.
 */
object SeasonDownloadQueue {
    private const val storageKey = "season_queue"
    /** Stored queue data that could not be read, kept instead of being overwritten (see SeasonQueueStorage). */
    private const val unreadableKey = "season_queue_unreadable"
    private const val holdsKey = "season_queue_holds"
    private const val searchTimeoutMs = 90_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Every profile's episodes, in queue order (stored together, device-wide). */
    private val _entries = MutableStateFlow<List<SeasonQueueEntry>>(emptyList())

    /** The active profile's episodes, for the screens. */
    private val _visible = MutableStateFlow<List<SeasonQueueEntry>>(emptyList())
    val entries: StateFlow<List<SeasonQueueEntry>> = _visible.asStateFlow()

    /** Pause all and paused seasons, every profile's. */
    private val _holds = MutableStateFlow(SeasonQueueHolds())
    /** The holds of the active profile only, for the screens. */
    private val _visibleHolds = MutableStateFlow(SeasonQueueHolds())
    val holds: StateFlow<SeasonQueueHolds> = _visibleHolds.asStateFlow()

    private val activeProfile: Int get() = ProfileRepository.activeProfileId

    private var started = false
    /** Running source searches, one per queue entry, so removing an entry stops only its own. */
    private val searchJobs = mutableMapOf<String, Job>()
    private var ordinal = 0L
    private var appVisible = true

    /**
     * True on platforms that may start a new download while the app is in the background. On
     * Android 14 and later this is false: the next episode then runs inside the download job that
     * is still active (see [continueInBackground]).
     */
    internal var startsInBackground = false

    /** Loads the saved queue and keeps it moving as downloads finish. Safe to call often. */
    fun ensureStarted() {
        if (started) return
        started = true
        val decoded = SeasonQueueStorage.decode(DownloadsStorage.loadExtra(storageKey))
        if (decoded.unreadable.isNotEmpty()) {
            // Kept, not dropped: the queue below would otherwise overwrite them on its first save.
            DownloadsStorage.saveExtra(
                unreadableKey,
                SeasonQueueStorage.keepUnreadable(DownloadsStorage.loadExtra(unreadableKey), decoded.unreadable),
            )
        }
        val loaded = decoded.entries
            // A search cut short by the app closing starts over.
            .map { if (it.state == SeasonQueueEntryState.Searching) it.copy(state = SeasonQueueEntryState.Waiting) else it }
        _holds.value = SeasonQueueStorage.decodeHolds(DownloadsStorage.loadExtra(holdsKey))
        update { SeasonQueuePolicy.migrate(loaded, activeProfile) }
        scope.launch {
            DownloadsRepository.uiState.collect { pump() }
        }
        scope.launch {
            // A profile switch shows that profile's queue and moves it on, even when both profiles'
            // download lists are equal (then the downloads above do not change). This runs after
            // ProfileRepository.selectProfile returns (Dispatchers.Main posts it), so the new profile's
            // downloads are loaded by then.
            ProfileRepository.state.map { it.activeProfile?.profileIndex }.distinctUntilChanged().collect { pump() }
        }
        scope.launch {
            AppForegroundMonitor.events().collect { visibility ->
                appVisible = visibility == AppVisibility.Foreground
                // Coming back to the app picks up episodes that waited while it was hidden.
                if (appVisible) pump()
            }
        }
    }

    /**
     * Called by a download job that just finished a queue episode, or ran one the user paused, while
     * the app may be hidden. Settles that episode, then looks up (or resumes) and hands over the next
     * one so the job can keep running it. Returns true when an episode was handed to the downloader.
     */
    internal suspend fun continueInBackground(finishedDownloadId: String?, pausedDownloadId: String? = null): Boolean {
        // Only a warm process has the add-ons, profile and downloads loaded; otherwise the queue
        // continues when the app is opened.
        if (!started || !DownloadsRepository.isLoaded) return false
        if (AddonRepository.uiState.value.addons.isEmpty()) return false
        if (pausedDownloadId != null) {
            // The pause reaches the downloads list a moment after the transfer stops; read it there
            // first, or the paused episode would still look like it is downloading.
            withTimeoutOrNull(5_000L) {
                DownloadsRepository.uiState.first { state ->
                    state.items.none { it.id == pausedDownloadId && it.status == DownloadStatus.Downloading }
                }
            }
        }
        if (finishedDownloadId != null) {
            update { entries ->
                entries.filterNot {
                    it.state == SeasonQueueEntryState.Downloading && it.downloadId == finishedDownloadId
                }
            }
        }
        while (true) {
            val current = settleWithDownloads()
            if (SeasonQueuePolicy.busy(current, activeProfile, searchJobs.keys) || isNetworkOffline()) return false
            val next = SeasonQueuePolicy.next(current, activeProfile, _holds.value) ?: return false
            if (next.state == SeasonQueueEntryState.Resuming) {
                if (resumeEntry(next)) return true else continue
            }
            if (trackSearch(next.id) { startEntry(next) }) return true
        }
    }

    /**
     * Downloads [referenceStream] for the chosen episode right away and queues the other episodes
     * of the season. See [SeasonStartResult] for what it returns.
     */
    suspend fun startSeason(
        contentType: String,
        parentMetaId: String,
        parentMetaType: String,
        title: String,
        logo: String?,
        poster: String?,
        background: String?,
        currentVideoId: String,
        seasonNumber: Int,
        episodeNumber: Int,
        currentEpisodeTitle: String?,
        currentEpisodeThumbnail: String?,
        referenceStream: StreamItem,
        downloadScope: SeasonDownloadScope,
    ): SeasonStartResult {
        ensureStarted()
        DownloadsRepository.ensureLoaded()
        // The profile the season is asked for; the episode list below may arrive after a switch.
        val requestedProfile = activeProfile
        val reference = SeasonQueueReference(
            addonId = referenceStream.addonId,
            addonName = referenceStream.addonName,
            bingeGroup = referenceStream.behaviorHints.bingeGroup?.trim()?.takeIf { it.isNotEmpty() },
            text = SeasonStreamMatcher.describe(referenceStream),
        )
        val meta = MetaDetailsRepository.peek(parentMetaType, parentMetaId)
            ?: runCatching { MetaDetailsRepository.fetch(parentMetaType, parentMetaId) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        // Switched while the episode list loaded: the loaded downloads are another profile's, so
        // nothing is queued (never into the profile now active, never checked against its downloads).
        if (activeProfile != requestedProfile) return SeasonStartResult.ProfileChanged
        val seasonEpisodes = meta?.videos.orEmpty()
            .filter { it.season == seasonNumber && it.episode != null && it.available }
            .distinctBy { it.episode }
            .sortedBy { it.episode }
        val currentEntry = baseEntry(
            contentType, parentMetaId, parentMetaType, title, logo, poster, background, reference,
            videoId = currentVideoId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = currentEpisodeTitle,
            episodeThumbnail = currentEpisodeThumbnail,
        )
        val others = seasonEpisodes
            .filter { video ->
                val episode = video.episode ?: return@filter false
                episode != episodeNumber &&
                    (downloadScope == SeasonDownloadScope.WholeSeason || episode > episodeNumber)
            }
            .map { video ->
                baseEntry(
                    contentType, parentMetaId, parentMetaType, title, logo, poster, background, reference,
                    videoId = video.id,
                    seasonNumber = seasonNumber,
                    episodeNumber = video.episode ?: 0,
                    episodeTitle = video.title.takeIf { it.isNotBlank() },
                    episodeThumbnail = video.thumbnail,
                )
            }
        val wanted = (listOf(currentEntry) + others)
            .filter { entry -> needsDownload(entry) && !isQueued(entry) }
            .sortedBy { it.episodeNumber }
        if (wanted.isEmpty()) return SeasonStartResult.NothingToAdd

        val currentWanted = wanted.firstOrNull { it.episodeNumber == episodeNumber }
        val queued = wanted.filterNot { it === currentWanted }
        update { it + queued }
        if (currentWanted != null) {
            // The chosen episode uses exactly the stream the user picked.
            update { listOf(currentWanted) + it }
            val handedOff = trackSearch(currentWanted.id) { safeHandOff(currentWanted, referenceStream) }
            if (!handedOff && _entries.value.any { it.id == currentWanted.id }) {
                // Stopped by a profile switch (its search cancelled, or the hand-off refused under
                // another profile), not by the stream: it waits in its own profile and is searched
                // again there with fresh links, like the other episodes. A real failure of the chosen
                // stream still asks the user to choose.
                val stoppedBySwitch = activeProfile != currentWanted.profileId
                setState(
                    currentWanted.id,
                    if (stoppedBySwitch) SeasonQueueEntryState.Waiting else SeasonQueueEntryState.NeedsChoice,
                )
            }
        }
        pump()
        return SeasonStartResult.Queued(wanted.size)
    }

    /**
     * Runs [block] in the queue's own scope, so a season request survives leaving the screen
     * it was made from.
     */
    fun launch(block: suspend () -> Unit): Job = scope.launch { block() }

    fun removePending(profile: Int, ids: Set<String>) {
        if (profile != activeProfile || ids.isEmpty()) return
        val pending = _entries.value.filter { it.profileId == profile && it.id in ids && it.downloadId == null }
        pending.forEach { searchJobs.remove(it.id)?.cancel() }
        update { rows -> rows - pending.toSet() }
        pump()
    }

    fun remove(entryId: String) {
        // Stop the search running for this episode only, so it is not downloaded afterwards.
        searchJobs.remove(entryId)?.cancel()
        update { entries -> entries.filterNot { it.id == entryId } }
        pump()
    }

    /**
     * Drops every episode and every hold of a deleted profile, so a new profile that later gets the
     * same index starts with an empty queue. The other profiles' episodes and holds are kept.
     */
    fun forgetProfile(profileId: Int) {
        ensureStarted()
        _entries.value.filter { it.profileId == profileId }.forEach { searchJobs.remove(it.id)?.cancel() }
        update { entries -> SeasonQueuePolicy.withoutProfile(entries, profileId) }
        updateHolds { holds -> holds.withoutProfile(profileId) }
        pump()
    }

    /** Looks again for a source for an episode that had none. */
    fun retry(entryId: String) {
        update { entries ->
            entries.map {
                if (it.id == entryId && it.state == SeasonQueueEntryState.NeedsChoice) {
                    it.copy(state = SeasonQueueEntryState.Waiting)
                } else it
            }
        }
        pump()
    }

    /**
     * Drops every episode of the active profile that has not started; running and paused downloads
     * keep their place, and other profiles' queues are left alone.
     */
    fun clear() {
        searchJobs.values.toList().forEach(Job::cancel)
        searchJobs.clear()
        update { entries ->
            entries.filter {
                it.profileId != activeProfile ||
                    it.state == SeasonQueueEntryState.Downloading || it.state == SeasonQueueEntryState.Paused ||
                    it.state == SeasonQueueEntryState.Resuming
            }
        }
        pump()
    }

    /**
     * Called before a paused download is resumed from the app or its notification. When it is a queue
     * episode and another of the profile's queue episodes is searched or downloading, it is not started
     * now: it waits in its place and continues after that one. Returns true when it was held so.
     */
    fun holdResume(downloadId: String): Boolean {
        if (!started || !DownloadsRepository.isLoaded) return false
        val settled = settleWithDownloads()
        if (!SeasonQueuePolicy.holdsResume(settled, activeProfile, downloadId, searchJobs.keys)) return false
        update { entries ->
            entries.map {
                if (it.profileId == activeProfile && it.downloadId == downloadId) it.copy(state = SeasonQueueEntryState.Resuming) else it
            }
        }
        return true
    }

    /** Pauses one season of the active profile: its running episode and every later one. */
    fun pauseSeason(parentMetaId: String, seasonNumber: Int) {
        ensureStarted()
        val key = SeasonKey(activeProfile, parentMetaId, seasonNumber)
        updateHolds { it.copy(pausedSeasons = it.pausedSeasons + key) }
        pauseEntries(SeasonPauseScope.Season) { it.seasonKey() == key }
        pump()
    }

    /** Resumes a season paused by [pauseSeason]; episodes paused one by one stay paused. */
    fun resumeSeason(parentMetaId: String, seasonNumber: Int) {
        ensureStarted()
        val key = SeasonKey(activeProfile, parentMetaId, seasonNumber)
        updateHolds { it.copy(pausedSeasons = it.pausedSeasons - key) }
        update { SeasonQueuePolicy.resume(it, SeasonPauseScope.Season) { entry -> entry.seasonKey() == key } }
        pump()
    }

    /**
     * Pauses every download of the active profile, the queue's and the others, and starts nothing new
     * until [resumeAll].
     */
    fun pauseAll() {
        ensureStarted()
        DownloadsRepository.ensureLoaded()
        val profile = activeProfile
        val queueDownloads = _entries.value.filter { it.profileId == profile }.mapNotNull { it.downloadId }.toSet()
        val others = DownloadsRepository.uiState.value.items
            .filter { it.status == DownloadStatus.Downloading && it.id !in queueDownloads }
            .map { it.id }
        updateHolds {
            it.copy(
                allPausedProfiles = it.allPausedProfiles + profile,
                pausedByAll = it.pausedByAll + (profile to (it.pausedByAll[profile].orEmpty() + others)),
            )
        }
        pauseEntries(SeasonPauseScope.All) { it.profileId == profile }
        others.forEach(DownloadsRepository::pauseDownload)
        pump()
    }

    /**
     * Undoes [pauseAll]: what it paused continues (queue episodes one at a time, in their order);
     * downloads paused one by one, and paused seasons, stay paused.
     */
    fun resumeAll() {
        ensureStarted()
        DownloadsRepository.ensureLoaded()
        val profile = activeProfile
        val others = _holds.value.pausedByAll[profile].orEmpty()
        updateHolds { it.copy(allPausedProfiles = it.allPausedProfiles - profile, pausedByAll = it.pausedByAll - profile) }
        update { SeasonQueuePolicy.resume(it, SeasonPauseScope.All) { entry -> entry.profileId == profile } }
        others.forEach { DownloadsRepository.resumeDownload(it, fromQueue = true) }
        pump()
    }

    /**
     * True while "pause all" holds the active profile: a download asked for now (a film, an episode,
     * a season's chosen episode) is added paused and starts with [resumeAll] (owner's rule, 2026-11-20).
     */
    fun holdsNewDownloads(): Boolean = started && _holds.value.allPaused(activeProfile)

    /** Records [downloadId], added paused during "pause all", as one [resumeAll] continues. */
    fun holdUntilResumeAll(downloadId: String) {
        val profile = activeProfile
        updateHolds { it.copy(pausedByAll = it.pausedByAll + (profile to (it.pausedByAll[profile].orEmpty() + downloadId))) }
    }

    /**
     * The user resumed [downloadId] on its own (the app or its notification): from now on it is theirs,
     * so if they pause it again on its own, [resumeAll] leaves it paused.
     */
    fun releaseFromPauseAll(downloadId: String) {
        val profile = activeProfile
        val held = _holds.value.pausedByAll[profile] ?: return
        if (downloadId !in held) return
        updateHolds { it.copy(pausedByAll = it.pausedByAll + (profile to (held - downloadId))) }
    }

    /** Pauses the matching episodes as [scope]: searches stop, running downloads pause. */
    private fun pauseEntries(scope: SeasonPauseScope, inScope: (SeasonQueueEntry) -> Boolean) {
        _entries.value.filter(inScope).forEach { searchJobs.remove(it.id)?.cancel() }
        val running = _entries.value.filter { inScope(it) && it.state == SeasonQueueEntryState.Downloading }
            .mapNotNull { it.downloadId }
        // Marked first, so the paused downloads below are read as this pause and not the user's.
        update { SeasonQueuePolicy.pause(it, scope, inScope) }
        running.forEach(DownloadsRepository::pauseDownload)
    }

    /**
     * Continues a paused episode the user resumed (its own download and partial file). True when it
     * is downloading again.
     */
    private fun resumeEntry(entry: SeasonQueueEntry): Boolean {
        val downloadId = entry.downloadId ?: return false
        setState(entry.id, SeasonQueueEntryState.Downloading)
        DownloadsRepository.resumeDownload(downloadId, fromQueue = true)
        return DownloadsRepository.uiState.value.items.any { it.id == downloadId && it.status == DownloadStatus.Downloading }
    }

    private fun updateHolds(transform: (SeasonQueueHolds) -> SeasonQueueHolds) {
        val updated = transform(_holds.value)
        _holds.value = updated
        refreshVisible()
        DownloadsStorage.saveExtra(holdsKey, SeasonQueueStorage.encodeHolds(updated))
    }

    /** Applies [SeasonQueuePolicy.settle] to the stored queue and returns the result. */
    private fun settleWithDownloads(): List<SeasonQueueEntry> {
        val downloads = DownloadsRepository.uiState.value.items.associateBy { it.id }
        val settled = SeasonQueuePolicy.settle(_entries.value, activeProfile, { downloads[it]?.status }, searchJobs.keys)
        if (settled != _entries.value) update { settled } else refreshVisible()
        return settled
    }

    private fun pump() {
        if (!started) return
        // After a profile switch, a search for the other profile's episode stops; it goes back to
        // waiting in that profile's queue instead of downloading into this profile.
        _entries.value.filter { it.profileId != activeProfile }.forEach { searchJobs.remove(it.id)?.cancel() }
        val settled = settleWithDownloads()
        // A paused season whose episodes have all left the queue holds nothing any more.
        val finishedSeasons = _holds.value.pausedSeasons.filter { key ->
            key.profileId == activeProfile && settled.none { it.seasonKey() == key }
        }
        if (finishedSeasons.isNotEmpty()) updateHolds { it.copy(pausedSeasons = it.pausedSeasons - finishedSeasons.toSet()) }
        // A search or a running download holds the queue; a paused episode does not.
        if (SeasonQueuePolicy.busy(settled, activeProfile, searchJobs.keys)) return
        if (isNetworkOffline()) return
        // Android cannot start a download job from the background; the running job continues instead.
        if (!appVisible && !startsInBackground) return
        val next = SeasonQueuePolicy.next(settled, activeProfile, _holds.value) ?: return
        if (next.state == SeasonQueueEntryState.Resuming) {
            resumeEntry(next)
            // Started: the queue is busy now. Not started (its download is gone): settle drops it.
            pump()
            return
        }
        // Undispatched: the search is registered (and the entry marked Searching) before this returns,
        // so a second pump in the same main-thread turn (a profile switch wakes two collectors) sees
        // the queue busy instead of starting the same episode again.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            trackSearch(next.id) { startEntry(next) }
            pump()
        }
    }

    /**
     * Finds the closest sources for [entry] and starts the first one that resolves (a debrid
     * source that is not cached, for example, falls through to the next). Leaves the entry as
     * Downloading or NeedsChoice and returns true when a download started.
     */
    private suspend fun startEntry(entry: SeasonQueueEntry): Boolean {
        val candidates = try {
            withContext(Dispatchers.Default) { findMatchingStreams(entry) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        for (candidate in candidates) {
            // The profile was switched while searching: the episode waits for its own profile.
            if (entry.profileId != activeProfile) return false
            if (safeHandOff(entry, candidate)) return true
        }
        if (entry.profileId != activeProfile) return false
        setState(entry.id, SeasonQueueEntryState.NeedsChoice)
        return false
    }

    /**
     * Runs the source search of one entry as its own job (see [remove]). Returns false when the
     * search found nothing or was cancelled because the entry was removed.
     */
    private suspend fun trackSearch(entryId: String, block: suspend () -> Boolean): Boolean = coroutineScope {
        val job = async(start = CoroutineStart.LAZY) { block() }
        searchJobs[entryId] = job
        setState(entryId, SeasonQueueEntryState.Searching)
        try {
            job.await()
        } catch (cancelled: CancellationException) {
            // Only this entry's search was cancelled; the caller keeps running.
            if (!job.isCancelled || !isActive) throw cancelled
            false
        } finally {
            if (searchJobs[entryId] === job) searchJobs.remove(entryId)
        }
    }

    private suspend fun safeHandOff(entry: SeasonQueueEntry, stream: StreamItem): Boolean =
        try {
            handOff(entry, stream)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }

    /** Resolves [stream] to a direct link when needed and starts its download; true on success. */
    private suspend fun handOff(entry: SeasonQueueEntry, stream: StreamItem): Boolean {
        val playable = when (
            val resolved = DirectDebridPlaybackResolver.resolveToPlayableStream(
                stream = stream,
                season = entry.seasonNumber,
                episode = entry.episodeNumber,
            )
        ) {
            is DirectDebridPlayableResult.Success -> resolved.stream
            else -> null
        }
        if (playable == null) return false
        // The episode may have been removed from the queue, or the profile switched, while its source
        // was being resolved: never download it into another profile.
        if (_entries.value.none { it.id == entry.id } || entry.profileId != activeProfile) return false
        val result = DownloadsRepository.enqueueFromStream(
            contentType = entry.contentType,
            videoId = entry.videoId,
            parentMetaId = entry.parentMetaId,
            parentMetaType = entry.parentMetaType,
            title = entry.title,
            logo = entry.logo,
            poster = entry.poster,
            background = entry.background,
            seasonNumber = entry.seasonNumber,
            episodeNumber = entry.episodeNumber,
            episodeTitle = entry.episodeTitle,
            episodeThumbnail = entry.episodeThumbnail,
            stream = playable,
        )
        val download = DownloadsRepository.findDownload(entry.parentMetaId, entry.seasonNumber, entry.episodeNumber)
        if (result == DownloadEnqueueResult.Held && download != null) {
            // Added paused during "pause all": the queue entry carries that pause, so resume all
            // continues it in queue order (not also as one of the downloads outside the queue).
            val profile = activeProfile
            updateHolds { holds ->
                holds.copy(pausedByAll = holds.pausedByAll + (profile to (holds.pausedByAll[profile].orEmpty() - download.id)))
            }
            update { entries ->
                entries.map {
                    if (it.id == entry.id) {
                        it.copy(state = SeasonQueueEntryState.Paused, pausedBy = SeasonPauseScope.All, downloadId = download.id)
                    } else it
                }
            }
            return true
        }
        if (
            (result == DownloadEnqueueResult.Started || result == DownloadEnqueueResult.Replaced) &&
            download != null
        ) {
            update { entries ->
                entries.map {
                    if (it.id == entry.id) {
                        it.copy(state = SeasonQueueEntryState.Downloading, downloadId = download.id)
                    } else it
                }
            }
            return true
        }
        return false
    }

    private suspend fun findMatchingStreams(entry: SeasonQueueEntry): List<StreamItem> {
        val type = entry.contentType
        val targets = AddonRepository.uiState.value.addons.enabledAddons().mapNotNull { addon ->
            val manifest = addon.manifest ?: return@mapNotNull null
            if (!manifest.supportsStream(type, entry.videoId)) return@mapNotNull null
            InstalledStreamAddonTarget(
                addonName = addon.displayTitle.ifBlank { manifest.name },
                addonId = addon.streamAddonInstanceId(manifest.id),
                manifest = manifest,
            )
        }
        // Ask the add-on that supplied the first episode; fall back to all add-ons if it is gone.
        val preferred = targets.filter { it.addonId == entry.reference.addonId }
            .ifEmpty { targets.filter { it.addonName == entry.reference.addonName } }
        val searchTargets = preferred.ifEmpty { targets }
        if (searchTargets.isEmpty()) return emptyList()

        val debridSettings = DebridSettingsRepository.snapshot()
        suspend fun matches(addons: List<InstalledStreamAddonTarget>): List<StreamItem> {
            val streams = mutableListOf<StreamItem>()
            withTimeoutOrNull(searchTimeoutMs) {
                StreamSearchSessions.search(
                    profileId = ProfileRepository.activeProfileId,
                    targets = StreamSearchTargets(
                        type = type,
                        videoId = entry.videoId,
                        season = entry.seasonNumber,
                        episode = entry.episodeNumber,
                        streamAddons = addons,
                        serverSources = emptyList(),
                        pluginProviderGroups = emptyList(),
                    ),
                    forceRefresh = false,
                ).collect { completion ->
                    if (completion is StreamLoadCompletion.Addon) {
                        DebridStreamPresentation.apply(listOf(completion.group), debridSettings)
                            .forEach { streams += it.streams }
                    }
                }
            }
            return SeasonStreamMatcher.rank(streams, entry.reference).take(3)
        }
        val fromPreferred = matches(searchTargets)
        if (fromPreferred.isNotEmpty() || preferred.isEmpty()) return fromPreferred
        // Owner's choice (2026-11-21): when that add-on has nothing for this episode, the other
        // add-ons are asked too, and rank() still accepts only the same resolution and release type
        // as the first episode; with no such source the episode asks the user, as before.
        val others = targets.filterNot { it in preferred }
        return if (others.isEmpty()) emptyList() else matches(others)
    }

    private fun needsDownload(entry: SeasonQueueEntry): Boolean {
        val existing = DownloadsRepository.findDownload(entry.parentMetaId, entry.seasonNumber, entry.episodeNumber)
            ?: return true
        // Finished, running and paused downloads are kept; only failed ones are tried again.
        return existing.status == DownloadStatus.Failed
    }

    private fun isQueued(entry: SeasonQueueEntry): Boolean =
        _entries.value.any {
            it.profileId == entry.profileId &&
                it.parentMetaId == entry.parentMetaId &&
                it.seasonNumber == entry.seasonNumber &&
                it.episodeNumber == entry.episodeNumber
        }

    private fun baseEntry(
        contentType: String,
        parentMetaId: String,
        parentMetaType: String,
        title: String,
        logo: String?,
        poster: String?,
        background: String?,
        reference: SeasonQueueReference,
        videoId: String,
        seasonNumber: Int,
        episodeNumber: Int,
        episodeTitle: String?,
        episodeThumbnail: String?,
    ): SeasonQueueEntry {
        ordinal += 1
        return SeasonQueueEntry(
            id = "${DownloadsClock.nowEpochMs().toString(36)}_${ordinal.toString(36)}",
            contentType = contentType,
            parentMetaId = parentMetaId,
            parentMetaType = parentMetaType,
            title = title,
            logo = logo,
            poster = poster,
            background = background,
            videoId = videoId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle,
            episodeThumbnail = episodeThumbnail,
            reference = reference,
            profileId = activeProfile,
        )
    }

    private fun setState(entryId: String, state: SeasonQueueEntryState) {
        update { entries -> entries.map { if (it.id == entryId) it.copy(state = state) else it } }
    }

    private fun update(transform: (List<SeasonQueueEntry>) -> List<SeasonQueueEntry>) {
        val updated = transform(_entries.value)
        _entries.value = updated
        refreshVisible()
        DownloadsStorage.saveExtra(storageKey, SeasonQueueStorage.encode(updated))
    }

    private fun refreshVisible() {
        val visible = SeasonQueuePolicy.visible(_entries.value, activeProfile)
        if (visible != _visible.value) _visible.value = visible
        val profile = activeProfile
        val holds = _holds.value.let { all ->
            SeasonQueueHolds(
                allPausedProfiles = all.allPausedProfiles.filter { it == profile }.toSet(),
                pausedSeasons = all.pausedSeasons.filter { it.profileId == profile }.toSet(),
                pausedByAll = all.pausedByAll.filterKeys { it == profile },
            )
        }
        if (holds != _visibleHolds.value) _visibleHolds.value = holds
    }
}

/**
 * Picks the stream for a later episode that is most like the one chosen for the first episode:
 * the same binge group when the add-on provides one, otherwise the same resolution and release
 * type with the closest release name.
 */
internal object SeasonStreamMatcher {
    private const val minimumScore = 0.3
    private val ignoredTokens = Regex("^(s\\d+e\\d+|s\\d+|e\\d+|ep\\d*|episode|season|\\d+(\\.\\d+)?|\\d+(\\.\\d+)?(gb|mb|gib|mib))$")
    private val flagPatterns = mapOf(
        "remux" to Regex("\\bremux\\b"),
        "hdr" to Regex("\\bhdr(10\\+?|10plus)?\\b"),
        "dv" to Regex("\\b(dv|dovi|dolby[ ._-]?vision)\\b"),
        "hevc" to Regex("\\b(hevc|x265|h\\.?265)\\b"),
        "av1" to Regex("\\bav1\\b"),
    )

    fun describe(stream: StreamItem): String =
        listOfNotNull(stream.name, stream.title, stream.description, stream.behaviorHints.filename)
            .joinToString(" ")
            .lowercase()

    /**
     * Acceptable matches, best first. Only streams with the same resolution and release type count;
     * among them, streams of the same binge group lead, then the rest by name similarity. Sources a debrid service
     * reported as not cached are left out, and cached ones are preferred.
     */
    fun rank(streams: List<StreamItem>, reference: SeasonQueueReference): List<StreamItem> {
        val downloadable = streams
            .filter(::isDownloadable)
            .filterNot { it.debridCacheStatus?.state == StreamDebridCacheState.NOT_CACHED }
        if (downloadable.isEmpty()) return emptyList()

        val referenceText = reference.text
        val referenceResolution = resolution(referenceText)
        val referenceFlags = flags(referenceText)
        val referenceTokens = tokens(referenceText)
        // Resolution and release type (HDR, Dolby Vision, HEVC...) must match, even within a binge group.
        fun sameQuality(stream: StreamItem): Boolean {
            val text = describe(stream)
            if (referenceResolution != null && resolution(text) != referenceResolution) return false
            return flags(text) == referenceFlags
        }
        val sameGroup = reference.bingeGroup?.let { group ->
            downloadable.filter { it.behaviorHints.bingeGroup?.trim() == group && sameQuality(it) }
        }.orEmpty()
        val similar = downloadable
            .filterNot { it in sameGroup }
            .filter(::sameQuality)
            .mapNotNull { stream ->
                val text = describe(stream)
                val score = similarity(referenceTokens, tokens(text)) +
                    (if (stream.addonId == reference.addonId) 0.1 else 0.0) +
                    (if (stream.debridCacheStatus?.state == StreamDebridCacheState.CACHED) 0.15 else 0.0)
                (stream to score).takeIf { score >= minimumScore }
            }
            .sortedByDescending { (_, score) -> score }
            .map { (stream, _) -> stream }
        val cachedFirst = compareBy<StreamItem> {
            if (it.debridCacheStatus?.state == StreamDebridCacheState.CACHED) 0 else 1
        }
        return sameGroup.sortedWith(cachedFirst) + similar
    }

    private fun isDownloadable(stream: StreamItem): Boolean {
        val url = stream.playableDirectUrl?.lowercase()
        if (url != null && (url.startsWith("http://") || url.startsWith("https://")) &&
            !url.contains(".m3u8") && !url.contains(".mpd")
        ) {
            return true
        }
        return DirectDebridPlaybackResolver.shouldResolveToPlayableStream(stream)
    }

    private fun resolution(text: String): Int? = when {
        Regex("\\b(2160p|4k|uhd)\\b").containsMatchIn(text) -> 2160
        Regex("\\b1440p\\b").containsMatchIn(text) -> 1440
        Regex("\\b1080p\\b").containsMatchIn(text) -> 1080
        Regex("\\b720p\\b").containsMatchIn(text) -> 720
        Regex("\\b(480p|576p|sd)\\b").containsMatchIn(text) -> 480
        else -> null
    }

    private fun flags(text: String): Set<String> =
        flagPatterns.filterValues { it.containsMatchIn(text) }.keys

    private fun tokens(text: String): Set<String> =
        text.split(Regex("[^a-z0-9+]+"))
            .filter { it.length >= 2 && !ignoredTokens.matches(it) }
            .toSet()

    private fun similarity(first: Set<String>, second: Set<String>): Double {
        if (first.isEmpty() || second.isEmpty()) return 0.0
        val shared = first.intersect(second).size.toDouble()
        return shared / first.union(second).size.toDouble()
    }
}
