package com.nuvio.app.features.profiles

import android.app.Application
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
import com.russhwolf.settings.SettingsInitializer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ProfileCreationTest {
    @Test
    fun failedProfileReadDoesNotOverwriteThePrimaryProfile() = withTestAccount { account ->
        ProfileRepository.pullProfiles()
        assertTrue(ProfileRepository.state.value.profiles.isEmpty())

        val created = ProfileRepository.createProfile(name = "New viewer", avatarColorHex = "#43A047", avatarId = "new-avatar")

        assertEquals(ProfileCreationResult.Failed, created)
        assertEquals(listOf(PrimaryProfile), account.profiles)
        assertEquals(0, account.pushCount)
    }

    @Test
    fun successfulRefreshAfterAFailedReadCreatesASeparateProfile() = withTestAccount { account ->
        ProfileRepository.pullProfiles()
        assertTrue(ProfileRepository.state.value.profiles.isEmpty())
        account.rejectProfileReads = false

        val created = ProfileRepository.createProfile(name = "New viewer", avatarColorHex = "#43A047", avatarId = "new-avatar")

        assertEquals(ProfileCreationResult.Created, created)
        assertEquals(listOf(PrimaryProfile, NewProfile), account.profiles)
        assertEquals(1, account.pushCount)
    }

    @Test
    fun newAccountShowsItsPrimaryProfile() = withTestAccount(emptyList()) { account ->
        account.rejectProfileReads = false

        ProfileRepository.pullProfiles()

        val state = ProfileRepository.state.value
        assertEquals(listOf(1 to "Profile 1"), state.profiles.map { it.profileIndex to it.name })
        assertEquals(1, state.activeProfile?.profileIndex)
        assertEquals(0, account.pushCount)
    }

    @Test
    fun newAccountCanLockItsPrimaryProfile() = withTestAccount(emptyList()) { account ->
        account.rejectProfileReads = false
        ProfileRepository.pullProfiles()

        val result = ProfileRepository.setPin(profileIndex = 1, pin = "1234")

        assertTrue(result.unlocked)
        assertEquals(listOf(NewAccountProfile.copy(pinEnabled = true)), account.profiles)
    }

    @Test
    fun creatingAProfileOnANewAccountKeepsItsPrimaryProfile() = withTestAccount(emptyList()) { account ->
        account.rejectProfileReads = false

        val created = ProfileRepository.createProfile(name = "New viewer", avatarColorHex = "#43A047", avatarId = "new-avatar")

        assertEquals(ProfileCreationResult.Created, created)
        assertEquals(listOf(NewAccountProfile, NewProfile), account.profiles)
        assertEquals(1, account.pushCount)
    }

    @Test
    fun creationReportsTheLimitWhenAnotherDeviceFillsTheLastSlot() {
        val profiles = (1..MAX_PROFILES).map { index ->
            PrimaryProfile.copy(profileIndex = index, name = "Viewer $index")
        }
        withTestAccount(profiles.dropLast(1)) { account ->
            account.rejectProfileReads = false
            ProfileRepository.pullProfiles()
            assertEquals(MAX_PROFILES - 1, ProfileRepository.state.value.profiles.size)
            account.addProfile(profiles.last())

            val created = ProfileRepository.createProfile(name = "New viewer", avatarColorHex = "#43A047")

            assertEquals(ProfileCreationResult.LimitReached, created)
            assertEquals(profiles, account.profiles)
            assertEquals(0, account.pushCount)
        }
    }

    @Test
    fun creationReportsWhenSignInIsRequired() = withTestAccount { account ->
        AuthRepository.prepareForServerSwitch().getOrThrow()

        val result = ProfileRepository.createProfile(name = "New viewer", avatarColorHex = "#43A047")

        assertEquals(ProfileCreationResult.SignInRequired, result)
        assertEquals(listOf(PrimaryProfile), account.profiles)
        assertEquals(0, account.pushCount)
    }

    @Test
    fun failedWriteLeavesTheExistingProfileUntouched() = withTestAccount { account ->
        account.rejectProfileReads = false
        account.rejectProfileWrites = true

        val result = ProfileRepository.createProfile(name = "New viewer", avatarColorHex = "#43A047")

        assertEquals(ProfileCreationResult.Failed, result)
        assertEquals(listOf(PrimaryProfile), account.profiles)
    }

    private fun withTestAccount(
        initialProfiles: List<NuvioProfile> = listOf(PrimaryProfile),
        test: suspend (TestAccount) -> Unit,
    ): Unit = runBlocking {
        assumeTrue(AppFeaturePolicy.customServerConnectionsEnabled)
        val context = RuntimeEnvironment.getApplication()
        AppInitializer.getInstance(context).initializeComponent(SettingsInitializer::class.java)
        AuthStorage.initialize(context)
        ProfileStorage.initialize(context)
        ServerConfigurationStorage.initialize(context)
        ProfileStorage.savePayload("")
        ProfileRepository.clearInMemory()

        val account = TestAccount(initialProfiles)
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
                AuthRepository.signInWithEmail("profiles@example.test", "test-password").getOrThrow()
                val auth = withTimeout(5_000) { AuthRepository.state.first { it is AuthState.Authenticated } }
                assertEquals(TestUserId, (auth as AuthState.Authenticated).userId)
                ProfileRepository.ensureLoaded(auth.userId)
                test(account)
            } finally {
                AuthRepository.prepareForServerSwitch().getOrThrow()
                SupabaseProvider.reset()
                ServerConfigurationRepository.useOfficial()
                ProfileRepository.clearInMemory()
            }
        }
    }

    private class TestAccount(initialProfiles: List<NuvioProfile>) : Dispatcher() {
        @Volatile var profiles = initialProfiles
            private set
        @Volatile var pushCount = 0
            private set
        @Volatile var rejectProfileReads = true
        @Volatile var rejectProfileWrites = false

        fun addProfile(profile: NuvioProfile) {
            profiles = profiles + profile
        }

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.requestUrl?.encodedPath
            if (path == "/auth/v1/token") {
                return json(
                    """{"access_token":"test-access","refresh_token":"test-refresh","expires_in":3600,"token_type":"bearer","user":$UserJson}""",
                )
            }
            if (request.getHeader("Authorization") != "Bearer test-access") {
                return json("""{"message":"Test session required"}""").setResponseCode(401)
            }
            return when (path) {
                "/auth/v1/user" -> json(UserJson)
                "/rest/v1/rpc/sync_pull_profiles" -> if (rejectProfileReads) {
                    json("""{"code":"XX000","message":"Profile read failed"}""").setResponseCode(500)
                } else {
                    json(Json.encodeToString(profiles))
                }
                "/rest/v1/rpc/sync_push_profiles" -> if (rejectProfileWrites) {
                    json("""{"code":"XX000","message":"Profile write failed"}""").setResponseCode(500)
                } else {
                    val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    val incoming = checkNotNull(body["p_profiles"]).jsonArray.map {
                        Json.decodeFromJsonElement(NuvioProfile.serializer(), it).copy(userId = TestUserId)
                    }
                    profiles = (profiles + incoming).associateBy { it.profileIndex }.values.sortedBy { it.profileIndex }
                    pushCount++
                    json("null")
                }
                "/rest/v1/rpc/set_profile_pin" -> {
                    val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    val index = checkNotNull(body["p_profile_id"]).jsonPrimitive.int
                    if (profiles.none { it.profileIndex == index }) {
                        json("""{"code":"P0001","message":"Profile not found for current user"}""").setResponseCode(400)
                    } else {
                        profiles = profiles.map { if (it.profileIndex == index) it.copy(pinEnabled = true) else it }
                        json("null")
                    }
                }
                else -> json("""{"message":"Unexpected test request"}""").setResponseCode(404)
            }
        }

        private fun json(body: String) = MockResponse()
            .setHeader("Content-Type", "application/json")
            .setBody(body)
    }

    private companion object {
        const val TestUserId = "00000000-0000-4000-8000-000000000015"
        const val UserJson = """{"id":"$TestUserId","aud":"authenticated","email":"profiles@example.test","created_at":"2026-01-01T00:00:00Z"}"""
        val PrimaryProfile = NuvioProfile(
            userId = TestUserId,
            profileIndex = 1,
            name = "Primary viewer",
            avatarId = "primary-avatar",
        )
        val NewAccountProfile = NuvioProfile(userId = TestUserId, profileIndex = 1, name = "Profile 1")
        val NewProfile = NuvioProfile(
            userId = TestUserId,
            profileIndex = 2,
            name = "New viewer",
            avatarColorHex = "#43A047",
            avatarId = "new-avatar",
        )
    }
}
