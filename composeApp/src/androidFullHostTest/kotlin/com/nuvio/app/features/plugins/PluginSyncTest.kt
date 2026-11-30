package com.nuvio.app.features.plugins

import com.nuvio.app.core.network.ServerCapabilities
import com.nuvio.app.core.network.ServerConfiguration
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.network.ServerConfigurationStorage
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.AddonStorage
import com.russhwolf.settings.SettingsInitializer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.tls.HeldCertificate
import okhttp3.tls.HandshakeCertificates
import java.security.KeyStore
import java.io.File
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PluginSyncTest {
    private val server = MockWebServer()
    private val addonServer = MockWebServer()
    private val trustProperties = listOf("javax.net.ssl.trustStore", "javax.net.ssl.trustStoreType", "javax.net.ssl.trustStorePassword")
    private val previousTrust = trustProperties.associateWith(System::getProperty)
    private lateinit var trustFile: File
    private val manifestUrl get() = addonServer.url("/plugin/manifest.json").toString()

    @Before
    fun setUp(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        SettingsInitializer().create(context)
        PluginStorage.initialize(context)
        AddonStorage.initialize(context)
        ServerConfigurationStorage.initialize(context)
        PluginRepository.clearLocalState()
        AddonRepository.clearLocalState()
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost")
            .addSubjectAlternativeName("127.0.0.1").build()
        val identity = HandshakeCertificates.Builder().heldCertificate(cert).build()
        server.useHttps(identity.sslSocketFactory(), false)
        val trust = KeyStore.getInstance("PKCS12")
        trust.load(null, null)
        trust.setCertificateEntry("local-test-server", cert.certificate)
        trustFile = File.createTempFile("plugin-sync-tls", ".p12")
        trustFile.outputStream().use { trust.store(it, "test-only".toCharArray()) }
        System.setProperty(trustProperties[0], trustFile.absolutePath)
        System.setProperty(trustProperties[1], "PKCS12")
        System.setProperty(trustProperties[2], "test-only")
        addonServer.start()
        server.start()
        assertTrue(
            ServerConfigurationRepository.saveCustom(
                ServerConfiguration(
                    backendUrl = server.url("/").toString(),
                    publishableKey = "test-key",
                    capabilities = ServerCapabilities(emailPasswordAuth = true, tvLogin = false),
                    isCustom = true,
                ),
            ),
        )
        SupabaseProvider.reset()
    }

    @After
    fun tearDown(): Unit = runBlocking {
        PluginRepository.clearLocalState()
        AddonRepository.clearLocalState()
        SupabaseProvider.reset()
        ServerConfigurationRepository.useOfficial()
        try {
            server.shutdown()
            addonServer.shutdown()
        } finally {
            previousTrust.forEach { (key, prior) ->
                if (prior == null) System.clearProperty(key) else System.setProperty(key, prior)
            }
            if (::trustFile.isInitialized) trustFile.delete()
        }
        Unit
    }

    @Test
    fun emptyRemoteRemovesCachedPluginsWithoutUploadingAndStaysEmptyAfterReload(): Unit = runBlocking {
        seedPlugins()
        PluginRepository.initialize()
        assertEquals(1, PluginRepository.uiState.value.repositories.size)
        respond("[]")

        PluginRepository.pullFromServer(1)

        assertTrue(PluginRepository.uiState.value.repositories.isEmpty())
        assertTrue(PluginRepository.uiState.value.scrapers.isEmpty())
        val stored = Json.decodeFromString<StoredPluginsState>(assertNotNull(PluginStorage.loadState(1)))
        assertTrue(stored.repositories.isEmpty())
        assertTrue(stored.scrapers.isEmpty())
        PluginRepository.clearLocalState()
        PluginRepository.initialize()
        respond("[]")
        PluginRepository.pullFromServer(1)

        assertTrue(PluginRepository.uiState.value.repositories.isEmpty())
        assertPullsOnly("plugins", count = 2)
    }

    @Test
    fun nonemptyRemoteRemovesOnlyDeletedPluginsWithoutUploading(): Unit = runBlocking {
        val retainedUrl = addonServer.url("/retained/manifest.json").toString()
        seedPlugins(listOf(manifestUrl, retainedUrl))
        respond("""[{"url":"$retainedUrl"}]""")

        PluginRepository.pullFromServer(1)

        assertEquals(listOf(retainedUrl), PluginRepository.uiState.value.repositories.map { it.manifestUrl })
        assertEquals(listOf(retainedUrl), PluginRepository.uiState.value.scrapers.map { it.repositoryUrl })
        assertPullsOnly("plugins")
    }

    @Test
    fun failedPullPreservesCachedPluginsWithoutUploading(): Unit = runBlocking {
        seedPlugins()
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"message":"Forbidden"}"""))

        PluginRepository.pullFromServer(1)

        assertEquals(listOf(manifestUrl), PluginRepository.uiState.value.repositories.map { it.manifestUrl })
        val stored = Json.decodeFromString<StoredPluginsState>(assertNotNull(PluginStorage.loadState(1)))
        assertEquals(listOf(manifestUrl), stored.repositories.map { it.manifestUrl })
        assertPullsOnly("plugins")
    }

    @Test
    fun automaticRefreshDoesNotUploadPlugins(): Unit = runBlocking {
        seedPlugins()
        respond(
            """{"name":"Refreshed plugin","version":"1","scrapers":[{"id":"scraper","name":"Scraper","version":"1","filename":"scraper.js"}]}""", addonServer,
        )
        respond("module.exports = {}", addonServer)

        PluginRepository.refreshAll()
        withTimeout(5_000) {
            PluginRepository.uiState.first { state -> state.repositories.none { it.isRefreshing } }
        }

        assertEquals("Refreshed plugin", PluginRepository.uiState.value.repositories.single().name)
        repeat(2) {
            assertEquals("GET", assertNotNull(addonServer.takeRequest(5, TimeUnit.SECONDS)).method)
        }
        assertNull(server.takeRequest(750, TimeUnit.MILLISECONDS))
    }

    @Test
    fun explicitRemovalStillUploadsTheUpdatedPlugins(): Unit = runBlocking {
        seedPlugins()
        respond("{}")

        PluginRepository.removeRepository(manifestUrl)

        val request = assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("POST", request.method)
        assertEquals("/rest/v1/rpc/sync_push_plugins", request.requestUrl?.encodedPath)
        assertTrue(request.body.readUtf8().contains("\"p_plugins\":[]"))
        assertTrue(PluginRepository.uiState.value.repositories.isEmpty())
    }

    @Test
    fun emptyRemoteRemovesCachedAddonsWithoutUploadingAndStaysEmptyAfterReload(): Unit = runBlocking {
        AddonStorage.saveInstalledAddonUrls(1, listOf(manifestUrl))
        AddonStorage.saveAddonEnabledStates(1, mapOf(manifestUrl to false))
        AddonRepository.initialize()
        assertEquals(1, AddonRepository.uiState.value.addons.size)
        respond("[]")

        AddonRepository.pullFromServer(1)

        assertTrue(AddonRepository.uiState.value.addons.isEmpty())
        assertTrue(AddonStorage.loadInstalledAddonUrls(1).isEmpty())
        assertTrue(AddonStorage.loadAddonEnabledStates(1).isEmpty())
        AddonRepository.clearLocalState()
        AddonRepository.initialize()
        respond("[]")
        AddonRepository.pullFromServer(1)

        assertTrue(AddonRepository.uiState.value.addons.isEmpty())
        assertPullsOnly("addons", count = 2)
    }

    private fun seedPlugins(urls: List<String> = listOf(manifestUrl)) {
        val state = PluginsUiState(
            repositories = urls.map { url ->
                PluginRepositoryItem(
                    manifestUrl = url,
                    name = "Cached plugin",
                    scraperCount = 1,
                    lastUpdated = System.currentTimeMillis(),
                )
            },
            scrapers = urls.map { url ->
                PluginScraper(
                    id = "$url:scraper",
                    repositoryUrl = url,
                    name = "Cached scraper",
                    description = "",
                    version = "1.0.0",
                    filename = "scraper.js",
                    supportedTypes = listOf("movie"),
                    enabled = true,
                    manifestEnabled = true,
                    code = "module.exports = {}",
                )
            },
        )
        state.scrapers.forEach { scraper ->
            assertTrue(PluginStorage.saveScraperCode(1, scraper.id, scraper.code, overwrite = true))
        }
        PluginStorage.saveState(1, Json.encodeToString(state.toStoredPluginsState()))
    }

    private fun respond(body: String, target: MockWebServer = server) {
        target.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(body))
    }

    private fun assertPullsOnly(table: String, count: Int = 1) {
        repeat(count) {
            val request = assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertEquals("GET", request.method)
            assertEquals("/rest/v1/$table", request.requestUrl?.encodedPath)
        }
        assertNull(server.takeRequest(750, TimeUnit.MILLISECONDS))
    }
}
