package com.nuvio.app.features.streams

import com.nuvio.app.features.debrid.DebridProviders
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class StreamBadgePresentationTest {
    @Test
    fun `parses fusion badge url payload shape`() {
        val importedRules = StreamBadgeRulesParser.parse(
            sourceUrl = "https://example.test/fusion-tags-ume.json",
            payload = """
                {
                  "filters": [
                    {
                      "borderColor": "#27C04F",
                      "groupId": "media",
                      "id": "remux",
                      "imageURL": "https://example.test/remux.png",
                      "isEnabled": true,
                      "name": "REMUX",
                      "pattern": "(?i)\\bremux\\b",
                      "tagColor": "#27C04F",
                      "tagStyle": "filled",
                      "textColor": "#FFFFFF",
                      "type": "filter"
                    }
                  ],
                  "groups": [
                    {
                      "color": "#96CEB4",
                      "id": "media",
                      "isExpanded": true,
                      "name": "Media Source"
                    }
                  ]
                }
            """.trimIndent(),
        )

        assertEquals("https://example.test/fusion-tags-ume.json", importedRules.sourceUrl)
        assertEquals(1, importedRules.filters.size)
        assertEquals("REMUX", importedRules.filters.single().name)
        assertEquals("(?i)\\bremux\\b", importedRules.filters.single().pattern)
        assertEquals("https://example.test/remux.png", importedRules.filters.single().imageURL)
        assertEquals("Media Source", importedRules.groups.single().name)
    }

    @Test
    fun `attaches badges to every supported stream shape`() {
        val rules = StreamBadgeRules(
            imports = listOf(
                StreamBadgeImport(
                    sourceUrl = "https://example.test/badges.json",
                    filters = listOf(
                        StreamBadgeFilter(
                            name = "WEB",
                            pattern = "(?i)web-dl",
                            imageURL = "https://example.test/web.png",
                        ),
                        StreamBadgeFilter(
                            name = "REMUX",
                            pattern = "(?i)\\bremux\\b",
                            imageURL = "https://example.test/remux.png",
                        ),
                        StreamBadgeFilter(
                            name = "PLUGIN",
                            pattern = "(?i)plugin-source",
                            imageURL = "https://example.test/plugin.png",
                        ),
                        StreamBadgeFilter(
                            name = "TRUEHD",
                            pattern = "(?i)truehd",
                            imageURL = "https://example.test/truehd.png",
                        ),
                    ),
                ),
            ),
        )
        val normalUrlStream = StreamItem(
            name = "Movie.2026.1080p.WEB-DL-GRP",
            url = "https://example.test/movie.mp4",
            addonName = "Direct",
            addonId = "direct",
            badges = listOf(StreamBadge(name = "EXISTING", imageURL = "https://example.test/existing.png")),
        )
        val addonTorrentStream = StreamItem(
            infoHash = "abcdef1234567890abcdef1234567890abcdef12",
            addonName = "Addon",
            addonId = "addon:test",
            behaviorHints = StreamBehaviorHints(filename = "Movie.2026.2160p.REMUX-GRP.mkv"),
        )
        val pluginStream = StreamItem(
            title = "Plugin result",
            externalUrl = "https://example.test/plugin.m3u8",
            sourceName = "plugin-source",
            addonName = "Plugin Source",
            addonId = "plugin:test",
        )
        val debridStream = StreamItem(
            name = "Cached",
            infoHash = "1234567890abcdef1234567890abcdef12345678",
            addonName = "Addon",
            addonId = "addon:test",
            debridCacheStatus = StreamDebridCacheStatus(
                providerId = DebridProviders.TORBOX_ID,
                providerName = DebridProviders.Torbox.displayName,
                state = StreamDebridCacheState.CACHED,
                cachedName = "Movie.2026.TrueHD.7.1-GRP.mkv",
            ),
        )

        val presented = StreamBadgePresentation.apply(
            groups = listOf(
                AddonStreamGroup(
                    addonName = "Mixed",
                    addonId = "mixed",
                    streams = listOf(normalUrlStream, addonTorrentStream, pluginStream, debridStream),
                ),
            ),
            rules = rules,
        ).single().streams

        assertEquals(listOf("EXISTING", "WEB"), presented[0].badges.map { it.name })
        assertEquals(listOf("REMUX"), presented[1].badges.map { it.name })
        assertEquals(listOf("PLUGIN"), presented[2].badges.map { it.name })
        assertEquals(listOf("TRUEHD"), presented[3].badges.map { it.name })
    }

    @Test
    fun `uses only active badge import`() {
        val rules = StreamBadgeRules(
            imports = listOf(
                StreamBadgeImport(
                    sourceUrl = "https://example.test/inactive.json",
                    isActive = false,
                    filters = listOf(
                        StreamBadgeFilter(
                            name = "INACTIVE",
                            pattern = "(?i)web-dl",
                            imageURL = "https://example.test/inactive.png",
                        ),
                    ),
                ),
                StreamBadgeImport(
                    sourceUrl = "https://example.test/active.json",
                    isActive = true,
                    filters = listOf(
                        StreamBadgeFilter(
                            name = "ACTIVE",
                            pattern = "(?i)web-dl",
                            imageURL = "https://example.test/active.png",
                        ),
                    ),
                ),
            ),
        )

        val presented = StreamBadgePresentation.apply(
            groups = listOf(
                AddonStreamGroup(
                    addonName = "Direct",
                    addonId = "direct",
                    streams = listOf(
                        StreamItem(
                            name = "Movie.2026.1080p.WEB-DL-GRP",
                            url = "https://example.test/movie.mp4",
                            addonName = "Direct",
                            addonId = "direct",
                        ),
                    ),
                ),
            ),
            rules = rules,
        ).single().streams.single()

        assertEquals(listOf("ACTIVE"), presented.badges.map { it.name })
    }

    @Test
    fun `applies new rules after reusing the previous ones`() {
        fun rules(name: String, pattern: String) = StreamBadgeRules(
            imports = listOf(
                StreamBadgeImport(
                    sourceUrl = "https://example.test/badges.json",
                    filters = listOf(
                        StreamBadgeFilter(name = name, pattern = pattern, imageURL = "https://example.test/$name.png"),
                    ),
                ),
            ),
        )
        val group = AddonStreamGroup(
            addonName = "Direct",
            addonId = "direct",
            streams = listOf(
                StreamItem(
                    name = "Movie.2026.2160p.WEB-DL.REMUX-GRP",
                    url = "https://example.test/movie.mp4",
                    addonName = "Direct",
                    addonId = "direct",
                ),
            ),
        )
        fun badgeNames(rules: StreamBadgeRules) =
            StreamBadgePresentation.apply(listOf(group), rules).single().streams.single().badges.map { it.name }

        val webRules = rules("WEB", "(?i)web-dl")
        assertEquals(listOf("WEB"), badgeNames(webRules))
        assertEquals(listOf("WEB"), badgeNames(webRules))
        assertEquals(listOf("WEB"), badgeNames(rules("WEB", "(?i)web-dl")))
        assertEquals(listOf("REMUX"), badgeNames(rules("REMUX", "(?i)remux")))
        assertEquals(emptyList(), badgeNames(StreamBadgeRules()))
        assertEquals(listOf("WEB"), badgeNames(webRules))
    }

    @Test
    fun `keeps matched badges for streams with the same match key until the rules change`() {
        val rules = singleFilterRules("CACHED", "(?i)cached-release")
        val stream = StreamItem(name = "Movie.cached-release", url = "https://example.test/a.mp4", addonName = "A", addonId = "a")
        val key = StreamBadgeMatcher.matchKey(stream)

        assertEquals(null, StreamBadgePresentation.cachedBadges(key, rules))
        StreamBadgePresentation.match(stream, key, rules)
        val sameText = stream.copy(url = "https://example.test/b.mp4")
        assertEquals(key, StreamBadgeMatcher.matchKey(sameText))
        assertEquals(listOf("CACHED"), StreamBadgePresentation.cachedBadges(key, rules)?.map { it.name })

        StreamBadgePresentation.hasFilters(singleFilterRules("OTHER", "(?i)other"))
        assertEquals(null, StreamBadgePresentation.cachedBadges(key, rules))
    }

    @Test
    fun `merges matched badges by match key and leaves the other streams as they are`() {
        val existing = StreamBadge(name = "EXISTING", imageURL = "https://example.test/existing.png")
        val matchedStream = StreamItem(name = "Matched", url = "https://example.test/a.mp4", addonName = "A", addonId = "a", badges = listOf(existing))
        val otherStream = StreamItem(name = "Other", url = "https://example.test/b.mp4", addonName = "A", addonId = "a")
        val untouchedGroup = AddonStreamGroup(addonName = "B", addonId = "b", streams = listOf(otherStream.copy(addonName = "B", addonId = "b")))
        val groups = listOf(AddonStreamGroup(addonName = "A", addonId = "a", streams = listOf(matchedStream, otherStream)), untouchedGroup)
        val web = StreamBadge(name = "WEB", imageURL = "https://example.test/web.png")

        val merged = StreamBadgePresentation.merge(
            groups,
            mapOf(StreamBadgeMatcher.matchKey(matchedStream) to listOf(existing, web)),
        )

        assertEquals(listOf("EXISTING", "WEB"), merged[0].streams[0].badges.map { it.name })
        assertSame(otherStream, merged[0].streams[1])
        assertSame(untouchedGroup, merged[1])
        assertSame(groups, StreamBadgePresentation.merge(groups, mapOf("unknown" to listOf(web))))
    }

    private fun singleFilterRules(name: String, pattern: String) = StreamBadgeRules(
        imports = listOf(
            StreamBadgeImport(
                sourceUrl = "https://example.test/$name.json",
                filters = listOf(StreamBadgeFilter(name = name, pattern = pattern, imageURL = "https://example.test/$name.png")),
            ),
        ),
    )
}
