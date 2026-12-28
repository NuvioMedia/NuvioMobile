package com.nuvio.app.features.library

import com.nuvio.app.features.library.sync.LibraryDeltaEvent
import com.nuvio.app.features.library.sync.LibrarySyncKey
import com.nuvio.app.features.tracking.TrackingListStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LibraryStatusSyncTest {

    @Test
    fun `adding an item starts as plan to watch stamped when saved`() {
        val state = loadedState()

        val saved = state.upsert(item("movie", savedAtEpochMs = 50L)).items.single()

        assertEquals(TrackingListStatus.PLAN_TO_WATCH, saved.status)
        assertEquals(50L, saved.statusUpdatedAt)
    }

    @Test
    fun `adding with a chosen status keeps it`() {
        val state = loadedState()

        val saved = state.toggle(
            item("movie", savedAtEpochMs = 50L, status = TrackingListStatus.COMPLETED),
        ).snapshot.items.single()

        assertEquals(TrackingListStatus.COMPLETED, saved.status)
        assertEquals(50L, saved.statusUpdatedAt)
    }

    @Test
    fun `saving again without a status keeps the saved one`() {
        val state = loadedState(
            listOf(item("show", status = TrackingListStatus.WATCHING, statusUpdatedAt = 10L)),
        )

        val saved = state.upsert(item("show", savedAtEpochMs = 99L)).items.single()

        assertEquals(TrackingListStatus.WATCHING, saved.status)
        assertEquals(10L, saved.statusUpdatedAt)
        assertEquals(99L, saved.savedAtEpochMs)
    }

    @Test
    fun `newer status change is stored and queued for upload`() {
        val state = loadedState(
            listOf(item("show", status = TrackingListStatus.PLAN_TO_WATCH, statusUpdatedAt = 10L)),
        )

        val result = state.setStatuses(listOf(change("show", TrackingListStatus.WATCHING, 20L)))

        assertEquals(1, result.affectedCount)
        assertEquals(TrackingListStatus.WATCHING, result.snapshot.items.single().status)
        assertEquals(20L, result.snapshot.items.single().statusUpdatedAt)
        assertEquals(listOf("show"), result.snapshot.pendingUpsertKeys.map(LibrarySyncKey::contentId))
    }

    @Test
    fun `automatic changes for a profile that is no longer loaded are dropped`() {
        val state = loadedState(listOf(item("show", status = TrackingListStatus.PLAN_TO_WATCH, statusUpdatedAt = 10L)))
        val staleToken = state.snapshot().token
        val nextToken = state.beginProfileLoad(profileId = 2).snapshot.token
        state.completeProfileLoad(
            token = nextToken,
            activeProfileId = 2,
            items = listOf(item("show", status = TrackingListStatus.PLAN_TO_WATCH, statusUpdatedAt = 10L)),
        )

        val stale = state.setStatuses(listOf(change("show", TrackingListStatus.WATCHING, 20L)), staleToken)
        val current = state.setStatuses(listOf(change("show", TrackingListStatus.WATCHING, 20L)), nextToken)

        assertEquals(0, stale.affectedCount)
        assertEquals(1, current.affectedCount)
    }

    @Test
    fun `older same or missing status changes are ignored`() {
        val state = loadedState(
            listOf(item("show", status = TrackingListStatus.WATCHING, statusUpdatedAt = 20L)),
        )
        val before = state.snapshot()

        val result = state.setStatuses(
            listOf(
                change("show", TrackingListStatus.DROPPED, 20L),
                change("show", TrackingListStatus.WATCHING, 30L),
                change("missing", TrackingListStatus.DROPPED, 40L),
            ),
        )

        assertEquals(0, result.affectedCount)
        assertEquals(before.revision, result.snapshot.revision)
        assertTrue(result.snapshot.pendingUpsertKeys.isEmpty())
    }

    @Test
    fun `remote event without a status keeps the local status`() {
        val local = item("show", status = TrackingListStatus.ON_HOLD, statusUpdatedAt = 10L)

        val merged = reconcileLibraryDelta(
            events = listOf(LibraryDeltaEvent(2L, "upsert", item("show", name = "Renamed"))),
            currentItemsByKey = mapOf(key(local) to local),
            pendingUpsertKeysByKey = emptyMap(),
            pendingDeleteKeysByKey = emptyMap(),
            currentCursorEventId = 1L,
        ).itemsByKey.getValue(key(local))

        assertEquals("Renamed", merged.name)
        assertEquals(TrackingListStatus.ON_HOLD, merged.status)
        assertEquals(10L, merged.statusUpdatedAt)
    }

    @Test
    fun `remote status is taken when nothing is pending`() {
        val local = item("show", status = TrackingListStatus.WATCHING, statusUpdatedAt = 10L)
        val remote = item("show", status = TrackingListStatus.DROPPED, statusUpdatedAt = 5L)

        val merged = reconcileLibraryDelta(
            events = listOf(LibraryDeltaEvent(2L, "upsert", remote)),
            currentItemsByKey = mapOf(key(local) to local),
            pendingUpsertKeysByKey = emptyMap(),
            pendingDeleteKeysByKey = emptyMap(),
            currentCursorEventId = 1L,
        ).itemsByKey.getValue(key(local))

        assertEquals(TrackingListStatus.DROPPED, merged.status)
        assertEquals(5L, merged.statusUpdatedAt)
    }

    @Test
    fun `pending local item takes only a newer remote status`() {
        val local = item("show", name = "Local", status = TrackingListStatus.WATCHING, statusUpdatedAt = 20L)
        val pending = mapOf(key(local) to LibrarySyncKey(local.id, local.type))

        val older = reconcileLibraryDelta(
            events = listOf(
                LibraryDeltaEvent(2L, "upsert", item("show", status = TrackingListStatus.DROPPED, statusUpdatedAt = 10L)),
            ),
            currentItemsByKey = mapOf(key(local) to local),
            pendingUpsertKeysByKey = pending,
            pendingDeleteKeysByKey = emptyMap(),
            currentCursorEventId = 1L,
        )
        val newer = reconcileLibraryDelta(
            events = listOf(
                LibraryDeltaEvent(3L, "upsert", item("show", status = TrackingListStatus.COMPLETED, statusUpdatedAt = 30L)),
            ),
            currentItemsByKey = mapOf(key(local) to local),
            pendingUpsertKeysByKey = pending,
            pendingDeleteKeysByKey = emptyMap(),
            currentCursorEventId = 2L,
        ).itemsByKey.getValue(key(local))

        assertFalse(older.changed)
        assertEquals("Local", newer.name)
        assertEquals(TrackingListStatus.COMPLETED, newer.status)
        assertEquals(30L, newer.statusUpdatedAt)
    }

    @Test
    fun `snapshot takes a newer remote status for a pending item and marks the version`() {
        val state = loadedState()
        state.upsert(item("show", savedAtEpochMs = 20L, status = TrackingListStatus.WATCHING))

        val synced = assertNotNull(
            state.applyServerItems(
                pullSnapshot = state.snapshot(),
                serverItems = listOf(item("show", status = TrackingListStatus.COMPLETED, statusUpdatedAt = 30L)),
                cursorEventId = 5L,
            ),
        ).snapshot
        val merged = synced.items.single()

        assertEquals(TrackingListStatus.COMPLETED, merged.status)
        assertEquals(30L, merged.statusUpdatedAt)
        assertEquals(20L, merged.savedAtEpochMs)
        assertEquals(LIBRARY_SNAPSHOT_VERSION, synced.snapshotVersion)
        assertFalse(synced.needsSnapshot)
    }

    @Test
    fun `snapshot from a server without statuses is pulled again later`() {
        val state = loadedState()

        val synced = assertNotNull(
            state.applyServerItems(
                pullSnapshot = state.snapshot(),
                serverItems = listOf(item("show")),
                cursorEventId = 5L,
            ),
        ).snapshot

        assertTrue(synced.deltaInitialized)
        assertTrue(synced.needsSnapshot)
    }

    @Test
    fun `stored library keeps statuses and the snapshot version`() {
        val state = loadedState()
        val synced = assertNotNull(
            state.applyServerItems(
                pullSnapshot = state.snapshot(),
                serverItems = listOf(item("show", status = TrackingListStatus.DROPPED, statusUpdatedAt = 7L)),
                cursorEventId = 3L,
            ),
        ).snapshot

        val stored = LibraryStoragePayloadCodec.decode(LibraryStoragePayloadCodec.encode(synced))
        val reloaded = loadedState(
            items = stored.items,
            deltaInitialized = stored.deltaInitialized,
            snapshotVersion = stored.snapshotVersion,
        ).snapshot()

        assertEquals(TrackingListStatus.DROPPED, reloaded.items.single().status)
        assertEquals(7L, reloaded.items.single().statusUpdatedAt)
        assertFalse(reloaded.needsSnapshot)
    }

    @Test
    fun `library saved before statuses pulls one fresh snapshot`() {
        val stored = LibraryStoragePayloadCodec.decode(
            """{"items":[],"deltaCursorEventId":12,"deltaInitialized":true}""",
        )

        val reloaded = loadedState(
            items = stored.items,
            deltaInitialized = stored.deltaInitialized,
            snapshotVersion = stored.snapshotVersion,
        ).snapshot()

        assertEquals(0, stored.snapshotVersion)
        assertTrue(reloaded.needsSnapshot)
    }

    private fun loadedState(
        items: List<LibraryItem> = emptyList(),
        deltaInitialized: Boolean = false,
        snapshotVersion: Int = 0,
    ): LibraryLocalState {
        val state = LibraryLocalState()
        val token = state.beginProfileLoad(profileId = 1).snapshot.token
        state.completeProfileLoad(
            token = token,
            activeProfileId = 1,
            items = items,
            deltaInitialized = deltaInitialized,
            snapshotVersion = snapshotVersion,
        )
        return state
    }

    private fun item(
        id: String,
        name: String = id,
        savedAtEpochMs: Long = 1L,
        status: TrackingListStatus? = null,
        statusUpdatedAt: Long = 0L,
    ): LibraryItem =
        LibraryItem(
            id = id,
            type = "series",
            name = name,
            savedAtEpochMs = savedAtEpochMs,
            status = status,
            statusUpdatedAt = statusUpdatedAt,
        )

    private fun change(id: String, status: TrackingListStatus, statusUpdatedAt: Long): LibraryStatusChange =
        LibraryStatusChange(contentId = id, contentType = "series", status = status, statusUpdatedAt = statusUpdatedAt)

    private fun key(item: LibraryItem): String = libraryItemKey(item.id, item.type)
}
