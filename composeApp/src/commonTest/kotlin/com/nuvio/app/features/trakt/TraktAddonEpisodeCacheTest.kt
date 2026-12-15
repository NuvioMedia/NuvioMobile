package com.nuvio.app.features.trakt

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TraktAddonEpisodeCacheTest {
    private val store = MemoryMappingStore()
    private val requests = mutableListOf<Triple<String, Int, Int>>()
    private var nowMs = 1_800_000_000_000L
    private var unavailable = false

    @BeforeTest
    fun setUp() {
        TraktAddonEpisodeCache.clear()
        TraktAddonEpisodeCache.storage = store
        TraktAddonEpisodeCache.activeProfileId = { 1 }
        TraktAddonEpisodeCache.now = { nowMs }
        TraktAddonEpisodeCache.saveDelayMs = 0L
        TraktAddonEpisodeCache.resolver = { contentId, season, episode, _ ->
            requests += Triple(contentId, season, episode)
            when {
                unavailable -> AddonEpisodeResolution.Unavailable
                season == 1 && episode == 26 -> AddonEpisodeResolution.Mapped(
                    EpisodeMappingEntry(2, 2, title = "Kitsu title", videoId = "kitsu:45857:2"),
                )
                else -> AddonEpisodeResolution.Unchanged
            }
        }
    }

    @AfterTest
    fun tearDown() {
        TraktAddonEpisodeCache.clear()
        TraktAddonEpisodeCache.storage = object : TraktEpisodeMappingPayloadStore {
            override fun load(profileId: Int): String? = TraktSyncStorage.loadEpisodeMappings(profileId)
            override fun save(profileId: Int, payload: String) = TraktSyncStorage.saveEpisodeMappings(profileId, payload)
        }
        TraktAddonEpisodeCache.activeProfileId = { com.nuvio.app.features.profiles.ProfileRepository.activeProfileId }
        TraktAddonEpisodeCache.now = { TraktPlatformClock.nowEpochMs() }
        TraktAddonEpisodeCache.saveDelayMs = 1_000L
        TraktAddonEpisodeCache.resolver = { contentId, season, episode, title ->
            TraktEpisodeMappingService.resolveAddonEpisode(contentId, "series", season, episode, title)
        }
    }

    @Test
    fun `mappings resolved before a restart are not resolved again`() = runTest {
        TraktAddonEpisodeCache.resolve("tt12343534", 1, 26)
        TraktAddonEpisodeCache.resolve("tt12343534", 1, 24)
        awaitSaved(episodes = 2)

        TraktAddonEpisodeCache.clear()
        val mapped = TraktAddonEpisodeCache.resolve("tt12343534", 1, 26)
        val unchanged = TraktAddonEpisodeCache.resolve("tt12343534", 1, 24)

        assertEquals(listOf(Triple("tt12343534", 1, 26), Triple("tt12343534", 1, 24)), requests)
        assertEquals(
            AddonEpisodeResolution.Mapped(EpisodeMappingEntry(2, 2, title = "Kitsu title", videoId = "kitsu:45857:2")),
            mapped,
        )
        assertEquals(AddonEpisodeResolution.Unchanged, unchanged)
        assertEquals("kitsu:45857:2", TraktAddonEpisodeCache.known("tt12343534", 1, 26)?.entry?.videoId)
    }

    @Test
    fun `mappings older than thirty days are resolved again`() = runTest {
        TraktAddonEpisodeCache.resolve("tt12343534", 1, 26)
        awaitSaved(episodes = 1)

        TraktAddonEpisodeCache.clear()
        nowMs += 31L * 24L * 60L * 60L * 1_000L
        TraktAddonEpisodeCache.resolve("tt12343534", 1, 26)

        assertEquals(2, requests.size)
    }

    @Test
    fun `an unavailable addon list is not remembered`() = runTest {
        unavailable = true
        assertEquals(AddonEpisodeResolution.Unavailable, TraktAddonEpisodeCache.resolve("tt12343534", 1, 26))
        assertNull(TraktAddonEpisodeCache.known("tt12343534", 1, 26))

        unavailable = false
        TraktAddonEpisodeCache.resolve("tt12343534", 1, 26)

        assertEquals(2, requests.size)
        assertTrue(TraktAddonEpisodeCache.known("tt12343534", 1, 26)?.entry != null)
    }

    private suspend fun awaitSaved(episodes: Int) = withContext(Dispatchers.Default) {
        withTimeout(5_000) {
            store.payloads.first { payloads ->
                payloads[1]?.split("\"contentId\"")?.size?.minus(1) == episodes
            }
        }
    }

    private class MemoryMappingStore : TraktEpisodeMappingPayloadStore {
        val payloads = MutableStateFlow<Map<Int, String>>(emptyMap())

        override fun load(profileId: Int): String? = payloads.value[profileId]

        override fun save(profileId: Int, payload: String) {
            payloads.update { it + (profileId to payload) }
        }
    }
}
