package com.nuvio.app.features.downloads

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

private var externalDownloadManagersContext: Context? = null

internal fun initializeExternalDownloadManagers(context: Context) {
    externalDownloadManagersContext = context.applicationContext
}

internal actual object ExternalDownloadManagers {
    private val abdmPackages = listOf(
        "com.abdownloadmanager.android",
        "com.abdownloadmanager.mobile",
    )
    private val oneDmPackages = listOf(
        "idm.internet.download.manager",
        "idm.internet.download.manager.plus",
    )
    private val admPackages = listOf(
        "com.dv.adm",
        "com.dv.adm.pay",
    )

    private val pingClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    actual fun isAvailable(engine: DownloadEngine): Boolean = when (engine) {
        DownloadEngine.BuiltIn -> true
        DownloadEngine.SystemChooser -> true
        DownloadEngine.AbDownloadManager -> installedPackage(abdmPackages) != null
        DownloadEngine.OneDm -> installedPackage(oneDmPackages) != null
        DownloadEngine.Adm -> installedPackage(admPackages) != null
    }

    actual fun launch(engine: DownloadEngine, url: String, fileName: String?): Boolean {
        val context = externalDownloadManagersContext ?: return false
        if (url.isBlank()) return false
        val intents = when (engine) {
            DownloadEngine.BuiltIn -> return false
            DownloadEngine.SystemChooser -> listOf(systemChooserIntent(url, fileName))
            DownloadEngine.AbDownloadManager -> externalIntents(url, fileName, installedPackage(abdmPackages))
            DownloadEngine.OneDm -> externalIntents(url, fileName, installedPackage(oneDmPackages))
            DownloadEngine.Adm -> externalIntents(url, fileName, installedPackage(admPackages))
        }.filterNotNull()

        return intents.any { intent ->
            runCatching {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
        }
    }

    actual suspend fun pingAbdm(baseUrl: String, apiKey: String): AbdmPingResult {
        val normalized = normalizeAbdmBaseUrl(baseUrl)
        if (normalized.isEmpty()) {
            return AbdmPingResult.Failure("Missing integration URL")
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                val requestBuilder = Request.Builder()
                    .url("$normalized/ping")
                    .post(ByteArray(0).toRequestBody(null))
                apiKey.trim().takeIf { it.isNotEmpty() }?.let { key ->
                    requestBuilder.header("X-Api-Key", key)
                }
                pingClient.newCall(requestBuilder.build()).execute().use { response ->
                    val body = response.body?.string().orEmpty().trim()
                    when {
                        !response.isSuccessful -> AbdmPingResult.Failure(
                            buildString {
                                append("HTTP ")
                                append(response.code)
                                if (body.isNotEmpty()) {
                                    append(": ")
                                    append(body.take(140))
                                }
                            },
                        )
                        body.contains("pong", ignoreCase = true) -> AbdmPingResult.Success(body)
                        else -> AbdmPingResult.Failure(body.take(140).ifEmpty { "Unexpected response" })
                    }
                }
            }.getOrElse { error ->
                AbdmPingResult.Failure(error.message ?: "Connection failed")
            }
        }
    }

    private fun installedPackage(candidates: List<String>): String? {
        val context = externalDownloadManagersContext ?: return null
        return candidates.firstOrNull { packageName ->
            runCatching {
                context.packageManager.getPackageInfo(packageName, 0)
                true
            }.getOrDefault(false)
        }
    }

    /**
     * Both known manager families expose an "add download" activity that accepts a
     * plain URL through ACTION_SEND. ACTION_VIEW is tried first because some builds
     * only register that one.
     */
    private fun externalIntents(url: String, fileName: String?, packageName: String?): List<Intent?> {
        if (packageName == null) return emptyList()
        val uri = Uri.parse(url)
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            data = uri
            setPackage(packageName)
        }
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
            if (!fileName.isNullOrBlank()) {
                putExtra(Intent.EXTRA_TITLE, fileName)
            }
            setPackage(packageName)
        }
        return listOf(viewIntent, sendIntent)
    }

    private fun systemChooserIntent(url: String, fileName: String?): Intent {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
            if (!fileName.isNullOrBlank()) {
                putExtra(Intent.EXTRA_TITLE, fileName)
            }
        }
        return Intent.createChooser(sendIntent, null)
    }
}
