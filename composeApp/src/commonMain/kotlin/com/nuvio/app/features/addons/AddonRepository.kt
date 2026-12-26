package com.nuvio.app.features.addons

import co.touchlab.kermit.Logger
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

private const val ADDON_PUSH_DEBOUNCE_MS = 500L

object AddonRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("AddonRepository")
    private val stateLock = SynchronizedObject()
    private val syncMutex = Mutex()
    private val _uiState = MutableStateFlow(AddonsUiState())
    val uiState: StateFlow<AddonsUiState> = _uiState.asStateFlow()

    private var initialized = false
    private var sync = AddonSync(1, null)
    private val activeRefreshJobs = AddonRefreshJobs()
    private var pushJob: Job? = null

    fun initialize() = synchronized(stateLock) {
        loadLocalAddons()
    }

    private fun loadLocalAddons() {
        val profileId = resolveEffectiveProfileId(ProfileRepository.activeProfileId)
        selectSync(profileId)
        if (initialized) return
        val storedUrls = dedupeManifestUrls(AddonStorage.loadInstalledAddonUrls(profileId))
        val enabled = AddonStorage.loadAddonEnabledStates(profileId)
            .mapKeys { (url, _) -> ensureManifestSuffix(url) }
        applyRows(storedUrls.map { AddonRow(it, enabled = enabled[it] ?: true) })
    }

    fun onProfileChanged(profileId: Int) = synchronized(stateLock) {
        selectSync(resolveEffectiveProfileId(profileId))
    }

    fun clearLocalState() = synchronized(stateLock) {
        reset(AddonSync(1, null))
    }

    private fun reset(target: AddonSync) {
        scope.coroutineContext.cancelChildren()
        pushJob = null
        activeRefreshJobs.cancelAll()
        sync = target
        initialized = false
        _uiState.value = AddonsUiState()
        _pendingTrackingConsent.value = null
    }

    private fun selectSync(profileId: Int) {
        val account = currentAddonAccount()
        if (sync.profileId != profileId || sync.account != account) {
            reset(AddonSync(profileId, account))
        }
    }

    private fun isCurrent(target: AddonSync): Boolean =
        target === sync && target.account == currentAddonAccount() &&
            target.profileId == resolveEffectiveProfileId(ProfileRepository.activeProfileId)

    suspend fun pullFromServer(profileId: Int) {
        val target = synchronized(stateLock) {
            if (profileId != ProfileRepository.activeProfileId) return
            loadLocalAddons()
            sync
        }
        syncAddons(target, pendingOnly = false)
    }

    private suspend fun syncAddons(target: AddonSync, pendingOnly: Boolean): Unit = syncMutex.withLock {
        synchronized(stateLock) {
            if (!isCurrent(target) || (pendingOnly && target.pending.isEmpty())) return
        }
        val remote = target.pull()
        currentCoroutineContext().ensureActive()
        val (rows, count) = synchronized(stateLock) {
            if (!isCurrent(target)) return
            val edits = target.pending
            val merged = remote.applyEdits(edits)
            applyRows(merged)
            persist()
            if (edits.isEmpty() || isUsingPrimaryAddonsFromSecondaryProfile()) return
            if (merged == remote) {
                target.acknowledge(edits.size)
                return
            }
            merged to edits.size
        }

        currentCoroutineContext().ensureActive()
        if (!target.push(rows)) return
        synchronized(stateLock) {
            if (isCurrent(target)) target.acknowledge(count)
        }
    }

    private fun applyRows(rows: List<AddonRow>) {
        val unique = rows.distinctBy(AddonRow::manifestUrl)
        _uiState.update { current ->
            val existing = current.addons.associateBy(ManagedAddon::manifestUrl)
            val addons = unique.map { row ->
                val manifest = existing[row.manifestUrl]?.manifest
                ManagedAddon(
                    manifestUrl = row.manifestUrl,
                    manifest = manifest,
                    userSetName = row.name?.takeIf { it.isNotBlank() },
                    enabled = row.enabled,
                    isRefreshing = row.enabled && manifest == null,
                )
            }
            AddonsUiState(addons)
        }
        initialized = true
        _uiState.value.addons.filter { it.enabled && it.manifest == null }.forEach {
            refreshAddon(it.manifestUrl)
        }
    }

    suspend fun awaitManifestsLoaded() {
        if (_uiState.value.addons.isEmpty()) return
        uiState.first { state ->
            state.addons.isEmpty() ||
                state.addons.any { it.manifest != null } ||
                state.addons.none { it.isRefreshing }
        }
    }

    private val _pendingTrackingConsent = MutableStateFlow<AddonManifest?>(null)
    val pendingTrackingConsent: StateFlow<AddonManifest?> = _pendingTrackingConsent.asStateFlow()

    fun requestTrackingConsent(manifest: AddonManifest) {
        _pendingTrackingConsent.value = manifest
    }

    fun dismissTrackingConsent() {
        _pendingTrackingConsent.value = null
    }

    suspend fun installWithTrackingConsent(manifest: AddonManifest): AddAddonResult {
        _pendingTrackingConsent.value = null
        val target = synchronized(stateLock) { sync }
        return installManifest(target, manifest)
    }

    suspend fun addAddon(rawUrl: String): AddAddonResult {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) {
            return AddAddonResult.Error(getString(Res.string.profile_primary_addons_required))
        }
        val target = synchronized(stateLock) { sync }
        val manifestUrl = try {
            normalizeManifestUrl(rawUrl)
        } catch (error: IllegalArgumentException) {
            return AddAddonResult.Error(error.message ?: getString(Res.string.addon_invalid_url))
        }

        if (_uiState.value.addons.any { it.manifestUrl == manifestUrl }) {
            return AddAddonResult.Error(getString(Res.string.addon_already_installed))
        }

        val manifest = try {
            withContext(Dispatchers.Default) {
                val payload = fetchAddonResponseText(manifestUrl)
                AddonManifestParser.parse(
                    manifestUrl = manifestUrl,
                    payload = payload,
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            return AddAddonResult.Error(error.message ?: getString(Res.string.addon_load_manifest_failed))
        }

        if (manifest.isTrackingAddon) {
            return AddAddonResult.TrackingConsentRequired(manifest)
        }
        return installManifest(target, manifest)
    }

    private suspend fun installManifest(target: AddonSync, manifest: AddonManifest): AddAddonResult {
        val url = manifest.transportUrl
        val error = synchronized(stateLock) {
            when {
                !isCurrent(target) -> Res.string.addon_load_manifest_failed
                isUsingPrimaryAddonsFromSecondaryProfile() -> Res.string.profile_primary_addons_required
                _uiState.value.addons.any { it.manifestUrl == url } -> Res.string.addon_already_installed
                else -> {
                    _uiState.update { it.copy(addons = it.addons + ManagedAddon(url, manifest)) }
                    edited(AddonEdit.Install(url, manifest.name))
                    return AddAddonResult.Success(manifest)
                }
            }
        }
        return AddAddonResult.Error(getString(error))
    }

    fun removeAddon(manifestUrl: String): Unit = synchronized(stateLock) {
        if (!canEdit() || _uiState.value.addons.none { it.manifestUrl == manifestUrl }) return
        _uiState.update { state ->
            state.copy(addons = state.addons.filterNot { it.manifestUrl == manifestUrl })
        }
        edited(AddonEdit.Remove(manifestUrl))
    }

    fun moveAddon(fromIndex: Int, toIndex: Int): Boolean = synchronized(stateLock) {
        val addons = _uiState.value.addons
        if (!canEdit() || fromIndex !in addons.indices || toIndex !in addons.indices || fromIndex == toIndex) {
            return false
        }
        val move = AddonEdit.Move(addons[fromIndex].manifestUrl, addons[toIndex].manifestUrl, fromIndex < toIndex)
        _uiState.update { state ->
            val reordered = state.addons.toMutableList()
            reordered.add(toIndex, reordered.removeAt(fromIndex))
            state.copy(addons = reordered)
        }
        edited(move)
        true
    }

    fun setAddonEnabled(manifestUrl: String, enabled: Boolean): Unit = synchronized(stateLock) {
        if (!canEdit()) return
        val existing = _uiState.value.addons.firstOrNull { it.manifestUrl == manifestUrl } ?: return
        if (existing.enabled == enabled) return
        _uiState.update { state ->
            state.copy(addons = state.addons.map {
                if (it.manifestUrl == manifestUrl) it.copy(enabled = enabled) else it
            })
        }
        edited(AddonEdit.SetEnabled(manifestUrl, enabled))
        if (enabled && existing.manifest == null && !existing.isRefreshing) refreshAddon(manifestUrl)
    }

    private fun canEdit(): Boolean = isCurrent(sync) && !isUsingPrimaryAddonsFromSecondaryProfile()

    fun refreshAll() {
        _uiState.value.addons.filter { it.enabled }.distinctBy { it.manifestUrl }.forEach { addon ->
            refreshAddon(
                manifestUrl = addon.manifestUrl,
                forceRefresh = true,
            )
        }
    }

    fun refreshAddon(
        manifestUrl: String,
        forceRefresh: Boolean = false,
    ) {
        val refreshJob = scope.launch(start = CoroutineStart.LAZY) {
            val context = currentCoroutineContext()
            val job = context.job
            markRefreshing(manifestUrl, job)
            val result = runCatching {
                val payload = fetchAddonResponseText(
                    url = manifestUrl,
                    forceRefresh = forceRefresh,
                )
                AddonManifestParser.parse(
                    manifestUrl = manifestUrl,
                    payload = payload,
                )
            }

            context.ensureActive()
            _uiState.update { current ->
                if (!activeRefreshJobs.isCurrent(manifestUrl, job)) return@update current
                current.copy(
                    addons = current.addons.map { addon ->
                        if (addon.manifestUrl != manifestUrl) {
                            addon
                        } else {
                            result.fold(
                                onSuccess = { manifest ->
                                    addon.copy(
                                        manifest = manifest,
                                        isRefreshing = false,
                                        errorMessage = null,
                                    )
                                },
                                onFailure = { error ->
                                    addon.copy(
                                        isRefreshing = false,
                                        errorMessage = error.message ?: getString(Res.string.addon_load_manifest_failed),
                                    )
                                },
                            )
                        }
                    },
                )
            }
        }
        activeRefreshJobs.start(manifestUrl, refreshJob)
    }

    private fun edited(edit: AddonEdit) {
        persist()
        if (sync.account == null) return
        sync.enqueue(edit)
        schedulePush(sync)
    }

    internal fun retryPendingEdits(profileId: Int) = synchronized(stateLock) {
        if (profileId == sync.profileId && canEdit() && sync.pending.isNotEmpty() && pushJob == null) {
            schedulePush(sync)
        }
    }

    private fun schedulePush(target: AddonSync) {
        pushJob?.cancel()
        pushJob = scope.launch {
            delay(ADDON_PUSH_DEBOUNCE_MS)
            val job = currentCoroutineContext().job
            synchronized(stateLock) {
                if (pushJob !== job) return@launch
                pushJob = null
            }
            try {
                syncAddons(target, pendingOnly = true)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                log.e(error) { "Failed to sync add-on edits for profile ${target.profileId}" }
            }
        }
    }

    private fun markRefreshing(manifestUrl: String, job: Job) {
        _uiState.update { current ->
            if (!activeRefreshJobs.isCurrent(manifestUrl, job)) return@update current
            current.copy(
                addons = current.addons.map { addon ->
                    if (addon.manifestUrl == manifestUrl) {
                        addon.copy(
                            isRefreshing = true,
                            errorMessage = null,
                        )
                    } else {
                        addon
                    }
                },
            )
        }
    }

    private fun persist() {
        val addons = _uiState.value.addons
        AddonStorage.saveInstalledAddonUrls(
            sync.profileId,
            dedupeManifestUrls(addons.map { it.manifestUrl }),
        )
        AddonStorage.saveAddonEnabledStates(
            sync.profileId,
            addons.associate { it.manifestUrl to it.enabled },
        )
    }

    private fun resolveEffectiveProfileId(profileId: Int): Int {
        val active = ProfileRepository.state.value.activeProfile
        return if (active != null && active.profileIndex != 1 && active.usesPrimaryAddons) 1 else profileId
    }

    private fun isUsingPrimaryAddonsFromSecondaryProfile(): Boolean {
        val active = ProfileRepository.state.value.activeProfile
        return active != null && active.profileIndex != 1 && active.usesPrimaryAddons
    }
}

internal class AddonRefreshJobs {
    private val active = MutableStateFlow<Map<String, Job>>(emptyMap())

    fun start(manifestUrl: String, job: Job) {
        val previous = active.getAndUpdate { jobs ->
            if (manifestUrl in jobs) jobs else jobs + (manifestUrl to job)
        }
        if (manifestUrl in previous) {
            job.cancel()
            return
        }

        job.invokeOnCompletion {
            active.update { jobs -> if (jobs[manifestUrl] === job) jobs - manifestUrl else jobs }
        }
        job.start()
    }

    fun isCurrent(manifestUrl: String, job: Job): Boolean = active.value[manifestUrl] === job

    fun cancelAll() {
        val previous = active.getAndUpdate { emptyMap() }
        previous.values.forEach(Job::cancel)
    }
}

private fun dedupeManifestUrls(urls: List<String>): List<String> =
    urls.map(::ensureManifestSuffix).distinct()

internal fun ensureManifestSuffix(url: String): String {
    val path = url.substringBefore("?").trimEnd('/')
    val query = url.substringAfter("?", "")
    val withSuffix = if (path.endsWith("/manifest.json")) path else "$path/manifest.json"
    return if (query.isEmpty()) withSuffix else "$withSuffix?$query"
}

private fun normalizeManifestUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    require(trimmed.isNotEmpty()) { runBlocking { getString(Res.string.addons_error_enter_url) } }

    val normalizedScheme = when {
        trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
        trimmed.startsWith("stremio://") -> "https://${trimmed.removePrefix("stremio://")}"
        else -> "https://$trimmed"
    }

    val withoutFragment = normalizedScheme.substringBefore("#")
    val query = withoutFragment.substringAfter("?", "")
    val path = withoutFragment.substringBefore("?").trimEnd('/')
    val manifestPath = if (path.endsWith("/manifest.json")) {
        path
    } else {
        "$path/manifest.json"
    }

    return if (query.isEmpty()) manifestPath else "$manifestPath?$query"
}
