package com.nuvio.app.features.home

import android.app.Application
import android.content.Context
import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.collection.CollectionRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeHeroLoadingTest {
    private val server = MockWebServer()
    private val slowCatalogs = CountDownLatch(1)

    @Volatile
    private var slowCatalogIds = emptySet<String>()

    @BeforeTest
    fun initialize() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("nuvio_home_catalog_settings", Context.MODE_PRIVATE).edit().clear().commit()
        HomeCatalogSettingsStorage.initialize(context)
        CollectionRepository.clearLocalState()
        HomeRepository.clear()
        HomeCatalogSettingsRepository.clearLocalState()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val id = request.path.orEmpty().substringAfterLast('/').removeSuffix(".json")
                if (id in slowCatalogIds) slowCatalogs.await(30, TimeUnit.SECONDS)
                return MockResponse().setBody("""{"metas":[{"id":"$id-item","type":"series","name":"$id"}]}""")
            }
        }
    }

    @AfterTest
    fun clearState() {
        slowCatalogs.countDown()
        HomeRepository.clear()
        HomeCatalogSettingsRepository.clearLocalState()
        CollectionRepository.clearLocalState()
        server.shutdown()
    }

    @Test
    fun heroDoesNotWaitForSlowCatalogsAheadOfItsSource(): Unit = runBlocking {
        slowCatalogIds = setOf("row5", "row6", "row7", "row8")
        load(rows = 9, heroSources = listOf("hero"))

        val state = withTimeout(WAIT_MS) { HomeRepository.uiState.first { it.heroItems.isNotEmpty() } }

        assertEquals(listOf("hero-item"), state.heroItems.map { it.id })
        assertTrue(state.isLoading)
    }

    @Test
    fun rowsDoNotWaitForASlowHeroSource(): Unit = runBlocking {
        slowCatalogIds = setOf("hero")
        load(rows = 2, heroSources = listOf("hero"))

        val state = withTimeout(WAIT_MS) { HomeRepository.uiState.first { it.sections.size == 2 } }

        assertTrue(state.heroItems.isEmpty())
        assertTrue(state.isLoading)
        slowCatalogs.countDown()
        val loaded = withTimeout(WAIT_MS) { HomeRepository.uiState.first { !it.isLoading } }
        assertEquals(listOf("hero-item"), loaded.heroItems.map { it.id })
        assertEquals(3, loaded.sections.size)
    }

    @Test
    fun heroWaitsForAllItsSources(): Unit = runBlocking {
        slowCatalogIds = setOf("hero2")
        load(rows = 4, heroSources = listOf("hero1", "hero2"))

        val rows = withTimeout(WAIT_MS) { HomeRepository.uiState.first { it.sections.size >= 4 } }

        assertTrue(rows.heroItems.isEmpty())
        slowCatalogs.countDown()
        val loaded = withTimeout(WAIT_MS) { HomeRepository.uiState.first { !it.isLoading } }
        assertEquals(setOf("hero1-item", "hero2-item"), loaded.heroItems.map { it.id }.toSet())
        assertEquals(6, loaded.sections.size)
    }

    @Test
    fun everyCatalogLoadsWithoutAHeroSource(): Unit = runBlocking {
        load(rows = 6, heroSources = emptyList())

        val loaded = withTimeout(WAIT_MS) { HomeRepository.uiState.first { !it.isLoading && it.sections.isNotEmpty() } }

        assertTrue(loaded.heroItems.isEmpty())
        assertEquals(6, loaded.sections.size)
    }

    private fun load(rows: Int, heroSources: List<String>) {
        val catalogIds = (1..rows).map { "row$it" } + heroSources
        val addons = listOf(
            ManagedAddon(
                manifestUrl = server.url("/manifest.json").toString(),
                manifest = AddonManifest(
                    id = "test",
                    name = "Catalogs",
                    description = "",
                    version = "1",
                    resources = emptyList(),
                    types = listOf("series"),
                    catalogs = catalogIds.map { AddonCatalog(type = "series", id = it, name = it) },
                    transportUrl = server.url("/").toString(),
                ),
            ),
        )
        HomeCatalogSettingsRepository.syncCatalogs(addons)
        catalogIds.forEach { HomeCatalogSettingsRepository.setHeroSourceEnabled("test:series:$it", false) }
        heroSources.forEach { HomeCatalogSettingsRepository.setHeroSourceEnabled("test:series:$it", true) }
        HomeRepository.refresh(addons)
    }

    private companion object {
        const val WAIT_MS = 5_000L
    }
}
