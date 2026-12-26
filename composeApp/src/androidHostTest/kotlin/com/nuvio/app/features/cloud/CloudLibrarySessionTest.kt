package com.nuvio.app.features.cloud

import android.app.Application
import com.nuvio.app.core.storage.LocalAccountDataCleaner
import com.nuvio.app.core.storage.PlatformLocalAccountDataCleaner
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DebridSettingsStorage
import com.nuvio.app.features.mdblist.PlatformMdbListAuthPersistence
import com.nuvio.app.features.mdblist.PlatformMdbListSyncStorage
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.profiles.ProfileStorage
import io.mockk.coEvery
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CloudLibrarySessionTest {
    private val api = checkNotNull(CloudLibraryProviderApis.apiFor("torbox"))
    private val file = CloudLibraryFile("1", "movie.mkv")
    private val item = CloudLibraryItem("torbox", "TorBox", "1", CloudLibraryItemType.Torrent, "Movie", files = listOf(file))

    @BeforeTest
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        PlatformMdbListAuthPersistence.initialize(context)
        PlatformMdbListSyncStorage.initialize(context)
        ProfileStorage.initialize(context)
        DebridSettingsStorage.initialize(context)
        PlatformLocalAccountDataCleaner.initialize(context)
        ProfileRepository.selectProfile(1)
        DebridSettingsRepository.setTorboxApiKey("first")
        mockkObject(api)
        coEvery { api.listItems(any()) } returns Result.success(listOf(item))
    }

    @AfterTest
    fun tearDown() {
        unmockkObject(api)
        LocalAccountDataCleaner.wipe()
    }

    private suspend fun lookup() = CloudLibraryRepository.findPlaybackTargetForProgress(item.stableKey, item.playbackVideoId(file))

    @Test
    fun selectingTheSameProfileKeepsItsLibraryUntilTheProfileChanges() = runBlocking {
        assertEquals(item, lookup()?.item)
        ProfileRepository.selectProfile(1)
        assertEquals(listOf(item), CloudLibraryRepository.uiState.value.items)
        ProfileRepository.selectProfile(2)
        assertTrue(CloudLibraryRepository.uiState.value.items.isEmpty())
        assertEquals("", DebridSettingsRepository.snapshot().torboxApiKey)
    }

    @Test
    fun signOutClearsCloudItemsWhenTheNextAccountUsesTheSameProfileNumber() = runBlocking {
        assertEquals(item, lookup()?.item)
        LocalAccountDataCleaner.wipe()
        ProfileRepository.selectProfile(1)
        assertEquals("", DebridSettingsRepository.snapshot().torboxApiKey)
        assertTrue(CloudLibraryRepository.uiState.value.items.isEmpty())
    }

    @Test
    fun failedStorageWipeStillClearsInMemoryItemsAndKeys() = runBlocking {
        assertEquals(item, lookup()?.item)
        assertFailsWith<IllegalStateException> {
            LocalAccountDataCleaner.wipePlatformStorage { error("Storage unavailable") }
        }
        assertEquals("", DebridSettingsRepository.uiState.value.torboxApiKey)
        assertTrue(CloudLibraryRepository.uiState.value.items.isEmpty())
    }

    @Test
    fun pendingRefreshCannotRepopulateTheLibraryAfterSignOut() = runBlocking {
        val resume = CompletableDeferred<Unit>()
        coEvery { api.listItems("first") } coAnswers {
            resume.await()
            Result.success(listOf(item))
        }
        val target = async(start = CoroutineStart.UNDISPATCHED) { lookup() }
        LocalAccountDataCleaner.wipe()
        ProfileRepository.selectProfile(1)
        resume.complete(Unit)
        assertNull(target.await())
        assertTrue(CloudLibraryRepository.uiState.value.items.isEmpty())
    }

    @Test
    fun playbackLinkFromAnEarlierSessionIsDiscarded() = runBlocking {
        val resume = CompletableDeferred<Unit>()
        coEvery { api.resolvePlayback("first", item, file) } coAnswers {
            resume.await()
            CloudLibraryPlaybackResult.Success("https://example.test/movie.mkv")
        }
        val playback = async(start = CoroutineStart.UNDISPATCHED) { CloudLibraryRepository.resolvePlayback(item, file) }
        ProfileRepository.selectProfile(2)
        ProfileRepository.selectProfile(1)
        resume.complete(Unit)
        assertEquals(CloudLibraryPlaybackResult.MissingCredentials, playback.await())
    }
}
