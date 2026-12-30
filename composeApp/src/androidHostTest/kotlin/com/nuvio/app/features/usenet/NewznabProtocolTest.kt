package com.nuvio.app.features.usenet

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class NewznabProtocolTest {
    private val indexer = UsenetIndexer(id = "one", name = "Indexer", apiUrl = "https://indexer.test/api?custom=value", apiKey = "secret &+key")

    @Test fun `season packs are told from episodes`() {
        assertEquals(listOf(1), NewznabProtocol.packSeasons("Slow.Horses.S01.1080p.ATVP.WEB-DL-NTb"))
        assertEquals(listOf(2), NewznabProtocol.packSeasons("Show Season 2 Complete 2160p"))
        assertEquals(listOf(1, 2, 3), NewznabProtocol.packSeasons("Show.S01-S03.1080p"))
        assertEquals(listOf(1, 2, 3), NewznabProtocol.packSeasons("Show.S01-03.1080p"))
        assertEquals(listOf(1, 2, 3), NewznabProtocol.packSeasons("Show Season 1-3 1080p"))
        assertEquals(listOf(1, 3), NewznabProtocol.packSeasons("Show.S01.S03.1080p"))
        assertEquals(listOf(2), NewznabProtocol.packSeasons("Show.S02-720p"))
        assertTrue(NewznabProtocol.packSeasons("Slow.Horses.S01E03.1080p").isEmpty())
        assertTrue(NewznabProtocol.packSeasons("Show.1x03.720p").isEmpty())
        assertTrue(NewznabProtocol.packSeasons("Movie.2020.2160p").isEmpty())
    }

    @Test fun `a single-season pack is filtered and sorted by its size per episode`() {
        val gb = 1L shl 30
        val pack = UsenetRelease("Show.S01.1080p-GRP", "https://a/pack", size = 9 * gb, indexerId = "one")
        val episode = UsenetRelease("Show.S01E02.1080p-GRP", "https://a/ep", size = 2 * gb, indexerId = "one")
        val config = UsenetSourceConfiguration(indexers = listOf(indexer), maxSizeGb = 5, sort = UsenetSort.LARGEST)
        // Without an episode count the pack is its whole size: over the limit.
        assertEquals(listOf(episode), NewznabProtocol.arrange(listOf(pack, episode), config))
        // Nine episodes: 1 GB each, under the limit and smaller than the 2 GB episode.
        assertEquals(listOf(episode, pack), NewznabProtocol.arrange(listOf(pack, episode), config, seasonEpisodes = mapOf(1 to 9)))
        assertEquals(listOf(pack, episode),
            NewznabProtocol.arrange(listOf(pack, episode), config.copy(sort = UsenetSort.SMALLEST), seasonEpisodes = mapOf(1 to 9)))
    }

    @Test fun `a pack of several seasons is found for each of them and sized by all their episodes`() {
        val gb = 1L shl 30
        val pack = UsenetRelease("Show.S01-S03.1080p-GRP", "https://a/pack", size = 34 * gb, indexerId = "one")
        assertEquals(gb, pack.episodeSize(mapOf(1 to 10, 2 to 12, 3 to 12)))
        // A season without a count leaves the whole size.
        assertEquals(34 * gb, pack.episodeSize(mapOf(1 to 10, 2 to 12)))
        assertEquals(34 * gb, pack.episodeSize(null))

        fun holds(release: String, season: Int) = NewznabProtocol.matches(UsenetRelease(release, "url"),
            UsenetSearchRequest(imdbId = "tt1", series = true, season = season, episode = 1), idSearch = true, requireNumbering = true)
        assertTrue(holds(pack.title, 2))
        assertFalse(holds(pack.title, 4))
        assertTrue(holds("Show.S01-10.1080p", 9))
        assertTrue(holds("Show Season 1-10 1080p", 9))
        // Listed seasons are no range, and a resolution after a hyphen is no season.
        assertTrue(holds("Show.S01.S03.1080p", 3))
        assertFalse(holds("Show.S01.S03.1080p", 2))
        assertTrue(holds("Show.S02-720p", 2))
        assertFalse(holds("Show.S02-720p", 720))
    }

    @Test fun `the result limit never cuts a release ranked first`() {
        val releases = (1..5).map { UsenetRelease("Movie.2020.2160p-G$it", "https://a/$it", size = it.toLong(), indexerId = "one") } +
            UsenetRelease("Movie.2020.720p-OK", "https://a/ok", indexerId = "one")
        val config = UsenetSourceConfiguration(indexers = listOf(indexer), maxResults = 3)
        // Best resolution first would cut the 720p release; ranked first, it stays and leads.
        val kept = NewznabProtocol.arrange(releases, config) { if (it.title.endsWith("OK")) 0 else 1 }
        assertEquals(listOf("Movie.2020.720p-OK", "Movie.2020.2160p-G5", "Movie.2020.2160p-G4"), kept.map { it.title })
    }

    @Test fun `the result limit lists up to 500 or every result, read from more than are listed`() {
        val unlimited = UsenetSourceConfiguration(indexers = listOf(indexer), maxResults = UsenetSourceConfiguration.UNLIMITED_RESULTS,
            indexerResultsLimit = UsenetSourceConfiguration.AUTO_INDEXER_RESULTS)
        assertEquals(200, unlimited.copy(maxResults = 50).indexerResults)
        assertEquals(500, unlimited.copy(maxResults = 500).indexerResults)
        assertEquals(1000, unlimited.indexerResults)
        val releases = (1..600).map { UsenetRelease("Movie.2020.1080p-G$it", "https://a/$it", size = it.toLong(), indexerId = "one") }
        assertEquals(600, NewznabProtocol.arrange(releases, unlimited).size)
        assertEquals(500, NewznabProtocol.arrange(releases, unlimited.copy(maxResults = 500)).size)
        unlimited.validate()
        unlimited.copy(maxResults = 500).validate()
        assertThrows(IllegalArgumentException::class.java) { unlimited.copy(maxResults = 501).validate() }
    }

    @Test fun `provider credentials are encoded once and IPv6 is preserved`() {
        val provider = UsenetProvider(name = "News", host = "2001:db8::1", username = "a@b", password = "a:+ %/", connections = 30)
        provider.validate()
        val uri = URI(provider.serverUrl())
        assertEquals("nntps", uri.scheme)
        assertEquals("a@b:a:+ %/", uri.userInfo)
        assertEquals(563, uri.port)
        assertEquals("/30", uri.path)
        assertEquals("priority=1", uri.query)
        assertFalse(provider.toString().contains(provider.password))
    }

    @Test fun `hierarchy orders sources by priority and keeps user order within a priority`() {
        val providers = listOf(3, 1, 2, 1).mapIndexed { i, p -> UsenetProvider(id = "p$i", name = "P", host = "h", priority = p) }
        val indexers = listOf(2, 1).mapIndexed { i, p -> indexer.copy(id = "i$i", priority = p) }
        val normalized = UsenetSourceConfiguration(providers = providers, indexers = indexers).normalized()
        assertEquals(listOf("p1", "p3", "p2", "p0"), normalized.providers.map { it.id })
        assertEquals(listOf("i1", "i0"), normalized.indexers.map { it.id })
        assertThrows(IllegalArgumentException::class.java) { providers[0].copy(priority = 0).validate() }
        assertThrows(IllegalArgumentException::class.java) { indexer.copy(priority = 6).validate() }
    }

    @Test fun `episode id search keeps season zero and encoded keys`() {
        val url = NewznabProtocol.searchUrl(indexer, UsenetSearchRequest(imdbId = "tt123", series = true, season = 0, episode = 2), NewznabCapabilities())!!
        assertEquals("123", url.queryParameter("imdbid"))
        assertEquals("0", url.queryParameter("season"))
        assertEquals("2", url.queryParameter("ep"))
        assertEquals("tvsearch", url.queryParameter("t"))
        assertEquals("1", url.queryParameter("extended"))
        assertEquals("secret &+key", url.queryParameter("apikey"))
        assertEquals("value", url.queryParameter("custom"))
        assertNull(NewznabProtocol.searchUrl(indexer, UsenetSearchRequest(imdbId = "tt123", series = true), NewznabCapabilities()))
    }

    @Test fun `tv searches use tvdb when imdb is unsupported and season searches drop only the episode`() {
        val caps = NewznabCapabilities(tvParams = setOf("q", "tvdbid", "season", "ep"))
        val episode = UsenetSearchRequest(imdbId = "tt1", tvdbId = "121361", series = true, season = 1, episode = 2)
        val url = NewznabProtocol.searchUrl(indexer, episode, caps)!!
        assertEquals("121361", url.queryParameter("tvdbid"))
        assertNull(url.queryParameter("imdbid"))
        val season = NewznabProtocol.searchUrl(indexer, episode, caps, wholeSeason = true)!!
        assertEquals("121361", season.queryParameter("tvdbid"))
        assertEquals("1", season.queryParameter("season"))
        assertNull(season.queryParameter("ep"))
        // Season-wide text searches and movies are never shared.
        assertNull(NewznabProtocol.searchUrl(indexer, episode.copy(tvdbId = null, title = "A Show"), caps, wholeSeason = true))
        assertNull(NewznabProtocol.searchUrl(indexer, UsenetSearchRequest(imdbId = "tt1"), NewznabCapabilities(), wholeSeason = true))
        assertNull(NewznabProtocol.searchUrl(indexer, UsenetSearchRequest(tvdbId = "1"), NewznabCapabilities(movieParams = setOf("tvdbid"))))
        val obfuscated = UsenetRelease("a8f3k2b9", "url")
        assertTrue(NewznabProtocol.matches(obfuscated, episode, idSearch = true))
        assertFalse(NewznabProtocol.matches(obfuscated, episode, idSearch = true, requireNumbering = true))
    }

    @Test fun `episode names that tell the time number no other episode`() {
        fun names(release: String, episode: Int) = NewznabProtocol.matches(UsenetRelease(release, "url"),
            UsenetSearchRequest(imdbId = "tt1", series = true, season = 1, episode = episode), idSearch = true)
        val e02 = "The.Pitt.2025-S01E02-8-00.A.M.WEB-DL-2160p.DV.HDR10.EAC3.Atmos5.1.EN+FR.x265.-FRESH"
        val e08 = "The.Pitt.2025-S01E08-2-00.P.M.WEB-DL-2160p.DV.HDR10.EAC3.Atmos5.1.EN+FR.x265.-FRESH"
        assertTrue(names(e02, 2))
        assertFalse(names(e02, 5)) // Not E02 to E08.
        assertTrue(names(e08, 8))
        assertFalse(names(e08, 2)) // Not E08 to E02.
        val e04 = "The.Pitt.2025-S01E04-10-00.A.M.WEB-DL-2160p.DV.HDR10.EAC3.Atmos5.1.EN+FR.x265.-FRESH"
        assertTrue(names(e04, 4))
        assertFalse(names(e04, 5)) // Not E04 to E10: ten o'clock.
        assertFalse(names(e04, 10))
        // Ranges and lists still span and list their episodes.
        assertTrue(names("Show.S01E01-03.1080p", 2))
        assertTrue(names("Show.S01E01-E03.1080p", 2))
        assertTrue(names("Show.S01E9-10.1080p", 10))
        assertTrue(names("Show.S01E01E02.1080p", 2))
        assertFalse(names("Show.S01E01E03.1080p", 2))
        // These times are an episode's name: its upload's other episodes still share its key.
        assertEquals(NewznabProtocol.episodeTemplate(e02.lowercase())?.first,
            NewznabProtocol.episodeTemplate(e08.lowercase())?.first)
        assertEquals(8, NewznabProtocol.episodeTemplate(e08)?.second)
    }

    @Test fun `capabilities select tmdb searches and respect disabled search types`() {
        val caps = NewznabProtocol.capabilities("""<caps><limits max="50"/><searching><movie-search available="yes" supportedParams="q,tmdbid,year"/><tv-search available="no"/><search available="yes"/></searching></caps>""")
        val url = NewznabProtocol.searchUrl(indexer, UsenetSearchRequest(imdbId = "tt1", tmdbId = "20"), caps)!!
        assertEquals("20", url.queryParameter("tmdbid"))
        assertEquals("50", url.queryParameter("limit"))
        assertNull(NewznabProtocol.searchUrl(indexer, UsenetSearchRequest(imdbId = "tt1", series = true, season = 1, episode = 1), caps))
        val fallback = NewznabProtocol.searchUrl(indexer, UsenetSearchRequest(title = "A Show", series = true, season = 2, episode = 3), caps)!!
        assertEquals("search", fallback.queryParameter("t"))
        assertEquals("A Show S02E03", fallback.queryParameter("q"))
        val episodeFallback = NewznabProtocol.searchUrl(indexer,
            UsenetSearchRequest(imdbId = "tt1", title = "A Show", series = true, season = 2, episode = 3),
            caps.copy(tvParams = setOf("imdbid", "q")))!!
        assertNull(episodeFallback.queryParameter("imdbid"))
        assertEquals("A Show S02E03", episodeFallback.queryParameter("q"))
    }

    @Test fun `namespaced rss yields playable releases and rejects non nzb enclosures`() {
        val page = NewznabProtocol.releases("""
            <rss xmlns:newznab="http://www.newznab.com/DTD/2010/feeds/attributes/"><channel>
            <newznab:response offset="0" total="8"/>
            <item><title>Movie.2020.2160p</title><pubDate>Fri, 09 Oct 2026 12:00:00 +0000</pubDate>
            <enclosure type="application/x-nzb" url="/get?id=1&amp;apikey=secret" length="1000"/>
            <newznab:attr name="imdb" value="tt0012345"/><newznab:attr name="imdbid" value="12345"/>
            <newznab:attr name="tvdb" value="0"/><newznab:attr name="tmdbid" value="55"/><newznab:attr name="tmdb" value="56"/>
            <newznab:attr name="size" value="2000"/><newznab:attr name="password" value="1"/></item>
            </channel></rss>
        """.trimIndent(), indexer)
        val release = page.releases.single()
        assertEquals(8, page.total)
        // Two forms of one IMDb ID agree; two different TMDB IDs give none.
        assertEquals(12345L, release.imdbId)
        assertNull(release.tvdbId)
        assertNull(release.tmdbId)
        assertEquals(2000L, release.size)
        assertEquals(2160, release.resolution)
        assertTrue(release.passworded)
        assertTrue(release.publishedAt > 0)
        assertEquals("https://indexer.test/get?id=1&apikey=secret", release.nzbUrl)
    }

    @Test fun `indexer audio and subtitle attributes retain repeated and comma separated languages`() {
        val releases = NewznabProtocol.releases("""
            <rss xmlns:n="urn:newznab"><channel>
              <item><title>Release</title><link>/one</link>
                <n:attr name="language" value="Japanese, ENG"/>
                <n:attr name="language" value="jpn"/>
                <n:attr name="subs" value="Arabic (SA), Dutch"/>
                <n:attr name="subs" value="Portuguese (BR), Spanish (Latin America), nld, zh-TW"/>
              </item>
              <item><title>Release.English.MULTi</title><link>/two</link></item>
            </channel></rss>
        """.trimIndent(), indexer).releases
        assertEquals(setOf("ja", "en"), releases.first().audioLanguages)
        assertEquals(setOf("ar", "nl", "pt-br", "es-419", "zh-tw"), releases.first().subtitleLanguages)
        assertTrue(releases.last().audioLanguages.isEmpty())
        assertTrue(releases.last().subtitleLanguages.isEmpty())
    }

    @Test fun `language matches precede every sort and the limit without hiding unknowns`() {
        val plain = UsenetRelease("Movie.2160p", "unknown", size = 10)
        val audio = plain.copy(nzbUrl = "audio", audioLanguages = setOf("ja"))
        val subs = plain.copy(nzbUrl = "subs", subtitleLanguages = setOf("nl"))
        val both = audio.copy(nzbUrl = "both", subtitleLanguages = setOf("nl"), size = 1)
        val largerBoth = both.copy(nzbUrl = "larger", size = 2)
        val releases = listOf(plain, audio, subs, both)
        val config = UsenetSourceConfiguration(audioLanguageFilters = UsenetFilterRules(preferred = listOf("ja")),
            subtitleLanguageFilters = UsenetFilterRules(preferred = listOf("nl")))
        for (sort in UsenetSort.entries) {
            assertEquals(listOf(both, audio, subs, plain), NewznabProtocol.arrange(releases, config.copy(sort = sort)))
        }
        assertEquals(listOf(largerBoth, both), NewznabProtocol.arrange(releases + largerBoth,
            config.copy(sort = UsenetSort.LARGEST, maxResults = 2)))
        assertEquals(subs, NewznabProtocol.arrange(listOf(audio, subs), config.copy(audioLanguageFilters = null)).first())
        assertEquals(audio, NewznabProtocol.arrange(listOf(subs, audio), config.copy(subtitleLanguageFilters = null)).first())
        assertEquals(plain, NewznabProtocol.arrange(listOf(plain, both), UsenetSourceConfiguration(sort = UsenetSort.LARGEST)).first())
    }

    @Test fun `duplicate selection prefers a playable copy with the requested subtitle language`() {
        val second = indexer.copy(id = "two")
        val config = UsenetSourceConfiguration(indexers = listOf(indexer, second),
            subtitleLanguageFilters = UsenetFilterRules(preferred = listOf("zh-TW")))
        val firstCopy = UsenetRelease("Movie", "a", indexerId = indexer.id, subtitleLanguages = setOf("zh"))
        val match = firstCopy.copy(nzbUrl = "b", indexerId = second.id, subtitleLanguages = setOf("zh-tw"))
        val candidates = listOf(firstCopy, match)
        assertEquals(listOf(match), NewznabProtocol.withoutDuplicates(candidates, config))
        assertEquals(listOf(firstCopy), NewznabProtocol.withoutDuplicates(candidates,
            config.copy(subtitleLanguageFilters = UsenetFilterRules(preferred = listOf("zh")))))
        assertEquals(listOf(firstCopy), NewznabProtocol.withoutDuplicates(listOf(firstCopy, match.copy(passworded = true)), config))
    }

    @Test fun `direct indexer variables use advertised metadata and strip credentials from the website`() {
        val caps = NewznabProtocol.capabilities("""
            <caps><server title="Example Indexer" url="https://user:password@indexer.example/site?apikey=secret#account"
                strapline="Usenet search"/></caps>
        """.trimIndent())
        val rss = """
            <rss><channel><title>RSS feed</title><link>https://feed.example</link>
            <item><title>Movie.2020.1080p</title><link>/get</link></item>
            </channel></rss>
        """.trimIndent()
        val release = NewznabProtocol.releases(rss, indexer, caps).releases.single()
        val metadata = release.indexerMetadata
        assertEquals("Example Indexer", metadata.name)
        assertEquals("indexer.example", metadata.host)
        assertEquals("https://indexer.example/site", metadata.url)
        assertEquals("Usenet search", metadata.tagline)
        assertNull(metadata.aggregator)
        assertEquals("Example Indexer (Indexer) at indexer.example",
            formatUsenetAddonName("{indexer.name} ({indexer.customName}) at {indexer.host} {indexer.aggregator}", release.indexerName, metadata))
        assertEquals("Indexer", formatUsenetAddonName("{indexer}", release.indexerName, metadata))
        assertEquals("nuvio usenet", formatUsenetAddonName("nuvio usenet", release.indexerName, metadata))

        val feedOnly = NewznabProtocol.releases(rss, indexer).releases.single().indexerMetadata
        assertEquals("RSS feed", feedOnly.name)
        assertEquals("https://feed.example/", feedOnly.url)
        assertNull(feedOnly.tagline)
        assertEquals("Indexer", formatUsenetAddonName(UsenetSourceConfiguration().addonNameFormat, "Indexer", UsenetIndexerMetadata()))
    }

    @Test fun `an aggregator's results carry the indexer each came from and the aggregator's own details`() {
        val caps = NewznabProtocol.capabilities("""
            <caps><server title="NZBHydra 2" url="https://aggregator.example/site" strapline="Combined search"/></caps>
        """.trimIndent())
        val releases = NewznabProtocol.releases("""
            <rss xmlns:newznab="http://www.newznab.com/DTD/2010/feeds/attributes/">
            <channel><title>NZBHydra 2</title><generator>NZBHydra2</generator>
            <item><title>Movie.1080p</title><link>/get?id=1</link>
            <newznab:attr name="hydraIndexerName" value="First Indexer"/>
            <newznab:attr name="hydraIndexerHost" value="first.example"/></item>
            <item><title>Movie.720p</title><link>/get?id=2</link>
            <newznab:attr name="hydraIndexerName" value="Another Indexer"/></item>
            </channel></rss>
        """.trimIndent(), indexer.copy(name = "My Aggregator"), caps).releases
        val format = "{indexer.name} via {indexer.aggregator} ({indexer.customName}) {indexer.host} {indexer.url} {indexer.tagline}"
        val suffix = "via NZBHydra2 (My Aggregator) indexer.test https://aggregator.example/site Combined search"
        assertEquals(listOf("First Indexer $suffix", "Another Indexer $suffix"),
            releases.map { formatUsenetAddonName(format, "My Aggregator", it.indexerMetadata) })
    }

    @Test fun `repeated releases keep the highest priority copy that passes the filters`() {
        val low = indexer.copy(id = "low", priority = 2)
        val config = UsenetSourceConfiguration(indexers = listOf(indexer, low))
        val preferred = UsenetRelease("Show.S01E01.1080p-GRP", "https://a/1", indexerId = indexer.id)
        val repeat = UsenetRelease("show s01e01 1080p grp", "https://b/1", indexerId = low.id)
        val other = UsenetRelease("Show.S01E01.720p-GRP", "https://b/2", indexerId = low.id)
        assertEquals(listOf(preferred, other), NewznabProtocol.withoutDuplicates(listOf(repeat, preferred, other), config))
        // A passworded preferred copy is filtered out later; the repeat must survive instead.
        assertEquals(listOf(repeat, other),
            NewznabProtocol.withoutDuplicates(listOf(preferred.copy(passworded = true), repeat, other), config))
    }

    @Test fun `sort filters duplicates and is stable regardless of response order`() {
        val now = 1800000000000L
        val gb = 1L shl 30
        val config = UsenetSourceConfiguration(indexers = listOf(indexer), maxResults = 2, minResolution = 720, maxSizeGb = 10, maxAgeDays = 30)
        val releases = listOf(
            UsenetRelease("Good.1080p", "https://test/1", 4 * gb, now, "one"),
            UsenetRelease("Good.2160p", "https://test/2", 5 * gb, now, "one"),
            UsenetRelease("Bad.HDCAM.1080p", "https://test/3", 6 * gb, now),
            UsenetRelease("Old.2160p", "https://test/4", 4 * gb, now - 40L * 86400000),
            UsenetRelease("Huge.2160p", "https://test/5", 11 * gb, now),
            UsenetRelease("Locked.2160p", "https://test/6", 6 * gb, now, passworded = true)
        )
        val sorted = NewznabProtocol.arrange(releases + releases.first(), config, now)
        assertEquals(listOf("Good.2160p", "Good.1080p"), sorted.map { it.title })
        assertEquals(sorted, NewznabProtocol.arrange(releases.reversed(), config, now))
        assertEquals("Good.1080p", NewznabProtocol.arrange(releases, config.copy(sort = UsenetSort.SMALLEST), now).first().title)
    }

    @Test fun `id search results whose name gives another year are another film`() {
        val stone = UsenetSearchRequest(imdbId = "tt0241527", title = "Harry Potter and the Sorcerer's Stone", year = 2001)
        fun byId(release: String, request: UsenetSearchRequest = stone) =
            NewznabProtocol.matches(UsenetRelease(release, "url"), request, idSearch = true)
        // An indexer filed Deathly Hallows Part 2 under the 2001 film.
        assertFalse(byId("Harry.Potter.und.die.Heiligtuemer.des.Todes.Teil.2.2011.German.DL.2160p.HDR.BluRay.AV1-Bi0hazard"))
        assertTrue(byId("Harry.Potter.and.the.Sorcerers.Stone.2001.2160p.UHD.BluRay.x265"))
        assertTrue(byId("Harry.Potter.und.der.Stein.der.Weisen.2002.German.1080p")) // Off by one.
        assertTrue(byId("d-pate-1080p")) // No year: the ID is trusted.
        assertTrue(byId("Blade.Runner.2049.2017.2160p", UsenetSearchRequest(imdbId = "tt1856101", title = "Blade Runner 2049", year = 2017)))
        assertTrue(byId("Blade.Runner.2049.1080p", UsenetSearchRequest(imdbId = "tt1856101", title = "Blade Runner 2049", year = 2017)))
        // Series carry season years; only movies are checked.
        assertTrue(NewznabProtocol.matches(UsenetRelease("Show.S01E01.1999.1080p", "url"),
            UsenetSearchRequest(imdbId = "tt1", series = true, season = 1, episode = 1, year = 2010), idSearch = true))
    }

    @Test fun `id search results named after another film of the same year are another film`() {
        // Some of the names TMDB lists for the film, in other languages among them.
        val towers = UsenetSearchRequest(imdbId = "tt0167261", title = "The Lord of the Rings: The Two Towers", year = 2002,
            otherTitles = listOf("Der Herr der Ringe - Die zwei Türme", "Il Signore degli Anelli - Le due torri",
                "LOTR2 - The Two Towers", "In de ban van de ring: De twee torens", "ロード・オブ・ザ・リング／二つの塔", "Властелин колец 2"))
        fun kept(movie: UsenetSearchRequest, vararg releases: String) =
            NewznabProtocol.idResultsOf(movie, releases.map { UsenetRelease(it, it) }).map { it.title }
        // An indexer filed The Ring (2002) under the film.
        assertEquals(emptyList<String>(), kept(towers, "The.Ring.2002.2160p.UHD.BluRay.REMUX.DV.HDR.HEVC.DTS-HD.MA.5.1-TRiToN",
            "The Ring 2002 1080p PCOK WEB-DL DDP 5 1 H 264-PiRaTeS", "The.Ring.2002.MULTi.COMPLETE.BLURAY-OLDHAM"))
        val named = arrayOf(
            "The.Lord.of.the.Rings.The.Two.Towers.2002.Extended.2160p.UHD.BluRay.x265",
            "The Lord of the Rings-The Two Towers 2002 2160p 35mm HDR v1.1",
            "Lord.of.the.Rings.Two.Towers.2002.1080p.BluRay.x264", // Articles left out.
            "LOTR The Two Towers 2002 1080p BluRay", // Shortened.
            "The Lord of thee Rings The Two Towers 2002 720p", // Misspelled.
            "Der.Herr.der.Ringe.Die.zwei.Tuerme.2002.German.DL.1080p", // Translated.
            "Der Herr der Ringe II Die zwei Tuerme 2002 German 1080p",
            "Il.Signore.degli.Anelli.Le.Due.Torri.2002.iTALiAN.1080p",
            "{ Der.Herr.der.Ringe.die.zwei.Tuerme.2002.German.AC3.DVDRiP.XViD } }ghost-of-usenet.org{",
            "a8f3c1e9d2b7", "d-pate-1080p") // No year, as obfuscated names: the ID is trusted.
        assertEquals(named.toList(), kept(towers, *named))
        // The year still judges a name of the film's.
        assertEquals(emptyList<String>(), kept(towers, "The.Lord.of.the.Rings.The.Two.Towers.2012.1080p"))
        // Unknown names leave the title unjudged.
        assertEquals(listOf("The.Ring.2002.1080p"), kept(towers.copy(otherTitles = null), "The.Ring.2002.1080p"))

        // Posts that lost a title's accented letters, a subtitle after the title, year-like titles.
        val amelie = UsenetSearchRequest(title = "Amélie", originalTitle = "Le Fabuleux Destin d'Amélie Poulain", year = 2001, otherTitles = emptyList())
        assertEquals(listOf("Amlie.2001.DVDRiP.XviD", "Le.Fabuleux.Destin.D.Amelie.Poulain.2001.1080p"),
            kept(amelie, "Amlie.2001.DVDRiP.XviD", "Le.Fabuleux.Destin.D.Amelie.Poulain.2001.1080p", "Soul.Assassin.2001.WEBRip.x264"))
        val starWars = UsenetSearchRequest(title = "Star Wars", year = 1977, otherTitles = emptyList())
        assertEquals(listOf("Star.Wars.Episode.IV.A.New.Hope.1977.1080p"),
            kept(starWars, "Star.Wars.Episode.IV.A.New.Hope.1977.1080p", "Scum.1977.1080p.BluRay.x264-GHOULS"))
        assertEquals(listOf("Blade.Runner.2049.2017.2160p", "1917.2019.1080p"), kept(
            UsenetSearchRequest(title = "Blade Runner 2049", year = 2017, otherTitles = emptyList()), "Blade.Runner.2049.2017.2160p") +
            kept(UsenetSearchRequest(title = "1917", year = 2019, otherTitles = emptyList()), "1917.2019.1080p"))
    }

    @Test fun `full disc releases are recognised and hidden unless allowed`() {
        listOf("The.Drama.2026.COMPLETE.UHD.BLURAY-GRP", "Movie.2020.Complete.Bluray-GRP", "Movie 2020 BD50",
            "Movie.2020.1080p.BDMV.AVC.DTS-HD.MA", "Movie.2020.DVD9-GRP", "Movie.2020.ISO", "[Movie 2020 BD25]",
            "Show.S01.COMPLETE.BLURAY.AVC.DTS-HD.MA.5.1-GRP"
        ).forEach { assertTrue(it, UsenetRelease(it, "url").fullDisc) }
        listOf("The.Drama.2026.2160p.UHD.Remux.HEVC.DoVi.TrueHD.Atmos.7.1-playBD",
            "Movie.2020.COMPLETE.BLURAY.REMUX-GRP", "Show.S01.COMPLETE.BluRay.1080p.x264-GRP", "Movie.2020.BDRip.x265",
            "Movie.2020.Complete.BDRip", "Movie.2020.1080p.BluRay.DTS-HD.MA", "Isolation.2020.1080p", "Show.S01.Complete.DVDRip",
            // DVD5 here is the encode's target size, not a disc.
            "Oppenheimer.2023.BluRay.2160p.HDR.MULTi.5.1.AV1.Opus.DVD5-CAV1aR",
            "Interstellar.2014.Complete.BluRay.1080p.Re-Encode.AVC.DTS-HD.MA.5.1-GRP"
        ).forEach { assertFalse(it, UsenetRelease(it, "url").fullDisc) }
        val releases = listOf(UsenetRelease("Disc.COMPLETE.UHD.BLURAY", "https://test/1"),
            UsenetRelease("Remux.2160p.REMUX", "https://test/2"))
        val config = UsenetSourceConfiguration(indexers = listOf(indexer))
        // Discs show by default; the filter hides them.
        assertEquals(2, NewznabProtocol.arrange(releases, config).size)
        assertEquals(listOf("Remux.2160p.REMUX"),
            NewznabProtocol.arrange(releases, config.copy(excludeFullDisc = true)).map { it.title })
    }

    @Test fun `a whole Blu-ray is labelled by its kind, and nothing else is`() {
        mapOf(
            "Movie.2010.COMPLETE.BLURAY-GRP" to "BLU-RAY",
            "Movie 2010 BD50" to "BLU-RAY",
            "Movie.2019.COMPLETE.UHD.BLURAY-GRP" to "UHD BLU-RAY",
            "Movie.2019.2160p.BDMV.HEVC" to "UHD BLU-RAY",
            "Reservoir.Dogs.1992.1080p.BluRay.DDP5.1.iso" to "BLU-RAY ISO",
            "Die.Hard.1.1988.4K.UHD.Bluray.Disc.ISO.File-Sixty" to "UHD BLU-RAY ISO",
        ).forEach { (title, label) -> assertEquals(title, label, UsenetRelease(title, "url").blurayLabel) }
        // DVDs play no better as discs; encodes and remuxes are single videos.
        listOf("Movie.2005.COMPLETE.DVD-GRP", "Movie.2005.DVD9-GRP", "Movie.2005.DVD9.ISO",
            "Movie.2019.2160p.UHD.BluRay.REMUX.HEVC-GRP", "Movie.2019.1080p.BluRay.x264-GRP"
        ).forEach { assertNull(it, UsenetRelease(it, "url").blurayLabel) }
    }

    @Test fun `entity declarations are rejected without accessing external resources`() {
        assertThrows(IllegalArgumentException::class.java) {
            NewznabProtocol.releases("""<!DOCTYPE rss [<!ENTITY secret SYSTEM "file:///secret">]><rss/>""", indexer)
        }
        val error = assertThrows(IllegalStateException::class.java) {
            NewznabProtocol.capabilities("""<error code="100" description="API key secret &amp; URL"/>""")
        }
        assertEquals("Indexer authentication failed", error.message)
    }

    @Test fun `sort modes distinguish resolution size date and user indexer priority`() {
        val gb = 1L shl 30
        val preferred = indexer.copy(id = "preferred")
        val config = UsenetSourceConfiguration(indexers = listOf(preferred, indexer.copy(priority = 2)))
        val releases = listOf(
            UsenetRelease("Sharp.2160p", "https://test/sharp", 4 * gb, 1000, indexer.id),
            UsenetRelease("Large.1080p", "https://test/large", 8 * gb, 2000, indexer.id),
            UsenetRelease("Recent.720p", "https://test/recent", 1 * gb, 3000, indexer.id),
            UsenetRelease("Preferred.1080p", "https://test/preferred", 2 * gb, 1500, preferred.id)
        )
        fun first(sort: UsenetSort, indexers: List<UsenetIndexer> = config.indexers) =
            NewznabProtocol.arrange(releases, config.copy(sort = sort, indexers = indexers)).first().title
        assertEquals("Sharp.2160p", first(UsenetSort.QUALITY))
        assertEquals("Large.1080p", first(UsenetSort.LARGEST))
        assertEquals("Recent.720p", first(UsenetSort.SMALLEST))
        assertEquals("Recent.720p", first(UsenetSort.NEWEST))
        assertEquals("Preferred.1080p", first(UsenetSort.INDEXER))
        // Equal priorities tie whatever their list order: the best resolution leads.
        assertEquals("Sharp.2160p", first(UsenetSort.INDEXER, listOf(preferred, indexer)))
    }

    @Test fun `indexers of equal priority mix their results by size within a resolution`() {
        val gb = 1L shl 30
        val first = indexer.copy(id = "a")
        val second = indexer.copy(id = "b")
        val releases = listOf(
            UsenetRelease("Film.2160p-A1", "https://a/1", 30 * gb, indexerId = first.id),
            UsenetRelease("Film.2160p-A2", "https://a/2", 10 * gb, indexerId = first.id),
            UsenetRelease("Film.2160p-B1", "https://b/1", 40 * gb, indexerId = second.id),
            UsenetRelease("Film.2160p-B2", "https://b/2", 20 * gb, indexerId = second.id),
            UsenetRelease("Film.1080p-A3", "https://a/3", 50 * gb, indexerId = first.id)
        )
        val config = UsenetSourceConfiguration(indexers = listOf(first, second))
        val bySize = listOf("Film.2160p-B1", "Film.2160p-A1", "Film.2160p-B2", "Film.2160p-A2", "Film.1080p-A3")
        assertEquals(bySize, NewznabProtocol.arrange(releases, config).map { it.title })
        // Best resolution first keeps sorting by size even when the priorities differ.
        assertEquals(bySize, NewznabProtocol.arrange(releases, config.copy(indexers = listOf(first, second.copy(priority = 2)))).map { it.title })
        // Indexer priority sorts by priority first, then as Best resolution first.
        assertEquals(listOf("Film.2160p-A1", "Film.2160p-A2", "Film.1080p-A3", "Film.2160p-B1", "Film.2160p-B2"),
            NewznabProtocol.arrange(releases, config.copy(sort = UsenetSort.INDEXER,
                indexers = listOf(first, second.copy(priority = 2)))).map { it.title })
    }

    @Test fun `sizes that look equal are ordered by indexer priority, not by a few bytes`() {
        val gb = 1L shl 30
        val first = indexer.copy(id = "first")
        val second = indexer.copy(id = "second", priority = 2)
        val config = UsenetSourceConfiguration(indexers = listOf(first, second))
        // The same release, reported a few kilobytes larger by the lower priority.
        val preferred = UsenetRelease("Film.2160p-GRP", "https://a/1", 25 * gb, indexerId = first.id)
        val repeat = UsenetRelease("Film.2160p-GRP", "https://b/1", 25 * gb + 4096, indexerId = second.id)
        val larger = UsenetRelease("Film.2160p-BIG", "https://b/2", 25 * gb + 20 * (1L shl 20), indexerId = second.id)
        for (sort in listOf(UsenetSort.QUALITY, UsenetSort.LARGEST, UsenetSort.SMALLEST)) {
            val arranged = NewznabProtocol.arrange(listOf(repeat, larger, preferred), config.copy(sort = sort))
            assertTrue(sort.name, arranged.indexOf(preferred) < arranged.indexOf(repeat))
        }
        // A difference that shows (0.02 GB) still decides.
        assertEquals(larger, NewznabProtocol.arrange(listOf(repeat, preferred, larger), config).first())
    }

    @Test fun `titles match release spellings without accents, apostrophes or ampersands`() {
        fun matches(title: String, release: String, year: Int? = null) =
            NewznabProtocol.matches(UsenetRelease(release, "url"), UsenetSearchRequest(title = title, year = year), false)
        assertTrue(matches("Amélie", "Amelie.2001.1080p", 2001))
        assertTrue(matches("Der König der Löwen", "Der.Koenig.der.Loewen.2019.German.1080p", 2019))
        assertTrue(matches("Der König der Löwen", "Der.Konig.der.Lowen.2019.1080p", 2019))
        assertTrue(matches("Marvel's The Avengers", "Marvels.The.Avengers.2012.1080p", 2012))
        assertTrue(matches("Marvel’s The Avengers", "Marvel's.The.Avengers.2012.1080p", 2012))
        assertTrue(matches("Fast & Furious", "Fast.and.Furious.2009.1080p", 2009))
        assertTrue(matches("Fast and Furious", "Fast.&.Furious.2009.1080p", 2009))
        assertTrue(matches("Straße", "Strasse.2020.1080p"))
        assertFalse(matches("Amélie", "Amelia.2001.1080p", 2001))

        val caps = NewznabCapabilities(movieParams = setOf("q"))
        fun query(title: String) = NewznabProtocol.searchUrl(indexer, UsenetSearchRequest(title = title), caps)!!.queryParameter("q")
        assertEquals("Amelie", query("Amélie"))
        assertEquals("Der Koenig der Loewen", query("Der König der Löwen"))
        assertEquals("Marvels The Avengers", query("Marvel's The Avengers"))
        assertEquals("Mission Impossible Fallout", query("Mission: Impossible – Fallout"))
        // Marks belong to the letter outside the Latin script.
        assertEquals("ガンダム", query("ガンダム"))
    }

    @Test fun `titles inside other titles are rejected and original titles are accepted`() {
        fun movie(title: String, release: String, year: Int, original: String? = null) = NewznabProtocol.matches(
            UsenetRelease(release, "url"), UsenetSearchRequest(title = title, originalTitle = original, year = year), false)
        fun episode(title: String, release: String) = NewznabProtocol.matches(UsenetRelease(release, "url"),
            UsenetSearchRequest(title = title, series = true, season = 1, episode = 1), false)

        // Another title that contains the requested one, before or after it.
        assertFalse(movie("Interstellar", "The.Science.of.Interstellar.2014.1080p", 2014))
        assertTrue(movie("Interstellar", "Interstellar.2014.IMAX.2160p", 2014))
        assertTrue(movie("Interstellar", "Interstellar.German.DL.1080p.BluRay", 2014))
        assertFalse(episode("The Rookie", "The.Rookie.Feds.S01E01.1080p"))
        assertTrue(episode("The Rookie", "The.Rookie.S01E01.1080p"))
        // Only the year judges what comes between a movie title and its year.
        assertTrue(movie("Star Wars", "Star.Wars.Episode.IV.A.New.Hope.1977.1080p", 1977))
        assertFalse(movie("Cars", "Cars.2.2011.1080p", 2006))
        assertFalse(movie("Cars", "Cars.2.1080p", 2006))
        // Series names keep prefixes and country tags; an article still makes a one-word title another show.
        assertTrue(episode("Daredevil", "Marvels.Daredevil.S01E01.1080p"))
        assertTrue(episode("The Office", "The.Office.US.S01E01.720p"))
        assertTrue(episode("Doctor Who", "Doctor.Who.2005.S01E01.720p"))
        assertFalse(episode("Batman", "The.Batman.S01E01.720p"))
        // A one-word title takes one word before it at most: a longer name is another show's.
        assertFalse(episode("War", "Chief.of.War.S01E01.2160p.ATVP.WEB-DL"))
        assertFalse(episode("War", "Juni.Taisen.Zodiac.War.S01E01.1080p.BluRay"))
        assertFalse(episode("War", "[01/25] \"group-chief.of.war.s01e01.1080p.bluray.x264.r20\""))
        assertTrue(episode("War", "War.2026.S01E01.2160p.WEB.H265"))
        assertTrue(episode("War", "group-war.s01e01.1080p.web.h264"))
        // An upload's part count is no word of its name.
        assertTrue(episode("War", "[1/2] \"War 2026 S01E01 1080p AMZN WEB-DL.mkv\""))
        // After the episode number comes its own name, which is not the show's.
        assertFalse(episode("Suits", "Supernoobs.S01E01.Super.Noob.Suits.480p.WEB-DL"))
        assertTrue(episode("Suits", "Suits.S01E01.Pilot.1080p"))

        assertTrue(movie("Money Heist", "La.Casa.de.Papel.2017.1080p", 2017, original = "La casa de papel"))
        assertFalse(movie("Money Heist", "La.Casa.de.Papel.2017.1080p", 2017))
    }

    @Test fun `explicit episode labels never turn a single episode into a season pack`() {
        val show = UsenetSearchRequest(title = "House", series = true, season = 1, episode = 3)
        for (name in listOf("House.Season.1.Episode.4.1080p", "House_S01_Ep04_720p", "House_Season_1_Episode_04", "House-Season-1-Episode-4")) {
            val release = UsenetRelease(name, "url")
            assertTrue(name, release.packSeasons.isEmpty())
            for (byId in listOf(true, false)) {
                assertFalse(name, NewznabProtocol.matches(release, show, byId))
                assertTrue(name, NewznabProtocol.matches(release, show.copy(episode = 4), byId))
            }
        }
        fun holds(name: String) = NewznabProtocol.matches(UsenetRelease(name, "url"), show, idSearch = false)
        assertTrue(holds("House.Season.1.Episode.2-Episode.4.1080p"))
        assertTrue(holds("House.Season.1.Episodes.2-4.1080p"))
        assertTrue(holds("House Season 1 Episodes 2 to 4 1080p"))
        assertTrue(holds("House Season 1 Episodes 2 and 3 1080p"))
        assertFalse(holds("House Season 1 Episodes 2 & 4 1080p"))
        assertFalse(holds("House.Season.1.Episode.2.Episode.4.1080p"))
        assertTrue(holds("House.Season.1.Complete.1080p"))
    }

    @Test fun `ambiguous query titles need a known name or corroborating id only in strict mode`() {
        val house = UsenetSearchRequest(title = "House", series = true, season = 1, episode = 3)
        val scream = UsenetSearchRequest(imdbId = "tt11245972", tmdbId = "646385", title = "Scream", year = 2022)
        fun check(request: UsenetSearchRequest, release: UsenetRelease, strictMatch: Boolean) {
            assertTrue(release.title, NewznabProtocol.matches(release, request, idSearch = false))
            assertEquals(release.title, strictMatch, NewznabProtocol.filterQueryResults(request, listOf(release),
                rejectConflictingIds = false, strictTitleMatching = true).isNotEmpty())
        }
        check(house, UsenetRelease("Full.House.S01E03.1080p", "url"), false)
        check(house, UsenetRelease("House.S01E03.1080p", "url"), true)
        check(scream, UsenetRelease("Scream.VI.2023.1080p", "url"), false)
        check(scream, UsenetRelease("Scream.2023.1080p", "url"), true)
        check(UsenetSearchRequest(title = "Star Wars", year = 1977, otherTitles = listOf("Star Wars: Episode IV - A New Hope")),
            UsenetRelease("Star.Wars.Episode.IV.A.New.Hope.1977.1080p", "url"), true)
        val prefixed = UsenetRelease("Marvels.Daredevil.S01E03.1080p", "url", tmdbId = 61889)
        val daredevil = house.copy(title = "Daredevil", tmdbId = "61889", tvdbId = "281662")
        check(daredevil, prefixed, true)
        check(daredevil, prefixed.copy(tvdbId = 123), false)
    }

    @Test fun `a capped imdb id only contradicts a smaller one`() {
        val show = UsenetSearchRequest(title = "The Show", imdbId = "tt33043892", tmdbId = "456", tvdbId = "789",
            series = true, season = 1, episode = 1)
        fun kept(vararg ids: Pair<String, String>, request: UsenetSearchRequest = show): Boolean {
            val attributes = ids.joinToString("") { (name, value) -> """<newznab:attr name="$name" value="$value"/>""" }
            val feed = """<rss xmlns:newznab="http://www.newznab.com/DTD/2010/feeds/attributes/"><channel><item>
                <title>The.Show.S01E01.1080p</title><enclosure url="https://indexer.test/1.nzb" type="application/x-nzb"/>
                $attributes</item></channel></rss>"""
            val found = NewznabProtocol.releases(feed, indexer).releases
            assertEquals(1, found.size)
            return NewznabProtocol.filterQueryResults(request, found, rejectConflictingIds = true, strictTitleMatching = false).isNotEmpty()
        }
        assertTrue(kept("imdbid" to "16777215", "tmdbid" to "456", "tvdbid" to "789"))
        assertTrue(kept("imdb" to "tt16777215"))
        // An older series' ID was never capped: the release is of a newer series of its name.
        assertFalse(kept("imdbid" to "16777215", request = show.copy(imdbId = "tt0090481")))
        assertFalse(kept("imdbid" to "16777215", request = show.copy(imdbId = "tt16777214")))
        assertFalse(kept("imdbid" to "16777215", "tvdbid" to "999"))
        assertFalse(kept("imdbid" to "999", "tvdbid" to "789"))
        // Only IMDb IDs are capped so.
        assertFalse(kept("tvdbid" to "16777215"))
    }

    @Test fun `a conflicting known id rejects an exact title even if another id agrees`() {
        val movie = UsenetSearchRequest(title = "The Perfect Lie", imdbId = "tt00123", tmdbId = "456")
        val exact = UsenetRelease("The.Perfect.Lie.1080p", "url")
        val accepted = listOf(exact, exact.copy(imdbId = 123), exact.copy(tvdbId = 789))
        val conflicting = listOf(exact.copy(imdbId = 999), exact.copy(imdbId = 123, tmdbId = 999))
        for (strict in listOf(false, true)) {
            assertEquals(accepted, NewznabProtocol.filterQueryResults(movie, accepted + conflicting,
                rejectConflictingIds = true, strictTitleMatching = strict))
        }
    }

    @Test fun `title searches drop the endpoint's own search terms and use the generic search when offered`() {
        val withQuery = indexer.copy(apiUrl = "https://indexer.test/api?q=stale&imdbid=9&custom=value")
        val url = NewznabProtocol.searchUrl(withQuery, UsenetSearchRequest(title = "The Movie", year = 2020), NewznabCapabilities(
            movieParams = setOf("q", "year")))!!
        assertEquals("search", url.queryParameter("t"))
        assertEquals("The Movie", url.queryParameter("q"))
        assertNull(url.queryParameter("imdbid"))
        assertNull(url.queryParameter("year"))
        assertEquals("value", url.queryParameter("custom"))
        // Without a generic search, the movie search takes the year.
        val movie = NewznabProtocol.searchUrl(indexer, UsenetSearchRequest(title = "The Movie", year = 2020),
            NewznabCapabilities(movieParams = setOf("q", "year"), searchAvailable = false))!!
        assertEquals("movie", movie.queryParameter("t"))
        assertEquals("2020", movie.queryParameter("year"))
        // A structured TV search gives the episode in its own fields.
        val show = NewznabProtocol.searchUrl(indexer, UsenetSearchRequest(title = "A Show", series = true, season = 2, episode = 3),
            NewznabCapabilities(tvParams = setOf("q", "season", "ep"), searchAvailable = false))!!
        assertEquals("A Show", show.queryParameter("q"))
        assertEquals("2", show.queryParameter("season"))
        assertEquals("3", show.queryParameter("ep"))
    }

    @Test fun `text fallback rejects wrong title year and episode but allows season packs`() {
        val movie = UsenetSearchRequest(title = "The Movie", year = 2020)
        assertTrue(NewznabProtocol.matches(UsenetRelease("The.Movie.2020.1080p", "url"), movie, false))
        assertTrue(NewznabProtocol.matches(UsenetRelease("The.Movie.2021.1080p", "url"), movie, false))
        assertFalse(NewznabProtocol.matches(UsenetRelease("The.Movie.2022.1080p", "url"), movie, false))
        assertFalse(NewznabProtocol.matches(UsenetRelease("Another.Movie.2020.1080p", "url"), movie, false))
        assertTrue(NewznabProtocol.matches(UsenetRelease("The.Movie.(2020).1080p", "url"), movie, false))
        // Year-like words in the title are not the release year.
        val sequel = UsenetSearchRequest(title = "Blade Runner 2049", year = 2017)
        assertTrue(NewznabProtocol.matches(UsenetRelease("Blade.Runner.2049.2017.2160p", "url"), sequel, false))
        assertTrue(NewznabProtocol.matches(UsenetRelease("Blade.Runner.2049.1080p", "url"), sequel, false))
        assertFalse(NewznabProtocol.matches(UsenetRelease("Blade.Runner.2049.2019.1080p", "url"), sequel, false))
        assertTrue(NewznabProtocol.matches(UsenetRelease("1917.2019.1080p", "url"), UsenetSearchRequest(title = "1917", year = 2019), false))
        val series = UsenetSearchRequest(title = "A Show", series = true, season = 1, episode = 5)
        assertFalse(NewznabProtocol.matches(UsenetRelease("A.Show.S01E04.1080p", "url"), series, true))
        assertFalse(NewznabProtocol.matches(UsenetRelease("A.Show.1x04.1080p", "url"), series, true))
        assertTrue(NewznabProtocol.matches(UsenetRelease("A.Show.S01E01-E10", "url"), series, false))
        // A hyphen spans a range; episodes written one after another are a list of exactly those.
        fun episode(title: String, number: Int) =
            NewznabProtocol.matches(UsenetRelease(title, "url"), series.copy(episode = number), true)
        assertTrue(episode("A.Show.S01E01-05.1080p", 3))
        assertTrue(episode("A.Show.S01E04E05E06.1080p", 6))
        assertTrue(episode("A.Show.S01E04E05E06.1080p", 5))
        assertFalse(episode("A.Show.S01E04E06.1080p", 5))
        assertTrue(episode("A.Show.S01E04E06.1080p", 6))
        assertTrue(episode("A.Show.S01E01E02-E04.1080p", 3))
        assertTrue(episode("A.Show.1x04-06.1080p", 5))
        assertFalse(episode("A.Show.S01E04-1080p", 5))
        assertTrue(NewznabProtocol.matches(UsenetRelease("A.Show.S01.Complete", "url"), series, false))
        assertFalse(NewznabProtocol.matches(UsenetRelease("A.Show.S02.Complete", "url"), series, true))
    }

    private fun seriesKept(show: UsenetSearchRequest, vararg names: String) =
        NewznabProtocol.seriesResultsOf(show, names.map { UsenetRelease(it, it) }).map { it.title }

    @Test fun `a series' results named with another series' year are dropped`() {
        // The Korean Suits (2018) shares its name with the American one (2011).
        val korean = UsenetSearchRequest(title = "Suits", year = 2018, seasonYear = 2018, series = true, season = 1, episode = 2)
        val names = arrayOf("Suits.2018.S01E02.1080p.NF.WEB-DL.H.264-TSRG",
            "Suits.S01E02.2011.1080p.Netflix.WEB-DL.AVC.DDP.5.1-DBTV",
            "Suits (2011) S01E02 1080p BluRay x265 10bit HEVC",
            "Suits.2011.S01E02.1080p.NF.WEBRip.H.264-PTerWEB",
            "Suits 2011 1x02 Errores Y Omisiones Micro-HD",
            "Suits.S01E02.1080p.BluRay.H264-GERUDO",
            "8f3a2c1d9e7b6a5f4e3d2c1b")
        assertEquals(listOf("Suits.2018.S01E02.1080p.NF.WEB-DL.H.264-TSRG", "Suits.S01E02.1080p.BluRay.H264-GERUDO",
            "8f3a2c1d9e7b6a5f4e3d2c1b"), seriesKept(korean, *names))
        // Without the series' year every name passes.
        assertEquals(names.toList(), seriesKept(korean.copy(year = null), *names))

        // A later season is named with the series' first year or the season's, within one.
        val american = UsenetSearchRequest(title = "Suits", year = 2011, seasonYear = 2019, series = true, season = 9, episode = 1)
        assertEquals(listOf("Suits.2011.S09E01.1080p", "Suits.S09E01.2019.1080p", "Suits.S09E01.2020.720p"),
            seriesKept(american, "Suits.2011.S09E01.1080p", "Suits.S09E01.2019.1080p", "Suits.S09E01.2020.720p", "Suits.2015.S09E01.1080p"))
        // With the season's year unknown, any year of the series' run.
        val unknownSeason = american.copy(seasonYear = null, lastYear = 2019)
        assertEquals(listOf("Suits.2016.S09E01.1080p"), seriesKept(unknownSeason, "Suits.2016.S09E01.1080p", "Suits.2022.S09E01.1080p"))
    }

    @Test fun `title words, dates and spans of years are not a series' year`() {
        val show = UsenetSearchRequest(title = "1923", year = 2022, seasonYear = 2022, series = true, season = 1, episode = 1)
        assertEquals(listOf("1923.S01E01.1080p.WEB", "1923.2022.S01E01.720p"),
            seriesKept(show, "1923.S01E01.1080p.WEB", "1923.2022.S01E01.720p", "1923.2019.S01E01.720p"))
        // A daily show's date is the day an episode aired, and a span of years in a pack is no one year.
        val daily = UsenetSearchRequest(title = "The Daily Show", year = 1996, seasonYear = 1996, series = true, season = 29, episode = 50)
        assertEquals(2, seriesKept(daily, "The.Daily.Show.2024.05.12.Guest.720p.WEB", "The.Daily.Show.S29.2020-2024.1080p").size)
        // A pack of several seasons may carry any of their years.
        assertEquals(1, seriesKept(show.copy(year = 2011, seasonYear = 2011), "Show.S01-S03.2013.1080p").size)
    }

    @Test fun `a series' results with another country's tag are dropped when a series of its name is known`() {
        val uk = UsenetSearchRequest(title = "The Office", year = 2001, seasonYear = 2001, countries = setOf("GB"),
            namesakes = listOf(UsenetNamesake(2005, setOf("US"), 5765)), series = true, season = 1, episode = 1)
        assertEquals(listOf("The.Office.UK.S01E01.720p", "The.Office.S01E01.1080p.BluRay"),
            seriesKept(uk, "The.Office.US.S01E01.720p", "The.Office.UK.S01E01.720p", "The.Office.S01E01.1080p.BluRay"))
        // Without a known series of its name a country tag says nothing; "us" in the title is no tag.
        assertEquals(1, seriesKept(uk.copy(namesakes = null), "The.Office.US.S01E01.720p").size)
        assertEquals(1, seriesKept(UsenetSearchRequest(title = "This Is Us", year = 2016, seasonYear = 2016, countries = setOf("US"),
            namesakes = listOf(UsenetNamesake(2020, setOf("GB"), 50)), series = true, season = 1, episode = 1),
            "This.Is.Us.S01E01.1080p").size)
    }

    @Test fun `a newer series' bare names are another's once one is named with its year or country`() {
        val older = UsenetNamesake(2011, setOf("US"), 6055)
        val korean = UsenetSearchRequest(title = "Suits", year = 2018, seasonYear = 2018, countries = setOf("KR"), votes = 24,
            namesakes = listOf(older, UsenetNamesake(2018, setOf("JP"), 11)), series = true, season = 1, episode = 2)
        fun kept(show: UsenetSearchRequest, vararg names: String) =
            NewznabProtocol.withoutNamesakeReleases(show, names.map { UsenetRelease(it, it) }).map { it.title }
        val names = arrayOf("Suits.2018.S01E02.1080p.NF.WEB-DL-TSRG", "Suits.S01E02.1080p.BluRay.H264-GERUDO",
            "Suits - S01E02 - Errors and Omissions - Bluray-720p", "8f3a2c1d9e7b6a5f4e3d2c1b", "Pearson.S01E02.1080p")
        assertEquals(listOf("Suits.2018.S01E02.1080p.NF.WEB-DL-TSRG", "8f3a2c1d9e7b6a5f4e3d2c1b", "Pearson.S01E02.1080p"),
            kept(korean, *names))
        // Never emptied: without a release named with its year, the bare names stay.
        assertEquals(names.size - 1, kept(korean, *names.drop(1).toTypedArray()).size)
        // A year after the episode number is often the year it aired: a fitting one keeps its release,
        // but does not name the series.
        assertEquals(names.size, kept(korean, "Suits.S01E02.2018.1080p.WEB", *names.drop(1).toTypedArray()).size)
        assertEquals(4, kept(korean, *names, "Suits.S01E02.2018.1080p.WEB").size)
        // The older series counts only when it is by far the better known, and known enough.
        assertEquals(names.size, kept(korean.copy(namesakes = listOf(older.copy(votes = 9))), *names).size)
        assertEquals(names.size, kept(korean.copy(votes = 606), *names).size)
        assertEquals(3, kept(korean.copy(votes = 605), *names).size)
        assertEquals(names.size, kept(korean.copy(votes = null), *names).size)
        // The older series' own names are never touched by it.
        assertEquals(names.size, kept(korean.copy(year = 2011, votes = 6055, namesakes = listOf(UsenetNamesake(2018, setOf("KR"), 24))), *names).size)
        // A country tag names a series as well as a year does.
        val us = UsenetSearchRequest(title = "The Office", year = 2005, seasonYear = 2005, countries = setOf("US"), votes = 100,
            namesakes = listOf(UsenetNamesake(2001, setOf("GB"), 1030)), series = true, season = 2, episode = 1)
        assertEquals(listOf("The.Office.US.S02E01.720p"), kept(us, "The.Office.US.S02E01.720p", "The.Office.S02E01.720p"))
    }

    private fun airDay(date: String) = java.time.LocalDate.parse(date).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()

    @Test fun `a bare name is a namesake's when it gives its episode's name or was posted when only that episode was out`() {
        // Two series of one name, as well known as each other, whose S02E01 aired ten years apart.
        val older = UsenetEpisodeFacts(airDay("2016-07-01"), "Welcome to Your New Home")
        val newer = UsenetEpisodeFacts(airDay("2026-08-27"), "A Quiet Life")
        val first = UsenetSearchRequest(title = "Dark Matter", year = 2015, seasonYear = 2016, countries = setOf("CA"), votes = 912,
            episodeFacts = older, namesakes = listOf(UsenetNamesake(2024, setOf("US"), 903, newer)), series = true, season = 2, episode = 1)
        val second = UsenetSearchRequest(title = "Dark Matter", year = 2024, seasonYear = 2026, countries = setOf("US"), votes = 903,
            episodeFacts = newer, namesakes = listOf(UsenetNamesake(2015, setOf("CA"), 912, older)), series = true, season = 2, episode = 1)
        val releases = listOf(
            "Dark.Matter.S02E01.1080p.BluRay.x264-ROVERS" to "2017-06-25",
            "Dark.Matter.S02E01.Welcome.to.Your.New.Home.720p.WEB-DL.x265" to "2026-08-28",
            "Dark.Matter.S02E01.2160p.ATVP.WEB-DL.DV.HDR10P" to "2026-10-31",
            "Dark Matter_S02E01_A Quiet Life" to "2016-07-02",
            "Dark.Matter.2024.S02E01.A.Quiet.Life.1080p.WEB" to "2026-08-28",
            "Dark.Matter.S02E01.1080p.WEB.H264" to "2026-08-26",
            "8f3a2c1d9e7b6a5f4e3d2c1b" to "2026-10-31"
        ).map { (name, posted) -> UsenetRelease(name, name, publishedAt = airDay(posted)) }
        fun kept(show: UsenetSearchRequest, list: List<UsenetRelease> = releases) =
            NewznabProtocol.seriesResultsOf(show, list).map { it.title }
        // The episode's name decides first; without it, a bare name posted once the later episode was out
        // (within two days, for time zones) is that one's, and one posted before an episode aired is not of it.
        assertEquals(listOf("Dark.Matter.S02E01.1080p.BluRay.x264-ROVERS", "Dark.Matter.S02E01.Welcome.to.Your.New.Home.720p.WEB-DL.x265",
            "8f3a2c1d9e7b6a5f4e3d2c1b"), kept(first))
        assertEquals(listOf("Dark.Matter.S02E01.2160p.ATVP.WEB-DL.DV.HDR10P", "Dark Matter_S02E01_A Quiet Life",
            "Dark.Matter.2024.S02E01.A.Quiet.Life.1080p.WEB", "Dark.Matter.S02E01.1080p.WEB.H264", "8f3a2c1d9e7b6a5f4e3d2c1b"), kept(second))
        // Without the series' own episode, or the namesake's, only years and countries tell.
        assertEquals(releases.size - 1, kept(first.copy(episodeFacts = null)).size)
        assertEquals(releases.size - 1, kept(first.copy(namesakes = listOf(UsenetNamesake(2024, setOf("US"), 903)))).size)
        // Bare names posted since a less known namesake's episode aired are re-posts; before an episode aired, none is of it.
        assertEquals(kept(first), kept(first.copy(votes = 1806)))
        assertEquals(releases.size - 2, kept(first.copy(votes = 1807)).size)
        assertEquals(kept(second), kept(second.copy(votes = 9030)))
        // Bare names posted months after the later episode aired are re-posts of either, and stay unless
        // the later series has twice the votes.
        val reposts = listOf("Dark.Matter.S02E01.1080p.WEB-DL.DD5.1" to "2026-11-20", "Dark.Matter.S02E01.1080p.BluRay.REMUX" to "2027-02-01")
            .map { (name, posted) -> UsenetRelease(name, name, publishedAt = airDay(posted)) }
        assertEquals(listOf("Dark.Matter.S02E01.1080p.BluRay.REMUX"), kept(first, reposts))
        val betterKnown = first.copy(namesakes = listOf(UsenetNamesake(2024, setOf("US"), 1824, newer)))
        assertEquals(emptyList<String>(), kept(betterKnown, reposts))
        assertEquals(listOf("Dark.Matter.S02E01.1080p.BluRay.REMUX"), kept(betterKnown.copy(votes = 913), reposts))
        // Episodes that aired within days of each other leave the day a name was posted out of it.
        assertEquals(releases.size - 2, kept(first.copy(namesakes = listOf(UsenetNamesake(2024, setOf("US"), 903,
            newer.copy(aired = airDay("2016-07-02")))))).size)
        // A name without its post day, or a pack of several seasons, stays; a pack of the season does not.
        val packs = listOf(UsenetRelease("Dark.Matter.S02E01.2160p.WEB", "a"), UsenetRelease("Dark.Matter.S01-S03.1080p.BluRay", "b",
            publishedAt = airDay("2026-10-01")), UsenetRelease("Dark.Matter.S02.2160p.ATVP.WEB-DL", "c", publishedAt = airDay("2026-10-01")))
        assertEquals(listOf("Dark.Matter.S02E01.2160p.WEB", "Dark.Matter.S01-S03.1080p.BluRay"), kept(first, packs))
        // An episode name TMDB only numbers names nothing.
        val numbered = first.copy(namesakes = listOf(UsenetNamesake(2024, setOf("US"), 903, newer.copy(name = "Episode 1"))))
        assertEquals(listOf("Dark.Matter.S02E01.Episode.1.1080p.WEB"),
            kept(numbered, listOf(UsenetRelease("Dark.Matter.S02E01.Episode.1.1080p.WEB", "a", publishedAt = airDay("2017-01-01")))))
    }

    @Test fun `a newer series' bare names that give its episode's name are its own`() {
        // The newer series is far less known, so its bare names are the older one's unless they name its episode.
        val show = UsenetSearchRequest(title = "Suits", year = 2018, seasonYear = 2018, countries = setOf("KR"), votes = 24,
            episodeFacts = UsenetEpisodeFacts(airDay("2018-04-26"), "The Second Case"),
            namesakes = listOf(UsenetNamesake(2011, setOf("US"), 6055, UsenetEpisodeFacts(airDay("2011-06-30"), "Errors and Omissions"))),
            series = true, season = 1, episode = 2)
        val releases = listOf("Suits.S01E02.The.Second.Case.1080p.WEB", "Suits.S01E02.1080p.WEB-DL", "Suits.S01E02.1080p.BluRay")
            .map { UsenetRelease(it, it, publishedAt = airDay("2019-01-01")) }
        assertEquals(listOf("Suits.S01E02.The.Second.Case.1080p.WEB"),
            NewznabProtocol.withoutNamesakeReleases(show, NewznabProtocol.seriesResultsOf(show, releases)).map { it.title })
    }

    @Test fun `names are compared as releases spell them`() {
        assertTrue(NewznabProtocol.sameName("Marvel's Daredevil", "Marvels Daredevil"))
        assertTrue(NewznabProtocol.sameName("SUITS", "Suits"))
        assertFalse(NewznabProtocol.sameName("Suits LA", "Suits"))
        assertFalse(NewznabProtocol.sameName(null, "Suits"))
    }
}
