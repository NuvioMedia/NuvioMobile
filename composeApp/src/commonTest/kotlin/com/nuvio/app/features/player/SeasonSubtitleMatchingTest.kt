package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SeasonSubtitleMatchingTest {
    @Test fun acceptsExplicitSingleEpisodeNumbers() {
        val rows = matchSeasonSubtitleFiles(
            listOf("Show.S03E17.1080p.BluRay.ar.srt", "folder/Show 3x18.ass", "S03E19 - Title.vtt"),
            3, setOf(17, 18, 19),
        )
        assertEquals(listOf(17, 18, 19), rows.map { it.episode })
    }

    @Test fun rejectsWrongSeasonAndUnknownEpisode() {
        val rows = matchSeasonSubtitleFiles(listOf("S04E17.srt", "S03E99.srt", "episode 17.srt", "S03E17.zip"), 3, setOf(17))
        assertEquals(listOf(SeasonSubtitleRejection.WrongSeason, SeasonSubtitleRejection.UnknownEpisode,
            SeasonSubtitleRejection.MissingOrAmbiguousNumber, SeasonSubtitleRejection.UnsupportedFormat), rows.map { it.rejection })
    }

    @Test fun rejectsMultiEpisodeAndConflictingNumbers() {
        val rows = matchSeasonSubtitleFiles(listOf("S03E17E18.srt", "S03E17-E18.srt", "S03E17-18.srt",
            "S03E17.S03E18.srt", "3x17-18.srt"), 3, setOf(17, 18))
        rows.forEach {
            assertNull(it.episode)
            assertEquals(SeasonSubtitleRejection.MissingOrAmbiguousNumber, it.rejection)
        }
    }

    @Test fun duplicatesNeverSelectFirstByAccident() {
        val rows = matchSeasonSubtitleFiles(listOf("S03E17.ar.srt", "other/S03E17.en.srt", "S03E18.ar.srt"), 3, setOf(17, 18))
        assertEquals(listOf(null, null, 18), rows.map { it.episode })
        assertEquals(SeasonSubtitleRejection.DuplicateEpisode, rows[0].rejection)
        assertEquals(SeasonSubtitleRejection.DuplicateEpisode, rows[1].rejection)
    }

    @Test fun acceptsTxtCandidateWithEpisodeNumberAndRejectsReadmeTxt() {
        val rows = matchSeasonSubtitleFiles(listOf("Show.S03E17.ar.txt", "README.txt"), 3, setOf(17))
        assertEquals(listOf(17, null), rows.map { it.episode })
        assertEquals(SeasonSubtitleRejection.MissingOrAmbiguousNumber, rows[1].rejection)
    }
}
