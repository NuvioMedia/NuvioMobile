package com.nuvio.app.features.home

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.startup.AppInitializer
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.auth.AuthStorage
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.network.ServerCapabilities
import com.nuvio.app.core.network.ServerConfiguration
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.network.ServerConfigurationStorage
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.storage.PlatformLocalAccountDataCleaner
import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.AddonStorage
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.collection.Collection
import com.nuvio.app.features.collection.CollectionFolder
import com.nuvio.app.features.collection.CollectionMobileSettingsRepository
import com.nuvio.app.features.collection.CollectionMobileSettingsStorage
import com.nuvio.app.features.collection.CollectionRepository
import com.nuvio.app.features.collection.CollectionSource
import com.nuvio.app.features.collection.CollectionStorage
import com.nuvio.app.features.mdblist.PlatformMdbListAuthPersistence
import com.nuvio.app.features.profiles.ProfileRepository
import com.russhwolf.settings.SettingsInitializer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeCatalogSettingsRepositoryTest {
    private lateinit var preferences: RecordingPreferences
    private lateinit var originalLocale: Locale

    @BeforeTest
    fun initialize() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.ENGLISH)
        val context = RuntimeEnvironment.getApplication()
        val stored = context.getSharedPreferences("nuvio_home_catalog_settings", Context.MODE_PRIVATE)
        stored.edit().clear().commit()
        preferences = RecordingPreferences(stored)
        HomeCatalogSettingsStorage.initialize(object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = preferences
        })
        CollectionRepository.clearLocalState()
        HomeRepository.clear()
        HomeCatalogSettingsRepository.clearLocalState()
        HomeCatalogSettingsRepository.setHeroEnabled(false)
    }

    @AfterTest
    fun clearState() {
        Locale.setDefault(originalLocale)
        HomeCatalogSettingsRepository.clearLocalState()
        CollectionRepository.clearLocalState()
        HomeRepository.clear()
    }

    @Test
    fun unchangedCatalogsDoNotRewriteSettings() {
        val addons = listOf(addon())
        HomeCatalogSettingsRepository.syncCatalogs(addons)
        val editCount = preferences.editCount

        HomeCatalogSettingsRepository.syncCatalogs(addons.map { it.copy() })

        assertEquals(editCount, preferences.editCount)
        assertEquals("test:movie:popular", HomeCatalogSettingsRepository.uiState.value.items.single().key)
    }

    @Test
    fun unchangedCollectionsDoNotRewriteSettings() {
        val collections = listOf(collection())
        HomeCatalogSettingsRepository.syncCollections(collections)
        val editCount = preferences.editCount

        HomeCatalogSettingsRepository.syncCollections(collections.map { it.copy() })

        assertEquals(editCount, preferences.editCount)
        assertEquals("Favorites", HomeCatalogSettingsRepository.uiState.value.items.single().defaultTitle)
    }

    @Test
    fun collectionSyncReappliesInputsAfterCatalogSyncReplacedCollections() {
        val collections = listOf(collection())
        HomeCatalogSettingsRepository.syncCollections(collections)
        HomeCatalogSettingsRepository.syncCatalogs(listOf(addon()))
        assertTrue(HomeCatalogSettingsRepository.uiState.value.items.none { it.isCollection })

        HomeCatalogSettingsRepository.syncCollections(collections)

        assertEquals(
            listOf("Favorites"),
            HomeCatalogSettingsRepository.uiState.value.items.filter { it.isCollection }.map { it.defaultTitle },
        )
    }

    @Test
    fun catalogSyncReappliesInputsAfterCollectionSyncReplacedCollections() {
        val addons = listOf(addon())
        HomeCatalogSettingsRepository.syncCatalogs(addons)
        HomeCatalogSettingsRepository.syncCollections(listOf(collection()))
        assertTrue(HomeCatalogSettingsRepository.uiState.value.items.any { it.isCollection })

        HomeCatalogSettingsRepository.syncCatalogs(addons)

        assertTrue(HomeCatalogSettingsRepository.uiState.value.items.none { it.isCollection })
        assertEquals("test:movie:popular", HomeCatalogSettingsRepository.uiState.value.items.single().key)
    }

    @Test
    fun catalogSyncPreservesPendingCollectionHeroSourceChanges(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        listOf("nuvio_addons", "nuvio_collections", "nuvio_collection_mobile_settings").forEach { name ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        AddonStorage.initialize(context)
        CollectionStorage.initialize(context)
        CollectionMobileSettingsStorage.initialize(context)
        AddonRepository.clearLocalState()
        CollectionMobileSettingsRepository.clearLocalState()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""
                {"id":"test","name":"Catalogs","description":"","version":"1","resources":["catalog"],
                 "types":["movie"],"catalogs":[{"type":"movie","id":"old"},{"type":"movie","id":"new"}]}
            """.trimIndent()))
            server.enqueue(MockResponse().setBody("""{"metas":[{"id":"old","type":"movie","name":"Old"}]}"""))
            server.enqueue(MockResponse().setBody("""{"metas":[{"id":"new","type":"movie","name":"New"}]}"""))
            try {
                AddonStorage.saveInstalledAddonUrls(ProfileRepository.activeProfileId, listOf(server.url("/manifest.json").toString()))
                AddonRepository.initialize()
                withTimeout(5_000) { AddonRepository.awaitManifestsLoaded() }
                val addons = AddonRepository.uiState.value.addons
                assertNotNull(addons.single().manifest)
                HomeCatalogSettingsRepository.setHeroEnabled(true)
                val initialCollection = collection().copy(
                    folders = listOf(CollectionFolder(
                        id = "movies",
                        title = "Movies",
                        sources = listOf(CollectionSource(addonId = "test", type = "movie", catalogId = "old")),
                    )),
                )
                CollectionRepository.setCollections(listOf(initialCollection))
                HomeCatalogSettingsRepository.syncCatalogs(addons)
                HomeCatalogSettingsRepository.syncCollections(CollectionRepository.collections.value)
                withTimeout(5_000) { HomeRepository.uiState.first { it.heroItems.singleOrNull()?.id == "old" } }
                val settings = HomeCatalogSettingsRepository.uiState.value
                CollectionRepository.updateCollection(initialCollection.copy(
                    folders = initialCollection.folders.map { folder ->
                        folder.copy(sources = listOf(CollectionSource(addonId = "test", type = "movie", catalogId = "new")))
                    },
                ))

                HomeCatalogSettingsRepository.syncCatalogs(addons)
                val editCount = preferences.editCount
                assertEquals(settings, HomeCatalogSettingsRepository.uiState.value)
                assertEquals("old", HomeRepository.uiState.value.heroItems.single().id)
                HomeCatalogSettingsRepository.syncCollections(CollectionRepository.collections.value)

                withTimeout(5_000) { HomeRepository.uiState.first { it.heroItems.singleOrNull()?.id == "new" } }
                assertEquals(editCount + 1, preferences.editCount)
                HomeCatalogSettingsRepository.syncCatalogs(addons)
                HomeCatalogSettingsRepository.syncCollections(CollectionRepository.collections.value)
                assertEquals(editCount + 1, preferences.editCount)
                assertEquals(3, server.requestCount)
            } finally {
                HomeRepository.clear()
                AddonRepository.clearLocalState()
                CollectionMobileSettingsRepository.clearLocalState()
            }
        }
    }

    @Test
    fun collectionSourceChangesAreAppliedWithTheSameTitleAndFolderCount() {
        val collection = collection()
        HomeCatalogSettingsRepository.syncCollections(listOf(collection))
        val editCount = preferences.editCount
        val settings = HomeCatalogSettingsRepository.uiState.value
        val changed = collection.copy(
            folders = collection.folders.map { folder ->
                folder.copy(sources = listOf(CollectionSource(addonId = "other", type = "movie", catalogId = "new")))
            },
        )

        HomeCatalogSettingsRepository.syncCollections(listOf(changed))

        assertTrue(preferences.editCount > editCount)
        assertEquals(settings, HomeCatalogSettingsRepository.uiState.value)
    }

    @Test
    fun localeChangesRebuildCatalogAndCollectionLabels() {
        val addons = listOf(addon())
        val collections = listOf(collection())
        HomeCatalogSettingsRepository.syncCatalogs(addons)
        HomeCatalogSettingsRepository.syncCollections(collections)
        val editCount = preferences.editCount

        Locale.setDefault(Locale.FRENCH)
        HomeCatalogSettingsRepository.syncCatalogs(addons)
        HomeCatalogSettingsRepository.syncCollections(collections)

        assertEquals(editCount + 2, preferences.editCount)
    }

    @Test
    fun profileChangesRebuildTheSameCatalogAndCollectionInputs() {
        val addons = listOf(addon())
        val collections = listOf(collection())
        HomeCatalogSettingsRepository.syncCatalogs(addons)
        HomeCatalogSettingsRepository.syncCollections(collections)
        val settings = HomeCatalogSettingsRepository.uiState.value

        HomeCatalogSettingsRepository.onProfileChanged()
        HomeCatalogSettingsRepository.syncCatalogs(addons)
        HomeCatalogSettingsRepository.syncCollections(collections)

        assertEquals(settings, HomeCatalogSettingsRepository.uiState.value)
    }

    @Test
    fun followAddonsOrderShowsTheAddonOrderAndKeepsTheCustomOrder() {
        HomeCatalogSettingsRepository.syncCatalogs(twoAddons())
        HomeCatalogSettingsRepository.moveByIndex(fromIndex = 2, toIndex = 0)
        assertEquals(listOf("b:movie:b1", "a:movie:a1", "a:movie:a2"), itemKeys())

        HomeCatalogSettingsRepository.setFollowAddonsOrder(true)

        assertEquals(listOf("a:movie:a1", "a:movie:a2", "b:movie:b1"), itemKeys())
        assertTrue(HomeCatalogSettingsRepository.uiState.value.items.none { it.canReorder })
        assertEquals(
            listOf("a:movie:a1", "a:movie:a2", "b:movie:b1"),
            HomeCatalogSettingsRepository.snapshot().preferences.entries.sortedBy { it.value.order }.map { it.key },
        )
        HomeCatalogSettingsRepository.moveByIndex(fromIndex = 2, toIndex = 0)
        assertEquals(listOf("a:movie:a1", "a:movie:a2", "b:movie:b1"), itemKeys())

        HomeCatalogSettingsRepository.setFollowAddonsOrder(false)

        assertEquals(listOf("b:movie:b1", "a:movie:a1", "a:movie:a2"), itemKeys())
    }

    @Test
    fun followAddonsOrderMovesACollectionOverAWholeAddon() {
        HomeCatalogSettingsRepository.syncCatalogs(twoAddons())
        HomeCatalogSettingsRepository.syncCollections(listOf(collection()))
        HomeCatalogSettingsRepository.setFollowAddonsOrder(true)
        assertEquals(listOf("a:movie:a1", "a:movie:a2", "b:movie:b1", "collection_favorites"), itemKeys())

        HomeCatalogSettingsRepository.moveByIndex(fromIndex = 3, toIndex = 2)
        assertEquals(listOf("a:movie:a1", "a:movie:a2", "collection_favorites", "b:movie:b1"), itemKeys())

        HomeCatalogSettingsRepository.moveByIndex(fromIndex = 2, toIndex = 1)
        assertEquals(listOf("collection_favorites", "a:movie:a1", "a:movie:a2", "b:movie:b1"), itemKeys())
    }

    @Test
    fun followAddonsOrderIsRestoredFromStorage() {
        HomeCatalogSettingsRepository.syncCatalogs(twoAddons())
        HomeCatalogSettingsRepository.moveByIndex(fromIndex = 2, toIndex = 0)
        HomeCatalogSettingsRepository.setFollowAddonsOrder(true)

        HomeCatalogSettingsRepository.onProfileChanged()
        HomeCatalogSettingsRepository.syncCatalogs(twoAddons())

        assertTrue(HomeCatalogSettingsRepository.uiState.value.followAddonsOrder)
        assertEquals(listOf("a:movie:a1", "a:movie:a2", "b:movie:b1"), itemKeys())
    }

    @Test
    fun moveByKeyMovesACatalogButNotAPinnedCollection() {
        HomeCatalogSettingsRepository.syncCatalogs(twoAddons())
        HomeCatalogSettingsRepository.syncCollections(listOf(collection().copy(pinToTop = true)))
        assertEquals(listOf("collection_favorites", "a:movie:a1", "a:movie:a2", "b:movie:b1"), itemKeys())

        assertTrue(HomeCatalogSettingsRepository.moveByKey("b:movie:b1", "a:movie:a1"))
        assertEquals(listOf("collection_favorites", "b:movie:b1", "a:movie:a1", "a:movie:a2"), itemKeys())

        assertFalse(HomeCatalogSettingsRepository.moveByKey("b:movie:b1", "collection_favorites"))
        assertFalse(HomeCatalogSettingsRepository.moveByKey("collection_favorites", "a:movie:a1"))
        assertEquals(listOf("collection_favorites", "b:movie:b1", "a:movie:a1", "a:movie:a2"), itemKeys())
    }

    @Test
    fun remoteSettingsRestoreAnExplicitlyEmptyHeroSelection() {
        HomeCatalogSettingsRepository.syncCatalogs(twoAddons())
        HomeCatalogSettingsRepository.setHeroSourceEnabled("a:movie:a1", false)
        HomeCatalogSettingsRepository.setHeroSourceEnabled("a:movie:a2", false)
        assertTrue(selectedHeroKeys().isEmpty())

        val syncJson = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }
        val savedAccountSettings = syncJson.encodeToString(
            SyncHomeCatalogPayload.serializer(),
            HomeCatalogSettingsRepository.exportToSyncPayload(),
        )
        preferences.edit().clear().commit()
        HomeCatalogSettingsRepository.clearLocalState()
        HomeCatalogSettingsRepository.applyFromRemote(
            syncJson.decodeFromString(SyncHomeCatalogPayload.serializer(), savedAccountSettings),
        )
        HomeCatalogSettingsRepository.syncCatalogs(twoAddons())

        assertEquals(emptyList(), selectedHeroKeys())
    }

    @Test
    fun remoteHeroSelectionPreservesCatalogsMissingFromTheRemoteSnapshot() {
        HomeCatalogSettingsRepository.syncCatalogs(twoAddons())
        HomeCatalogSettingsRepository.setHeroSourceEnabled("a:movie:a2", false)
        val olderRemoteSettings = HomeCatalogSettingsRepository.exportToSyncPayload()
        val localAddons = twoAddons() + catalogAddon(id = "c", catalogIds = listOf("c1"))
        HomeCatalogSettingsRepository.syncCatalogs(localAddons)
        assertEquals(listOf("a:movie:a1", "c:movie:c1"), selectedHeroKeys())

        HomeCatalogSettingsRepository.applyFromRemote(olderRemoteSettings)

        assertEquals(listOf("a:movie:a1", "c:movie:c1"), selectedHeroKeys())
    }

    @Test
    fun olderClientCanAddACatalogWithoutChangingItsHeroDefault() {
        HomeCatalogSettingsRepository.syncCatalogs(twoAddons())
        HomeCatalogSettingsRepository.setHeroSourceEnabled("a:movie:a2", false)
        val remoteSettings = HomeCatalogSettingsRepository.exportToSyncPayload()
        val newCatalog = SyncCatalogItem(addonId = "c", type = "movie", catalogId = "c1", order = 3)
        val olderClientUpdate = remoteSettings.copy(items = remoteSettings.items + newCatalog)

        preferences.edit().clear().commit()
        HomeCatalogSettingsRepository.clearLocalState()
        HomeCatalogSettingsRepository.applyFromRemote(olderClientUpdate)
        HomeCatalogSettingsRepository.syncCatalogs(twoAddons() + catalogAddon("c", listOf("c1")))

        assertEquals(listOf("a:movie:a1", "c:movie:c1"), selectedHeroKeys())
    }

    @Test
    fun coldStartWithAnUnsentHeroChangeKeepsTheLocalSelection() {
        HomeCatalogSettingsRepository.syncCatalogs(twoAddons())
        val remoteSettings = HomeCatalogSettingsRepository.exportToSyncPayload()
        selectOnlyThirdCatalogForHero()

        HomeCatalogSettingsRepository.onProfileChanged()
        HomeCatalogSettingsRepository.applyFromRemote(remoteSettings)
        HomeCatalogSettingsRepository.syncCatalogs(twoAddons())

        assertEquals(listOf("b:movie:b1"), selectedHeroKeys())
    }

    @Test
    fun resettingWithoutAddonCatalogsDoesNotHideRemoteHeroChoices() {
        HomeCatalogSettingsRepository.syncCatalogs(twoAddons())
        selectOnlyThirdCatalogForHero()
        val savedAccountSettings = HomeCatalogSettingsRepository.exportToSyncPayload()

        preferences.edit().clear().commit()
        HomeCatalogSettingsRepository.clearLocalState()
        HomeCatalogSettingsRepository.resetToDefaults()
        HomeCatalogSettingsRepository.applyFromRemote(savedAccountSettings)
        HomeCatalogSettingsRepository.syncCatalogs(twoAddons())

        assertEquals(listOf("b:movie:b1"), selectedHeroKeys())
    }

    @Test
    fun oldAccountSettingsPreserveAnExistingLocalHeroSelection() {
        HomeCatalogSettingsRepository.syncCatalogs(twoAddons())
        selectOnlyThirdCatalogForHero()
        val legacySettings = Json.decodeFromString<SyncHomeCatalogPayload>(
            """{"items":[{"addon_id":"b","type":"movie","catalog_id":"b1","order":2}]}""",
        )

        HomeCatalogSettingsRepository.applyFromRemote(legacySettings)

        assertEquals(listOf("b:movie:b1"), selectedHeroKeys())
    }

    @Test
    fun signingOutImmediatelyAfterChangingHeroSourcesRestoresThemOnSignIn() =
        assertHeroSelectionSurvivesSignOut(changeAfterFirstPull = true)

    @Test
    fun firstSignOutAfterUpgradePreservesPreviouslyLocalHeroChoices() =
        assertHeroSelectionSurvivesSignOut(changeAfterFirstPull = false)

    private fun assertHeroSelectionSurvivesSignOut(changeAfterFirstPull: Boolean): Unit = runBlocking {
        withHeroSettingsTestAccount { account ->
            if (!changeAfterFirstPull) {
                HomeCatalogSettingsStorage.savePayload(
                    """
                    {"items":[
                        {"key":"a:movie:a1","heroSourceEnabled":false,"order":0},
                        {"key":"a:movie:a2","heroSourceEnabled":false,"order":1},
                        {"key":"b:movie:b1","heroSourceEnabled":true,"order":2}
                    ]}
                    """.trimIndent(),
                )
                HomeCatalogSettingsRepository.onProfileChanged()
                account.savedSettings = """
                    {"items":[
                        {"addon_id":"a","type":"movie","catalog_id":"a1","order":0},
                        {"addon_id":"a","type":"movie","catalog_id":"a2","order":1},
                        {"addon_id":"b","type":"movie","catalog_id":"b1","order":2}
                    ]}
                """.trimIndent()
            }
            HomeCatalogSettingsRepository.syncCatalogs(twoAddons())
            signIntoHeroSettingsTestAccount()
            HomeCatalogSettingsSyncService.pullFromServer(1)
            if (changeAfterFirstPull) selectOnlyThirdCatalogForHero()

            AuthRepository.signOut().getOrThrow()
            assertTrue(preferences.all.isEmpty())

            signIntoHeroSettingsTestAccount()
            HomeCatalogSettingsSyncService.pullFromServer(1)
            HomeCatalogSettingsRepository.syncCatalogs(twoAddons())

            assertEquals(listOf("b:movie:b1"), selectedHeroKeys())
        }
    }

    @Test
    fun aPullThatStartedBeforeAHeroEditCannotUndoIt(): Unit = runBlocking {
        withHeroSettingsTestAccount { account ->
            signIntoHeroSettingsTestAccount()
            HomeCatalogSettingsRepository.syncCatalogs(twoAddons())
            account.savedSettings = Json.encodeToString(
                SyncHomeCatalogPayload.serializer(),
                HomeCatalogSettingsRepository.exportToSyncPayload(),
            )
            HomeCatalogSettingsSyncService.pullFromServer(1)

            val pause = HeroSettingsTestAccount.PausedPull()
            account.pauseNextPull = pause
            val pull = async(Dispatchers.Default) { HomeCatalogSettingsSyncService.pullFromServer(1) }
            try {
                assertTrue(pause.started.await(5, TimeUnit.SECONDS))
                selectOnlyThirdCatalogForHero()
                withTimeoutOrNull(2_000) { awaitHeroPush() }
            } finally {
                pause.release.countDown()
            }
            pull.await()
            withTimeout(5_000) { awaitHeroPush() }

            assertEquals(listOf("b:movie:b1"), selectedHeroKeys())
        }
    }

    @Test
    fun signingOutDoesNotOverwriteCloudSettingsThatCouldNotBeRead(): Unit = runBlocking {
        withHeroSettingsTestAccount { account ->
            val unreadableSettings = """{"items":"unreadable"}"""
            account.savedSettings = unreadableSettings
            HomeCatalogSettingsRepository.syncCatalogs(twoAddons())
            signIntoHeroSettingsTestAccount()
            selectOnlyThirdCatalogForHero()
            HomeCatalogSettingsSyncService.pullFromServer(1)

            AuthRepository.signOut().getOrThrow()

            assertEquals(unreadableSettings, account.savedSettings)
        }
    }

    private suspend fun awaitHeroPush() {
        while (HomeCatalogSettingsRepository.pendingHeroSourceChange() != null) delay(10)
    }

    private suspend fun withHeroSettingsTestAccount(test: suspend (HeroSettingsTestAccount) -> Unit) {
        assumeTrue(
            "The local auth fixture requires -Pnuvio.android.distribution=full",
            AppFeaturePolicy.customServerConnectionsEnabled,
        )
        val context = RuntimeEnvironment.getApplication()
        AppInitializer.getInstance(context).initializeComponent(SettingsInitializer::class.java)
        AuthStorage.initialize(context)
        PlatformLocalAccountDataCleaner.initialize(context)
        PlatformMdbListAuthPersistence.initialize(context)
        ServerConfigurationStorage.initialize(context)

        val account = HeroSettingsTestAccount()
        MockWebServer().use { server ->
            server.dispatcher = account
            server.start()
            val configuration = ServerConfiguration(
                backendUrl = server.url("/").toString().trimEnd('/'),
                publishableKey = "test-publishable-key",
                capabilities = ServerCapabilities(emailPasswordAuth = true, tvLogin = false),
                isCustom = true,
            )
            assertTrue(ServerConfigurationRepository.saveCustom(configuration))
            SupabaseProvider.reset()
            try {
                AuthRepository.reinitialize()
                test(account)
            } finally {
                AuthRepository.prepareForServerSwitch().onFailure { it.printStackTrace() }
                HomeCatalogSettingsSyncService.clearAccountState()
                SupabaseProvider.reset()
                ServerConfigurationRepository.useOfficial()
            }
        }
    }

    private fun selectOnlyThirdCatalogForHero() {
        HomeCatalogSettingsRepository.setHeroSourceEnabled("a:movie:a1", false)
        HomeCatalogSettingsRepository.setHeroSourceEnabled("a:movie:a2", false)
        HomeCatalogSettingsRepository.setHeroSourceEnabled("b:movie:b1", true)
    }

    private suspend fun signIntoHeroSettingsTestAccount() {
        AuthRepository.signInWithEmail("hero@example.test", "test-password").getOrThrow()
        val auth = withTimeout(5_000) { AuthRepository.state.first { it is AuthState.Authenticated } }
        assertEquals(HeroSettingsTestAccount.UserId, (auth as AuthState.Authenticated).userId)
    }

    private class HeroSettingsTestAccount : Dispatcher() {
        @Volatile var savedSettings: String? = null
        @Volatile var pauseNextPull: PausedPull? = null

        class PausedPull {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
        }

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.requestUrl?.encodedPath
            if (path == "/auth/v1/token") {
                return json(
                    """{"access_token":"hero-test-access","refresh_token":"hero-test-refresh","expires_in":3600,"token_type":"bearer","user":$UserJson}""",
                )
            }
            if (request.getHeader("Authorization") != "Bearer hero-test-access") {
                return json("""{"message":"Test session required"}""").setResponseCode(401)
            }
            return when (path) {
                "/auth/v1/user" -> json(UserJson)
                "/auth/v1/logout" -> MockResponse().setResponseCode(204)
                "/rest/v1/rpc/sync_pull_home_catalog_settings" -> {
                    val settings = savedSettings
                    pauseNextPull?.let { pause ->
                        pauseNextPull = null
                        pause.started.countDown()
                        if (!pause.release.await(5, TimeUnit.SECONDS)) return MockResponse().setResponseCode(500)
                    }
                    json(if (settings == null) "[]" else """[{"profile_id":1,"settings_json":$settings}]""")
                }
                "/rest/v1/rpc/sync_push_home_catalog_settings" -> {
                    val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    savedSettings = body.getValue("p_settings_json").toString()
                    json("null")
                }
                else -> json("""{"message":"Unexpected test request"}""").setResponseCode(404)
            }
        }

        private fun json(body: String) = MockResponse()
            .setHeader("Content-Type", "application/json")
            .setBody(body)

        companion object {
            const val UserId = "00000000-0000-4000-8000-000000000016"
            private const val UserJson =
                """{"id":"$UserId","aud":"authenticated","email":"hero@example.test","created_at":"2026-01-01T00:00:00Z"}"""
        }
    }

    private fun selectedHeroKeys() = HomeCatalogSettingsRepository.uiState.value.items
        .filter { it.heroSourceEnabled }
        .map { it.key }

    private fun itemKeys() = HomeCatalogSettingsRepository.uiState.value.items.map { it.key }

    private fun twoAddons() = listOf(
        catalogAddon(id = "a", catalogIds = listOf("a1", "a2")),
        catalogAddon(id = "b", catalogIds = listOf("b1")),
    )

    private fun catalogAddon(id: String, catalogIds: List<String>) = ManagedAddon(
        manifestUrl = "https://$id.example.com/manifest.json",
        manifest = AddonManifest(
            id = id,
            name = id,
            description = "",
            version = "1",
            resources = emptyList(),
            types = listOf("movie"),
            catalogs = catalogIds.map { AddonCatalog(type = "movie", id = it, name = it) },
            transportUrl = "https://$id.example.com",
        ),
    )

    private fun addon() = ManagedAddon(
        manifestUrl = "https://example.com/manifest.json",
        manifest = AddonManifest(
            id = "test",
            name = "Catalogs",
            description = "",
            version = "1",
            resources = emptyList(),
            types = listOf("movie"),
            catalogs = listOf(AddonCatalog(type = "movie", id = "popular", name = "Popular")),
            transportUrl = "https://example.com",
        ),
    )

    private fun collection() = Collection(
        id = "favorites",
        title = "Favorites",
        folders = listOf(CollectionFolder(id = "movies", title = "Movies")),
    )

    private class RecordingPreferences(
        private val delegate: SharedPreferences,
    ) : SharedPreferences by delegate {
        var editCount = 0

        override fun edit(): SharedPreferences.Editor {
            editCount += 1
            return delegate.edit()
        }
    }
}
