package com.nuvio.app.features.updater

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.updates_archive_installed_unreadable
import nuvio.composeapp.generated.resources.updates_archive_not_newer
import nuvio.composeapp.generated.resources.updates_archive_other_app
import nuvio.composeapp.generated.resources.updates_archive_other_signer
import nuvio.composeapp.generated.resources.updates_archive_unreadable
import nuvio.composeapp.generated.resources.updates_archive_unsigned
import nuvio.composeapp.generated.resources.updates_download_failed
import nuvio.composeapp.generated.resources.updates_download_failed_http
import nuvio.composeapp.generated.resources.updates_downloaded_file_missing
import nuvio.composeapp.generated.resources.updates_empty_download_body
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jetbrains.compose.resources.getString
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

object AndroidAppUpdaterPlatform {
    private const val preferencesName = "nuvio_updater"
    private const val ignoredTagKey = "ignored_release_tag"
    private const val updateChannelKey = "update_channel"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(false)
        .build()

    private var appContext: Context? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    fun getSupportedAbis(): List<String> = Build.SUPPORTED_ABIS?.toList().orEmpty()

    fun isDebugBuild(): Boolean {
        val context = appContext ?: return false
        return context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    }

    fun getIgnoredTag(): String? =
        preferences().getString(ignoredTagKey, null)

    fun setIgnoredTag(tag: String?) {
        preferences().edit().apply {
            if (tag == null) remove(ignoredTagKey) else putString(ignoredTagKey, tag)
        }.apply()
    }

    fun getUpdateChannel(): String? = preferences().getString(updateChannelKey, null)

    fun setUpdateChannel(channel: String) {
        preferences().edit().putString(updateChannelKey, channel).apply()
    }

    fun deleteDownloadedApk(path: String) {
        File(path).delete()
    }

    suspend fun downloadApk(
        assetUrl: String,
        assetName: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ): Result<String> = downloadApkWithClient(assetUrl, assetName, onProgress, httpClient)

    // Testable transport; the HTTPS policy is enforced even with an injected TLS trust store.
    internal suspend fun downloadApkWithClient(
        assetUrl: String,
        assetName: String,
        onProgress: (Long, Long?) -> Unit,
        client: OkHttpClient,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(assetUrl).build()
            require(request.url.isHttps) { getString(Res.string.updates_download_failed) }
            val context = requireContext()
            val safeName = assetName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val destination = File(File(context.cacheDir, "updates"), safeName)
            val directory = requireNotNull(destination.parentFile)
            directory.mkdirs()
            val partial = File.createTempFile("update-", ".part", directory)
            try {
                val secureClient = if (client.followSslRedirects) client.newBuilder().followSslRedirects(false).build() else client
                secureClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        error(runBlocking { getString(Res.string.updates_download_failed_http, response.code) })
                    }

                    val body = response.body ?: error(runBlocking { getString(Res.string.updates_empty_download_body) })
                    val totalBytes = body.contentLength().takeIf { it > 0L }
                    body.byteStream().use { input ->
                        FileOutputStream(partial).use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var downloadedBytes = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                currentCoroutineContext().ensureActive()
                                if (read <= 0) break
                                output.write(buffer, 0, read)
                                downloadedBytes += read
                                onProgress(downloadedBytes, totalBytes)
                            }
                            output.flush()
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                if (!partial.renameTo(destination)) error(getString(Res.string.updates_download_failed))
            } finally {
                partial.delete()
            }

            destination.absolutePath
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        val context = appContext ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                context.packageManager.canRequestPackageInstalls()
            } catch (_: SecurityException) {
            
                true
            }
        } else {
            true
        }
    }

    fun openUnknownSourcesSettings() {
        val context = appContext ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun installDownloadedApk(path: String): Result<Unit> = runCatching {
        val context = requireContext()
        val apkFile = File(path)
        check(apkFile.exists()) { runBlocking { getString(Res.string.updates_downloaded_file_missing) } }
        UpdateArchiveCheck.check(context, apkFile.path)?.let { problem ->
            apkFile.delete()
            error(
                runBlocking {
                    getString(
                        when (problem) {
                            UpdateArchiveProblem.Unreadable -> Res.string.updates_archive_unreadable
                            UpdateArchiveProblem.Unsigned -> Res.string.updates_archive_unsigned
                            UpdateArchiveProblem.InstalledUnreadable -> Res.string.updates_archive_installed_unreadable
                            UpdateArchiveProblem.OtherApp -> Res.string.updates_archive_other_app
                            UpdateArchiveProblem.NotNewer -> Res.string.updates_archive_not_newer
                            UpdateArchiveProblem.OtherSigner -> Res.string.updates_archive_other_signer
                        },
                    )
                },
            )
        }

        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )

        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(apkUri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        context.startActivity(intent)
    }

    private fun preferences() = requireContext().getSharedPreferences(preferencesName, Context.MODE_PRIVATE)

    private fun requireContext(): Context =
        requireNotNull(appContext) { "AndroidAppUpdaterPlatform.initialize must be called before use." }
}
