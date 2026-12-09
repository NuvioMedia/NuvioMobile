package com.nuvio.app.features.trakt

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TraktLibraryPersistenceTest {
    private class MemoryLibraryStore(var payload: String? = null) : TraktLibraryPayloadStore {
        val saves = mutableListOf<String>()

        override fun load(): String? = payload

        override fun save(payload: String) {
            saves += payload
            this.payload = payload
        }
    }

    private lateinit var store: MemoryLibraryStore

    @BeforeTest
    fun setUp() {
        store = MemoryLibraryStore()
        TraktLibraryRepository.storage = store
    }

    @AfterTest
    fun tearDown() {
        store.payload = null
        TraktLibraryRepository.onProfileChanged()
    }

    @Test
    fun `a stored library is restored with its memberships`() {
        store.payload = payload(version = 1)

        TraktLibraryRepository.onProfileChanged()

        val state = TraktLibraryRepository.uiState.value
        assertTrue(state.hasLoaded)
        assertEquals(listOf("trakt:watchlist", "trakt:list:7"), state.listTabs.map { it.key })
        assertEquals(setOf("trakt:watchlist", "trakt:list:7"), state.membershipByContent["series:tt0903747"])
        assertTrue(TraktLibraryRepository.isInAnyList("tt0903747", "series"))
    }

    @Test
    fun `a library stored without the current version is ignored`() {
        store.payload = payload(version = null)

        TraktLibraryRepository.onProfileChanged()

        assertFalse(TraktLibraryRepository.uiState.value.hasLoaded)
        assertTrue(TraktLibraryRepository.uiState.value.listTabs.isEmpty())
    }

    @Test
    fun `a broken payload is ignored`() {
        store.payload = "{not json"

        TraktLibraryRepository.onProfileChanged()

        assertFalse(TraktLibraryRepository.uiState.value.hasLoaded)
    }

    @Test
    fun `disconnecting Trakt removes the stored library`() {
        store.payload = payload(version = 1)
        TraktLibraryRepository.onProfileChanged()

        TraktLibraryRepository.clearCurrentProfile()

        assertEquals("", store.payload)
        assertTrue(TraktLibraryRepository.uiState.value.listTabs.isEmpty())
        assertFalse(TraktLibraryRepository.isInAnyList("tt0903747", "series"))
    }

    private fun payload(version: Int?): String {
        val item = """{"id":"tt0903747","type":"series","name":"Breaking Bad","savedAtEpochMs":1}"""
        val versionField = version?.let { "\"version\":$it," }.orEmpty()
        return """{$versionField"listTabs":[""" +
            """{"key":"trakt:watchlist","title":"Watchlist","type":"WATCHLIST"},""" +
            """{"key":"trakt:list:7","title":"Favourites","type":"PERSONAL","traktListId":7}],""" +
            """"entriesByList":{"trakt:watchlist":[$item],"trakt:list:7":[$item]}}"""
    }
}
