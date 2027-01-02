package com.nuvio.app.core.sync

import com.nuvio.app.features.usenet.StoredUsenetSources
import com.nuvio.app.features.usenet.UsenetIndexer
import com.nuvio.app.features.usenet.UsenetProvider
import com.nuvio.app.features.usenet.UsenetSourceConfiguration
import com.nuvio.app.features.usenet.UsenetSyncBinding
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

class UsenetSyncTest {
    private val binding = UsenetSyncBinding("user", "profile")
    private val empty = StoredUsenetSources(sync = binding)
    private val provider = UsenetProvider("provider", "News", "news.test", username = "user", password = " key ")
    private val indexer = UsenetIndexer("a", "Index", "https://a.test/?token=value", "api-key")
    private val sources = UsenetSourceConfiguration(
        enabled = true,
        firstUseAccepted = true,
        providers = listOf(provider),
        indexers = listOf(indexer),
        addonsAbove = listOf("private"),
    )
    private val payload = sources.syncPayload(null)
    private val remote = RemoteUsenetSettings("profile", 3L, payload)

    private fun UsenetSyncChange.saved() = assertIs<UsenetSyncChange.Save>(this).updated
    private fun UsenetSyncChange.pushed() = assertIs<UsenetSyncChange.Push>(this).settings

    @Test
    fun existingSourcesRemainLocalUntilEnabled() {
        val local = StoredUsenetSources.decode("""{"firstUseAccepted":true,"maxResults":100}""")
        assertNull(local.sync)
        assertTrue(local.sources.firstUseAccepted)
        assertEquals(100, local.sources.maxResults)
        assertEquals(local, StoredUsenetSources.decode(local.encode()))
        assertFalse(local.encode().contains("localSync"))
        assertFails { local.reconcile(remote) }
    }

    @Test
    fun firstPullSeedsOnlyNonEmptySources() {
        val missing = RemoteUsenetSettings("profile", 0, null)
        val waiting = empty.reconcile(missing).saved()
        assertEquals(0L, waiting.sync?.revision)
        assertEquals(payload, waiting.copy(sources = sources).reconcile(missing).pushed())
        assertEquals(JsonPrimitive(1), payload["schemaVersion"])
        assertEquals(JsonPrimitive(50), payload["maxResults"])
        for (field in listOf("firstUseAccepted", "addonsAbove", "engine", "localSync")) assertFalse(field in payload)
        assertFalse(payload.toString().contains("private"))
    }

    @Test
    fun firstUseAndAddonPlacementStayLocal() {
        val local = empty.copy(sources = UsenetSourceConfiguration(addonsAbove = listOf("local")))
        val imported = local.reconcile(remote).saved()
        assertFalse(imported.sources.firstUseAccepted)
        assertFalse(imported.sources.enabled)
        assertEquals(listOf("local"), imported.sources.addonsAbove)
        assertEquals(provider, imported.sources.providers.single())
        assertEquals(indexer, imported.sources.indexers.single())
        assertEquals(imported, imported.reconcile(remote).saved())
        val changed = imported.copy(sources = imported.sources.copy(maxResults = 10))
        assertEquals(JsonPrimitive(true), changed.reconcile(remote).pushed()["enabled"])
        val accepted = local.copy(sources = local.sources.copy(firstUseAccepted = true))
        assertTrue(accepted.reconcile(remote).saved().sources.enabled)
        assertFalse(remote.toString().contains(indexer.apiKey))
        assertFalse(imported.toString().contains(indexer.apiKey))
    }

    @Test
    fun divergentProfilesRequireChoiceAndPreserveEditsAcrossRestart() {
        val local = StoredUsenetSources(sources.copy(maxResults = 20), binding)
        val conflict = local.reconcile(remote).saved()
        assertEquals(3L, conflict.sync?.conflictRevision)
        assertEquals(JsonPrimitive(20), conflict.reconcile(remote, UsenetResolution.LOCAL).pushed()["maxResults"])
        val restored = conflict.reconcile(remote, UsenetResolution.CLOUD).saved()
        assertEquals(sources, restored.sources)
        val edited = restored.copy(sources = sources.copy(maxResults = 70))
        val reopened = StoredUsenetSources.decode(edited.encode())
        assertEquals(edited, reopened)
        assertEquals(JsonPrimitive(70), reopened.reconcile(remote).pushed()["maxResults"])
        val newer = RemoteUsenetSettings("profile", 4, sources.copy(maxResults = 80).syncPayload(null))
        val nextConflict = reopened.reconcile(newer).saved()
        assertEquals(4L, nextConflict.sync?.conflictRevision)
        assertEquals(80, restored.reconcile(newer).saved().sources.maxResults)
        assertEquals(4L, nextConflict.reconcile(newer, UsenetResolution.CLOUD).saved().sync?.revision)
    }

    @Test
    fun initialConflictPersistsUntilResolvedAndCannotReviveDeletedSettings() {
        val local = StoredUsenetSources(sources.copy(maxResults = 20), binding)
        val conflict = StoredUsenetSources.decode(local.reconcile(remote).saved().encode())
        assertEquals(conflict, conflict.reconcile(remote).saved())
        val newer = remote.copy(revision = 4)
        assertEquals(4L, conflict.reconcile(newer, UsenetResolution.LOCAL).saved().sync?.conflictRevision)
        val deleted = conflict.reconcile(newer.copy(settings = null)).saved()
        assertNull(deleted.sync)
        assertEquals(local.sources, deleted.sources)
        assertFalse(deleted.matches("replacement", "https://server.test"))
        assertTrue(deleted.matches("profile", "https://server.test"))
        val localServer = deleted.copy(server = "https://server.test")
        val restored = StoredUsenetSources.decode(localServer.encode())
        assertFalse(restored.matches("profile", "http://server.test"))
        assertTrue(restored.matches("profile", "https://server.test"))
    }

    @Test
    fun lostAcknowledgementDoesNotCauseRepeatedUpload() {
        val reopened = StoredUsenetSources(sources, binding)
        assertEquals(3L, reopened.reconcile(remote).saved().sync?.revision)
    }

    @Test
    fun unknownFieldsSurviveEditsReorderAndDeletionById() {
        val second = indexer.copy(id = "b", name = "Other", apiUrl = "https://b.test")
        val both = sources.copy(indexers = listOf(indexer, second))
        val full = both.syncPayload(null)
        val entries = full.getValue("indexers").jsonArray.mapIndexed { i, row ->
            JsonObject(row.jsonObject + ("futureSearchMode" to JsonPrimitive(if (i == 0) "BOTH" else "AUTO")))
        }
        val ranking = JsonObject(full.getValue("ranking").jsonObject + ("future" to JsonPrimitive(9)))
        val tv = JsonObject(full + mapOf(
            "indexers" to JsonArray(entries),
            "ranking" to ranking,
            "futureNameFormat" to JsonPrimitive("format"),
        ))
        val imported = empty.reconcile(remote.copy(settings = tv)).saved()
        val moved = imported.copy(sources = imported.sources.copy(indexers = listOf(second, indexer)))
        val updated = moved.reconcile(remote.copy(settings = tv)).pushed()
        assertEquals(ranking, updated["ranking"])
        assertEquals(tv["futureNameFormat"], updated["futureNameFormat"])
        assertEquals(entries.reversed(), updated.getValue("indexers").jsonArray.toList())
        val replacement = both.copy(indexers = listOf(indexer.copy(id = "new")))
        assertFalse("futureSearchMode" in replacement.syncPayload(tv).getValue("indexers").jsonArray.single().jsonObject)
    }

    @Test
    fun tombstoneDisconnectsWithoutErasingOrReuploadingLocalChanges() {
        val enrolled = empty.reconcile(remote).saved().copy(sources = sources.copy(maxResults = 44))
        val removed = RemoteUsenetSettings("profile", 4, null)
        val disconnected = enrolled.reconcile(removed).saved()
        assertNull(disconnected.sync)
        assertEquals(enrolled.sources, disconnected.sources)
        assertEquals(4L, empty.reconcile(removed).saved().sync?.revision)
    }

    @Test
    fun mismatchedProfilesOldRevisionsAndMalformedImportsFailClosed() {
        assertFails { empty.reconcile(remote.copy(profileUuid = "other")) }
        val enrolled = empty.reconcile(remote).saved()
        assertFails { enrolled.reconcile(remote.copy(revision = 1)) }
        assertFails { empty.reconcile(remote.copy(settings = JsonObject(payload + ("schemaVersion" to JsonPrimitive(2))))) }
        assertFails { empty.reconcile(remote.copy(settings = JsonObject(payload - "indexers"))) }
        val providerWithoutId = JsonObject(payload.getValue("providers").jsonArray.single().jsonObject - "id")
        assertFails {
            empty.reconcile(remote.copy(settings = JsonObject(payload + ("providers" to JsonArray(listOf(providerWithoutId))))))
        }
        assertFails { empty.reconcile(remote.copy(settings = JsonObject(payload + ("maxResults" to JsonPrimitive(9999))))) }
    }
}
