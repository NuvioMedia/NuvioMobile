package com.nuvio.app.core.sync

import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal actual object SettingsBackupCrypto {
    private const val KEY_LENGTH_BITS = 256
    private const val TAG_LENGTH_BITS = 128

    actual fun encrypt(plaintext: ByteArray, password: String): SettingsBackupEncryption {
        val random = SecureRandom()
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        val iterations = 200_000
        val key = deriveKey(password, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_LENGTH_BITS, iv))
        val ciphertext = cipher.doFinal(plaintext)
        return SettingsBackupEncryption(
            iterations = iterations,
            salt = Base64.encodeToString(salt, Base64.NO_WRAP),
            iv = Base64.encodeToString(iv, Base64.NO_WRAP),
            ciphertext = Base64.encodeToString(ciphertext, Base64.NO_WRAP),
        )
    }

    actual fun decrypt(encryption: SettingsBackupEncryption, password: String): ByteArray {
        val salt = Base64.decode(encryption.salt, Base64.NO_WRAP)
        val iv = Base64.decode(encryption.iv, Base64.NO_WRAP)
        val ciphertext = Base64.decode(encryption.ciphertext, Base64.NO_WRAP)
        val key = deriveKey(password, salt, encryption.iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LENGTH_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val chars = password.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, KEY_LENGTH_BITS)
        val bytes = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        return SecretKeySpec(bytes, "AES")
    }
}

@Composable
actual fun rememberSettingsBackupActions(
    onResult: (Result<SettingsBackupActionResult>) -> Unit,
): SettingsBackupActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestResult = rememberUpdatedState(onResult)

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val pending = exportPending
        exportPending = null
        if (uri == null || pending == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = try {
                Result.success(withContext(Dispatchers.IO) {
                    val archive = ProfileSettingsSync.exportSettingsBackup(
                        includeSensitive = pending.includeSensitive,
                        password = pending.password,
                    )
                    val text = SettingsBackupSerializer.serialize(archive)
                    context.contentResolver.openOutputStream(uri, "wt")?.use {
                        it.write(text.encodeToByteArray())
                        it.flush()
                    } ?: error("Could not open the selected export location")
                    SettingsBackupActionResult(operation = "export", archive = archive)
                })
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Result.failure(error)
            }
            latestResult.value(result)
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val password = importPassword
        importPassword = null
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = try {
                Result.success(withContext(Dispatchers.IO) {
                    val text = context.contentResolver.openInputStream(uri)?.use { input ->
                        input.readLimited(SETTINGS_BACKUP_MAX_BYTES).decodeToString()
                    } ?: error("Could not open the selected backup")
                    val archive = SettingsBackupSerializer.parse(text, password)
                    ProfileSettingsSync.applySettingsBackup(
                        archive,
                        preserveLocalSecrets = !archive.includesSensitive,
                    )
                    SettingsBackupActionResult(operation = "import", archive = archive)
                })
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Result.failure(error)
            }
            latestResult.value(result)
        }
    }

    return SettingsBackupActions(
        exportBackup = { includeSensitive, password ->
            exportPending = PendingExport(includeSensitive, password)
            exportLauncher.launch("nuvio-settings-${System.currentTimeMillis()}.nuviobackup")
        },
        importBackup = { password ->
            importPassword = password
            importLauncher.launch(arrayOf("application/json", "*/*"))
        },
    )
}

private data class PendingExport(
    val includeSensitive: Boolean,
    val password: String?,
)

private var exportPending: PendingExport? = null
private var importPassword: String? = null

private fun InputStream.readLimited(maxBytes: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var totalBytes = 0
    while (true) {
        val remaining = maxBytes - totalBytes
        val count = read(buffer, 0, minOf(buffer.size, remaining + 1))
        if (count < 0) break
        require(count <= remaining) { "Settings backup is too large" }
        totalBytes += count
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}
