package com.nuvio.app.features.player

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.KeyFactory
import java.security.KeyPair
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

internal const val RememberHello = "NuvioTV/3"
internal const val TrustWindowMs = 30L * 24 * 60 * 60 * 1000
internal data class TvPeer(val fingerprint: String, val remembered: Boolean, val code: String)

internal fun isRecentTv(saved: String?, last: Long, actual: String, now: Long): Boolean =
    last > 0 && now >= last && now - last < TrustWindowMs && saved == actual

/** Prove both stored device keys with fresh challenges. Both ends must recognize one
 * another. First use always requires a manual comparison. This does not encrypt LAN video. */
internal fun identifyTvPeer(
    local: KeyPair, receiver: Boolean, input: DataInputStream, output: DataOutputStream,
    known: (String) -> Boolean,
): TvPeer {
    fun DataOutputStream.frame(value: ByteArray) {
        require(value.size in 1..256)
        writeShort(value.size)
        write(value)
    }
    fun readFrame(): ByteArray {
        val n = input.readUnsignedShort()
        require(n in 1..256)
        return ByteArray(n).also { input.readFully(it) }
    }
    val nonce = ByteArray(32).also { SecureRandom().nextBytes(it) }
    val key = local.public.encoded
    output.frame(key)
    output.frame(nonce)
    output.flush()
    val other = readFrame()
    val challenge = readFrame()
    require(challenge.size == 32 && !key.contentEquals(other))
    val peerKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(other))
    val data = ByteArrayOutputStream()
    DataOutputStream(data).use { stream ->
        stream.writeUTF(RememberHello)
        stream.frame(if (receiver) key else other)
        stream.frame(if (receiver) nonce else challenge)
        stream.frame(if (receiver) other else key)
        stream.frame(if (receiver) challenge else nonce)
    }
    val transcript = data.toByteArray()
    val signer = Signature.getInstance("SHA256withECDSA")
    signer.initSign(local.private)
    signer.update(transcript)
    output.frame(signer.sign())
    output.flush()
    val verifier = Signature.getInstance("SHA256withECDSA")
    verifier.initVerify(peerKey)
    verifier.update(transcript)
    check(verifier.verify(readFrame()))
    val digest = MessageDigest.getInstance("SHA-256")
    val id = digest.digest(other).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    val recognized = known(id)
    output.writeBoolean(recognized)
    output.flush()
    val remembered = input.readBoolean() && recognized
    val number = java.math.BigInteger(1, digest.digest(transcript)).mod(java.math.BigInteger.valueOf(1000000))
    return TvPeer(id, remembered, number.toString().padStart(6, '0'))
}
