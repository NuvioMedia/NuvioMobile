package com.nuvio.app.features.usenet

import co.touchlab.kermit.Logger
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.sync.UsenetSync
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class UsenetUiState(
    val profileId: Int = 0,
    val sources: UsenetSourceConfiguration = UsenetSourceConfiguration(),
    val engine: UsenetConfiguration = UsenetConfiguration(),
    val loaded: Boolean = false,
    /** The stored sources could not be read, for example after the device keystore was reset. */
    val error: Boolean = false,
)

object UsenetRepository {
    private val log = Logger.withTag("UsenetRepository")
    private val _uiState = MutableStateFlow(UsenetUiState())
    val uiState: StateFlow<UsenetUiState> = _uiState.asStateFlow()

    /** Whether this build and platform can play Usenet at all. */
    val isSupported: Boolean
        get() = AppFeaturePolicy.usenetEnabled && UsenetPlatform.isSupported

    private val lock = SynchronizedObject()
    private var stored: StoredUsenetSources? = null

    private val backendUrl: String get() = ServerConfigurationRepository.active.value.backendUrl
    private val profileUuid: String?
        get() = ProfileRepository.state.value.activeProfile
            ?.takeIf { it.profileIndex == ProfileRepository.activeProfileId && it.id.isNotBlank() }?.id

    fun ensureLoaded() = synchronized(lock) {
        if (isSupported && (_uiState.value.profileId != ProfileRepository.activeProfileId || stored?.matches(profileUuid, backendUrl) == false)) {
            load()
        }
    }

    fun onProfileChanged() = synchronized(lock) {
        if (isSupported) load()
    }

    /** After an account reset: every profile's sources and the search state are gone. */
    fun clearLocalState() = synchronized(lock) {
        stored = null
        if (isSupported) runCatching { UsenetPlatform.clearAll() }
        _uiState.value = UsenetUiState()
    }

    /** A deleted profile's sources and credentials are removed from this device. */
    fun removeProfile(profileId: Int) = synchronized(lock) {
        if (!isSupported) return@synchronized
        runCatching { UsenetPlatform.removeProfile(profileId) }
        if (_uiState.value.profileId == profileId) load()
    }

    fun onAppForegrounded() {
        if (isSupported) {
            UsenetPlatform.onAppForegrounded()
            UsenetSync.refresh()
        }
    }

    fun onAppBackgrounded() {
        if (isSupported) UsenetPlatform.onAppBackgrounded()
    }

    /** The active profile's sources, loaded if needed; empty where Usenet is unsupported. */
    fun sources(): UsenetSourceConfiguration {
        ensureLoaded()
        val state = _uiState.value
        return if (state.profileId == ProfileRepository.activeProfileId) state.sources else UsenetSourceConfiguration()
    }

    fun engineSettings(): UsenetConfiguration {
        ensureLoaded()
        return _uiState.value.engine
    }

    /**
     * Applies [change] to the active profile's sources and stores the result. Failure carries the
     * validation message, which names no credential.
     */
    fun updateSources(change: (UsenetSourceConfiguration) -> UsenetSourceConfiguration): Result<UsenetSourceConfiguration> =
        runCatching {
            synchronized(lock) {
                ensureLoaded()
                val current = checkNotNull(stored) { "Usenet sources are not loaded" }
                val updated = current.copy(sources = change(current.sources).normalized())
                save(updated)
                updated.sources
            }
        }.onSuccess { UsenetSync.onLocalChange() }

    internal fun syncSnapshot(profileId: Int): StoredUsenetSources? = synchronized(lock) {
        ensureLoaded()
        stored?.takeIf { profileId == _uiState.value.profileId && profileId == ProfileRepository.activeProfileId }
    }

    internal fun saveSync(profileId: Int, expected: StoredUsenetSources, updated: StoredUsenetSources): Boolean =
        synchronized(lock) {
            if (stored !== expected || _uiState.value.profileId != profileId || ProfileRepository.activeProfileId != profileId) {
                return@synchronized false
            }
            if (expected != updated) save(updated)
            true
        }

    private fun save(updated: StoredUsenetSources) {
        val state = _uiState.value
        check(state.loaded && state.profileId == ProfileRepository.activeProfileId)
        check(updated.matches(profileUuid, backendUrl))
        val scoped = updated.copy(profileUuid = profileUuid ?: updated.profileUuid, server = backendUrl)
        UsenetPlatform.saveSources(state.profileId, scoped)
        stored = scoped
        _uiState.value = state.copy(sources = updated.sources, error = false)
    }

    fun updateEngineSettings(change: (UsenetConfiguration) -> UsenetConfiguration) = synchronized(lock) {
        ensureLoaded()
        val updated = change(_uiState.value.engine).sanitized()
        runCatching { UsenetPlatform.saveEngineSettings(updated) }
            .onSuccess { _uiState.value = _uiState.value.copy(engine = updated) }
            .onFailure { log.w { "Could not save Usenet engine settings: ${it::class.simpleName}" } }
        Unit
    }

    private fun load() {
        val profileId = ProfileRepository.activeProfileId
        val engine = runCatching { UsenetPlatform.loadEngineSettings() }.getOrDefault(UsenetConfiguration())
        stored = null
        _uiState.value = runCatching { UsenetPlatform.loadSources(profileId) }.fold(
            onSuccess = {
                val local = if (it.matches(profileUuid, backendUrl)) it else StoredUsenetSources()
                stored = local
                UsenetUiState(profileId, local.sources, engine, loaded = true)
            },
            onFailure = {
                // Never overwrite stored credentials that could not be read.
                log.w { "Could not read Usenet sources: ${it::class.simpleName}" }
                UsenetUiState(profileId, engine = engine, error = true)
            },
        )
    }
}
