package com.nuvio.app.features.usenet

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

@Serializable
internal data class UsenetSyncBinding(
    val userId: String,
    val profileUuid: String,
    val revision: Long? = null,
    val baseline: JsonObject? = null,
    val conflictRevision: Long? = null,
) {
    override fun toString() = "UsenetSyncBinding(revision=$revision)"
}

internal data class StoredUsenetSources(
    val sources: UsenetSourceConfiguration = UsenetSourceConfiguration(),
    val sync: UsenetSyncBinding? = null,
    val profileUuid: String? = sync?.profileUuid,
    val server: String? = null,
) {
    fun matches(uuid: String?, backendUrl: String): Boolean =
        (server == null || server == backendUrl) && (uuid == null || profileUuid == null || profileUuid == uuid)

    fun encode(): String {
        val fields = json.encodeToJsonElement(sources).jsonObject.toMutableMap()
        if (sync != null) fields[SYNC_KEY] = json.encodeToJsonElement(sync)
        if (profileUuid != null) fields[PROFILE_KEY] = JsonPrimitive(profileUuid)
        if (server != null) fields[SERVER_KEY] = JsonPrimitive(server)
        return JsonObject(fields).toString()
    }

    override fun toString() = "StoredUsenetSources(sync=$sync)"

    companion object {
        private const val SYNC_KEY = "localSync"
        private const val PROFILE_KEY = "localProfileUuid"
        private const val SERVER_KEY = "localServer"
        private val json = Json { ignoreUnknownKeys = true }

        fun decode(value: String): StoredUsenetSources {
            val fields = json.parseToJsonElement(value).jsonObject
            return StoredUsenetSources(
                sources = json.decodeFromJsonElement(fields),
                sync = fields[SYNC_KEY]?.let { json.decodeFromJsonElement<UsenetSyncBinding>(it) },
                profileUuid = fields[PROFILE_KEY]?.let { json.decodeFromJsonElement<String>(it) },
                server = fields[SERVER_KEY]?.let { json.decodeFromJsonElement<String>(it) },
            )
        }
    }
}
