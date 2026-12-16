package com.nuvio.app.features.player

import android.app.Application
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.AddonStorage
import com.nuvio.app.features.debrid.DebridSettingsStorage
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.plugins.PluginsUiState
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamBadgeSettingsStorage
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamQualityFilter
import com.nuvio.app.features.streams.StreamsUiState
import com.nuvio.app.features.streams.buildProviderAccordionItems
import com.nuvio.app.features.streams.selectBestMatchStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.emptyFlow
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayerSourcesPanelTest {

    @BeforeTest
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        PlayerSettingsStorage.initialize(context)
        AddonStorage.initialize(context)
        StreamBadgeSettingsStorage.initialize(context)
        DebridSettingsStorage.initialize(context)
        PlayerSettingsRepository.clearLocalState()
        AddonRepository.clearLocalState()
        MetaDetailsRepository.clear()
        PlayerStreamsRepository.clearAll()
        PlayerStreamsRepository.setRoutingDependenciesForTest()
    }

    @AfterTest
    fun tearDown() {
        PlayerStreamsRepository.clearAll()
        PlayerStreamsRepository.setRoutingDependenciesForTest()
        PlayerSettingsRepository.clearLocalState()
        AddonRepository.clearLocalState()
        MetaDetailsRepository.clear()
    }

    @Test
    fun autoExpandPlayerAccordionKeysExpandsCurrentStreamProviderAndFindsIndex() {
        val current = StreamItem(
            addonName = "AnimeBlkom",
            addonId = "plugin:animeblkom",
            title = "1080p",
            url = "https://example.com/current.mp4",
        )
        val other = StreamItem(
            addonName = "RistoAnime",
            addonId = "plugin:risto",
            title = "4K 2160p",
            url = "https://example.com/other.mp4",
        )
        val groups = listOf(
            AddonStreamGroup(addonName = "RistoAnime", addonId = "plugin:risto", streams = listOf(other)),
            AddonStreamGroup(addonName = "AnimeBlkom", addonId = "plugin:animeblkom", streams = listOf(current)),
        )

        val items = buildProviderAccordionItems(
            groups = groups,
            episodeProgress = null,
            isCurrentStream = { it === current },
        )

        // Current stream's provider ranks first due to hasLastPlayed
        assertEquals("plugin:animeblkom:AnimeBlkom", items.first().key)
        assertTrue(items.first().hasLastPlayed)

        val expanded = mutableMapOf<String, Boolean>()
        autoExpandPlayerAccordionKeys(items, expanded, collapsedByUser = emptySet())
        assertEquals(true, expanded["plugin:animeblkom:AnimeBlkom"])
        assertEquals(0, findCurrentAccordionIndex(items, hasBestMatch = false))
        assertEquals(1, findCurrentAccordionIndex(items, hasBestMatch = true))
    }

    @Test
    fun qualityFilterResetsOnLoadSourcesAndClearAll() {
        PlayerStreamsRepository.setRoutingDependenciesForTest(
            pluginUiState = PluginsUiState(pluginsEnabled = true),
            enabledScrapers = { emptyList() },
            streamSearch = { _, _, _ -> emptyFlow() },
        )

        PlayerStreamsRepository.selectSourceQualityFilter(StreamQualityFilter.UHD_4K)
        assertEquals(StreamQualityFilter.UHD_4K, PlayerStreamsRepository.sourceState.value.selectedQualityFilter)

        PlayerStreamsRepository.clearAll()
        assertEquals(StreamQualityFilter.ALL, PlayerStreamsRepository.sourceState.value.selectedQualityFilter)

        PlayerStreamsRepository.selectSourceQualityFilter(StreamQualityFilter.HLS)
        assertEquals(StreamQualityFilter.HLS, PlayerStreamsRepository.sourceState.value.selectedQualityFilter)

        PlayerStreamsRepository.loadSources(
            type = "movie",
            videoId = "tt0133093",
            parentMetaId = "tt0133093",
        )
        assertEquals(StreamQualityFilter.ALL, PlayerStreamsRepository.sourceState.value.selectedQualityFilter)
    }

    @Test
    fun qualityFilterEmptyStateDetectedOnlyWhenAllStreamsExistButFilteredGroupsEmpty() {
        val stream480 = StreamItem(
            addonName = "RistoAnime",
            addonId = "plugin:risto",
            title = "480p",
            url = "https://example.com/480.mp4",
        )
        val state = StreamsUiState(
            groups = listOf(AddonStreamGroup(addonName = "RistoAnime", addonId = "plugin:risto", streams = listOf(stream480))),
            selectedQualityFilter = StreamQualityFilter.UHD_4K,
            isAnyLoading = false,
        )

        assertTrue(isPlayerQualityFilterEmptyState(state, state.filteredGroups))

        val allState = state.copy(selectedQualityFilter = StreamQualityFilter.ALL)
        assertFalse(isPlayerQualityFilterEmptyState(allState, allState.filteredGroups))
    }

    @Test
    fun selectBestMatchStreamExcludesCurrentStreamAndPicksBestAlternative() {
        val current4k = StreamItem(
            addonName = "AnimeBlkom",
            addonId = "plugin:animeblkom",
            title = "4K 2160p",
            url = "https://example.com/current-4k.mp4",
        )
        val alt1080 = StreamItem(
            addonName = "RistoAnime",
            addonId = "plugin:risto",
            title = "1080p",
            url = "https://example.com/alt-1080.mp4",
        )
        val alt720 = StreamItem(
            addonName = "Anime4Up",
            addonId = "plugin:anime4up",
            title = "720p",
            url = "https://example.com/alt-720.mp4",
        )
        val groups = listOf(
            AddonStreamGroup(addonName = "AnimeBlkom", addonId = "plugin:animeblkom", streams = listOf(current4k)),
            AddonStreamGroup(addonName = "RistoAnime", addonId = "plugin:risto", streams = listOf(alt1080)),
            AddonStreamGroup(addonName = "Anime4Up", addonId = "plugin:anime4up", streams = listOf(alt720)),
        )

        val picked = selectBestMatchStream(
            groups = groups,
            debridEnabled = false,
            episodeProgress = null,
            isCurrentStream = { it === current4k },
            excludeStream = { it === current4k },
        )

        assertEquals(alt1080, picked)
    }
}
