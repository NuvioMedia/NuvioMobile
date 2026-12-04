package com.nuvio.app.features.library.sync

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.sync.putSyncOriginClientId
import com.nuvio.app.features.home.PosterShape
import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.library.NativeLibraryStatus
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.EncodeDefault
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

object SupabaseLibrarySyncAdapter : LibrarySyncAdapter {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override suspend fun pullSnapshot(
        profileId: Int,
        pageSize: Int,
    ): List<LibraryItem> {
        val compatibility = readCompatibility(profileId)
        return pullRawSnapshot(profileId, pageSize).applyCompatibilityStatuses(compatibility?.statuses.orEmpty())
    }

    // Status-only writes on older backends need not emit library delta events.
    // Refresh the membership snapshot when the compatibility blob exists.
    override suspend fun pullCompatibilitySnapshot(profileId: Int): List<LibraryItem>? {
        val compatibility = readCompatibility(profileId) ?: return null
        return pullRawSnapshot(profileId, librarySnapshotPageSize)
            .applyCompatibilityStatuses(compatibility.statuses)
    }

    private suspend fun pullRawSnapshot(profileId: Int, pageSize: Int): List<LibraryItem> =
        collectOffsetPages(pageSize) { limit, offset -> pullSnapshotPage(profileId, limit, offset) }

    private suspend fun pullSnapshotPage(profileId: Int, limit: Int, offset: Int): List<LibraryItem> {
        val params = buildJsonObject {
            put("p_profile_id", profileId)
            put("p_limit", limit)
            put("p_offset", offset)
        }
        return SupabaseProvider.client.postgrest
            .rpc("sync_pull_library", params)
            .decodeList<LibrarySyncItem>()
            .map(LibrarySyncItem::toLibraryItem)
    }

    override suspend fun getDeltaCursor(profileId: Int): Long {
        val params = buildJsonObject {
            put("p_profile_id", profileId)
        }
        return SupabaseProvider.client.postgrest
            .rpc("sync_get_library_delta_cursor", params)
            .decodeAs<Long>()
    }

    override suspend fun pullDelta(
        profileId: Int,
        sinceEventId: Long,
        limit: Int,
    ): List<LibraryDeltaEvent> {
        val params = buildJsonObject {
            put("p_profile_id", profileId)
            put("p_since_event_id", sinceEventId)
            put("p_limit", limit)
        }
        val events = SupabaseProvider.client.postgrest
            .rpc("sync_pull_library_delta", params)
            .decodeList<LibraryDeltaSyncItem>()
        val compatibility = if (events.any { it.operation == "upsert" && it.nativeStatus == null }) {
            readCompatibility(profileId)
        } else null
        val statusesByKey = compatibility?.statuses.orEmpty().associateBy { it.key }
        return events.map { event ->
            LibraryDeltaEvent(
                eventId = event.eventId,
                operation = event.operation,
                item = event.toLibraryItem().withCompatibilityStatus(statusesByKey),
            )
        }
    }

    override suspend fun pushItems(
        profileId: Int,
        items: Collection<LibraryItem>,
    ) {
        if (items.isEmpty()) return
        val account = requireSyncAccount()
        forEachMutationBatch(items, libraryMutationBatchSize) { batch ->
            check(AuthRepository.state.value == account) { "Library sync account changed" }
            val params = buildJsonObject {
                put("p_profile_id", profileId)
                put("p_items", json.encodeToJsonElement(batch.map(LibraryItem::toSyncItem)))
                putSyncOriginClientId()
            }
            SupabaseProvider.client.postgrest.rpc("sync_push_library_items", params)
        }
        check(AuthRepository.state.value == account) { "Library sync account changed" }
        val explicit = items.filter { it.nativeStatus != null }
        if (explicit.isEmpty()) return
        val remaining = explicit.mapTo(mutableSetOf(), LibraryItem::toLibrarySyncKey)
        val raw = collectOffsetPages(
            pageSize = librarySnapshotPageSize,
            stopAfterPage = { page: List<LibraryItem> ->
                page.forEach { remaining.remove(it.toLibrarySyncKey()) }
                remaining.isEmpty()
            },
        ) { limit, offset ->
            check(AuthRepository.state.value == account) { "Library sync account changed" }
            pullSnapshotPage(profileId, limit, offset)
        }.associateBy(LibraryItem::toLibrarySyncKey)
        check(AuthRepository.state.value == account) { "Library sync account changed" }
        val missing = explicit.mapNotNull { item ->
            val remote = checkNotNull(raw[item.toLibrarySyncKey()]) { "Library membership not confirmed" }
            if (remote.nativeStatus == item.nativeStatus) return@mapNotNull null
            check(remote.nativeStatus == null) { "Remote library status conflicts with requested status" }
            check(remote.savedAtEpochMs == item.savedAtEpochMs) { "Remote library membership changed" }
            CompatibilityStatus(item.toLibrarySyncKey(), item.savedAtEpochMs, checkNotNull(item.nativeStatus))
        }
        if (missing.isNotEmpty()) updateCompatibility(account, profileId, missing, emptySet())
    }

    override suspend fun deleteItems(
        profileId: Int,
        keys: Collection<LibrarySyncKey>,
    ) {
        if (keys.isEmpty()) return
        val account = requireSyncAccount()
        forEachMutationBatch(keys, libraryMutationBatchSize) { batch ->
            check(AuthRepository.state.value == account) { "Library sync account changed" }
            val params = buildJsonObject {
                put("p_profile_id", profileId)
                put("p_keys", json.encodeToJsonElement(batch))
                putSyncOriginClientId()
            }
            SupabaseProvider.client.postgrest.rpc("sync_delete_library_items", params)
        }
        updateCompatibility(account, profileId, emptyList(), keys.toSet())
    }

    private suspend fun readCompatibility(profileId: Int): CompatibilitySnapshot? {
        val params = buildJsonObject {
            put("p_profile_id", profileId)
            put("p_platform", LIBRARY_STATUS_PLATFORM)
        }
        val row = SupabaseProvider.client.postgrest.rpc("sync_pull_profile_settings_blob", params)
            .decodeList<CompatibilityRow>().firstOrNull() ?: return null
        val payload = json.decodeFromJsonElement<CompatibilityPayload>(row.settingsJson)
        check(payload.version == 1) { "Unsupported library status compatibility payload" }
        return CompatibilitySnapshot(row.updatedAt, payload.statuses)
    }

    private fun requireSyncAccount(): AuthState.Authenticated =
        (AuthRepository.state.value as? AuthState.Authenticated)
            ?.takeUnless { it.isAnonymous }
            ?: error("Library status sync requires authentication")

    private suspend fun updateCompatibility(
        account: AuthState.Authenticated,
        profileId: Int,
        updates: List<CompatibilityStatus>,
        deletes: Set<LibrarySyncKey>,
    ) {
        check(AuthRepository.state.value == account) { "Library sync account changed" }
        val previous = readCompatibility(profileId)
        check(AuthRepository.state.value == account) { "Library sync account changed" }
        if (previous == null && updates.isEmpty()) return
        val next = previous?.statuses.orEmpty().associateBy { it.key }.toMutableMap()
        deletes.forEach { next.remove(it) }
        updates.forEach { next[it.key] = it }
        val statuses = next.values.sortedWith(compareBy({ it.key.contentType }, { it.key.contentId }))
        if (statuses.toSet() == previous?.statuses.orEmpty().toSet()) return
        check(AuthRepository.state.value == account) { "Library sync account changed" }
        val params = buildJsonObject {
            put("p_profile_id", profileId)
            put("p_platform", LIBRARY_STATUS_PLATFORM)
            put("p_settings_json", json.encodeToJsonElement(CompatibilityPayload(statuses = statuses)))
            put("p_expected_updated_at", previous?.updatedAt?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: JsonNull)
        }
        // Do not replace a newer blob using an unguarded write. A conflict leaves
        // the existing mutation queue pending for the next sync.
        SupabaseProvider.client.postgrest.rpc("sync_push_profile_settings_blob_guarded", params)
        check(AuthRepository.state.value == account) { "Library sync account changed" }
        val confirmed = checkNotNull(readCompatibility(profileId)).statuses.associateBy { it.key }
        check(updates.all { confirmed[it.key] == it } && deletes.none { it in confirmed }) {
            "Compatibility library status write not confirmed"
        }
    }
}

private const val LIBRARY_STATUS_PLATFORM = "zuvio_library_status_v1"

@Serializable
internal data class CompatibilityStatus(
    val key: LibrarySyncKey,
    val addedAt: Long,
    val status: NativeLibraryStatus,
)

@Serializable
private data class CompatibilityPayload(
    val version: Int = 1,
    val statuses: List<CompatibilityStatus> = emptyList(),
)

@Serializable
private data class CompatibilityRow(
    @SerialName("settings_json") val settingsJson: JsonObject,
    @SerialName("updated_at") val updatedAt: String,
)

private data class CompatibilitySnapshot(val updatedAt: String, val statuses: List<CompatibilityStatus>)

private fun List<LibraryItem>.applyCompatibilityStatuses(statuses: List<CompatibilityStatus>): List<LibraryItem> {
    if (statuses.isEmpty()) return this
    val byKey = statuses.associateBy { it.key }
    return map { it.withCompatibilityStatus(byKey) }
}

internal fun LibraryItem.withCompatibilityStatus(statuses: List<CompatibilityStatus>): LibraryItem =
    withCompatibilityStatus(statuses.associateBy { it.key })

private fun LibraryItem.withCompatibilityStatus(statuses: Map<LibrarySyncKey, CompatibilityStatus>): LibraryItem {
    if (nativeStatus != null) return this
    val match = statuses[toLibrarySyncKey()]?.takeIf { it.addedAt == savedAtEpochMs }
    return if (match != null) copy(nativeStatus = match.status) else this
}

@Serializable
internal data class LibrarySyncItem(
    @SerialName("content_id") override val contentId: String,
    @SerialName("content_type") override val contentType: String,
    override val name: String = "",
    override val poster: String? = null,
    @SerialName("poster_shape") override val posterShape: String = "POSTER",
    override val background: String? = null,
    override val logo: String? = null,
    override val description: String? = null,
    @SerialName("release_info") override val releaseInfo: String? = null,
    @SerialName("imdb_rating") override val imdbRating: Float? = null,
    override val genres: List<String> = emptyList(),
    @SerialName("addon_base_url") override val addonBaseUrl: String? = null,
    @SerialName("added_at") override val addedAt: Long = 0,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("native_status") override val nativeStatus: String? = null,
    @SerialName("imdb_id") override val imdbId: String? = null,
    @SerialName("tmdb_id") override val tmdbId: Int? = null,
    @SerialName("media_category") override val mediaCategory: String? = null,
) : LibrarySyncFields

@Serializable
internal data class LibraryDeltaSyncItem(
    @SerialName("event_id") val eventId: Long,
    val operation: String,
    @SerialName("content_id") override val contentId: String,
    @SerialName("content_type") override val contentType: String,
    override val name: String = "",
    override val poster: String? = null,
    @SerialName("poster_shape") override val posterShape: String = "POSTER",
    override val background: String? = null,
    override val logo: String? = null,
    override val description: String? = null,
    @SerialName("release_info") override val releaseInfo: String? = null,
    @SerialName("imdb_rating") override val imdbRating: Float? = null,
    override val genres: List<String> = emptyList(),
    @SerialName("addon_base_url") override val addonBaseUrl: String? = null,
    @SerialName("added_at") override val addedAt: Long = 0,
    @SerialName("native_status") override val nativeStatus: String? = null,
    @SerialName("imdb_id") override val imdbId: String? = null,
    @SerialName("tmdb_id") override val tmdbId: Int? = null,
    @SerialName("media_category") override val mediaCategory: String? = null,
) : LibrarySyncFields

internal interface LibrarySyncFields {
    val contentId: String
    val contentType: String
    val name: String
    val poster: String?
    val posterShape: String
    val background: String?
    val logo: String?
    val description: String?
    val releaseInfo: String?
    val imdbRating: Float?
    val genres: List<String>
    val addonBaseUrl: String?
    val addedAt: Long
    val nativeStatus: String?
    val imdbId: String?
    val tmdbId: Int?
    val mediaCategory: String?
}

internal fun LibrarySyncFields.toLibraryItem(): LibraryItem =
    LibraryItem(
        id = contentId,
        type = contentType,
        name = name,
        poster = poster,
        banner = background,
        logo = logo,
        description = description,
        releaseInfo = releaseInfo,
        imdbRating = imdbRating?.toString(),
        genres = genres,
        posterShape = posterShape.toPosterShape(),
        addonBaseUrl = addonBaseUrl,
        imdbId = imdbId,
        tmdbId = tmdbId,
        mediaCategory = mediaCategory,
        savedAtEpochMs = addedAt,
        nativeStatus = NativeLibraryStatus.fromWireValue(nativeStatus),
    )

internal fun LibraryItem.toSyncItem(): LibrarySyncItem =
    LibrarySyncItem(
        contentId = id,
        contentType = type,
        name = name,
        poster = poster,
        posterShape = posterShape.toSyncName(),
        background = banner,
        logo = logo,
        description = description,
        releaseInfo = releaseInfo,
        imdbRating = imdbRating?.toFloatOrNull(),
        genres = genres,
        addonBaseUrl = addonBaseUrl,
        imdbId = imdbId,
        tmdbId = tmdbId,
        mediaCategory = mediaCategory,
        addedAt = savedAtEpochMs,
        nativeStatus = nativeStatus?.name?.lowercase(),
    )

private fun String.toPosterShape(): PosterShape =
    when (trim().uppercase()) {
        "LANDSCAPE" -> PosterShape.Landscape
        "SQUARE" -> PosterShape.Square
        else -> PosterShape.Poster
    }

private fun PosterShape.toSyncName(): String =
    when (this) {
        PosterShape.Poster -> "POSTER"
        PosterShape.Square -> "SQUARE"
        PosterShape.Landscape -> "LANDSCAPE"
    }
