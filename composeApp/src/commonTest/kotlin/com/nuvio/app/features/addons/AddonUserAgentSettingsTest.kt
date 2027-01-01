package com.nuvio.app.features.addons

import com.nuvio.app.core.build.appUserAgent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AddonUserAgentSettingsTest {
    @Test
    fun `appends suffix to the base user agent unchanged`() {
        assertEquals("BaseApp/3.4.5/broomstick", addonUserAgentWithSuffix("BaseApp/3.4.5", "broomstick"))
    }

    @Test
    fun `blank suffix leaves the default user agent to the http client`() {
        assertNull(addonUserAgentWithSuffix("BaseApp/3.4.5", ""))
        assertNull(addonUserAgentWithSuffix("BaseApp/3.4.5", "   "))
    }

    @Test
    fun `suffix is trimmed`() {
        assertEquals("BaseApp/3.4.5/broom stick", addonUserAgentWithSuffix("BaseApp/3.4.5", "  broom stick "))
    }

    @Test
    fun `override extends the app user agent only while a suffix is set`() {
        try {
            AddonUserAgentSettingsRepository.setSuffix("broomstick")
            assertEquals("$appUserAgent/broomstick", AddonUserAgentSettingsRepository.userAgentOverride())
            AddonUserAgentSettingsRepository.setSuffix("")
            assertNull(AddonUserAgentSettingsRepository.userAgentOverride())
        } finally {
            AddonUserAgentSettingsRepository.setSuffix("")
        }
    }

    @Test
    fun `sanitize drops characters invalid in header values`() {
        assertEquals("brmstick", sanitizeAddonUserAgentSuffix("bröömstick\n\t"))
        assertEquals("a-b_c (1.0)", sanitizeAddonUserAgentSuffix("a-b_c (1.0)"))
    }

    @Test
    fun `sanitize caps suffix length`() {
        val limit = MAX_ADDON_USER_AGENT_SUFFIX_LENGTH
        assertEquals("a".repeat(limit), sanitizeAddonUserAgentSuffix("a".repeat(limit + 50)))
        assertEquals("a".repeat(limit), sanitizeAddonUserAgentSuffix("ö".repeat(10) + "a".repeat(limit)))
    }

    @Test
    fun `clearing local state resets suffix`() {
        try {
            AddonUserAgentSettingsRepository.setSuffix("broomstick")
            AddonUserAgentSettingsRepository.clearLocalState()
            assertEquals("", AddonUserAgentSettingsRepository.suffix.value)
        } finally {
            // Storage is wiped by the platform cleaner, not clearLocalState; don't leak the value to other tests.
            AddonUserAgentSettingsRepository.setSuffix("")
        }
    }
}
