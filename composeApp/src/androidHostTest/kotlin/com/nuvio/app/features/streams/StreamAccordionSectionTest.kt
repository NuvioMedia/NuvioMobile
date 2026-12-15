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
}
