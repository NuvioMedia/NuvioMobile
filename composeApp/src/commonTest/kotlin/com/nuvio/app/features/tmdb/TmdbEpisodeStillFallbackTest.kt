package com.nuvio.app.features.tmdb

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TmdbEpisodeStillFallbackTest {

    private fun video(
        season: Int,
        episode: Int,
        released: String? = null,
        thumbnail: String? = "https://episodes.metahub.space/tt26743760/$season/$episode/w780.jpg",
    ) = MetaVideo(
        id = "tt26743760:$season:$episode",
        title = "Episode $episode",
        released = released,
        thumbnail = thumbnail,
        season = season,
        episode = episode,
    )

    private fun enrichment(
        airDate: String? = "2025-01-10",
        thumbnail: String? = "https://image.tmdb.org/t/p/w500/still25.jpg",
        title: String? = "TMDB Title",
    ) = TmdbEpisodeEnrichment(
        title = title,
        overview = "TMDB Overview",
        thumbnail = thumbnail,
        seasonPoster = null,
        airDate = airDate,
        runtimeMinutes = 24,
    )

    @Test
    fun `s2e1 maps to tmdb 25 when released date matches within 1 day`() {
        val s1Videos = (1..24).map { video(season = 1, episode = it, released = "2023-10-22T14:00:00.000Z") }
        val s2e1 = video(season = 2, episode = 1, released = "2025-01-10T14:00:00.000Z")
        val meta = MetaDetails(
            id = "tt26743760",
            type = "series",
            name = "The Apothecary Diaries",
            videos = s1Videos + s2e1,
        )
        val episodeMap = mapOf(
            (1 to 25) to enrichment(
                airDate = "2025-01-10",
                thumbnail = "https://image.tmdb.org/t/p/w500/still25.jpg",
            ),
        )

        val result = TmdbMetadataService.applyEnrichment(
            meta = meta,
            enrichment = null,
            episodeMap = episodeMap,
            settings = TmdbSettings(useEpisodes = true),
        )

        val enrichedS2E1 = result.videos.last()
        assertEquals("https://image.tmdb.org/t/p/w500/still25.jpg", enrichedS2E1.thumbnail)
        assertEquals("Episode 1", enrichedS2E1.title)
        assertNull(enrichedS2E1.overview)
    }

    @Test
    fun `date diff greater than 1 day returns null`() {
        val s1Videos = (1..24).map { video(season = 1, episode = it) }
        val s2e1 = video(season = 2, episode = 1, released = "2025-01-12T14:00:00.000Z")
        val offsets = buildCumulativeSeasonOffsets(s1Videos + s2e1)
        val episodeMap = mapOf(
            (1 to 25) to enrichment(airDate = "2025-01-10"),
        )

        assertNull(resolveCumulativeTmdbEpisodeThumbnail(s2e1, offsets, episodeMap))
    }

    @Test
    fun `missing date on video or tmdb returns null`() {
        val s1Videos = (1..24).map { video(season = 1, episode = it) }
        val s2e1Missing = video(season = 2, episode = 1, released = null)
        val s2e2Present = video(season = 2, episode = 2, released = "2025-01-17T14:00:00.000Z")
        val offsets = buildCumulativeSeasonOffsets(s1Videos + s2e1Missing + s2e2Present)
        val episodeMap = mapOf(
            (1 to 25) to enrichment(airDate = "2025-01-10"),
            (1 to 26) to enrichment(airDate = null),
        )

        assertNull(resolveCumulativeTmdbEpisodeThumbnail(s2e1Missing, offsets, episodeMap))
        assertNull(resolveCumulativeTmdbEpisodeThumbnail(s2e2Present, offsets, episodeMap))
    }

    @Test
    fun `season already present directly in tmdb is unaffected`() {
        val s1e1 = video(season = 1, episode = 1, released = "2023-10-22T14:00:00.000Z")
        val s2e1 = video(season = 2, episode = 1, released = "2025-01-10T14:00:00.000Z")
        val meta = MetaDetails(
            id = "tt999",
            type = "series",
            name = "Regular Show",
            videos = listOf(s1e1, s2e1),
        )
        val episodeMap = mapOf(
            (1 to 1) to enrichment(airDate = "2023-10-22", thumbnail = "https://image.tmdb.org/t/p/w500/s1e1.jpg", title = "Direct S1E1"),
            (2 to 1) to enrichment(airDate = "2025-01-10", thumbnail = "https://image.tmdb.org/t/p/w500/s2e1.jpg", title = "Direct S2E1"),
            (1 to 2) to enrichment(airDate = "2025-01-10", thumbnail = "https://image.tmdb.org/t/p/w500/wrong.jpg", title = "Wrong"),
        )

        val result = TmdbMetadataService.applyEnrichment(
            meta = meta,
            enrichment = null,
            episodeMap = episodeMap,
            settings = TmdbSettings(useEpisodes = true),
        )

        assertEquals("https://image.tmdb.org/t/p/w500/s2e1.jpg", result.videos[1].thumbnail)
        assertEquals("Direct S2E1", result.videos[1].title)
    }

    @Test
    fun `season 0 is excluded from cumulative offset`() {
        val specials = (1..5).map { video(season = 0, episode = it) }
        val s1Videos = (1..24).map { video(season = 1, episode = it) }
        val s2e1 = video(season = 2, episode = 1, released = "2025-01-10T14:00:00.000Z")
        val offsets = buildCumulativeSeasonOffsets(specials + s1Videos + s2e1)

        assertEquals(24, offsets[2])
        assertNull(offsets[0])
    }

    @Test
    fun `empty or null still_path thumbnail returns null`() {
        val s1Videos = (1..24).map { video(season = 1, episode = it) }
        val s2e1 = video(season = 2, episode = 1, released = "2025-01-10T14:00:00.000Z")
        val offsets = buildCumulativeSeasonOffsets(s1Videos + s2e1)
        val episodeMapNull = mapOf((1 to 25) to enrichment(airDate = "2025-01-10", thumbnail = null))
        val episodeMapBlank = mapOf((1 to 25) to enrichment(airDate = "2025-01-10", thumbnail = "   "))

        assertNull(resolveCumulativeTmdbEpisodeThumbnail(s2e1, offsets, episodeMapNull))
        assertNull(resolveCumulativeTmdbEpisodeThumbnail(s2e1, offsets, episodeMapBlank))
    }
}
