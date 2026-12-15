package com.nuvio.app.features.library

import com.nuvio.app.features.tracking.TrackingLibraryTab
import com.nuvio.app.features.tracking.TrackingLibraryTabKind
import com.nuvio.app.features.tracking.TrackingListStatus
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.supportsContentType
import com.nuvio.app.features.tracking.toggleTrackingLibraryMembership
import com.nuvio.app.features.tracking.trackingMembershipSources
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LibraryStatusTabsTest {

    @Test
    fun `watching and on hold are offered only for series`() {
        fun keysFor(type: String) = localLibraryStatusTabs()
            .filter { tab -> tab.supportsContentType(type) }
            .map(TrackingLibraryTab::key)

        val allStatuses = TrackingListStatus.entries.map(::localLibraryStatusKey)
        val everyType = listOf(TrackingListStatus.PLAN_TO_WATCH, TrackingListStatus.COMPLETED, TrackingListStatus.DROPPED)
            .map(::localLibraryStatusKey)
        assertEquals(allStatuses, keysFor("series"))
        assertEquals(allStatuses, keysFor("anime"))
        assertEquals(everyType, keysFor("movie"))
        assertEquals(everyType, keysFor("channel"))
    }

    @Test
    fun `picking a status replaces the previous one and picking it again clears it`() {
        val tabs = localLibraryStatusTabs()
        val watching = localLibraryMembership(TrackingListStatus.WATCHING)

        val completed = toggleTrackingLibraryMembership(tabs, watching, localLibraryStatusKey(TrackingListStatus.COMPLETED))
        val cleared = toggleTrackingLibraryMembership(tabs, completed, localLibraryStatusKey(TrackingListStatus.COMPLETED))

        assertEquals(TrackingListStatus.COMPLETED, selectedLocalLibraryStatus(completed))
        assertEquals(1, completed.values.count { it })
        assertNull(selectedLocalLibraryStatus(cleared))
    }

    @Test
    fun `removing a title from its status list clears it`() {
        val membership = localLibraryMembership(TrackingListStatus.ON_HOLD)

        val removed = libraryMembershipWithRemovedList(membership, localLibraryStatusKey(TrackingListStatus.ON_HOLD))
        val otherList = libraryMembershipWithRemovedList(membership, localLibraryStatusKey(TrackingListStatus.DROPPED))

        assertNull(selectedLocalLibraryStatus(removed))
        assertEquals(TrackingListStatus.ON_HOLD, selectedLocalLibraryStatus(otherList))
        assertEquals(true, isLocalLibraryStatusKey(localLibraryStatusKey(TrackingListStatus.ON_HOLD)))
        assertEquals(false, isLocalLibraryStatusKey("trakt:watchlist"))
    }

    @Test
    fun `list picker groups lists by source and keeps the library first`() {
        val tabs = libraryTabsWithLocal(
            listOf(
                TrackingLibraryTab("trakt:watchlist", "Watchlist", TrackingProviderId.TRAKT, TrackingLibraryTabKind.WATCHLIST),
                TrackingLibraryTab(
                    key = "simkl:status:completed",
                    title = "Completed",
                    providerId = TrackingProviderId.SIMKL,
                    kind = TrackingLibraryTabKind.STATUS,
                    isMembershipDestination = false,
                ),
                TrackingLibraryTab("simkl:status:plantowatch", "Plan to Watch", TrackingProviderId.SIMKL, TrackingLibraryTabKind.STATUS),
            ),
        )

        val sources = trackingMembershipSources(tabs)

        assertEquals(listOf(null, TrackingProviderId.TRAKT, TrackingProviderId.SIMKL), sources.map { it.first })
        assertEquals(5, sources.first().second.size)
        assertEquals(listOf("simkl:status:plantowatch"), sources.last().second.map(TrackingLibraryTab::key))
    }

    @Test
    fun `local library is grouped by status in status order`() {
        val sections = localLibraryStatusSections(
            listOf(
                item("done", TrackingListStatus.COMPLETED),
                item("legacy", status = null),
                item("show", TrackingListStatus.WATCHING),
                item("later", TrackingListStatus.PLAN_TO_WATCH),
            ),
        )

        assertEquals(
            listOf(
                localLibraryStatusKey(TrackingListStatus.WATCHING) to listOf("show"),
                localLibraryStatusKey(TrackingListStatus.PLAN_TO_WATCH) to listOf("legacy", "later"),
                localLibraryStatusKey(TrackingListStatus.COMPLETED) to listOf("done"),
            ),
            sections.map { section -> section.type to section.items.map(LibraryItem::id) },
        )
    }

    @Test
    fun `local grid starts on all and filters by the chosen status`() {
        val sections = localLibraryStatusSections(
            listOf(
                item("show", TrackingListStatus.WATCHING),
                item("done", TrackingListStatus.COMPLETED),
            ),
        )
        fun projectionFor(sectionKey: String?) = buildLibraryVerticalProjection(
            sections = sections,
            sourceMode = LibrarySourceMode.LOCAL,
            selectedSectionKey = sectionKey,
            selectedType = null,
            sortOption = LibrarySortOption.TITLE_ASC,
        )

        val all = projectionFor(null)
        val completed = projectionFor(localLibraryStatusKey(TrackingListStatus.COMPLETED))
        val stale = projectionFor("simkl:status:watching")

        assertEquals(
            listOf(LOCAL_LIBRARY_ALL_KEY) + sections.map(LibrarySection::type),
            all.availableSections.map(LibrarySection::type),
        )
        assertEquals(LOCAL_LIBRARY_ALL_KEY, all.selectedSectionKey)
        assertEquals(listOf("done", "show"), all.entries.map { it.item.id })
        assertEquals(listOf("done"), completed.entries.map { it.item.id })
        assertEquals(LOCAL_LIBRARY_ALL_KEY, stale.selectedSectionKey)
        assertEquals(2, stale.entries.size)
    }

    private fun item(id: String, status: TrackingListStatus?): LibraryItem =
        LibraryItem(
            id = id,
            type = "series",
            name = id,
            savedAtEpochMs = 1L,
            status = status,
        )
}
