package com.nuvio.app.core.sync

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsBackupTest {
    @Test
    fun `plain backup strips forbidden secrets`() {
        val payload = buildJsonObject {
            put("theme", "dark")
            put("account_password", "never-export")
            put("refresh_token", "never-export")
            put("supabase_anon_key", "never-export")
            put("provider_api_key", "sensitive")
        }

        val archive = SettingsBackupSerializer.create(payload, includeSensitive = false, password = null)
        val serialized = SettingsBackupSerializer.serialize(archive)
        val parsed = SettingsBackupSerializer.parse(serialized, password = null)

        assertFalse("account_password" in parsed.payload!!)
        assertFalse("refresh_token" in parsed.payload!!)
        assertFalse("supabase_anon_key" in parsed.payload!!)
        assertFalse("provider_api_key" in parsed.payload!!)
        assertEquals(JsonPrimitive("dark"), parsed.payload!!["theme"])
    }

    @Test
    fun `imported plain archive cannot bypass sensitive field filtering`() {
        val archive = SettingsBackupArchive(
            payload = buildJsonObject {
                put("provider_api_key", "must-not-import-from-plain-backup")
                put("theme", "dark")
            },
        )

        val parsed = SettingsBackupSerializer.parse(
            SettingsBackupSerializer.serialize(archive),
            password = null,
        )

        assertFalse("provider_api_key" in parsed.payload!!)
        assertEquals(JsonPrimitive("dark"), parsed.payload!!["theme"])
    }

    @Test
    fun `encrypted backup may include provider credentials but never account secrets`() {
        val payload = buildJsonObject {
            put("provider_api_key", "keep-only-in-encrypted-backup")
            put("account_password", "never-export")
            put("session_token", "never-export")
        }

        val sanitized = SettingsBackupSerializer.sanitizePayload(payload, includeSensitive = true)

        assertEquals(JsonPrimitive("keep-only-in-encrypted-backup"), sanitized["provider_api_key"])
        assertFalse("account_password" in sanitized)
        assertFalse("session_token" in sanitized)
    }

    @Test
    fun `sensitive backup requires password`() {
        val payload = buildJsonObject { put("theme", "dark") }

        assertFailsWith<IllegalArgumentException> {
            SettingsBackupSerializer.create(payload, includeSensitive = true, password = null)
        }
    }

    @Test
    fun `archive format and version are validated`() {
        val invalid = SettingsBackupArchive(
            format = "other",
            version = 1,
            payload = buildJsonObject { put("theme", "dark") },
        )

        assertFailsWith<IllegalArgumentException> {
            SettingsBackupSerializer.serialize(invalid)
        }

        val oldVersion = invalid.copy(format = SETTINGS_BACKUP_FORMAT, version = 99)
        assertFailsWith<IllegalArgumentException> {
            SettingsBackupSerializer.serialize(oldVersion)
        }
    }

    @Test
    fun `sensitive encryption envelope is never serialized with plaintext`() {
        val archive = SettingsBackupArchive(
            includesSensitive = true,
            encryption = SettingsBackupEncryption(
                salt = "salt",
                iv = "iv",
                ciphertext = "ciphertext",
            ),
        )

        assertTrue(archive.includesSensitive)
        assertTrue(archive.payload == null)
    }
}
