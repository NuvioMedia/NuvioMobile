package com.nuvio.app.features.player

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.ECGenParameterSpec

internal class TvIdentity(context: Context, private val role: String) {
    private val prefs = context.getSharedPreferences("tv-trust", Context.MODE_PRIVATE)
    fun known(id: String) = isRecentTv(prefs.getString(role, null), prefs.getLong("$role.time", 0), id, System.currentTimeMillis())
    fun remember(peer: TvPeer) {
        prefs.edit().putString(role, peer.fingerprint).putLong("$role.time", System.currentTimeMillis()).apply()
    }
    fun forget() { prefs.edit().remove(role).remove("$role.time").apply() }

    // Devices without usable Android Keystore continue to use per-session PINs.
    fun keys(): KeyPair? = runCatching {
        val alias = "nuvio.tv.$role"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val entry = store.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
        if (entry != null) KeyPair(entry.certificate.publicKey, entry.privateKey)
        else KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256).build())
        }.generateKeyPair()
    }.getOrNull()
}
