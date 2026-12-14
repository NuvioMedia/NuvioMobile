package com.nuvio.app.features.streams

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.AddonStorage
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DebridSettingsStorage
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.PlayerSettingsStorage
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-port")
class StreamsRoutingWindowTest {
    @get:Rule
    val compose = createComposeRule()

    @BeforeTest
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        PlayerSettingsStorage.initialize(context)
        AddonStorage.initialize(context)
        BingeGroupCacheStorage.initialize(context)
        StreamBadgeSettingsStorage.initialize(context)
        DebridSettingsStorage.initialize(context)
        PlayerSettingsRepository.clearLocalState()
        AddonRepository.clearLocalState()
        MetaDetailsRepository.clear()
        StreamsRepository.clear()
    }

    @AfterTest
    fun tearDown() {
        StreamsRepository.clear()
        PlayerSettingsRepository.clearLocalState()
        AddonRepository.clearLocalState()
        MetaDetailsRepository.clear()
    }

    @Test
    fun streamsUiStateDefaultsToNotLoadingAndRoutingWindowSetsLoading() {
        assertFalse(StreamsUiState().isAnyLoading)

        StreamsRepository.load(
            type = "series",
            videoId = "tt26743760",
            parentMetaId = "tt26743760",
            season = 1,
            episode = 1,
        )

        val immediate = StreamsRepository.uiState.value
        assertEquals(StreamsRepository.requestToken("series", "tt26743760", 1, 1, false), immediate.requestToken)
        assertTrue(immediate.isAnyLoading)
    }

    @Test
    fun streamListShowsLoadingDuringRoutingWindowWithEmptyGroups() {
        compose.setContent {
            NuvioTheme {
                StreamList(
                    uiState = StreamsUiState(
                        requestToken = "req-routing",
                        groups = emptyList(),
                        isAnyLoading = true,
                    ),
                    debridEnabled = false,
                    appendInstantServiceToDefaultName = false,
                    onStreamSelected = { _, _, _ -> },
                    onStreamLongPress = {},
                    resumePositionMs = null,
                    resumeProgressFraction = null,
                )
            }
        }

        compose.onNodeWithText("Finding streams…").assertIsDisplayed()
        compose.onNodeWithText("No streams found").assertDoesNotExist()
    }

    @Test
    fun streamListShowsEmptyStateWhenGroupsEmptyAndNotLoading() {
        compose.setContent {
            NuvioTheme {
                StreamList(
                    uiState = StreamsUiState(
                        requestToken = "req-empty",
                        groups = emptyList(),
                        isAnyLoading = false,
                    ),
                    debridEnabled = false,
                    appendInstantServiceToDefaultName = false,
                    onStreamSelected = { _, _, _ -> },
                    onStreamLongPress = {},
                    resumePositionMs = null,
                    resumeProgressFraction = null,
                )
            }
        }

        compose.onNodeWithText("No streams found").assertIsDisplayed()
        compose.onNodeWithText("Finding streams…").assertDoesNotExist()
    }
}
