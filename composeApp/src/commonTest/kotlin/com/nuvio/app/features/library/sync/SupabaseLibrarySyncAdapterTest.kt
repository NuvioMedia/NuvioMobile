package com.nuvio.app.features.library.sync

import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.library.LibraryLocalState
import com.nuvio.app.features.library.LibraryStoragePayloadCodec
import com.nuvio.app.features.library.toMetaPreview
import com.nuvio.app.features.tracking.TrackingListStatus
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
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
    fun `library push sends the status with its time`() {
        val item = LibraryItem(
            id = "tt123",
            type = "series",
            name = "Show",
            savedAtEpochMs = 1L,
            status = TrackingListStatus.ON_HOLD,
            statusUpdatedAt = 42L,
        )

        val payload = json.parseToJsonElement(json.encodeToString(item.toSyncItem())).jsonObject

        assertEquals("hold", payload.getValue("status").jsonPrimitive.content)
        assertEquals(42L, payload.getValue("status_updated_at").jsonPrimitive.long)
        assertEquals(item, json.decodeFromString<LibrarySyncItem>(payload.toString()).toLibraryItem())
    }

    @Test
    fun `items without a status leave the server status alone`() {
        val item = LibraryItem(id = "tt123", type = "movie", name = "Movie", savedAtEpochMs = 1L, statusUpdatedAt = 42L)

        val payload = json.parseToJsonElement(json.encodeToString(item.toSyncItem())).jsonObject

        assertEquals(JsonNull, payload.getValue("status"))
        assertEquals(JsonNull, payload.getValue("status_updated_at"))
    }

    @Test
    fun `snapshot and delta rows read the status`() {
        val snapshot = json.decodeFromString<LibrarySyncItem>(
            """{"content_id":"tt1","content_type":"movie","status":"completed","status_updated_at":9}""",
        ).toLibraryItem()
        val delta = json.decodeFromString<LibraryDeltaSyncItem>(
            """{"event_id":1,"operation":"upsert","content_id":"tt2","content_type":"series","status":"dropped","status_updated_at":11}""",
        ).toLibraryItem()
        val unknown = json.decodeFromString<LibrarySyncItem>(
            """{"content_id":"tt3","content_type":"series","status":"rewatching","status_updated_at":12}""",
        ).toLibraryItem()
        val legacy = json.decodeFromString<LibrarySyncItem>(
            """{"content_id":"tt4","content_type":"series"}""",
        ).toLibraryItem()

        assertEquals(TrackingListStatus.COMPLETED, snapshot.status)
        assertEquals(9L, snapshot.statusUpdatedAt)
        assertEquals(TrackingListStatus.DROPPED, delta.status)
        assertEquals(11L, delta.statusUpdatedAt)
        assertNull(unknown.status)
        assertNull(legacy.status)
        assertEquals(0L, legacy.statusUpdatedAt)
    }

    private fun loadedState(items: List<LibraryItem> = emptyList()): LibraryLocalState {
        val state = LibraryLocalState()
        val token = state.beginProfileLoad(profileId = 1).snapshot.token
        state.completeProfileLoad(token = token, activeProfileId = 1, items = items)
        return state
    }
}
