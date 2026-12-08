package com.nuvio.app.features.downloads

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class DownloadsSettings(
    val engine: DownloadEngine = DownloadEngine.BuiltIn,
    val abdmIntegrationUrl: String = DownloadsSettingsRepository.DefaultAbdmUrl,
    val abdmApiKey: String = "",
    val folderUri: String? = null,
    val folderLabel: String? = null,
    val scanExternalFiles: Boolean = true,
) {
    val normalizedAbdmUrl: String
        get() = normalizeAbdmBaseUrl(abdmIntegrationUrl)

    val hasFolder: Boolean
        get() = !folderUri.isNullOrBlank()
}

/**
 * Download preferences shared by the download pipeline and the settings page.
 * The engine is global (not per item) so "Download" keeps using the last choice.
 */
object DownloadsSettingsRepository {
    const val DefaultAbdmUrl = "http://127.0.0.1:15151"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _uiState = MutableStateFlow(DownloadsSettings())
    val uiState: StateFlow<DownloadsSettings> = _uiState.asStateFlow()

    private var hasLoaded = false

    fun ensureLoaded() {
        if (hasLoaded) return
        hasLoaded = true
        val payload = DownloadsSettingsStorage.loadPayload().orEmpty().trim()
        if (payload.isEmpty()) {
            _uiState.value = DownloadsSettings()
            return
        }
        _uiState.value = runCatching {
            json.decodeFromString<DownloadsSettings>(payload)
        }.getOrDefault(DownloadsSettings())
    }

    fun onProfileChanged() {
        hasLoaded = false
        ensureLoaded()
    }

    fun setEngine(engine: DownloadEngine) = update { it.copy(engine = engine) }

    fun setAbdmIntegrationUrl(url: String) = update { it.copy(abdmIntegrationUrl = url) }

    fun setAbdmApiKey(apiKey: String) = update { it.copy(abdmApiKey = apiKey) }

    fun setFolder(uri: String?, label: String?) = update {
        it.copy(
            folderUri = uri?.takeIf(String::isNotBlank),
            folderLabel = label?.takeIf(String::isNotBlank),
        )
    }

    fun setScanExternalFiles(enabled: Boolean) = update { it.copy(scanExternalFiles = enabled) }

    private fun update(transform: (DownloadsSettings) -> DownloadsSettings) {
        ensureLoaded()
        val next = transform(_uiState.value)
        if (next == _uiState.value) return
        _uiState.value = next
        persist(next)
    }

    private fun persist(settings: DownloadsSettings) {
        runCatching {
            DownloadsSettingsStorage.savePayload(json.encodeToString(settings))
        }
    }
}
