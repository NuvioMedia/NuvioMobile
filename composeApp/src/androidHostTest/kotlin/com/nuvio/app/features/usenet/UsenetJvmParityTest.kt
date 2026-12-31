package com.nuvio.app.features.usenet

import java.io.File
import java.io.StringReader
import java.net.URI
import java.net.URLDecoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

/**
 * The common code that replaced JVM classes in Android's Usenet code, checked against those classes
 * on many generated inputs. Each `jvm` function is how Android read or wrote the value before the
 * code became common, so Android keeps sending the same requests and keeps finding what it stored:
 * release outcomes are kept under NZB links and server addresses, indexer state under endpoints.
 */
class UsenetJvmParityTest {
    /** Collects every difference, so one run shows them all; fails listing the first few. */
    private class Differences {
        private val found = mutableListOf<String>()

        fun check(expected: Any?, actual: Any?, input: String) {
            if (expected != actual) found += "$input\n    JVM:    $expected\n    common: $actual"
        }

        fun add(difference: String) {
            found += difference
        }

        fun assertNone() = assertTrue(found.isEmpty(), "${found.size} differences:\n" + found.distinct().take(12).joinToString("\n"))
    }

    // Dates

    @Test fun `indexer dates are read as java time read them`() {
        val random = Random(1123)
        val differences = Differences()
        repeat(5_000) {
            val instant = Instant.ofEpochSecond(random.nextLong(946_684_800, 1_924_992_000))
            val offset = ZoneOffset.ofTotalSeconds(random.nextInt(-72, 73) * 900)
            val rfc = DateTimeFormatter.RFC_1123_DATE_TIME.format(instant.atOffset(offset))
            differences.check(jvmDate(rfc), NewznabDates.parse(rfc), rfc)
            val withoutDay = rfc.substringAfter(", ")
            differences.check(jvmDate(withoutDay), NewznabDates.parse(withoutDay), withoutDay)
            val iso = instant.plusMillis(random.nextLong(0, 1_000)).toString()
            differences.check(jvmDate(iso), NewznabDates.parse(iso), iso)
        }
        differences.assertNone()
    }

    @Test fun `air dates are read as java time read them`() {
        val random = Random(8601)
        val differences = Differences()
        repeat(5_000) {
            val day = String.format(Locale.ROOT, "%04d-%02d-%02d", random.nextInt(1900, 2100), random.nextInt(0, 14), random.nextInt(0, 33))
            val jvm = runCatching { LocalDate.parse(day).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
            differences.check(jvm, NewznabDates.day(day), day)
        }
        differences.assertNone()
    }

    private fun jvmDate(value: String): Long? =
        runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()

    // XML

    @Test fun `indexer answers are read as DOM read them`() {
        val random = Random(2010)
        val differences = Differences()
        repeat(400) { index ->
            val xml = feed(random, crlf = index % 3 == 0)
            // The JVM parser refused a byte order mark in text; the common reader skips it.
            try {
                assertSameTree(jvmDocument(xml.removePrefix("﻿")), UsenetXml.parse(xml), "document $index")
            } catch (e: AssertionError) {
                differences.add(e.message.orEmpty())
            }
        }
        differences.assertNone()
    }

    private fun jvmDocument(xml: String): Element = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = true; isExpandEntityReferences = false }
        .newDocumentBuilder().parse(InputSource(StringReader(xml))).documentElement

    private fun assertSameTree(dom: Element, common: UsenetXmlElement, path: String) {
        val here = "$path/${dom.tagName}"
        assertEquals(dom.tagName, common.qualifiedName, here)
        assertEquals(dom.textContent, common.textContent, "$here text")
        val attributes = dom.attributes
        for (i in 0 until attributes.length) {
            val attribute = attributes.item(i)
            if (attribute.nodeName == "xmlns" || attribute.nodeName.startsWith("xmlns:")) continue
            assertEquals(attribute.nodeValue, common.attribute(attribute.nodeName), "$here@${attribute.nodeName}")
        }
        assertEquals("", common.attribute("absent"), "$here@absent")
        val domChildren = (0 until dom.childNodes.length).map { dom.childNodes.item(it) }
            .filter { it.nodeType == Node.ELEMENT_NODE }.map { it as Element }
        val commonChildren = common.nodes.filterIsInstance<UsenetXmlElement>()
        assertEquals(domChildren.map { it.tagName }, commonChildren.map { it.qualifiedName }, "$here children")
        domChildren.zip(commonChildren).forEach { (d, c) -> assertSameTree(d, c, here) }
    }

    /** A Newznab answer with the markup indexers send: entities, CDATA, comments, both quote styles. */
    private fun feed(random: Random, crlf: Boolean): String {
        val newline = if (crlf) "\r\n" else "\n"
        fun text(): String = buildString {
            repeat(random.nextInt(1, 6)) {
                append(listOf("Title", "Ünïcödé", "日本語", "A.B-C_D", "  spaced  ", "tab\there", "😀").random(random))
                append(listOf(" ", ".", "&amp;", "&lt;", "&gt;", "&quot;", "&apos;", "&#233;", "&#x1F600;", newline,
                    "<![CDATA[<b>&raw</b>]]>", "<!-- note -->", "<?pi data?>").random(random))
            }
        }
        fun value(quote: Char): String = buildString {
            repeat(random.nextInt(0, 5)) {
                append(listOf("https://x.test/get?id=1&amp;r=key", "100", "Ab Cd", "&#233;", "&#10;", "&#9;", "&lt;b&gt;",
                    if (quote == '"') "it's" else "say \"hi\"", "space  twice").random(random))
            }
        }
        fun attribute(name: String): String {
            val quote = if (random.nextBoolean()) '"' else '\''
            return " $name=$quote${value(quote)}$quote"
        }
        return buildString {
            if (random.nextBoolean()) append('﻿')
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>").append(newline)
            if (random.nextBoolean()) append("<!-- indexer -->").append(newline)
            append("<rss version=\"2.0\" xmlns:atom=\"http://www.w3.org/2005/Atom\"")
            append(" xmlns:newznab=\"http://www.newznab.com/DTD/2010/feeds/attributes/\">").append(newline)
            append("  <channel>").append(newline)
            append("    <atom:link").append(attribute("href")).append(" rel=\"self\"/>").append(newline)
            append("    <newznab:response offset=\"0\"").append(attribute("total")).append("/>").append(newline)
            repeat(random.nextInt(0, 6)) {
                append("    <item>").append(newline)
                append("      <title>").append(text()).append("</title>").append(newline)
                append("      <guid isPermaLink=\"true\">").append(text()).append("</guid>").append(newline)
                append("      <link>").append(text()).append("</link>").append(newline)
                append("      <pubDate>").append(text()).append("</pubDate>").append(newline)
                append("      <enclosure").append(attribute("url")).append(attribute("length"))
                    .append(" type=\"application/x-nzb\"/>").append(newline)
                repeat(random.nextInt(0, 4)) {
                    append("      <newznab:attr").append(attribute("name")).append(attribute("value")).append(" />").append(newline)
                }
                if (random.nextBoolean()) append("      <description>").append(text()).append("</description>").append(newline)
                append("    </item>").append(newline)
            }
            append("  </channel>").append(newline).append("</rss>")
            if (random.nextBoolean()) append(newline)
        }
    }

    // Endpoints, searches and NZB links

    private val apiUrls = listOf(
        "https://indexer.example", "https://indexer.example/", "https://Indexer.Example/api", "https://indexer.example/api/",
        "https://indexer.example:443/api", "http://indexer.example:8080/newznab", "https://indexer.example/sub/path/",
        "https://indexer.example/api?region=eu", "https://192.0.2.10:5076", "http://[2001:db8::7]:5076/api",
        "  https://indexer.example/api  ", "https://indexer.example/a%20b/", "https://indexer.example/~user/api",
        "https://xn--bcher-kva.example/api", "https://indexer.example/api?apikey=old&t=caps",
    )
    private val apiPaths = listOf("", "/api", "api", "/api/", "/newznab/api", "nzb/api")

    @Test fun `indexer endpoints are written as OkHttp wrote them`() {
        val differences = Differences()
        for (apiUrl in apiUrls) for (apiPath in apiPaths) {
            val indexer = UsenetIndexer(apiUrl = apiUrl, apiPath = apiPath, apiKey = "key")
            differences.check(indexer.jvmEndpoint(), indexer.endpoint, "$apiUrl + $apiPath")
        }
        differences.assertNone()
    }

    private fun UsenetIndexer.jvmEndpointUrl(): HttpUrl? {
        val url = apiUrl.trim().toHttpUrlOrNull() ?: return null
        val path = apiPath.trim().trim('/')
        if (path.isEmpty()) return url
        val segments = path.split('/')
        if (url.pathSegments.filter { it.isNotEmpty() }.takeLast(segments.size) == segments) return url
        return url.newBuilder().addPathSegments(path).build()
    }

    private fun UsenetIndexer.jvmEndpoint(): String =
        if (apiPath.isBlank()) apiUrl else jvmEndpointUrl()?.toString() ?: apiUrl

    @Test fun `search parameters reach the indexer as they were set`() {
        val random = Random(5000)
        val differences = Differences()
        val caps = NewznabCapabilities(
            movieParams = setOf("q", "imdbid", "year"), tvParams = setOf("q", "season", "ep"), searchAvailable = true, limit = 100,
        )
        val pieces = listOf("Amélie", "Marvel's", "C++", "R&D", "50% Off", "1+1=2", "Who?", "#1", "a/b", "Nausicaä", "東京",
            "Ça va", "Spaces  Here", "Tab\tTitle", "Plus+Minus-", "Semi;Colon", "100\$", "Quote\"d", "Back\\slash")
        for (apiUrl in apiUrls) repeat(40) {
            val title = List(random.nextInt(1, 4)) { pieces.random(random) }.joinToString(" ")
            val series = random.nextBoolean()
            val request = UsenetSearchRequest(title = title, series = series, year = 1990 + random.nextInt(40),
                season = if (series) random.nextInt(1, 30) else null, episode = if (series) random.nextInt(1, 30) else null)
            val indexer = UsenetIndexer(apiUrl = apiUrl, apiPath = "/api", apiKey = "k+e/y=1&2")
            val url = NewznabProtocol.searchUrl(indexer, request, caps) ?: return@repeat
            val sent = url.toString()
            val set = url.parameters.names().associateWith { url.parameters.getAll(it).orEmpty() }
            // What a PHP or Python indexer reads from the query string.
            differences.check(set, formDecodedQuery(sent), "form-decoded $sent")
            // OkHttp, which built these URLs before, reads the same parameters, host and path.
            val okhttp = sent.toHttpUrl()
            differences.check(set, okhttp.queryParameterNames.associateWith { okhttp.queryParameterValues(it).map { v -> v.orEmpty() } },
                "OkHttp-read $sent")
            differences.check(indexer.jvmEndpointUrl()!!.encodedPath, okhttp.encodedPath, "path $sent")
            differences.check(indexer.jvmEndpointUrl()!!.host, okhttp.host, "host $sent")
        }
        differences.assertNone()
    }

    private fun formDecodedQuery(url: String): Map<String, List<String>> {
        val query = url.substringAfter('?', "").substringBefore('#')
        if (query.isEmpty()) return emptyMap()
        return query.split('&').filter { it.isNotEmpty() }.map { pair ->
            URLDecoder.decode(pair.substringBefore('='), "UTF-8") to URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
        }.groupBy({ it.first }, { it.second })
    }

    @Test fun `nzb links resolve to the urls OkHttp resolved`() {
        val random = Random(3986)
        val differences = Differences()
        val links = listOf(
            "https://indexer.example/getnzb/0123456789abcdef.nzb&i=42&r=KEY",
            "https://indexer.example/api?t=get&id=0123456789abcdef&apikey=KEY",
            "https://INDEXER.example:443/getnzb?id=abc&r=KEY", "http://indexer.example:80/getnzb/abc.nzb",
            "https://dl.indexer.example/nzb/abc?token=a%2Fb%3D", "//cdn.indexer.example/getnzb/abc.nzb?r=KEY",
            "/getnzb/abc.nzb?i=1&r=KEY", "getnzb/abc.nzb?i=1&r=KEY", "api?t=get&id=abc&apikey=KEY", "./get?id=abc",
            "../getnzb/abc", "/a/./b/../c?x=1", "?t=get&id=abc", "#fragment", "", "https://indexer.example/get?id=a b",
            "https://indexer.example/get?name=Amélie.2001.mkv", "https://indexer.example/get/Amélie.nzb",
            "https://indexer.example/get?q=a+b&x=%41", "https://indexer.example/get?id=abc#part", "/get?id=a|b",
            "https://indexer.example/get?id=[1]", "https://indexer.example/get?id=\"q\"", "https://indexer.example/get?x=<y>",
            "https://indexer.example/get?x=a%zz", "https://indexer.example/get?x={y}&z=^", "https://indexer.example/get/a%2Fb.nzb",
            "https://indexer.example/get/~user/a.nzb", "https://indexer.example/get?x=`y`", "https://indexer.example/get?x=a'b",
            "ftp://indexer.example/a.nzb", "javascript:alert(1)", "https://user:pw@indexer.example/a.nzb",
            "https://xn--bcher-kva.example/a.nzb", "https://192.0.2.1:8443/a.nzb", "https://[2001:db8::1]/a.nzb",
        )
        for (apiUrl in apiUrls) for (link in links + List(20) { randomLink(random) }) {
            val indexer = UsenetIndexer(apiUrl = apiUrl, apiPath = "/api", apiKey = "key")
            val jvm = indexer.jvmEndpoint().toHttpUrlOrNull()?.resolve(link)
                ?.takeIf { it.scheme == "http" || it.scheme == "https" }?.toString()
            // OkHttp wrote a non-ASCII host in punycode; NZB links name their hosts in ASCII.
            if (jvm != null && Regex("://([^/?#]*)").find(jvm)!!.groupValues[1].contains("xn--") && "xn--" !in link) continue
            val common = httpUrlOrNull(indexer.endpoint)?.resolveLink(link)
            differences.check(jvm, common, "$apiUrl -> $link")
        }
        differences.assertNone()
    }

    private fun randomLink(random: Random): String = buildString {
        append(listOf("https://indexer.example", "", "/", "//dl.example").random(random))
        repeat(random.nextInt(0, 4)) { append('/').append(listOf("getnzb", "a.nzb", "..", ".", "x%20y", "Ünï").random(random)) }
        if (random.nextBoolean()) {
            append('?')
            append(List(random.nextInt(1, 4)) {
                listOf("id", "i", "r", "t").random(random) + "=" + listOf("abc", "1", "A%2B", "a+b", "é", "").random(random)
            }.joinToString("&"))
        }
    }

    // Provider servers

    @Test fun `provider servers are keyed as java net URI keyed them`() {
        val random = Random(119)
        val differences = Differences()
        val hosts = listOf("news.example.com", "NEWS.Example.COM", "eu.news.example.com", "192.0.2.5", "2001:db8::9",
            "[2001:db8::a]", "xn--bcher-kva.example", "news-1.example", "news.example.com.")
        val names = listOf("", "user", "User.Name", "a@b.example", "p:ss", "p@ss", "100%", "a+b", "sp ace", "#hash",
            "q?x", "sl/ash", "Ünï", "😀", "a&b=c", "semi;colon", "~tilde")
        repeat(3_000) {
            val provider = UsenetProvider(host = hosts.random(random), port = listOf(119, 443, 563, 5563, 80).random(random),
                tls = random.nextBoolean(), username = names.random(random), password = names.random(random),
                connections = random.nextInt(1, 100), priority = random.nextInt(0, 3))
            val server = provider.serverUrl()
            differences.check(jvmServerAddress(server), serverAddress(server), "address $server")
            differences.check(jvmProviderAccount(server), providerAccount(server), "account $server")
        }
        differences.assertNone()
    }

    private fun jvmServerAddress(server: String): String =
        runCatching { URI(server).let { "${it.scheme}://${it.host}:${it.port}" } }.getOrDefault("")

    private fun jvmProviderAccount(serverUrl: String?): String? {
        val uri = runCatching { URI(serverUrl ?: return null) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        val port = if (uri.port > 0) uri.port else if (uri.scheme.equals("nntps", ignoreCase = true)) 563 else 119
        val username = uri.rawUserInfo?.substringBefore(':')
            ?.let { runCatching { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrDefault(it) }.orEmpty()
        return "$host:$port\n$username"
    }

    // Result text

    @Test fun `sizes and bitrates are written as String format wrote them`() {
        val random = Random(1024)
        val differences = Differences()
        repeat(20_000) {
            val bytes = random.nextLong(1, 400L * 1024 * 1024 * 1024)
            val gigabytes = bytes / (1024.0 * 1024 * 1024)
            differences.check("%.2f".format(Locale.ROOT, gigabytes), formatDecimal(gigabytes, 2), "$bytes bytes")
            val minutes = random.nextInt(1, 400)
            val mbps = bytes * 8.0 / (minutes * 60) / 1_000_000
            differences.check("%.1f".format(Locale.ROOT, mbps), formatDecimal(mbps, 1), "$mbps Mbps")
            differences.check("%.0f".format(Locale.ROOT, mbps), formatDecimal(mbps, 0), "$mbps Mbps")
        }
        differences.assertNone()
    }

    @Test fun `every translation of the result texts fills as String format filled it`() {
        val keys = listOf("usenet_indexer_search_failed", "usenet_indexer_search_paused", "usenet_size_pack",
            "usenet_size_pack_share", "usenet_size_season", "usenet_size_season_share")
        val resources = File("src/commonMain/composeResources")
        assertTrue(resources.isDirectory, "run from the composeApp module")
        val translations = resources.listFiles { file -> file.name.startsWith("values") }.orEmpty().flatMap { folder ->
            folder.listFiles { file -> file.name.startsWith("strings") && file.extension == "xml" }.orEmpty().flatMap { file ->
                val strings = jvmDocument(file.readText()).getElementsByTagName("string")
                (0 until strings.length).map { strings.item(it) as Element }
                    .filter { it.getAttribute("name") in keys }
                    .map { "${folder.name}/${it.getAttribute("name")}" to it.textContent }
            }
        }
        val defaults = UsenetLabels().let {
            listOf(it.indexerFailed, it.indexerPaused, it.sizePack, it.sizePackShare, it.sizeSeason, it.sizeSeasonShare)
        }.map { "default" to it }
        assertTrue(translations.size >= keys.size, "found ${translations.size} texts")
        val differences = Differences()
        for ((name, template) in translations + defaults) {
            differences.check(String.format(Locale.ROOT, template, "12.34 GB", "1.23 GB"), fillTemplate(template, "12.34 GB", "1.23 GB"), name)
        }
        differences.assertNone()
    }
}
