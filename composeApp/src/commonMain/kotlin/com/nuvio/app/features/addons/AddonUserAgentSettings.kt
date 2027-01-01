package com.nuvio.app.features.addons

import com.nuvio.app.core.build.appUserAgent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Device-local User-Agent suffix for addon protocol requests.
 *
 * Not profile-scoped and not synced. Like the P2P settings, it is cleared on sign-out.
 */
internal object AddonUserAgentSettingsRepository {
    private val _suffix = MutableStateFlow("")
    val suffix: StateFlow<String> = _suffix.asStateFlow()

    private var hasLoaded = false

    fun ensureLoaded() {
        if (hasLoaded) return
        hasLoaded = true
        _suffix.value = sanitizeAddonUserAgentSuffix(AddonUserAgentSettingsStorage.loadSuffix().orEmpty())
    }

    fun clearLocalState() {
        hasLoaded = false
        _suffix.value = ""
    }

    fun setSuffix(suffix: String) {
        ensureLoaded()
        val sanitized = sanitizeAddonUserAgentSuffix(suffix)
        if (_suffix.value == sanitized) return
        _suffix.value = sanitized
        AddonUserAgentSettingsStorage.saveSuffix(sanitized)
    }

    /**
     * The User-Agent to send with addon protocol requests when the user set a suffix, or null to
     * leave the platform client's default [appUserAgent] in place.
     */
    fun userAgentOverride(): String? {
        ensureLoaded()
        return addonUserAgentWithSuffix(baseUserAgent = appUserAgent, suffix = _suffix.value)
    }
}

internal const val MAX_ADDON_USER_AGENT_SUFFIX_LENGTH = 200

/** [baseUserAgent] followed by [suffix], or null when there is no suffix to add. */
internal fun addonUserAgentWithSuffix(baseUserAgent: String, suffix: String): String? {
    val trimmed = suffix.trim()
    return if (trimmed.isEmpty()) null else "$baseUserAgent/$trimmed"
}

/** Keeps only characters both OkHttp and NSURLSession accept in a header value, up to the length limit. */
internal fun sanitizeAddonUserAgentSuffix(suffix: String): String =
    suffix.filter { it in ' '..'~' }.take(MAX_ADDON_USER_AGENT_SUFFIX_LENGTH)

internal expect object AddonUserAgentSettingsStorage {
    fun loadSuffix(): String?
    fun saveSuffix(suffix: String)
}
