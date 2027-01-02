package com.nuvio.app.core.sync

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.usenet.StoredUsenetSources
import com.nuvio.app.features.usenet.UsenetRepository
import com.nuvio.app.features.usenet.UsenetSyncBinding
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class UsenetSyncState(
    val available: Boolean = false,
    val enabled: Boolean = false,
    val busy: Boolean = false,
    val failed: Boolean = false,
    val conflict: Boolean = false,
    val removed: Boolean = false,
    val removeFailed: Boolean = false,
)

internal object UsenetSync {
    private enum class Action { REFRESH, EDIT, ENABLE, DISABLE, REMOVE, LOCAL, CLOUD }
    private data class Target(val userId: String, val profileId: Int, val uuid: String, val backendUrl: String)
    @Serializable private class Revision(val revision: Long)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    private val status = MutableStateFlow(UsenetSyncState())
    val state = status.asStateFlow()
    private var observer: Job? = null
    private var editJob: Job? = null
    private var active: Target? = null
    private var retryAction = Action.REFRESH

    fun startObserving() {
        if (!UsenetRepository.isSupported || observer?.isActive == true) return
        observer = scope.launch {
            combine(AuthRepository.state, ProfileRepository.state, ServerConfigurationRepository.active) { _, _, _ -> currentTarget() }
                .distinctUntilChanged()
                .collect { refresh() }
        }
    }

    fun clearAccountState() {
        scope.coroutineContext.cancelChildren()
        observer = null
        active = null
        status.value = UsenetSyncState()
    }

    fun onLocalChange() {
        if (!state.value.enabled || state.value.conflict) return
        val target = currentTarget() ?: return
        editJob?.cancel()
        editJob = scope.launch {
            delay(500L)
            if (target == currentTarget()) request(Action.EDIT)
        }
    }

    fun refresh() = request(Action.REFRESH)
    fun enable() = request(Action.ENABLE)
    fun disable() = request(Action.DISABLE)
    fun useCloud() = request(Action.CLOUD)
    fun useLocal() = request(Action.LOCAL)
    fun removeCloud() = request(Action.REMOVE)
    fun retry() = request(retryAction)

    private fun currentTarget(): Target? {
        if (!UsenetRepository.isSupported) return null
        val auth = AuthRepository.state.value as? AuthState.Authenticated ?: return null
        val profile = ProfileRepository.state.value.activeProfile ?: return null
        if (auth.isAnonymous || profile.id.isBlank() || profile.profileIndex != ProfileRepository.activeProfileId) return null
        if (profile.userId.isNotBlank() && profile.userId != auth.userId) return null
        return Target(auth.userId, profile.profileIndex, profile.id, ServerConfigurationRepository.active.value.backendUrl)
    }

    private fun request(action: Action) {
        val requested = currentTarget()
        scope.launch {
            if (requested != currentTarget()) return@launch
            if (active != requested) {
                active = requested
                status.value = UsenetSyncState()
                retryAction = Action.REFRESH
                if (action != Action.REFRESH) return@launch
            }
            if (requested == null || action == Action.REFRESH && state.value.busy) return@launch
            mutex.withLock {
                if (requested != currentTarget()) return@withLock
                try {
                    run(requested, action)
                } catch (error: CancellationException) {
                    if (active == requested) status.value = state.value.copy(busy = false)
                    throw error
                } catch (_: Exception) {
                    if (requested == currentTarget()) {
                        retryAction = when (action) {
                            Action.ENABLE, Action.DISABLE -> action
                            else -> Action.REFRESH
                        }
                        status.value = state.value.copy(
                            busy = false,
                            failed = action != Action.REMOVE,
                            removeFailed = action == Action.REMOVE,
                        )
                    }
                }
            }
        }
    }

    private suspend fun run(target: Target, action: Action) {
        val stored = UsenetRepository.syncSnapshot(target.profileId)
        if (stored == null || stored.sync?.let { it.profileUuid != target.uuid || it.userId != target.userId } == true) {
            status.value = UsenetSyncState()
            return
        }
        val binding = when (action) {
            Action.ENABLE -> stored.sync ?: UsenetSyncBinding(target.userId, target.uuid)
            Action.DISABLE, Action.REMOVE -> null
            else -> stored.sync
        }
        if (stored.sync != binding) {
            check(UsenetRepository.saveSync(target.profileId, stored, stored.copy(sync = binding)))
        }
        val initial = UsenetSyncState(available = true, enabled = binding != null)
        if (binding == null && action != Action.REMOVE) {
            status.value = initial
            return
        }
        status.value = initial.copy(busy = true)
        val remote = pull(target)
        if (target != currentTarget()) return
        if (action == Action.REMOVE) {
            if (remote.settings != null) check(push(target, remote.revision, null) != null)
            if (target == currentTarget()) status.value = initial.copy(removed = true)
            return
        }
        val local = checkNotNull(UsenetRepository.syncSnapshot(target.profileId))
        check(local.sync == binding)
        val resolution = when {
            action == Action.CLOUD -> UsenetResolution.CLOUD
            action == Action.LOCAL -> UsenetResolution.LOCAL
            else -> null
        }
        when (val change = local.reconcile(remote, resolution)) {
            is UsenetSyncChange.Save -> save(target, local, change.updated)
            is UsenetSyncChange.Push -> {
                val revision = push(target, remote.revision, change.settings)
                if (target != currentTarget()) return
                if (revision == null) {
                    val current = pull(target)
                    if (target != currentTarget()) return
                    val latest = checkNotNull(UsenetRepository.syncSnapshot(target.profileId))
                    check(latest.sync == binding)
                    val result = latest.reconcile(current)
                    val updated = if (result is UsenetSyncChange.Save) result.updated else latest.copy(sync = null)
                    save(target, latest, updated)
                    return
                }
                val latest = checkNotNull(UsenetRepository.syncSnapshot(target.profileId))
                check(latest.sync == binding)
                val next = checkNotNull(binding).copy(revision = revision, baseline = change.settings, conflictRevision = null)
                save(target, latest, latest.copy(sync = next))
            }
        }
    }

    private fun save(target: Target, expected: StoredUsenetSources, updated: StoredUsenetSources) {
        check(UsenetRepository.saveSync(target.profileId, expected, updated))
        status.value = UsenetSyncState(
            available = true,
            enabled = updated.sync != null,
            conflict = updated.sync?.conflictRevision != null,
        )
    }

    private suspend fun pull(target: Target): RemoteUsenetSettings =
        SupabaseProvider.client.postgrest.rpc(
            "sync_pull_usenet_settings",
            buildJsonObject { put("p_profile_id", target.profileId) },
        ).decodeList<RemoteUsenetSettings>().single().also {
            check(it.profileUuid == target.uuid && it.revision >= 0)
        }

    private suspend fun push(target: Target, revision: Long, settings: JsonObject?): Long? {
        check(target == currentTarget())
        val rows = SupabaseProvider.client.postgrest.rpc(
            "sync_push_usenet_settings",
            buildJsonObject {
                put("p_profile_id", target.profileId)
                put("p_profile_uuid", target.uuid)
                put("p_expected_revision", revision)
                put("p_settings", settings ?: JsonNull)
                putSyncOriginClientId()
            },
        ).decodeList<Revision>()
        if (rows.isEmpty()) return null
        return rows.single().revision.also { check(it > revision) }
    }
}
