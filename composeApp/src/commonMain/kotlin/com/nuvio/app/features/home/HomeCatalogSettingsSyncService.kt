package com.nuvio.app.features.home

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.sync.HOME_CATALOG_SHARED_SYNC_PLATFORM
import com.nuvio.app.core.sync.putSyncOriginClientId
import com.nuvio.app.features.profiles.ProfileRepository
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

@Serializable
data class SyncCatalogItem(
    @SerialName("addon_id") val addonId: String,
    val type: String,
    @SerialName("catalog_id") val catalogId: String,
    val enabled: Boolean = true,
    val order: Int = 0,
    @SerialName("custom_title") val customTitle: String = "",
    @SerialName("is_collection") val isCollection: Boolean = false,
    @SerialName("collection_id") val collectionId: String = "",
    val key: String = "",
)

private const val MOBILE_HERO_SOURCES = "mobile_hero_sources"

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SyncHomeCatalogPayload(
    @SerialName("show_catalog_type") val showCatalogType: Boolean = true,
    @SerialName("hide_unreleased_content") val hideUnreleasedContent: Boolean = false,
    val items: List<SyncCatalogItem> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName(MOBILE_HERO_SOURCES)
    val heroSources: Map<String, Boolean>? = null,
)

@Serializable
private data class SupabaseHomeCatalogSettingsBlob(
    @SerialName("profile_id") val profileId: Int = 1,
    @SerialName("settings_json") val settingsJson: JsonObject = buildJsonObject { },
)

private data class PullToken(
    val userId: String,
    val profileId: Int,
)

private data class CachedSharedSettings(
    val token: PullToken,
    val settingsJson: JsonObject,
)

internal fun mergeHomeCatalogSettingsJson(
    remoteJson: JsonObject?,
    localJson: JsonObject,
): JsonObject = buildJsonObject {
    remoteJson?.forEach { (key, value) -> put(key, value) }
    localJson.forEach { (key, value) -> put(key, value) }
}

object HomeCatalogSettingsSyncService {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("HomeCatalogSettingsSyncService")
    private val syncMutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private const val HIDE_UNRELEASED_CONTENT_KEY = "hide_unreleased_content"
    private const val SHOW_CATALOG_TYPE_KEY = "show_catalog_type"

    @Volatile
    var isSyncingFromRemote: Boolean = false

    @Volatile
    private var pushJob: Job? = null

    @Volatile
    private var completedInitialPull: PullToken? = null

    @Volatile
    private var cachedSharedSettings: CachedSharedSettings? = null

    suspend fun pullFromServer(profileId: Int) {
        runCatching {
            val pullToken = currentPullToken(profileId) ?: return
            syncMutex.withLock {
                if (currentPullToken() != pullToken) return
                val localPayload = HomeCatalogSettingsRepository.exportToSyncPayload()
                val remoteBlob = fetchRemoteBlob(profileId)
                if (currentPullToken() != pullToken) return
                cachedSharedSettings = CachedSharedSettings(
                    token = pullToken,
                    settingsJson = remoteBlob?.settingsJson ?: buildJsonObject { },
                )
                val remotePayload = remoteBlob?.let { blob ->
                    decodePayloadPreservingLocalDefaults(blob.settingsJson, localPayload)
                }

                if (remoteBlob == null) {
                    log.i { "pullFromServer — no remote home catalog settings found; preserving local" }
                    markInitialPullComplete(pullToken)
                    return
                }

                if (remotePayload == null) {
                    log.w { "pullFromServer — failed to parse remote home catalog settings" }
                    // Skip markInitialPullComplete: its automatic push would overwrite settings we can't read.
                    completedInitialPull = pullToken
                    return
                }

                if (remotePayload.items.isEmpty()) {
                    log.i { "pullFromServer — remote has empty items, preserving local catalog order" }
                    applyRemotePayload(remotePayload)
                    markInitialPullComplete(pullToken)
                    return
                }

                applyRemotePayload(remotePayload)
                log.i { "pullFromServer — applied ${remotePayload.items.size} items from remote" }
                markInitialPullComplete(pullToken)
            }
        }.onFailure { e ->
            if (e is CancellationException) throw e
            isSyncingFromRemote = false
            log.e(e) { "pullFromServer — FAILED" }
        }
    }

    fun triggerPush() {
        val requestedToken = currentPullToken()
        if (requestedToken == null || !hasCompletedInitialPull(requestedToken)) {
            log.d { "triggerPush — skipped before initial home catalog pull completed" }
            return
        }
        pushJob?.cancel()
        pushJob = scope.launch {
            delay(500)
            if (isSyncingFromRemote) return@launch
            if (currentPullToken() != requestedToken) return@launch
            pushToRemote(requestedToken)
        }
    }

    internal suspend fun flushHeroSourcesBeforeSignOut() {
        val token = currentPullToken() ?: return
        if (!hasCompletedInitialPull(token)) return

        val finished = withTimeoutOrNull(2_000L) {
            pushJob?.join()
            if (currentPullToken() != token) return@withTimeoutOrNull

            val localPayload = HomeCatalogSettingsRepository.exportToSyncPayload()
            val heroSources = localPayload.heroSources ?: return@withTimeoutOrNull
            val remoteSettings = cachedSharedSettings?.takeIf { it.token == token }?.settingsJson
                ?: return@withTimeoutOrNull
            if (decodePayloadPreservingLocalDefaults(remoteSettings, localPayload) == null) {
                log.w { "flushHeroSourcesBeforeSignOut — skipped, remote settings could not be read" }
                return@withTimeoutOrNull
            }
            if (remoteSettings[MOBILE_HERO_SOURCES] != json.encodeToJsonElement(heroSources)) {
                pushToRemote(token)
            }
        }
        if (finished == null) {
            log.w { "flushHeroSourcesBeforeSignOut — timed out, latest Hero source choices may not be saved" }
        }
    }

    internal fun clearAccountState() {
        pushJob?.cancel()
        pushJob = null
        completedInitialPull = null
        cachedSharedSettings = null
        isSyncingFromRemote = false
    }

    private suspend fun pushToRemote(token: PullToken) {
        runCatching {
            syncMutex.withLock {
                if (currentPullToken() != token) return
                val heroSourceChange = HomeCatalogSettingsRepository.pendingHeroSourceChange()
                val payload = HomeCatalogSettingsRepository.exportToSyncPayload()
                val jsonElement = mergedSharedPayloadJson(token, payload)

                val params = buildJsonObject {
                    put("p_profile_id", token.profileId)
                    put("p_platform", HOME_CATALOG_SHARED_SYNC_PLATFORM)
                    put("p_settings_json", jsonElement)
                    putSyncOriginClientId()
                }
                SupabaseProvider.client.postgrest.rpc("sync_push_home_catalog_settings", params)
                if (currentPullToken() != token) return
                cachedSharedSettings = CachedSharedSettings(token = token, settingsJson = jsonElement)
                if (payload.heroSources != null) {
                    HomeCatalogSettingsRepository.markHeroSourcesSynced(heroSourceChange)
                }
                log.d { "pushToRemote — success" }
            }
        }.onFailure { e ->
            if (e is CancellationException) throw e
            log.e(e) { "pushToRemote — FAILED" }
        }
    }

    private fun currentPullToken(profileId: Int = ProfileRepository.activeProfileId): PullToken? {
        val authState = AuthRepository.state.value
        if (authState !is AuthState.Authenticated || authState.isAnonymous) return null
        return PullToken(
            userId = authState.userId,
            profileId = profileId,
        )
    }

    private fun hasCompletedInitialPull(token: PullToken): Boolean =
        completedInitialPull == token

    private fun markInitialPullComplete(token: PullToken) {
        completedInitialPull = token
        if (pushJob?.isActive != true && HomeCatalogSettingsRepository.pendingHeroSourceChange() != null) {
            triggerPush()
        }
    }

    private fun applyRemotePayload(
        payload: SyncHomeCatalogPayload,
    ) {
        isSyncingFromRemote = true
        try {
            HomeCatalogSettingsRepository.applyFromRemote(payload)
        } finally {
            isSyncingFromRemote = false
        }
    }

    private suspend fun fetchRemoteBlob(
        profileId: Int,
    ): SupabaseHomeCatalogSettingsBlob? {
        val params = buildJsonObject {
            put("p_profile_id", profileId)
            put("p_platform", HOME_CATALOG_SHARED_SYNC_PLATFORM)
        }
        val result = SupabaseProvider.client.postgrest.rpc("sync_pull_home_catalog_settings", params)
        return result.decodeList<SupabaseHomeCatalogSettingsBlob>().firstOrNull()
    }

    private fun decodePayloadPreservingLocalDefaults(
        settingsJson: JsonObject,
        localPayload: SyncHomeCatalogPayload,
    ): SyncHomeCatalogPayload? = runCatching {
        val decoded = json.decodeFromJsonElement(SyncHomeCatalogPayload.serializer(), settingsJson)
        decoded.copy(
            showCatalogType = if (settingsJson.containsKey(SHOW_CATALOG_TYPE_KEY)) {
                decoded.showCatalogType
            } else {
                localPayload.showCatalogType
            },
            hideUnreleasedContent = if (settingsJson.containsKey(HIDE_UNRELEASED_CONTENT_KEY)) {
                decoded.hideUnreleasedContent
            } else {
                localPayload.hideUnreleasedContent
            },
        )
    }.getOrNull()

    private fun mergedSharedPayloadJson(
        token: PullToken,
        payload: SyncHomeCatalogPayload,
    ): JsonObject {
        val localJson = json.encodeToJsonElement(SyncHomeCatalogPayload.serializer(), payload).jsonObject
        val remoteJson = cachedSharedSettings
            ?.takeIf { cached -> cached.token == token }
            ?.settingsJson
        return mergeHomeCatalogSettingsJson(remoteJson = remoteJson, localJson = localJson)
    }
}
