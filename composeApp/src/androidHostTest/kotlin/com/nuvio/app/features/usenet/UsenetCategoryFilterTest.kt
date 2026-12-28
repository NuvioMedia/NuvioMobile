package com.nuvio.app.features.usenet

import com.nuvio.app.features.usenet.UsenetCriterion.AGE
import com.nuvio.app.features.usenet.UsenetCriterion.AUDIO
import com.nuvio.app.features.usenet.UsenetCriterion.AUDIO_LANGUAGE
import com.nuvio.app.features.usenet.UsenetCriterion.CHANNEL
import com.nuvio.app.features.usenet.UsenetCriterion.ENCODE
import com.nuvio.app.features.usenet.UsenetCriterion.INDEXER
import com.nuvio.app.features.usenet.UsenetCriterion.QUALITY
import com.nuvio.app.features.usenet.UsenetCriterion.RESOLUTION
import com.nuvio.app.features.usenet.UsenetCriterion.SIZE
import com.nuvio.app.features.usenet.UsenetCriterion.VISUAL
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UsenetCategoryFilterTest {
    private val hdr = UsenetRelease("Movie.2024.1440p.WEB-DL.HEVC.DV.HDR10+.DDP5.1.Atmos.DTS-HD.MA.7.1-G",
        "hdr", size = 20, publishedAt = 10, indexerId = "a")
    private val sdr = UsenetRelease("Movie.2024.720p.BluRay.SDR.AAC2.0-G", "sdr", size = 30, publishedAt = 20, indexerId = "b")
    private val releases = listOf(hdr, sdr)

    @Test fun `each category reads release facts and preserves multiple tags and channels`() {
        assertEquals(setOf("1440p"), RESOLUTION.tags(hdr))
        assertEquals(setOf("WEB-DL"), QUALITY.tags(hdr))
        assertEquals(setOf("HEVC"), ENCODE.tags(hdr))
        assertTrue(VISUAL.tags(hdr).containsAll(listOf("DV", "HDR10+", "HDR+DV")))
        assertEquals(setOf("DD+", "Atmos", "DTS-HD MA"), AUDIO.tags(hdr))
        assertEquals(setOf("5.1", "7.1"), CHANNEL.tags(hdr))
        assertEquals(setOf("Unknown"), CHANNEL.tags(hdr.copy(title = "Film.2024.1080p")))
        assertEquals(setOf("144p"), RESOLUTION.tags(hdr.copy(title = "Film.2024.144p")))
        assertEquals(setOf("b"), INDEXER.tags(sdr))
    }

    @Test fun `any excluded tag hides a release and an included tag bypasses ordinary filters`() {
        var config = UsenetSourceConfiguration().withRules(CHANNEL, UsenetFilterRules(required = listOf("2.0", "5.1")))
            .withRules(AUDIO, UsenetFilterRules(excluded = listOf("Atmos")))
        assertEquals(listOf(sdr), NewznabProtocol.arrange(releases, config))
        config = config.copy(maxAgeDays = 1).withRules(VISUAL, UsenetFilterRules(included = listOf("DV")))
        assertEquals(listOf(hdr), NewznabProtocol.arrange(releases + hdr.copy(nzbUrl = "locked", passworded = true), config))
    }

    @Test fun `the first enabled criterion wins before preset limits and later criteria break ties`() {
        val config = UsenetSourceConfiguration(maxResults = 1, ranking = StreamRankingSettings(StreamRankingPreset.BALANCED))
            .withRules(RESOLUTION, UsenetFilterRules(preferred = listOf("1440p", "720p")))
            .withRules(QUALITY, UsenetFilterRules(preferred = listOf("BluRay", "WEB-DL")))
        fun first(vararg order: UsenetCriterion) = NewznabProtocol.arrange(releases, config.copy(sortPriority = order.toList())).single()
        assertEquals(hdr, first(RESOLUTION, QUALITY))
        assertEquals(sdr, first(QUALITY, RESOLUTION))
        assertEquals(hdr, first(AUDIO_LANGUAGE, RESOLUTION))
        val updated = config.copy(sortPriority = listOf(SIZE, AGE), smallestFirst = true)
        assertEquals(hdr, NewznabProtocol.arrange(releases, updated).single())
        assertEquals(sdr, NewznabProtocol.arrange(releases, updated.copy(sortPriority = listOf(AGE, SIZE))).single())
        assertEquals(updated, Json.decodeFromString<UsenetSourceConfiguration>(Json.encodeToString(updated)))
        assertEquals(sdr, NewznabProtocol.arrange(releases, config.copy(sortPriority = listOf(RESOLUTION))) { if (it == hdr) 2 else 1 }.single())
    }

    @Test fun `a newly preferred category joins the end of a chosen order`() {
        val chosen = UsenetSourceConfiguration(sortPriority = listOf(SIZE))
        assertEquals(listOf(SIZE, QUALITY), chosen.withRules(QUALITY, UsenetFilterRules(preferred = listOf("BluRay"))).sortPriority)
        assertEquals(null, UsenetSourceConfiguration().withRules(QUALITY, UsenetFilterRules(preferred = listOf("BluRay"))).sortPriority)
        // Indexer rules keep only indexers that still exist.
        val indexers = UsenetSourceConfiguration(indexers = listOf(UsenetIndexer(id = "a")))
            .withRules(INDEXER, UsenetFilterRules(required = listOf("a", "gone")))
        assertEquals(listOf("a"), indexers.rules(INDEXER).required)
    }
}
