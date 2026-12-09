package com.nuvio.app.core.network

import com.nuvio.app.features.settings.DnsOverHttpsSettingsRepository
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.LinkedHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

internal data class DohDnsAnswer(
    val addresses: List<InetAddress>,
    val ttlSeconds: Long,
)

internal object DohDnsJsonParser {
    fun parse(json: String, expectedType: Int, hostname: String): DohDnsAnswer {
        val root = try {
            Json.parseToJsonElement(json).jsonObject
        } catch (error: Exception) {
            throw IOException("Invalid DNS-over-HTTPS response", error)
        }
        val status = root.int("Status") ?: throw IOException("DNS-over-HTTPS response has no status")
        if (status == 3) return DohDnsAnswer(emptyList(), 0)
        if (status != 0) throw IOException("DNS-over-HTTPS returned DNS status $status")

        val answers = root["Answer"] as? JsonArray ?: return DohDnsAnswer(emptyList(), 0)
        val addresses = mutableListOf<InetAddress>()
        var ttl = Long.MAX_VALUE
        answers.forEach { value ->
            val answer = value as? JsonObject ?: return@forEach
            if (answer.int("type") != expectedType) return@forEach
            val rawAddress = answer.string("data") ?: return@forEach
            val address = parseAddress(hostname, rawAddress, expectedType) ?: return@forEach
            val answerTtl = answer.long("TTL")?.takeIf { it >= 0 } ?: return@forEach
            addresses += address
            ttl = minOf(ttl, answerTtl)
        }
        return DohDnsAnswer(addresses, if (addresses.isEmpty()) 0 else ttl)
    }

    private fun parseAddress(hostname: String, address: String, type: Int): InetAddress? {
        return when (type) {
            TYPE_A -> {
                val octets = address.split('.')
                if (octets.size != 4) return null
                val bytes = octets.map { it.toIntOrNull()?.takeIf { octet -> octet in 0..255 } ?: return null }
                    .map { it.toByte() }
                    .toByteArray()
                InetAddress.getByAddress(hostname, bytes)
            }
            TYPE_AAAA -> {
                if (!address.contains(':') || !address.matches(Regex("[0-9a-fA-F:.]+"))) return null
                val parsed = try {
                    InetAddress.getByName(address)
                } catch (_: Exception) {
                    return null
                }
                parsed.takeIf { it is Inet6Address }?.let { InetAddress.getByAddress(hostname, it.address) }
            }
            else -> null
        }
    }

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.intOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.longOrNull

    private fun JsonObject.string(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.content }.getOrNull()

    private const val TYPE_A = 1
    private const val TYPE_AAAA = 28
}

internal class CloudflareDohResolver(
    private val query: (String, Int) -> DohDnsAnswer,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private data class CacheEntry(val addresses: List<InetAddress>, val expiresAtMillis: Long)

    private val cache = object : LinkedHashMap<String, CacheEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    fun lookup(hostname: String): List<InetAddress> {
        val normalized = hostname.trim().trimEnd('.').lowercase()
        if (normalized.isEmpty()) throw UnknownHostException("Host is empty")
        synchronized(cache) {
            cache[normalized]?.let { entry ->
                if (entry.expiresAtMillis > nowMillis()) return entry.addresses
                cache.remove(normalized)
            }
        }

        val answers = mutableListOf<DohDnsAnswer>()
        var queryFailure: Exception? = null
        listOf(TYPE_A, TYPE_AAAA).forEach { type ->
            try {
                answers += query(normalized, type)
            } catch (error: Exception) {
                queryFailure = error
            }
        }
        val addresses = answers.flatMap { it.addresses }.distinct()
        if (addresses.isEmpty()) {
            throw UnknownHostException("Cloudflare DNS-over-HTTPS could not resolve $normalized").also { error ->
                queryFailure?.let(error::initCause)
            }
        }

        val ttlSeconds = answers
            .filter { it.addresses.isNotEmpty() }
            .minOfOrNull { it.ttlSeconds }
            ?.coerceIn(0, MAX_TTL_SECONDS)
            ?: 0L
        if (ttlSeconds > 0) {
            val now = nowMillis()
            val ttlMillis = ttlSeconds * 1_000L
            val expiry = if (Long.MAX_VALUE - now < ttlMillis) Long.MAX_VALUE else now + ttlMillis
            synchronized(cache) { cache[normalized] = CacheEntry(addresses, expiry) }
        }
        return addresses
    }

    internal fun clearCache() = synchronized(cache) { cache.clear() }

    private companion object {
        const val TYPE_A = 1
        const val TYPE_AAAA = 28
        const val MAX_CACHE_ENTRIES = 512
        const val MAX_TTL_SECONDS = 7L * 24 * 60 * 60
    }
}

internal class AndroidAppDns(
    private val isDohEnabled: () -> Boolean = { DnsOverHttpsSettingsRepository.enabled.value },
    private val dohResolver: Dns = CloudflareDohDns.dns,
    private val systemDns: Dns = Dns.SYSTEM,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        if (isDohEnabled()) dohResolver.lookup(hostname) else systemDns.lookup(hostname)
}

internal object CloudflareDohDns {
    private const val DOH_HOST = "cloudflare-dns.com"
    private val bootstrapAddresses = listOf(
        InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)),
        InetAddress.getByAddress(byteArrayOf(1, 0, 0, 1)),
    )
    private val bootstrapDns = Dns { hostname ->
        if (hostname.equals(DOH_HOST, ignoreCase = true)) bootstrapAddresses
        else throw UnknownHostException("No bootstrap address for $hostname")
    }
    private val httpClient = OkHttpClient.Builder()
        .dns(bootstrapDns)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    val dns: Dns = Dns { hostname -> resolver.lookup(hostname) }
    private val resolver = CloudflareDohResolver(::query)

    private fun query(hostname: String, type: Int): DohDnsAnswer {
        val url = "https://$DOH_HOST/dns-query".toHttpUrl().newBuilder()
            .addQueryParameter("name", hostname)
            .addQueryParameter("type", type.toString())
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/dns-json")
            .header("Cache-Control", "no-cache")
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Cloudflare DNS-over-HTTPS returned HTTP ${response.code}")
            val body = response.body ?: throw IOException("Cloudflare DNS-over-HTTPS returned an empty body")
            val source = body.source()
            source.request(MAX_RESPONSE_BYTES + 1)
            if (source.buffer.size > MAX_RESPONSE_BYTES) throw IOException("DNS-over-HTTPS response is too large")
            return DohDnsJsonParser.parse(source.readUtf8(), type, hostname)
        }
    }

    private const val MAX_RESPONSE_BYTES = 64L * 1024
}
