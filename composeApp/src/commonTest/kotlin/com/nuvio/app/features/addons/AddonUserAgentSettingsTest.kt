package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AddonUserAgentSettingsTest {
    @Test
    fun `default user agent identifies Nuvio`() {
        assertEquals("Nuvio/3.4.5", nuvioUserAgent("3.4.5"))
    }

    @Test
    fun `blank version falls back to dev`() {
        assertEquals("Nuvio/dev", nuvioUserAgent(""))
        assertEquals("Nuvio/dev/broomstick", addonUserAgentWithSuffix("", "broomstick"))
    }

    @Test
    fun `appends suffix to default user agent`() {
        assertEquals("Nuvio/3.4.5/broomstick", addonUserAgentWithSuffix("3.4.5", "broomstick"))
    }

    @Test
    fun `blank suffix leaves the default user agent to the http client`() {
        assertNull(addonUserAgentWithSuffix("3.4.5", ""))
        assertNull(addonUserAgentWithSuffix("3.4.5", "   "))
    }

    @Test
    fun `suffix is trimmed`() {
        assertEquals("Nuvio/3.4.5/broom stick", addonUserAgentWithSuffix("3.4.5", "  broom stick "))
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
