package com.nuvio.app.core.network

import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CloudflareDohDnsTest {
    @Test
    fun parserUsesMatchingAddressRecordsAndLowestTtl() {
        val response = """{"Status":0,"Answer":[
                {"name":"video.example","type":1,"TTL":60,"data":"192.0.2.10"},
                {"name":"video.example","type":1,"TTL":30,"data":"192.0.2.11"},
                {"name":"video.example","type":28,"TTL":10,"data":"2001:db8::1"}
            ]}"""
        val answer = DohDnsJsonParser.parse(
            response,
            expectedType = 1,
            hostname = "video.example",
        )
        val ipv6Answer = DohDnsJsonParser.parse(response, expectedType = 28, hostname = "video.example")

        assertEquals(listOf("192.0.2.10", "192.0.2.11"), answer.addresses.map { it.hostAddress })
        assertEquals(30L, answer.ttlSeconds)
        assertEquals(1, ipv6Answer.addresses.size)
        assertEquals(10L, ipv6Answer.ttlSeconds)
    }

    @Test
    fun parserRejectsResolverErrorsAndIgnoresInvalidAddresses() {
        assertFailsWith<java.io.IOException> {
            DohDnsJsonParser.parse("""{"Status":2}""", expectedType = 1, hostname = "bad.example")
        }
        val answer = DohDnsJsonParser.parse(
            """{"Status":0,"Answer":[{"type":1,"TTL":10,"data":"not-an-ip"}]}""",
            expectedType = 1,
            hostname = "bad.example",
        )
        assertTrue(answer.addresses.isEmpty())
    }

    @Test
    fun resolverCachesAddressesUntilTheDnsTtlExpires() {
        var now = 1_000L
        var queryCount = 0
        val resolver = CloudflareDohResolver(
            query = { _, type ->
                queryCount++
                if (type == 1) answer("192.0.2.4", ttlSeconds = 5) else DohDnsAnswer(emptyList(), 0)
            },
            nowMillis = { now },
        )

        assertEquals("192.0.2.4", resolver.lookup("Video.Example.").single().hostAddress)
        assertEquals("192.0.2.4", resolver.lookup("video.example").single().hostAddress)
        assertEquals(2, queryCount)

        now += 5_001
        resolver.lookup("video.example")
        assertEquals(4, queryCount)
    }

    @Test
    fun failedDohDoesNotCacheAndEnabledResolverNeverUsesSystemDns() {
        var queryCount = 0
        val resolver = CloudflareDohResolver(query = { _, _ ->
            queryCount++
            throw java.io.IOException("DoH unavailable")
        })
        val systemDnsCalled = booleanArrayOf(false)
        val dns = AndroidAppDns(
            isDohEnabled = { true },
            dohResolver = Dns { resolver.lookup(it) },
            systemDns = Dns {
                systemDnsCalled[0] = true
                listOf(InetAddress.getByName("192.0.2.5"))
            },
        )

        assertFailsWith<UnknownHostException> { dns.lookup("video.example") }
        assertFailsWith<UnknownHostException> { dns.lookup("video.example") }

        assertEquals(4, queryCount)
        assertFalse(systemDnsCalled[0])
    }

    @Test
    fun disabledResolverContinuesUsingSystemDns() {
        val expected = InetAddress.getByName("192.0.2.9")
        val dns = AndroidAppDns(
            isDohEnabled = { false },
            dohResolver = Dns { error("DoH must not be used when disabled") },
            systemDns = Dns { listOf(expected) },
        )

        assertEquals(listOf(expected), dns.lookup("video.example"))
    }

    @Test
    fun ipv4FirstDnsStillPrefersIpv4Addresses() {
        val ipv6 = InetAddress.getByName("2001:db8::1")
        val ipv4 = InetAddress.getByName("192.0.2.10")

        assertEquals(
            listOf(ipv4, ipv6),
            IPv4FirstDns(Dns { listOf(ipv6, ipv4) }).lookup("video.example"),
        )
    }

    private fun answer(address: String, ttlSeconds: Long) =
        DohDnsAnswer(listOf(InetAddress.getByName(address)), ttlSeconds)
}
