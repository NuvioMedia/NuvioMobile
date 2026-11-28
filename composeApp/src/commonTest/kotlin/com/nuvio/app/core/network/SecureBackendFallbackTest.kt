package com.nuvio.app.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecureBackendFallbackTest {
    private val primary = "https://api.example.test"
    private val fallback = "https://backup.example.test"

    @Test
    fun preservesPathAndQueryOnConfiguredHttpsFallback() {
        assertEquals("$fallback/rest/v1/items?select=id", secureBackendFallbackUrl(primary, fallback, "$primary/rest/v1/items?select=id"))
        assertEquals("$fallback?select=id", secureBackendFallbackUrl(primary, fallback, "$primary?select=id"))
        assertEquals(fallback, secureBackendFallbackUrl(primary, fallback, primary))
    }

    @Test
    fun rejectsInsecureOrAmbiguousBackend() {
        assertTrue(isSecureBackendBase(primary))
        for (base in listOf("", "http://backup.example.test", "https://user@backup.example.test", "https://backup.example.test?x=1", "https://backup.example.test#fragment")) {
            assertFalse(isSecureBackendBase(base), base)
            assertNull(secureBackendFallbackUrl(primary, base, "$primary/rest/v1/items"))
        }
        assertNull(secureBackendFallbackUrl("http://api.example.test", fallback, "http://api.example.test/rest"))
    }

    @Test
    fun rejectsHostAndPathPrefixCollisions() {
        for (request in listOf("$primary.evil.test/rest", "$primary:8443/rest", "$primary@evil.test/rest", "$primary//evil.test", "$primary/rest#fragment")) {
            assertNull(secureBackendFallbackUrl(primary, fallback, request), request)
        }
        assertNull(secureBackendFallbackUrl("$primary/base", "$fallback/base", "$primary/base-other/rest"))
        assertEquals("$fallback/base/rest", secureBackendFallbackUrl("$primary/base", "$fallback/base", "$primary/base/rest"))
    }
}
