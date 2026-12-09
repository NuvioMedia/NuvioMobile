package com.nuvio.app.core.sync

import androidx.compose.runtime.Composable

internal actual object SettingsBackupCrypto {
    actual fun encrypt(plaintext: ByteArray, password: String): SettingsBackupEncryption =
        error("Encrypted settings backups are not implemented on iOS")

    actual fun decrypt(encryption: SettingsBackupEncryption, password: String): ByteArray =
        error("Encrypted settings backups are not implemented on iOS")
}

@Composable
actual fun rememberSettingsBackupActions(
    onResult: (Result<SettingsBackupActionResult>) -> Unit,
): SettingsBackupActions = SettingsBackupActions(
    exportBackup = { _, _ ->
        onResult(Result.failure(UnsupportedOperationException("Settings backup document actions are only available on Android")))
    },
    importBackup = { _ ->
        onResult(Result.failure(UnsupportedOperationException("Settings backup document actions are only available on Android")))
    },
)
