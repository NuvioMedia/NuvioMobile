package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class StreamAccordionSectionTest {

    private fun makeStream(
        url: String,
        sourceName: String,
        qualityBadge: String,
        health: StreamHealthStatus = StreamHealthStatus.UNCHECKED,
    ) = StreamItem(
        addonName = "3rabi",
        addonId = "plugin:3rabi",
        sourceName = sourceName,
        url = url,
        name = "$sourceName - $qualityBadge",
        badges = listOf(StreamBadge(name = qualityBadge)),
        healthStatus = health,
    )

    @Test
    fun `selectBestMatchStream prefers working high-quality stream over broken higher resolution`() {
        val broken4k = makeStream("https://example.com/4k.mp4", "AnimeRift", "4K", StreamHealthStatus.BROKEN)
        val working1080 = makeStream("https://example.com/1080.mp4", "Anime3rb", "1080p", StreamHealthStatus.WORKING)
        val working720 = makeStream("https://example.com/720.mp4", "Elif", "720p", StreamHealthStatus.WORKING)

        val group = AddonStreamGroup(
            addonName = "3rabi",
            addonId = "plugin:3rabi",
            streams = listOf(broken4k, working720, working1080),
        )

        val best = selectBestMatchStream(
            groups = listOf(group),
            debridEnabled = false,
            episodeProgress = null,
        )
        assertNotNull(best)
        assertEquals("https://example.com/1080.mp4", best.url)

        val accordion = buildProviderAccordionItems(listOf(group), episodeProgress = null)
        assertEquals("Anime3rb", accordion.first().sourceName)
        assertEquals(1, accordion.first().workingCount)
    }

    @Test
    fun `hasArabicTag treats arabic sub as positive and without arabic sub as negative`() {
        val withArabic = StreamItem(
            addonName = "KickAssAnime",
            addonId = "plugin:kaa",
            sourceName = "KickAssAnime",
            url = "https://example.com/ar.m3u8",
            name = "KickAssAnime (VidStreaming) • ترجمة عربية",
        )
        val withoutArabic = StreamItem(
            addonName = "KickAssAnime",
            addonId = "plugin:kaa",
            sourceName = "KickAssAnime",
            url = "https://example.com/noar.m3u8",
            name = "KickAssAnime (VidStreaming) • بدون ترجمة عربية",
        )
        kotlin.test.assertTrue(withArabic.hasArabicTag())
        kotlin.test.assertFalse(withoutArabic.hasArabicTag())
    }

    @Test
    fun `version labels distinguish same-name repo and dev scrapers in both grouped and ungrouped modes`() {
        val repoScraper = com.nuvio.app.features.plugins.PluginScraper(
            id = "repo:kaa",
            repositoryUrl = "https://example.com/repo.json",
            name = "KickAssAnime",
            description = "",
            version = "3",
            filename = "kaa.cs3",
            supportedTypes = listOf("series"),
            enabled = true,
            manifestEnabled = true,
            code = "",
        )
        val devScraper = repoScraper.copy(
            id = "dev:KickAssAnime",
            repositoryUrl = com.nuvio.app.features.plugins.DEV_SIDELOAD_REPOSITORY_URL,
            version = "v4",
        )
        val blankRepoScraper = repoScraper.copy(id = "repo:blank", name = "BlankRepo", version = "  ")
        val blankDevScraper = devScraper.copy(id = "dev:Blank", name = "BlankDev", version = "  ")
        val scrapers = listOf(repoScraper, devScraper, blankRepoScraper, blankDevScraper)

        val ungroupedLabels = buildScraperVersionLabelsByAddonId(scrapers)
        assertEquals("v3", ungroupedLabels["plugin:repo:kaa"])
        assertEquals("dev • v4", ungroupedLabels["plugin:dev:KickAssAnime"])
        assertEquals(null, ungroupedLabels["repo:kaa"])
        assertEquals(null, ungroupedLabels["plugin:repo:blank"])
        assertEquals("dev", ungroupedLabels["plugin:dev:Blank"])

        val groupedLabels = buildScraperVersionLabelsByRepoSource(scrapers)
        assertEquals("v3", groupedLabels["plugin-repo:https://example.com/repo.json" to "KickAssAnime"])
        assertEquals("dev • v4", groupedLabels["plugin-repo:dev://local" to "KickAssAnime"])
        assertEquals("dev", groupedLabels["plugin-repo:dev://local" to "BlankDev"])
    }
}
