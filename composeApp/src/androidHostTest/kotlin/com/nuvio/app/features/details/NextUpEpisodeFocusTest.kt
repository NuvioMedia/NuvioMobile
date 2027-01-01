package com.nuvio.app.features.details

import android.app.Application
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.nuvio.app.ContentPlayAction
import com.nuvio.app.DetailsDestination
import com.nuvio.app.core.ui.NuvioContinueWatchingActionSheet
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.HomeContinueWatchingSection
import com.nuvio.app.features.mdblist.MdbListSettingsRepository
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.tracking.WatchProgressSource
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import com.nuvio.app.features.watchprogress.ContinueWatchingSectionStyle
import com.nuvio.app.navigation.DetailRoute
import com.nuvio.app.navigation.NuvioNavigator
import com.nuvio.app.navigation.TabsRoute
import com.nuvio.app.toContinueWatchingDetailRoute
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "en-rUS-w393dp-h852dp-port-mdpi")
@OptIn(ExperimentalSharedTransitionApi::class)
class NextUpEpisodeFocusTest {
    @get:Rule
    val compose = createComposeRule()

    private val tappedTitle = "The Tapped Episode"
    private val meta = MetaDetails(
        id = "tt1001672",
        type = "series",
        name = "Next Up Test Series",
        description = "A fixture series with two seasons.",
        status = "Returning Series",
        videos = (1..2).flatMap { season ->
            (1..8).map { episode ->
                MetaVideo(
                    id = "tt1001672:$season:$episode",
                    title = if (season == 2 && episode == 5) tappedTitle else "Season $season Episode $episode",
                    season = season,
                    episode = episode,
                )
            }
        },
    )
    private val item = ContinueWatchingItem(
        parentMetaId = meta.id,
        parentMetaType = meta.type,
        videoId = "tt1001672:2:5",
        title = meta.name,
        subtitle = "S2 E5",
        imageUrl = null,
        seasonNumber = 2,
        episodeNumber = 5,
        episodeTitle = tappedTitle,
        isNextUp = true,
        resumePositionMs = 0,
        durationMs = 0,
        progressFraction = 0f,
    )

    @Before
    fun initialize() {
        MetaDetailsRepository.clear()
        MetaScreenSettingsRepository.clearLocalState()
        TmdbSettingsRepository.setEnabled(false)
        MdbListSettingsRepository.setEnabled(false)
        cacheMeta()
    }

    @After
    fun clearState() {
        MetaDetailsRepository.clear()
        MetaScreenSettingsRepository.clearLocalState()
        TmdbSettingsRepository.onProfileChanged()
        MdbListSettingsRepository.onProfileChanged()
    }

    @Test
    fun openDetailsShowsTheTappedEpisodeInATabbedRail() {
        MetaScreenSettingsRepository.setTabLayout(true)
        val sections = MetaScreenSettingsRepository.uiState.value.items
        MetaScreenSettingsRepository.moveByIndex(
            fromIndex = sections.indexOfFirst { it.key == MetaScreenSectionKey.DETAILS },
            toIndex = sections.indexOfFirst { it.key == MetaScreenSectionKey.EPISODES },
        )
        MetaScreenSettingsRepository.setTabGroup(MetaScreenSectionKey.DETAILS, 1)
        MetaScreenSettingsRepository.setTabGroup(MetaScreenSectionKey.EPISODES, 1)

        openDetails()
        compose.onNodeWithText(tappedTitle, substring = true).assertIsDisplayed()
    }

    @Test
    fun openDetailsShowsTheTappedEpisodeInAList() {
        MetaScreenSettingsRepository.setEpisodeCardStyle(MetaEpisodeCardStyle.List)

        openDetails()
        compose.onNodeWithText(tappedTitle, substring = true).assertIsDisplayed()
    }

    @Test
    fun goToDetailsFromTheActionSheetMatchesAnEpisodeWithADifferentProviderId() {
        openDetails(card = item.copy(videoId = "provider-episode-205"), useActionSheet = true)

        compose.onNodeWithText(tappedTitle, substring = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-rUS-w393dp-h640dp-port-mdpi")
    fun lateCastMetadataDoesNotDisplaceTheFocusedEpisode() {
        val initialMeta = meta.copy(
            moreLikeThis = listOf(MetaPreview(id = "tt1001673", type = "series", name = "Related series")),
        )
        cacheMeta(initialMeta)
        openDetails()
        val episode = compose.onNodeWithText(tappedTitle, substring = true)
        val initialTop = episode.fetchSemanticsNode().boundsInRoot.top

        compose.runOnIdle {
            cacheMeta(initialMeta.copy(cast = listOf(MetaPerson("Fixture Actor"))))
            MetaDetailsRepository.load(meta.type, meta.id)
        }

        episode.assertIsDisplayed()
        assertEquals(initialTop, episode.fetchSemanticsNode().boundsInRoot.top, absoluteTolerance = 1f)
    }

    private fun openDetails(card: ContinueWatchingItem = item, useActionSheet: Boolean = false) {
        val selected = mutableStateOf<DetailRoute?>(null)
        val actionItem = mutableStateOf<ContinueWatchingItem?>(null)
        val playback: ContentPlayAction = { _, _, _, _, _, _, _, _, _, _, _, _, _, _ ->
            error("Open Details must not start playback")
        }
        compose.setContent {
            val navigator = remember {
                NuvioNavigator(
                    NavBackStack<NavKey>(TabsRoute),
                    onLocalNavigate = { _, route -> selected.value = route as DetailRoute },
                )
            }
            NuvioTheme {
                SharedTransitionLayout {
                    AnimatedVisibility(visible = selected.value != null) {
                        selected.value?.let { route ->
                            DetailsDestination(
                                route = route,
                                navController = navigator,
                                onPlay = playback,
                                onPlayManually = playback,
                                onPlayFromStart = playback,
                                sharedTransitionScope = this@SharedTransitionLayout,
                                animatedVisibilityScope = this,
                            )
                        }
                    }
                    if (selected.value == null) {
                        HomeContinueWatchingSection(
                            items = listOf(card),
                            style = ContinueWatchingSectionStyle.Wide,
                            dataSourceKey = WatchProgressSource.NUVIO_SYNC,
                            title = "Next Up",
                            onItemClick = { navigator.navigate(it.toContinueWatchingDetailRoute()) },
                            onItemLongPress = { actionItem.value = it },
                        )
                    }
                    NuvioContinueWatchingActionSheet(
                        item = actionItem.value,
                        showManualPlayOption = false,
                        onDismiss = { actionItem.value = null },
                        onOpenDetails = {
                            actionItem.value?.let { navigator.navigate(it.toContinueWatchingDetailRoute()) }
                        },
                        onRemove = {},
                    )
                }
            }
        }
        val nextUpCard = compose.onNodeWithText(tappedTitle, substring = true)
        if (useActionSheet) {
            nextUpCard.performTouchInput { longClick() }
            compose.onNodeWithText("Go to details").performClick()
            compose.onNodeWithText("Go to details").assertDoesNotExist()
        } else {
            nextUpCard.performClick()
        }
        compose.waitForIdle()
    }

    @Suppress("UNCHECKED_CAST")
    private fun cacheMeta(meta: MetaDetails = this.meta) {
        val repositoryClass = MetaDetailsRepository::class.java
        val entryClass = repositoryClass.declaredClasses.single { it.simpleName == "CachedMetaEntry" }
        val entry = entryClass.getDeclaredConstructor(MetaDetails::class.java, MetaDetails::class.java, String::class.java)
            .apply { isAccessible = true }
            .newInstance(meta, null, null)
        val cache = repositoryClass.getDeclaredField("cachedMetaByRequestKey")
            .apply { isAccessible = true }
            .get(MetaDetailsRepository) as MutableMap<String, Any>
        cache["${meta.type}:${meta.id}"] = entry
    }
}
