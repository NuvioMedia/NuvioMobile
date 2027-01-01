package com.nuvio.app.features.usenet

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class UsenetIndexerOverridesTest {
    private val indexer = UsenetIndexer(id = "i1", name = "A", apiUrl = "https://a.test", apiPath = "/api", apiKey = "key")

    @Test
    fun categoriesAreNumbersSeparatedByCommasAndBlankKeepsTheDefaults() {
        assertEquals("2000", indexer.categories(series = false))
        assertEquals("5000", indexer.categories(series = true))
        assertEquals("5000", indexer.copy(tvCategories = " , ").categories(series = true))
        assertEquals("2000,2100", UsenetIndexer.normalizedCategories(" 2000 ,2100,, 2000"))
        assertEquals("", UsenetIndexer.normalizedCategories(" , "))
        for (good in listOf("", "2000", "2000, 2100", "100042")) assertTrue(UsenetIndexer.isValidCategories(good), good)
        for (bad in listOf("Movies", "2000;2100", "-2000", "2000.5", "1".repeat(8), (1..33).joinToString(","))) {
            assertFalse(UsenetIndexer.isValidCategories(bad), bad)
        }
        indexer.copy(movieCategories = "2000,2100", tvCategories = "5000, 5100").validate()
        assertFailsWith<IllegalArgumentException> { indexer.copy(tvCategories = "TV").validate() }
    }

    @Test
    fun anIndexersOwnUserAgentsAndTimeoutAreCheckedLikeTheGlobalOnes() {
        indexer.copy(searchUserAgent = "SearchClient/1.0", downloadUserAgent = "DownloadClient/2.0", timeoutSeconds = 60).validate()
        assertEquals("Mine/1", indexer.copy(searchUserAgent = " Mine/1 ").searchAgent("Global/1"))
        assertEquals("Global/1", indexer.copy(searchUserAgent = "  ").searchAgent("Global/1"))
        for (invalid in listOf(indexer.copy(searchUserAgent = "A\r\nX-Injected: 1"), indexer.copy(downloadUserAgent = "x".repeat(257)),
            indexer.copy(timeoutSeconds = 0), indexer.copy(timeoutSeconds = 121))) {
            assertFailsWith<IllegalArgumentException> { invalid.validate() }
        }
        assertTrue(UsenetIndexer.TIMEOUT_CHOICES.all { it in UsenetIndexer.TIMEOUT_RANGE })
    }

    @Test
    fun indexersSavedBeforeTheOverridesReadWithoutAny() {
        val json = Json { ignoreUnknownKeys = true }
        val old = json.decodeFromString<UsenetIndexer>("""{"id":"i1","name":"A","apiUrl":"https://a.test","apiKey":"key"}""")
        assertEquals("", old.searchUserAgent)
        assertEquals("", old.downloadUserAgent)
        assertEquals("2000", old.categories(series = false))
        assertNull(old.timeoutSeconds)
        val edited = old.copy(tvCategories = "5000,5100", timeoutSeconds = 45, downloadUserAgent = "OtherClient/3.0")
        assertEquals(edited, json.decodeFromString<UsenetIndexer>(json.encodeToString(UsenetIndexer.serializer(), edited)))
    }

    @Test
    fun anIndexersOwnDownloadAgentTravelsAsARequestHeader() {
        val hints = BuiltInUsenetService.usenetHints("group", 1_000L, " DownloadClient/2.0 ")
        assertEquals(mapOf(USER_AGENT to "DownloadClient/2.0"), hints.proxyHeaders?.request)
        assertNull(BuiltInUsenetService.usenetHints("group", 1_000L, "  ").proxyHeaders)
        assertNull(BuiltInUsenetService.usenetHints("group", 1_000L).proxyHeaders)
    }
}
