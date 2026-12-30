package com.nuvio.app.core.sync

import com.nuvio.app.features.usenet.StoredUsenetSources
import com.nuvio.app.features.usenet.UsenetSourceConfiguration
import com.nuvio.app.features.usenet.validate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

@Serializable
internal data class RemoteUsenetSettings(
    @SerialName("profile_uuid") val profileUuid: String,
    val revision: Long,
    @SerialName("settings_json") val settings: JsonObject?,
) {
    override fun toString() = "RemoteUsenetSettings(revision=$revision)"
}

private val payloadJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}
private val localKeys = setOf("addonsAbove", "firstUseAccepted", "localSync", "localProfileUuid", "localServer", "engine")
private val sourceId = Regex("[A-Za-z0-9_.-]{1,128}")

private fun JsonObject.importSources(local: UsenetSourceConfiguration): UsenetSourceConfiguration {
    require(get("schemaVersion") == JsonPrimitive(1))
    for (group in listOf("providers", "indexers")) {
        getValue(group).jsonArray.forEach { entry ->
            val id = entry.jsonObject.getValue("id") as JsonPrimitive
            require(id.isString && id.content.matches(sourceId))
        }
    }
    val sources = payloadJson.decodeFromJsonElement<UsenetSourceConfiguration>(JsonObject(this - localKeys))
    return sources.copy(
        enabled = sources.enabled && local.firstUseAccepted,
        firstUseAccepted = local.firstUseAccepted,
        addonsAbove = local.addonsAbove,
    ).normalized().also { it.validate() }
}

private fun preserveFields(previous: JsonElement?, value: JsonElement): JsonElement = when {
    previous is JsonObject && value is JsonObject ->
        JsonObject(previous + value.mapValues { (key, field) -> preserveFields(previous[key], field) })
    previous is JsonArray && value is JsonArray -> {
        val byId = previous.mapNotNull { item ->
            (item as? JsonObject)?.get("id")?.let { it to item }
        }.toMap()
        JsonArray(value.mapIndexed { index, item ->
            val id = (item as? JsonObject)?.get("id")
            val prior = if (id != null) byId[id] else previous.getOrNull(index)
            preserveFields(prior, item)
        })
    }
    else -> value
}

internal fun UsenetSourceConfiguration.syncPayload(previous: JsonObject?): JsonObject {
    validate()
    val fields = payloadJson.encodeToJsonElement(this).jsonObject.toMutableMap()
    fields["schemaVersion"] = JsonPrimitive(1)
    if (!firstUseAccepted) fields["enabled"] = previous?.get("enabled") ?: JsonPrimitive(false)
    val merged = preserveFields(previous, JsonObject(fields)).jsonObject
    return JsonObject(merged - localKeys)
}

internal enum class UsenetResolution { LOCAL, CLOUD }

internal sealed interface UsenetSyncChange {
    class Save(val updated: StoredUsenetSources) : UsenetSyncChange
    class Push(val settings: JsonObject) : UsenetSyncChange
}

internal fun StoredUsenetSources.reconcile(
    remote: RemoteUsenetSettings,
    resolution: UsenetResolution? = null,
): UsenetSyncChange {
    val binding = checkNotNull(sync)
    require(binding.profileUuid == remote.profileUuid)
    require(remote.revision >= (binding.conflictRevision ?: binding.revision ?: 0L))
    require(remote.revision > 0L || remote.settings == null)
    val updated = binding.copy(revision = remote.revision, baseline = remote.settings, conflictRevision = null)
    val empty = sources.copy(firstUseAccepted = false, addonsAbove = null) == UsenetSourceConfiguration()
    if (remote.settings == null) {
        return when {
            binding.conflictRevision != null || binding.revision != null && remote.revision > binding.revision ->
                UsenetSyncChange.Save(copy(sync = null))
            empty -> UsenetSyncChange.Save(copy(sync = updated))
            else -> UsenetSyncChange.Push(sources.syncPayload(null))
        }
    }
    val imported = remote.settings.importSources(sources)
    val changed = binding.baseline?.let { it.importSources(sources) != sources } ?: !empty
    val choice = resolution?.takeIf { binding.conflictRevision == remote.revision }
    return when {
        choice == UsenetResolution.CLOUD -> UsenetSyncChange.Save(copy(sources = imported, sync = updated))
        choice == UsenetResolution.LOCAL -> UsenetSyncChange.Push(sources.syncPayload(remote.settings))
        binding.conflictRevision != null || (changed && imported != sources && binding.revision != remote.revision) ->
            UsenetSyncChange.Save(copy(sync = binding.copy(conflictRevision = remote.revision)))
        changed && imported != sources -> UsenetSyncChange.Push(sources.syncPayload(remote.settings))
        else -> UsenetSyncChange.Save(copy(sources = imported, sync = updated))
    }
}
