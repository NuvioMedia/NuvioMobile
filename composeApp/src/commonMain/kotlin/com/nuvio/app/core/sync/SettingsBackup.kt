package com.nuvio.app.core.sync

import androidx.compose.runtime.Composable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

const val SETTINGS_BACKUP_FORMAT = "nuvio-settings-backup"
const val SETTINGS_BACKUP_VERSION = 1
const val SETTINGS_BACKUP_MAX_BYTES = 16 * 1024 * 1024

@Serializable
data class SettingsBackupEncryption(
    val algorithm: String = "AES-256-GCM",
    val kdf: String = "PBKDF2WithHmacSHA256",
    val iterations: Int = 200_000,
    val salt: String = "",
    val iv: String = "",
    val ciphertext: String = "",
)

@Serializable
data class SettingsBackupArchive(
    @SerialName("format") val format: String = SETTINGS_BACKUP_FORMAT,
    @SerialName("version") val version: Int = SETTINGS_BACKUP_VERSION,
    @SerialName("includes_sensitive") val includesSensitive: Boolean = false,
    val payload: JsonObject? = null,
    val encryption: SettingsBackupEncryption? = null,
)

data class SettingsBackupActions(
    val exportBackup: (includeSensitive: Boolean, password: String?) -> Unit,
    val importBackup: (password: String?) -> Unit,
)

data class SettingsBackupActionResult(
    val operation: String,
    val archive: SettingsBackupArchive? = null,
)

internal expect object SettingsBackupCrypto {
    fun encrypt(plaintext: ByteArray, password: String): SettingsBackupEncryption
    fun decrypt(encryption: SettingsBackupEncryption, password: String): ByteArray
}

@Composable
expect fun rememberSettingsBackupActions(
    onResult: (Result<SettingsBackupActionResult>) -> Unit,
): SettingsBackupActions

object SettingsBackupSerializer {
    private val json = Json {
        ignoreUnknownKeys = false
        encodeDefaults = true
        prettyPrint = false
    }

    fun create(
        payload: JsonObject,
        includeSensitive: Boolean,
        password: String?,
    ): SettingsBackupArchive {
        require(!includeSensitive || !password.isNullOrBlank()) {
            "A password is required when sensitive data is included"
        }
        val sanitized = sanitizePayload(payload, includeSensitive)
        if (!includeSensitive) {
            return SettingsBackupArchive(payload = sanitized)
        }
        val plaintext = json.encodeToString(sanitized).encodeToByteArray()
        return SettingsBackupArchive(
            includesSensitive = true,
            payload = null,
            encryption = SettingsBackupCrypto.encrypt(plaintext, password!!),
        )
    }

    fun serialize(archive: SettingsBackupArchive): String {
        validateEnvelope(archive)
        val text = json.encodeToString(SettingsBackupArchive.serializer(), archive)
        require(text.encodeToByteArray().size <= SETTINGS_BACKUP_MAX_BYTES) {
            "Settings backup is too large"
        }
        return text
    }

    fun parse(text: String, password: String?): SettingsBackupArchive {
        require(text.encodeToByteArray().size <= SETTINGS_BACKUP_MAX_BYTES) {
            "Settings backup is too large"
        }
        val archive = try {
            json.decodeFromString(SettingsBackupArchive.serializer(), text)
        } catch (error: Exception) {
            throw IllegalArgumentException("This is not a valid settings backup", error)
        }
        validateEnvelope(archive)
        if (archive.includesSensitive) {
            val encryption = requireNotNull(archive.encryption) { "Encrypted backup is missing encryption metadata" }
            require(!password.isNullOrBlank()) { "A password is required to open this backup" }
            val plaintext = try {
                SettingsBackupCrypto.decrypt(encryption, password!!)
            } catch (error: Exception) {
                throw IllegalArgumentException("Unable to decrypt backup; password may be incorrect", error)
            }
            require(plaintext.size <= SETTINGS_BACKUP_MAX_BYTES) { "Settings backup is too large" }
            val decrypted = try {
                json.parseToJsonElement(plaintext.decodeToString()).jsonObject
            } catch (error: Exception) {
                throw IllegalArgumentException("Decrypted settings backup payload is invalid", error)
            }
            return archive.copy(payload = sanitizePayload(decrypted, includeSensitive = true))
        }
        return archive.copy(
            payload = sanitizePayload(
                requireNotNull(archive.payload),
                includeSensitive = false,
            ),
        )
    }

    private fun validateEnvelope(archive: SettingsBackupArchive) {
        require(archive.format == SETTINGS_BACKUP_FORMAT) { "Unsupported settings backup format" }
        require(archive.version == SETTINGS_BACKUP_VERSION) {
            "Unsupported settings backup version: ${archive.version}"
        }
        if (archive.includesSensitive) {
            require(archive.payload == null) { "Sensitive backups must be encrypted" }
            require(archive.encryption != null) { "Sensitive backup encryption metadata is missing" }
            require(archive.encryption.algorithm == "AES-256-GCM") { "Unsupported backup encryption algorithm" }
            require(archive.encryption.kdf == "PBKDF2WithHmacSHA256") { "Unsupported backup key derivation" }
            require(archive.encryption.iterations in 100_000..1_000_000) { "Invalid backup key derivation parameters" }
        } else {
            require(archive.payload != null) { "Plain backup payload is missing" }
            require(archive.encryption == null) { "Plain backup must not contain encryption metadata" }
        }
    }

    internal fun sanitizePayload(payload: JsonObject, includeSensitive: Boolean): JsonObject =
        scrubForbiddenJson(payload, includeSensitive).jsonObject

    private fun scrubForbiddenJson(value: kotlinx.serialization.json.JsonElement, includeSensitive: Boolean): kotlinx.serialization.json.JsonElement {
        return when (value) {
            is JsonObject -> kotlinx.serialization.json.JsonObject(
                value.entries
                    .filter { (key, _) ->
                        !isForbiddenKey(key) && (includeSensitive || !isSensitiveKey(key))
                    }
                    .associate { (key, child) -> key to scrubForbiddenJson(child, includeSensitive) },
            )
            is kotlinx.serialization.json.JsonArray -> kotlinx.serialization.json.JsonArray(
                value.map { scrubForbiddenJson(it, includeSensitive) },
            )
            else -> value
        }
    }

    private fun isForbiddenKey(key: String): Boolean {
        val normalized = normalizeKey(key)
        return normalized.contains("password")
            || normalized.contains("passwd")
            || normalized.contains("token")
            || normalized.contains("session")
            || normalized.contains("bearer_token")
            || normalized.contains("supabase")
            || normalized.contains("service_role")
            || normalized.contains("service_key")
            || normalized.contains("anon_key")
            || normalized.contains("cookie")
    }

    private fun isSensitiveKey(key: String): Boolean {
        val normalized = normalizeKey(key)
        return normalized.contains("api_key")
            || normalized.contains("apikey")
            || normalized.contains("client_id")
            || normalized.contains("client_secret")
            || normalized.contains("secret")
            || normalized.contains("credential")
            || normalized.contains("private_key")
    }

    private fun normalizeKey(key: String): String =
        key.lowercase().replace("-", "_").replace(" ", "_")
}
