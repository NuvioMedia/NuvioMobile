package com.nuvio.app.features.player

import java.io.File
import java.net.URI
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PersonalSubtitleStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val season = PersonalSubtitleSeason(1, "tt123", 3, setOf(17, 18))
    private fun entry(episode: Int, text: String = "Hello") =
        PreparedPersonalSubtitle(episode, "S03E$episode.ar.srt",
            "1\n00:00:01,000 --> 00:00:02,000\n$text\n", "srt", "ar")

    @Test fun removingOneEpisodeNeitherRemovesItsNeighbourNorAReplacement() {
        val store = PersonalSubtitleStore(temp.newFolder())
        val old = store.saveBatch(season, listOf(entry(17), entry(18)), 0)
        val replaced = store.saveBatch(season, listOf(entry(17, "New")), 0)
        assertFailsWith<IllegalStateException> {
            store.deleteEpisode(season, 17, old.getValue(17).url, 0)
        }
        store.deleteEpisode(season, 17, replaced.getValue(17).url, 0)
        assertNull(store.load(season.key(17)))
        assertEquals(old[18], store.load(season.key(18)))
    }

    @Test fun noManifestDoesNotDelayOrdinarySubtitleSelection() {
        val store = PersonalSubtitleStore(temp.newFolder())
        assertTrue(!store.hasSeason(season.key(17)))
        store.saveBatch(season, listOf(entry(17)), store.generation(1))
        assertTrue(store.hasSeason(season.key(17)))
        assertTrue(!store.hasSeason(season.key(17).copy(season = 4)))
        store.deleteSeason(season, store.generation(1))
        assertTrue(!store.hasSeason(season.key(17)))
    }

    @Test fun batchPersistsAcrossRestartAndIsolatedFromOrdinaryPrune() {
        val root = temp.newFolder()
        val store = PersonalSubtitleStore(root)
        val saved = store.saveBatch(season, listOf(entry(17), entry(18)), store.generation(1))
        DeviceSubtitleStore(root).prune(1, emptySet())
        val restarted = PersonalSubtitleStore(root)
        assertEquals(saved[17], restarted.load(season.key(17)))
        assertEquals(saved[18], restarted.load(season.key(18)))
        assertNull(restarted.load(season.key(17).copy(profileId = 2)))
        assertNull(restarted.load(season.key(17).copy(workId = "tt456")))
        assertNull(restarted.load(season.key(17).copy(season = 4)))
        assertNull(restarted.load(season.key(99)))
    }

    @Test fun invalidBatchDoesNotReplaceExistingRecords() {
        val store = PersonalSubtitleStore(temp.newFolder())
        val original = store.saveBatch(season, listOf(entry(17)), store.generation(1))
        assertFailsWith<IllegalArgumentException> {
            store.saveBatch(season, listOf(entry(17, "Replacement"), entry(99)), store.generation(1))
        }
        assertEquals(original[17], store.load(season.key(17)))
        assertNull(store.load(season.key(18)))
    }

    @Test fun reimportUpdatesOnlyMatchedEpisodeAndRejectsCorruptCopy() {
        val store = PersonalSubtitleStore(temp.newFolder())
        val original = store.saveBatch(season, listOf(entry(17), entry(18)), store.generation(1))
        val replacement = store.saveBatch(season, listOf(entry(17, "New")), store.generation(1))
        val current = assertNotNull(store.load(season.key(17)))
        assertEquals(replacement[17], current)
        assertEquals(original[18], store.load(season.key(18)))
        assertTrue(original[17]?.url != current.url)
        File(URI(current.url)).writeText("corrupt")
        assertNull(store.load(season.key(17)))
        assertNotNull(store.load(season.key(18)))
    }

    @Test fun deletingSeasonDoesNotTouchOtherSeasonsProfilesOrManualFiles() {
        val root = temp.newFolder()
        val store = PersonalSubtitleStore(root)
        val otherSeason = season.copy(season = 4)
        val otherProfile = season.copy(profileId = 2)
        val manualTarget = LocalSubtitleTarget(1, season.workId, "tt123:3:17")
        val ordinary = DeviceSubtitleStore(root)
        val manual = ordinary.save(manualTarget, "ordinary", "srt")
        val removed = store.saveBatch(season, listOf(entry(17), entry(18)), store.generation(1))
        store.saveBatch(otherSeason, listOf(entry(17)), store.generation(1))
        store.saveBatch(otherProfile, listOf(entry(17)), store.generation(2))
        assertEquals(2, store.deleteSeason(season, store.generation(1)))
        assertNull(store.load(season.key(17)))
        assertNull(store.load(season.key(18)))
        assertTrue(removed.values.none { File(URI(it.url)).exists() })
        assertNotNull(store.load(otherSeason.key(17)))
        assertNotNull(store.load(otherProfile.key(17)))
        assertTrue(ordinary.validate(manualTarget, manual))
        assertEquals(0, store.deleteSeason(season, store.generation(1)))
    }

    @Test fun staleImportCannotRecreateDeletedProfile() {
        val store = PersonalSubtitleStore(temp.newFolder())
        val previous = store.generation(1)
        store.saveBatch(season, listOf(entry(17)), previous)
        store.removeProfile(1)
        assertNull(store.load(season.key(17)))
        assertFailsWith<IllegalStateException> {
            store.saveBatch(season, listOf(entry(17)), previous)
        }
    }
}
