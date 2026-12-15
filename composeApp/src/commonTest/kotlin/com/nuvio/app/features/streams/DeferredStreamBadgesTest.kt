package com.nuvio.app.features.streams

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DeferredStreamBadgesTest {
    @Test
    fun `shows the group first and hands over the badges once matched`() = runTest {
        val rules = rules("DEFERRED-WEB", "(?i)web-dl")
        val group = group(stream("Movie.2026.1080p.WEB-DL-GRP"), stream("Movie.2026.1080p.HDTV-GRP"))
        val shown = MutableList(1) { group }
        val badges = deferred(rules) { matched -> shown[0] = mergeInto(shown[0], matched) }

        val presented = badges.present(group)
        shown[0] = presented

        assertTrue(presented.streams.all { it.badges.isEmpty() })
        advanceUntilIdle()
        assertEquals(listOf(listOf("DEFERRED-WEB"), emptyList()), shown[0].streams.map { stream -> stream.badges.map { it.name } })
    }

    @Test
    fun `matches the streams that need badges before they are shown`() = runTest {
        val rules = rules("NOW-WEB", "(?i)web-dl")
        val formatted = stream("Movie.2026.1080p.WEB-DL-GRP", url = "https://example.test/formatted.mp4")
        val later = stream("Movie.2026.2160p.WEB-DL-GRP", url = "https://example.test/later.mp4")
        val badges = deferred(rules) {}

        val presented = badges.present(group(formatted, later)) { it.url == formatted.url }

        assertEquals(listOf("NOW-WEB"), presented.streams[0].badges.map { it.name })
        assertTrue(presented.streams[1].badges.isEmpty())
    }

    @Test
    fun `applies badges matched earlier without waiting`() = runTest {
        val rules = rules("KNOWN-WEB", "(?i)web-dl")
        val stream = stream("Movie.2026.720p.WEB-DL-GRP")
        deferred(rules) {}.present(group(stream))
        advanceUntilIdle()

        val again = deferred(rules) {}.present(group(stream.copy(url = "https://example.test/again.mp4")))

        assertEquals(listOf("KNOWN-WEB"), again.streams.single().badges.map { it.name })
    }

    @Test
    fun `keeps queued streams while paused and matches them on resume`() = runTest {
        val rules = rules("PAUSED-WEB", "(?i)web-dl")
        val matchedKeys = mutableListOf<String>()
        val badges = deferred(rules) { matched -> matchedKeys += matched.keys }
        val stream = stream("Movie.2026.480p.WEB-DL-GRP")

        badges.present(group(stream))
        badges.pause()
        advanceUntilIdle()
        assertTrue(matchedKeys.isEmpty())

        badges.resume()
        advanceUntilIdle()
        assertEquals(listOf(StreamBadgeMatcher.matchKey(stream)), matchedKeys)
    }

    @Test
    fun `cancel forgets the queued streams`() = runTest {
        val rules = rules("CANCELLED-WEB", "(?i)web-dl")
        val matchedKeys = mutableListOf<String>()
        val badges = deferred(rules) { matched -> matchedKeys += matched.keys }

        badges.present(group(stream("Movie.2026.576p.WEB-DL-GRP")))
        badges.cancel()
        badges.resume()
        advanceUntilIdle()

        assertTrue(matchedKeys.isEmpty())
    }

    // The test's own scope: advanceUntilIdle() doesn't run background work. The worker ends once
    // its queue is empty.
    private fun TestScope.deferred(
        rules: StreamBadgeRules,
        onMatched: (Map<String, List<StreamBadge>>) -> Unit,
    ) = DeferredStreamBadges(this, rules, onMatched)

    private fun mergeInto(group: AddonStreamGroup, matched: Map<String, List<StreamBadge>>) =
        StreamBadgePresentation.merge(listOf(group), matched).single()

    private fun group(vararg streams: StreamItem) =
        AddonStreamGroup(addonName = "Direct", addonId = "direct", streams = streams.toList())

    private fun stream(name: String, url: String = "https://example.test/${name.hashCode()}.mp4") =
        StreamItem(name = name, url = url, addonName = "Direct", addonId = "direct")

    private fun rules(name: String, pattern: String) = StreamBadgeRules(
        imports = listOf(
            StreamBadgeImport(
                sourceUrl = "https://example.test/$name.json",
                filters = listOf(StreamBadgeFilter(name = name, pattern = pattern, imageURL = "https://example.test/$name.png")),
            ),
        ),
    )
}
