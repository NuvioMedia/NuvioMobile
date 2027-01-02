package com.nuvio.app.features.player

import android.content.Context
import android.util.Log
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.ECGenParameterSpec

internal class TvIdentity(context: Context, private val role: String) {
    private val prefs = context.getSharedPreferences("tv-trust", Context.MODE_PRIVATE)

    @Synchronized
    private fun entries(now: Long = System.currentTimeMillis()): LinkedHashMap<String, Long> {
        val map = linkedMapOf<String, Long>()
        val legacyId = prefs.getString(role, null)
        val legacyTime = prefs.getLong("$role.time", 0)
        if (!legacyId.isNullOrBlank() && isRecentTv(legacyId, legacyTime, legacyId, now)) {
            map[legacyId] = legacyTime
        }
        prefs.getString("$role.peers", null)?.lineSequence()?.forEach { row ->
            val id = row.substringBefore(':', "").trim()
            val time = row.substringAfter(':', "").toLongOrNull() ?: 0L
            if (id.matches(SHA256_HEX) && isRecentTv(id, time, id, now)) map[id] = maxOf(map[id] ?: 0L, time)
        }
        return map
    }

    fun hasTrusted(): Boolean = entries().isNotEmpty()

    @Synchronized
    fun known(id: String): Boolean {
        val now = System.currentTimeMillis()
        val map = entries(now)
        val savedTime = map[id] ?: return false
        return isRecentTv(id, savedTime, id, now)
    }

    @Synchronized
    fun remember(peer: TvPeer) {
        val now = System.currentTimeMillis()
        val map = entries(now)
        map.remove(peer.fingerprint)
        map[peer.fingerprint] = now
        val kept = map.entries.toList().takeLast(5)
        val encoded = kept.joinToString("\n") { "${it.key}:${it.value}" }
        prefs.edit()
            .putString(role, peer.fingerprint)
            .putLong("$role.time", now)
            .putString("$role.peers", encoded)
            .apply()
    }

    @Synchronized
    fun forget() {
        prefs.edit().remove(role).remove("$role.time").remove("$role.peers").apply()
    }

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
    }.onFailure { Log.w("TvIdentity", "Keystore unavailable for $role", it) }.getOrNull()

    private companion object {
        val SHA256_HEX = Regex("[a-f0-9]{64}")
    }
}
