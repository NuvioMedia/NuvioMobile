package com.nuvio.app.features.addons

import android.app.Application
import androidx.startup.AppInitializer
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.auth.AuthStorage
import com.nuvio.app.core.network.ServerCapabilities
import com.nuvio.app.core.network.ServerConfiguration
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.network.ServerConfigurationStorage
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.features.profiles.ProfileRepository
import com.russhwolf.settings.SettingsInitializer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AddonSyncTest {
    private val server = MockWebServer()
    private val reads = LinkedBlockingQueue<Int>()
    private val writes = LinkedBlockingQueue<List<AddonRow>>()
    private val json = Json { encodeDefaults = true }
    private val id = "00000000-0000-4000-8000-000000000015"
    private val user = """{"id":"$id","aud":"authenticated","email":"addons@example.test","created_at":"2026-01-01T00:00:00Z"}"""

    @Volatile private var remote = emptyList<AddonRow>()
    @Volatile private var holdRead = CountDownLatch(0)
    @Volatile private var holdWrite = CountDownLatch(0)
    @Volatile private var failRead = false
    @Volatile private var failWrite = false
    @Volatile private var total: Int? = null

    private fun url(index: Int) = server.url("/$index/manifest.json").toString()

    @Before
    fun setUp(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        AppInitializer.getInstance(context).initializeComponent(SettingsInitializer::class.java)
        AuthStorage.initialize(context)
        AddonStorage.initialize(context)
        ServerConfigurationStorage.initialize(context)
        ProfileRepository.clearInMemory()
        AddonRepository.clearLocalState()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                "/auth/v1/token" -> response(
                    """{"access_token":"test-access","refresh_token":"test-refresh","expires_in":3600,"token_type":"bearer","user":$user}""",
                )
                "/auth/v1/user" -> response(user)
                "/rest/v1/addons" -> {
                    val rows = remote
                    val profile = request.requestUrl!!.queryParameter("profile_id")!!.removePrefix("eq.").toInt()
                    reads.add(profile)
                    check(holdRead.await(10, TimeUnit.SECONDS))
                    if (failRead) {
                        response("""{"message":"Read failed"}""").setResponseCode(403)
                    } else {
                        val range = if (rows.isEmpty()) "*" else "0-${rows.lastIndex}"
                        response(json.encodeToString(rows)).setHeader("Content-Range", "$range/${total ?: rows.size}")
                    }
                }
                "/rest/v1/rpc/sync_push_addons" -> {
                    val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    check(body.getValue("p_profile_id").toString() == "1")
                    val rows = json.decodeFromString<List<AddonRow>>(body.getValue("p_addons").toString())
                    val reject = failWrite
                    writes.add(rows)
                    check(holdWrite.await(10, TimeUnit.SECONDS))
                    if (reject) {
                        response("""{"message":"Write failed"}""").setResponseCode(403)
                    } else {
                        remote = rows
                        response("null")
                    }
                }
                else -> response("""{"id":"demo","name":"Demo","version":"1.0","resources":[]}""")
            }
        }
        server.start()
        val config = ServerConfiguration(
            backendUrl = server.url("/").toString().trimEnd('/'),
            publishableKey = "test-key",
            capabilities = ServerCapabilities(emailPasswordAuth = true, tvLogin = false),
            isCustom = true,
        )
        assertTrue(ServerConfigurationRepository.saveCustom(config))
        SupabaseProvider.reset()
        AuthRepository.reinitialize()
        AuthRepository.signInWithEmail("addons@example.test", "test-password").getOrThrow()
        withTimeout(5000) { AuthRepository.state.first { it is AuthState.Authenticated && it.userId == id } }
        remote = (1..74).map { AddonRow(url(it), "Custom $it", enabled = false, sortOrder = it - 1) }
    }

    @After
    fun tearDown(): Unit = runBlocking {
        holdRead.countDown()
        holdWrite.countDown()
        AddonRepository.clearLocalState()
        AuthRepository.prepareForServerSwitch().getOrThrow()
        SupabaseProvider.reset()
        ServerConfigurationRepository.useOfficial()
        server.shutdown()
    }

    @Test
    fun installingAnExistingAddonDuringSignInKeepsTheWholeListWithoutUploading(): Unit = runBlocking {
        initialize()
        holdRead = CountDownLatch(1)
        val pull = async(Dispatchers.Default) { AddonRepository.pullFromServer(1) }
        assertEquals(1, reads.poll(5, TimeUnit.SECONDS))
        assertIs<AddAddonResult.Success>(AddonRepository.addAddon(url(70)))
        holdRead.countDown()
        pull.await()
        assertEquals(remote.map { it.url }, AddonStorage.loadInstalledAddonUrls(1))
        assertEquals("Custom 70", AddonRepository.uiState.value.addons[69].userSetName)
        assertNull(writes.poll(800, TimeUnit.MILLISECONDS))
        assertNull(AddonStorage.loadPendingEdits(1))
    }

    @Test
    fun removingOneCachedAddonDuringASlowReadPreservesUnseenRows(): Unit = runBlocking {
        initialize(url(70))
        val expected = remote.filterNot { it.url == url(70) }
        holdRead = CountDownLatch(1)
        val pull = async(Dispatchers.Default) { AddonRepository.pullFromServer(1) }
        assertEquals(1, reads.poll(5, TimeUnit.SECONDS))
        AddonRepository.removeAddon(url(70))
        assertNull(writes.poll(800, TimeUnit.MILLISECONDS))
        holdRead.countDown()
        pull.await()
        assertEquals(expected.mapIndexed { i, row -> row.copy(sortOrder = i) }, nextWrite())
        assertEquals(expected.map { it.url }, AddonStorage.loadInstalledAddonUrls(1))
        assertNull(AddonStorage.loadPendingEdits(1))
    }

    @Test
    fun failedReadKeepsInstallForTheNextSession(): Unit = runBlocking {
        initialize()
        failRead = true
        assertIs<AddAddonResult.Success>(AddonRepository.addAddon(url(75)))
        assertEquals(1, reads.poll(5, TimeUnit.SECONDS))
        assertNull(writes.poll(800, TimeUnit.MILLISECONDS))
        assertNotNull(AddonStorage.loadPendingEdits(1))

        failRead = false
        AddonRepository.clearLocalState()
        AddonRepository.initialize()
        AddonRepository.pullFromServer(1)
        val uploaded = nextWrite()
        assertEquals((1..75).map(::url), uploaded.map { it.url })
        assertEquals("Demo", uploaded.last().name)
        assertNull(AddonStorage.loadPendingEdits(1))
    }

    @Test
    fun partialReadCannotReplaceTheListAndForegroundRetriesTheToggle(): Unit = runBlocking {
        initialize(url(1))
        val all = remote
        remote = all.take(1)
        total = all.size
        AddonRepository.setAddonEnabled(url(1), true)
        assertEquals(1, reads.poll(5, TimeUnit.SECONDS))
        assertNull(writes.poll(800, TimeUnit.MILLISECONDS))
        assertNotNull(AddonStorage.loadPendingEdits(1))
        remote = all
        AddonRepository.retryPendingEdits(1)
        assertEquals(all.first().copy(enabled = true), nextWrite().first())
        waitForAcknowledgement()
        assertEquals(all.drop(1), remote.drop(1))
    }

    @Test
    fun editingDuringAnUploadKeepsTheNewEditForTheNextWrite(): Unit = runBlocking {
        initialize()
        remote = remote.take(2)
        AddonRepository.pullFromServer(1)
        holdWrite = CountDownLatch(1)
        AddonRepository.removeAddon(url(1))
        assertEquals(listOf(url(2)), nextWrite().map { it.url })
        AddonRepository.removeAddon(url(2))
        holdWrite.countDown()
        assertEquals(emptyList(), nextWrite())
        waitForAcknowledgement()
        assertTrue(remote.isEmpty())
    }

    @Test
    fun failedUploadRetriesTheEditAgainstNewRemoteAddons(): Unit = runBlocking {
        initialize()
        remote = remote.take(2)
        AddonRepository.pullFromServer(1)
        failWrite = true
        AddonRepository.removeAddon(url(1))
        assertEquals(listOf(url(2)), nextWrite().map { it.url })
        remote = remote + AddonRow(url(3), "Other device", enabled = false)
        failWrite = false
        AddonRepository.pullFromServer(1)
        assertEquals(listOf(url(2), url(3)), nextWrite().map { it.url })
        assertNull(AddonStorage.loadPendingEdits(1))
    }

    @Test
    fun staleReorderCannotRestoreADeletedList(): Unit = runBlocking {
        initialize(*remote.map { it.url }.toTypedArray())
        remote = emptyList()
        assertTrue(AddonRepository.moveAddon(0, 1))
        assertEquals(1, reads.poll(5, TimeUnit.SECONDS))
        waitForAcknowledgement()
        assertTrue(AddonRepository.uiState.value.addons.isEmpty())
        assertTrue(writes.isEmpty())
    }

    @Test
    fun guestEditsStayLocalAndAnotherAccountsEditsAreIgnored(): Unit = runBlocking {
        val other = AddonSync(1, AddonAccount("another-user", ServerConfigurationRepository.active.value.backendUrl))
        other.enqueue(AddonEdit.Remove(url(1)))
        initialize()
        AddonRepository.pullFromServer(1)
        assertEquals(74, AddonRepository.uiState.value.addons.size)
        assertTrue(writes.isEmpty())
        val saved = AddonStorage.loadPendingEdits(1)
        AuthRepository.signInAnonymously()
        AddonRepository.initialize()
        AddonRepository.removeAddon(url(2))
        assertEquals(73, AddonStorage.loadInstalledAddonUrls(1).size)
        assertEquals(saved, AddonStorage.loadPendingEdits(1))
        assertNull(writes.poll(800, TimeUnit.MILLISECONDS))
    }

    @Test
    fun profileChangeDiscardsAStaleReadAndDefersItsEdit(): Unit = runBlocking {
        initialize(url(1))
        holdRead = CountDownLatch(1)
        val pull = async(Dispatchers.Default) { AddonRepository.pullFromServer(1) }
        assertEquals(1, reads.poll(5, TimeUnit.SECONDS))
        AddonRepository.removeAddon(url(1))
        ProfileRepository.selectProfile(2)
        AddonRepository.initialize()
        holdRead.countDown()
        pull.await()
        assertTrue(AddonRepository.uiState.value.addons.isEmpty())
        assertTrue(AddonStorage.loadInstalledAddonUrls(2).isEmpty())
        assertNull(AddonStorage.loadPendingEdits(2))
        assertNull(writes.poll(800, TimeUnit.MILLISECONDS))
        ProfileRepository.selectProfile(1)
        AddonRepository.pullFromServer(1)
        assertEquals((2..74).map(::url), nextWrite().map { it.url })
    }

    private fun initialize(vararg urls: String) {
        AddonStorage.saveInstalledAddonUrls(1, urls.toList())
        AddonStorage.saveAddonEnabledStates(1, urls.associateWith { false })
        AddonRepository.initialize()
    }

    private fun nextWrite() = assertNotNull(writes.poll(5, TimeUnit.SECONDS))

    private suspend fun waitForAcknowledgement() {
        withTimeout(5000) { while (AddonStorage.loadPendingEdits(1) != null) delay(10) }
    }

    private fun response(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
}
