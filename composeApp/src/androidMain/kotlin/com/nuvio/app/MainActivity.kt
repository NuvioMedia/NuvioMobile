package com.nuvio.app

import android.app.KeyguardManager
import android.content.DialogInterface
import android.content.Intent
import android.content.res.Configuration
import android.hardware.biometrics.BiometricPrompt
import android.hardware.fingerprint.FingerprintManager
import android.os.Build
import android.os.CancellationSignal
import com.nuvio.app.features.audiosync.AudioSyncFallback
import com.nuvio.app.features.autosync.AutoSyncPreferencesAndroid
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.auth.AuthStorage
import com.nuvio.app.core.network.ServerConfigurationStorage
import com.nuvio.app.core.diagnostics.SentryInitializer
import com.nuvio.app.core.diagnostics.DebugLogCapture
import com.nuvio.app.core.deeplink.handleAppUrl
import com.nuvio.app.core.storage.PlatformLocalAccountDataCleaner
import com.nuvio.app.core.sync.SyncClientIdentityStorage
import com.nuvio.app.features.addons.AddonHttpClientProvider
import com.nuvio.app.features.addons.AddonStorage
import com.nuvio.app.features.collection.CollectionMobileSettingsStorage
import com.nuvio.app.features.collection.CollectionStorage
import com.nuvio.app.features.debrid.DebridSettingsStorage
import com.nuvio.app.features.downloads.DownloadsLiveStatusPlatform
import com.nuvio.app.features.downloads.DownloadsPlatformDownloader
import com.nuvio.app.features.downloads.DownloadsStorage
import com.nuvio.app.features.library.LibraryDisplaySettingsStorage
import com.nuvio.app.features.membership.MemberAssetStorage
import com.nuvio.app.features.calendar.CalendarStorage
import com.nuvio.app.features.library.LibraryStorage
import com.nuvio.app.features.details.MetaScreenSettingsStorage
import com.nuvio.app.features.home.HomeCatalogSettingsStorage
import com.nuvio.app.features.mdblist.MdbListSettingsStorage
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationPlatform
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationsStorage
import com.nuvio.app.features.player.PlayerSettingsStorage
import com.nuvio.app.features.player.PlayerTrackPreferenceStorage
import com.nuvio.app.features.player.highestSupportedMode
import com.nuvio.app.features.player.ExternalPlayerPlatform
import com.nuvio.app.features.player.SubtitleFileCache
import com.nuvio.app.features.player.PlayerPictureInPictureManager
import com.nuvio.app.features.player.PipRemoteActionReceiver
import com.nuvio.app.features.p2p.P2pSettingsStorage
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.plugins.PluginStorage
import com.nuvio.app.features.profiles.AvatarStorage
import com.nuvio.app.features.profiles.ProfilePinCacheStorage
import com.nuvio.app.features.profiles.ProfileStorage
import com.nuvio.app.features.details.SeasonViewModeStorage
import com.nuvio.app.features.search.DiscoverSelectionStorage
import com.nuvio.app.features.search.SearchHistoryStorage
import com.nuvio.app.features.settings.SentrySettingsStorage
import com.nuvio.app.features.settings.AppIconPlatform
import com.nuvio.app.features.settings.BiometricUnlockSettingsRepository
import com.nuvio.app.features.settings.BiometricUnlockSettingsStorage
import com.nuvio.app.features.settings.ThemeSettingsStorage
import com.nuvio.app.features.trakt.TraktAuthStorage
import com.nuvio.app.features.trakt.TraktCommentsStorage
import com.nuvio.app.features.trakt.TraktLibraryStorage
import com.nuvio.app.features.trakt.TraktSettingsStorage
import com.nuvio.app.features.mdblist.PlatformMdbListAuthPersistence
import com.nuvio.app.features.mdblist.PlatformMdbListSyncStorage
import com.nuvio.app.features.servers.ServerStorage
import com.nuvio.app.features.simkl.SimklAuthStorage
import com.nuvio.app.features.simkl.SimklSyncStorage
import com.nuvio.app.features.tmdb.TmdbSettingsStorage
import com.nuvio.app.features.updater.AndroidAppUpdaterPlatform
import com.nuvio.app.core.ui.CardDepthStyleStorage
import com.nuvio.app.core.ui.PosterCardStyleStorage
import com.nuvio.app.core.poster.CustomPosterUrlStorage
import com.nuvio.app.features.usenet.UsenetPlatform
import com.nuvio.app.features.watched.WatchedStorage
import com.nuvio.app.features.streams.StreamLinkCacheStorage
import com.nuvio.app.features.streams.StreamBadgeSettingsStorage
import com.nuvio.app.features.streams.BingeGroupCacheStorage
import com.nuvio.app.features.watchprogress.ContinueWatchingEnrichmentStorage
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesStorage
import com.nuvio.app.features.watchprogress.ResumePromptStorage
import com.nuvio.app.features.watchprogress.WatchProgressStorage
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.app_unlock_description
import nuvio.composeapp.generated.resources.app_unlock_device_lock_missing
import nuvio.composeapp.generated.resources.app_unlock_disable_and_continue
import nuvio.composeapp.generated.resources.app_unlock_retry
import nuvio.composeapp.generated.resources.app_unlock_title
import org.jetbrains.compose.resources.stringResource

open class MainActivity : AppCompatActivity() {
    private var pipRemoteActionReceiver: PipRemoteActionReceiver? = null
    private var appUnlockRequired by mutableStateOf(false)
    private var appUnlocked by mutableStateOf(true)
    private var appUnlockMessage by mutableStateOf<String?>(null)
    private var deviceLockMissing by mutableStateOf(false)
    private var unlockPromptInProgress = false

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge(
            navigationBarStyle = SystemBarStyle.dark(
                scrim = 0xFF020404.toInt(),
            ),
        )
        ThemeSettingsStorage.initialize(applicationContext)
        AppIconPlatform.initialize(applicationContext)
        BiometricUnlockSettingsStorage.initialize(applicationContext)
        BiometricUnlockSettingsRepository.ensureLoaded()
        SentrySettingsStorage.initialize(applicationContext)
        DebugLogCapture.initialize()
        SentryInitializer.start(application)
        super.onCreate(savedInstanceState)
        AutoSyncPreferencesAndroid.initialize(applicationContext) // AutoSync hook
        AudioSyncFallback.initialize(applicationContext)
        window.setBackgroundDrawableResource(R.color.nuvio_background)
        pipRemoteActionReceiver = PipRemoteActionReceiver.register(this)
        SyncClientIdentityStorage.initialize(applicationContext)
        AddonHttpClientProvider.initialize(applicationContext)
        AddonStorage.initialize(applicationContext)
        AuthStorage.initialize(applicationContext)
        ServerConfigurationStorage.initialize(applicationContext)
        LibraryStorage.initialize(applicationContext)
        WatchedStorage.initialize(applicationContext)
        MetaScreenSettingsStorage.initialize(applicationContext)
        com.nuvio.app.features.shuffle.EpisodeShuffleStorage.initialize(applicationContext)
        HomeCatalogSettingsStorage.initialize(applicationContext)
        PlayerSettingsStorage.initialize(applicationContext)
        PlayerTrackPreferenceStorage.initialize(applicationContext)
        P2pSettingsStorage.initialize(applicationContext)
        P2pStreamingEngine.initialize(applicationContext)
        UsenetPlatform.initialize(applicationContext)
        ExternalPlayerPlatform.initialize(applicationContext)
        SubtitleFileCache.initialize(applicationContext)
        ProfileStorage.initialize(applicationContext)
        AvatarStorage.initialize(applicationContext)
        ProfilePinCacheStorage.initialize(applicationContext)
        MemberAssetStorage.initialize(applicationContext)
        DiscoverSelectionStorage.initialize(applicationContext)
        SearchHistoryStorage.initialize(applicationContext)
        SeasonViewModeStorage.initialize(applicationContext)
        PosterCardStyleStorage.initialize(applicationContext)
        CustomPosterUrlStorage.initialize(applicationContext)
        CardDepthStyleStorage.initialize(applicationContext)
        DebridSettingsStorage.initialize(applicationContext)
        TmdbSettingsStorage.initialize(applicationContext)
        MdbListSettingsStorage.initialize(applicationContext)
        TraktAuthStorage.initialize(applicationContext)
        TraktCommentsStorage.initialize(applicationContext)
        TraktLibraryStorage.initialize(applicationContext)
        TraktSettingsStorage.initialize(applicationContext)
        PlatformMdbListAuthPersistence.initialize(applicationContext)
        ServerStorage.initialize(applicationContext)
        PlatformMdbListSyncStorage.initialize(applicationContext)
        SimklAuthStorage.initialize(applicationContext)
        SimklSyncStorage.initialize(applicationContext)
        LibraryDisplaySettingsStorage.initialize(applicationContext)
        ContinueWatchingPreferencesStorage.initialize(applicationContext)
        ResumePromptStorage.initialize(applicationContext)
        ContinueWatchingEnrichmentStorage.initialize(applicationContext)
        EpisodeReleaseNotificationsStorage.initialize(applicationContext)
        CalendarStorage.initialize(applicationContext)
        WatchProgressStorage.initialize(applicationContext)
        StreamLinkCacheStorage.initialize(applicationContext)
        StreamBadgeSettingsStorage.initialize(applicationContext)
        BingeGroupCacheStorage.initialize(applicationContext)
        PluginStorage.initialize(applicationContext)
        CollectionMobileSettingsStorage.initialize(applicationContext)
        CollectionStorage.initialize(applicationContext)
        DownloadsStorage.initialize(applicationContext)
        DownloadsPlatformDownloader.initialize(applicationContext)
        DownloadsLiveStatusPlatform.initialize(applicationContext)
        AndroidAppUpdaterPlatform.initialize(applicationContext)
        PlatformLocalAccountDataCleaner.initialize(applicationContext)
        EpisodeReleaseNotificationPlatform.initialize(applicationContext)
        EpisodeReleaseNotificationPlatform.bindActivity(this)
        handleIncomingAppIntent(intent)

        appUnlockRequired = BiometricUnlockSettingsRepository.isSupported &&
            BiometricUnlockSettingsRepository.enabled.value
        appUnlocked = !appUnlockRequired ||
            (savedInstanceState != null && unlockedThisProcess)
        if (appUnlocked) unlockedThisProcess = true
        if (appUnlockRequired && !appUnlocked) {
            deviceLockMissing = !isDeviceLockConfigured()
        }

        setContent {
            if (appUnlockRequired && !appUnlocked) {
                AppEnvironment {
                    AppUnlockScreen(
                        message = appUnlockMessage,
                        deviceLockMissing = deviceLockMissing,
                        onRetry = ::startAppUnlock,
                        onDisableAndContinue = ::disableAppUnlockAndContinue,
                    )
                }
            } else {
                App()
            }
        }
        if (appUnlockRequired && !appUnlocked && !deviceLockMissing) {
            window.decorView.post(::startAppUnlock)
        }
        requestMaximumDisplayRefreshRate()
    }

    override fun onResume() {
        super.onResume()
        requestMaximumDisplayRefreshRate()
    }

    private fun requestMaximumDisplayRefreshRate() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val mode = window.decorView.display.highestSupportedMode() ?: return
        val attributes = window.attributes
        if (attributes.preferredDisplayModeId == mode.modeId) return
        attributes.preferredDisplayModeId = mode.modeId
        window.attributes = attributes
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingAppIntent(intent)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_DEVICE_CREDENTIAL) return
        unlockPromptInProgress = false
        if (resultCode == RESULT_OK) {
            appUnlockMessage = null
            unlockedThisProcess = true
            appUnlocked = true
        } else {
            appUnlockMessage = getString(R.string.app_unlock_prompt_failed)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        PlayerPictureInPictureManager.onUserLeaveHint(this)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        PlayerPictureInPictureManager.onPictureInPictureModeChanged(this, isInPictureInPictureMode)
    }

    override fun onDestroy() {
        EpisodeReleaseNotificationPlatform.unbindActivity(this)
        val receiver = pipRemoteActionReceiver
        if (receiver != null) {
            runCatching { unregisterReceiver(receiver) }
            pipRemoteActionReceiver = null
        }
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        if (EpisodeReleaseNotificationPlatform.handlePermissionRequestResult(requestCode, grantResults)) {
            return
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    private fun handleIncomingAppIntent(intent: Intent?) {
        val appUrl = (intent?.dataString ?: intent?.getStringExtra(LinkActivity.EXTRA_LINK))?.trim().orEmpty()
        if (appUrl.isBlank()) return
        handleAppUrl(appUrl)
    }

    @Suppress("DEPRECATION")
    private fun startAppUnlock() {
        if (!appUnlockRequired || appUnlocked || unlockPromptInProgress) return
        if (!isDeviceLockConfigured()) {
            deviceLockMissing = true
            appUnlockMessage = null
            return
        }
        deviceLockMissing = false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            appUnlockMessage = getString(R.string.app_unlock_prompt_failed)
            return
        }
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P && !hasEnrolledFingerprint()) {
            launchDeviceCredentialConfirmation()
            return
        }

        unlockPromptInProgress = true
        appUnlockMessage = null
        val builder = BiometricPrompt.Builder(this)
            .setTitle(getString(R.string.app_name))
            .setSubtitle(getString(R.string.app_unlock_prompt_subtitle))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setDeviceCredentialAllowed(true)
        } else {
            builder.setNegativeButton(
                getString(R.string.app_unlock_prompt_use_device_lock),
                mainExecutor,
                DialogInterface.OnClickListener { _, _ -> launchDeviceCredentialConfirmation() },
            )
        }

        builder.build().authenticate(
            CancellationSignal(),
            mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    unlockPromptInProgress = false
                    appUnlockMessage = null
                    unlockedThisProcess = true
                    appUnlocked = true
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    if (errorCode == BiometricPrompt.BIOMETRIC_ERROR_NEGATIVE_BUTTON &&
                        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                    ) {
                        unlockPromptInProgress = false
                        return
                    }
                    unlockPromptInProgress = false
                    appUnlockMessage = errString?.toString() ?: getString(R.string.app_unlock_prompt_failed)
                }
            },
        )
    }

    @Suppress("DEPRECATION")
    private fun launchDeviceCredentialConfirmation() {
        val keyguard = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        val confirmationIntent = keyguard.createConfirmDeviceCredentialIntent(
            getString(R.string.app_name),
            getString(R.string.app_unlock_prompt_subtitle),
        )
        if (confirmationIntent == null) {
            unlockPromptInProgress = false
            deviceLockMissing = true
            appUnlockMessage = null
            return
        }
        unlockPromptInProgress = false
        startActivityForResult(confirmationIntent, REQUEST_DEVICE_CREDENTIAL)
    }

    private fun isDeviceLockConfigured(): Boolean =
        (getSystemService(KEYGUARD_SERVICE) as KeyguardManager).isDeviceSecure

    @Suppress("DEPRECATION")
    private fun hasEnrolledFingerprint(): Boolean {
        val manager = getSystemService(FINGERPRINT_SERVICE) as FingerprintManager
        return manager.isHardwareDetected && manager.hasEnrolledFingerprints()
    }

    private fun disableAppUnlockAndContinue() {
        BiometricUnlockSettingsRepository.setEnabled(false)
        appUnlockRequired = false
        appUnlockMessage = null
        appUnlocked = true
        unlockedThisProcess = true
    }

    private companion object {
        const val REQUEST_DEVICE_CREDENTIAL = 8042
        var unlockedThisProcess = false
    }
}

@androidx.compose.runtime.Composable
private fun AppUnlockScreen(
    message: String?,
    deviceLockMissing: Boolean,
    onRetry: () -> Unit,
    onDisableAndContinue: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(Res.string.app_unlock_title),
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                text = when {
                    deviceLockMissing -> stringResource(Res.string.app_unlock_device_lock_missing)
                    !message.isNullOrBlank() -> message
                    else -> stringResource(Res.string.app_unlock_description)
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = onRetry) {
                Text(stringResource(Res.string.app_unlock_retry))
            }
            if (deviceLockMissing) {
                TextButton(onClick = onDisableAndContinue) {
                    Text(stringResource(Res.string.app_unlock_disable_and_continue))
                }
            }
        }
    }
}
