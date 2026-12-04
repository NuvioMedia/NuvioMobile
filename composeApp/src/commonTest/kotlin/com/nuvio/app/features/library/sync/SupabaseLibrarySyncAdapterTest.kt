package com.nuvio.app.features.library.sync

import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.library.NativeLibraryStatus
import com.nuvio.app.features.library.LibraryLocalState
import com.nuvio.app.features.library.LibraryStoragePayloadCodec
import com.nuvio.app.features.library.toMetaPreview
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SupabaseLibrarySyncAdapterTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `library push includes the saved logo`() {
        val item = LibraryItem(
            id = "tt123",
            type = "movie",
            name = "Title",
            logo = "https://example.com/logo.png",
            savedAtEpochMs = 1L,
        )

        val payload = json.parseToJsonElement(json.encodeToString(item.toSyncItem())).jsonObject

        assertEquals(item.logo, payload.getValue("logo").jsonPrimitive.content)
        assertEquals(item, json.decodeFromString<LibrarySyncItem>(payload.toString()).toLibraryItem())
    }

    @Test
    fun `snapshot logo survives local storage and reload`() {
        val remote = json.decodeFromString<LibrarySyncItem>(
            """{"content_id":"tt123","content_type":"movie","logo":"https://example.com/logo.png"}""",
        ).toLibraryItem()
        val state = loadedState()
        val synced = assertNotNull(
            state.applyServerItems(state.snapshot(), listOf(remote), cursorEventId = 1L),
        ).snapshot
        val stored = LibraryStoragePayloadCodec.decode(LibraryStoragePayloadCodec.encode(synced))
        val reloaded = loadedState(stored.items)

        assertEquals(remote.logo, reloaded.snapshot().items.single().toMetaPreview().logo)
    }

    @Test
    fun `delta logo survives local storage and reload`() {
        val event = json.decodeFromString<LibraryDeltaSyncItem>(
            """{"event_id":2,"operation":"upsert","content_id":"tt123","content_type":"movie","logo":"https://example.com/new-logo.png"}""",
        )
        val state = loadedState()
        val synced = assertNotNull(
            state.applyDeltaEvents(
                token = state.snapshot().token,
                events = listOf(LibraryDeltaEvent(event.eventId, event.operation, event.toLibraryItem())),
            ),
        )
        val stored = LibraryStoragePayloadCodec.decode(LibraryStoragePayloadCodec.encode(synced))
        val reloaded = loadedState(stored.items)

        assertEquals(event.logo, reloaded.snapshot().items.single().toMetaPreview().logo)
        assertEquals(event.eventId, stored.deltaCursorEventId)
    }

    @Test
    fun `older snapshot and delta payloads without logos still decode`() {
        val snapshot = json.decodeFromString<LibrarySyncItem>(
            """{"content_id":"tt123","content_type":"movie"}""",
        )
        val delta = json.decodeFromString<LibraryDeltaSyncItem>(
            """{"event_id":1,"operation":"upsert","content_id":"tt123","content_type":"movie"}""",
        )

        assertNull(snapshot.toLibraryItem().logo)
        assertNull(delta.toLibraryItem().logo)
    }

    @Test
    fun `nullable server logos retain the title fallback`() {
        val item = json.decodeFromString<LibrarySyncItem>(
            """{"content_id":"tt123","content_type":"movie","name":"Title","logo":null}""",
        ).toLibraryItem().toMetaPreview()

        assertNull(item.logo)
        assertEquals("Title", item.name)
    }

    @Test
    fun `compatibility status restores a fresh login without overriding native status`() {
        val remote = LibraryItem("tt123", "movie", "Title", savedAtEpochMs = 42L)
        val entry = CompatibilityStatus(remote.toLibrarySyncKey(), 42L, NativeLibraryStatus.ON_HOLD)
        val restored = remote.withCompatibilityStatus(listOf(entry))
        val fresh = loadedState()
        assertNotNull(fresh.applyServerItems(fresh.snapshot(), listOf(restored)))
        assertEquals(NativeLibraryStatus.ON_HOLD, fresh.snapshot().items.single().nativeStatus)
        assertEquals(
            NativeLibraryStatus.DROPPED,
            remote.copy(nativeStatus = NativeLibraryStatus.DROPPED).withCompatibilityStatus(listOf(entry)).nativeStatus,
        )
        assertNull(remote.copy(savedAtEpochMs = 43L).withCompatibilityStatus(listOf(entry)).nativeStatus)
        assertNull(remote.copy(type = "series").withCompatibilityStatus(listOf(entry)).nativeStatus)
    }

    @Test
    fun `verified identity survives snapshot delta and storage reload`() {
        val item = LibraryItem("tmdb:42", "series", "Title", imdbId = "tt123", tmdbId = 42,
            mediaCategory = "anime", nativeStatus = NativeLibraryStatus.ON_HOLD, savedAtEpochMs = 10L)
        val wire = json.encodeToString(item.toSyncItem())
        val restored = json.decodeFromString<LibrarySyncItem>(wire).toLibraryItem()
        assertEquals(item, restored)
        val event = json.decodeFromString<LibraryDeltaSyncItem>(
            """{"event_id":2,"operation":"upsert",${wire.drop(1)}""",
        )
        assertEquals(item, event.toLibraryItem())
        val state = loadedState(listOf(restored))
        assertEquals(item, LibraryStoragePayloadCodec.decode(LibraryStoragePayloadCodec.encode(state.snapshot())).items.single())
    }

    @Test
    fun `status edits update every saved alias without modifying another type`() {
        val first = LibraryItem("tmdb:42", "movie", "Title", imdbId = "tt123",
            nativeStatus = NativeLibraryStatus.ON_HOLD, savedAtEpochMs = 10L)
        val second = first.copy(id = "tt123", nativeStatus = null)
        val series = second.copy(type = "series")
        val state = loadedState(listOf(first, second, series))
        val updated = assertNotNull(state.moveNativeItem(1, first, NativeLibraryStatus.DROPPED))
        assertEquals(setOf(first.toLibrarySyncKey(), second.toLibrarySyncKey()), updated.pendingUpsertKeys.toSet())
        assertEquals(listOf(NativeLibraryStatus.DROPPED, NativeLibraryStatus.DROPPED),
            updated.items.filter { it.type == "movie" }.map { it.nativeStatus })
        assertEquals(series, updated.items.single { it.type == "series" })
        assertNull(state.moveNativeItem(1, first, NativeLibraryStatus.PLAN_TO_WATCH))
    }

    @Test
    fun `backfill keeps newer status and rejects stale profile results`() {
        val legacy = LibraryItem("tmdb:42", "movie", "Film", savedAtEpochMs = 10L)
        val state = loadedState(listOf(legacy))
        val token = state.snapshot().token
        state.moveNativeItem(1, legacy, NativeLibraryStatus.ON_HOLD)
        val enriched = legacy.copy(imdbId = "tt123", tmdbId = 42)
        val upgraded = assertNotNull(state.mergeNativeIds(token, listOf(enriched)))
        assertEquals(enriched.copy(nativeStatus = NativeLibraryStatus.ON_HOLD), upgraded.items.single())
        assertEquals(listOf(legacy.toLibrarySyncKey()), upgraded.pendingUpsertKeys)
        assertNull(state.mergeNativeIds(token, listOf(enriched)))
        state.remove(legacy.id, legacy.type)
        assertNull(state.mergeNativeIds(token, listOf(enriched)))
        state.beginProfileLoad(2)
        assertNull(state.mergeNativeIds(token, listOf(enriched)))
    }

    private fun loadedState(items: List<LibraryItem> = emptyList()): LibraryLocalState {
        val state = LibraryLocalState()
        val token = state.beginProfileLoad(profileId = 1).snapshot.token
        state.completeProfileLoad(token = token, activeProfileId = 1, items = items)
        return state
    }
}
