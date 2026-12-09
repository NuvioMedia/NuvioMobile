package com.nuvio.app.core.sync

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

class SettingsBackupAndroidTest {
    @Test
    fun `password encryption round trips`() {
        val plaintext = "settings".encodeToByteArray()
        val encryption = SettingsBackupCrypto.encrypt(plaintext, "correct horse battery staple")

        assertContentEquals(
            plaintext,
            SettingsBackupCrypto.decrypt(encryption, "correct horse battery staple"),
        )
    }

    @Test
    fun `wrong password fails decryption`() {
        val encryption = SettingsBackupCrypto.encrypt("settings".encodeToByteArray(), "correct")

        assertFailsWith<Exception> {
            SettingsBackupCrypto.decrypt(encryption, "wrong")
        }
    }
}
