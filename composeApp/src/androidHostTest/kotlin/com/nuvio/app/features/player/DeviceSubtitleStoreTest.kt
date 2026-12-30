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
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeviceSubtitleStoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun editorRequestsAreScopedSurviveRestartAndExpireOnDeletion() {
        val root = temp.newFolder()
        val key = LocalSubtitleTarget(1, "show", "episode")
        DeviceSubtitleStore(root).markEditor(key, 0, "clock")
        val store = DeviceSubtitleStore(root)
        store.saveEditorTerms(key, 0, "اسم")
        assertEquals("اسم", store.editorTerms(key.copy(videoId = "another")))
        assertEquals("", store.editorTerms(key.copy(profileId = 2)))
        assertTrue(store.matchesEditor(key, "clock"))
        assertFalse(store.matchesEditor(key, "other"))
        assertFalse(store.matchesEditor(key.copy(profileId = 2), "clock"))
        assertFalse(store.matchesEditor(key.copy(videoId = "other"), "clock"))
        store.removeProfile(1)
        assertFalse(store.matchesEditor(key, "clock"))
        assertFailsWith<IllegalStateException> { store.markEditor(key, 0, "clock") }
    }

    @Test fun historyDoesNotRestoreDeletedCopiesAndSeasonFilesRemainReachable() {
        val root = temp.newFolder()
        val store = DeviceSubtitleStore(root)
        val personal = PersonalSubtitleStore(root)
        val target = LocalSubtitleTarget(1, "show", "s6e3")
        val video = LibraryVideo(target, "Show", 6, 3)
        store.recordVideo(video, 0)
        fun saved() = savedSubtitleVideos(1, store.recordedVideos(1) + video, emptyList(), store, personal)
        assertTrue(saved().isEmpty())
        val url = store.save(target, "hello", "srt")
        assertEquals(listOf(video), saved())
        store.deleteCopy(target, url, 0)
        assertTrue(saved().isEmpty())
        val season = PersonalSubtitleSeason(1, "show", 6, setOf(3, 4))
        val record = personal.saveBatch(season, listOf(PreparedPersonalSubtitle(4, "four.srt", "hello", "srt", "en")), 0)
        assertEquals(4, saved().single().episode)
        personal.deleteEpisode(season, 4, record.getValue(4).url, 0)
        assertTrue(saved().isEmpty())
    }

    @Test fun managedCopiesKeepTheirNamesAndCannotBeRemovedAcrossProfiles() {
        val root = temp.newFolder()
        val store = DeviceSubtitleStore(root)
        val key = LocalSubtitleTarget(1, "show", "episode")
        val url = store.save(key, "hello", "srt", displayName = "episode.ar.srt")
        val video = LibraryVideo(key, "Show", 2, 3)
        store.recordVideo(video, 0)
        assertEquals(listOf(video), DeviceSubtitleStore(root).recordedVideos(1))
        assertTrue(store.recordedVideos(2).isEmpty())
        assertEquals("episode.ar.srt", store.copies(key).single().fileName)
        assertFailsWith<NoSuchElementException> { store.deleteCopy(key.copy(profileId = 2), url, 0) }
        assertTrue(store.validate(key, url))
        store.deleteCopy(key, url, 0)
        assertTrue(store.copies(key).isEmpty())
        store.removeProfile(1)
        store.recordVideo(video, 0)
        assertTrue(store.recordedVideos(1).isEmpty())
    }

    @Test fun persistentFilesAreContentAddressedAndIsolated() {
        val root = temp.newFolder()
        val target = LocalSubtitleTarget(1, "tt123", "tt123:1:1")
        val text = "1\n00:00:01,000 --> 00:00:02,000\nHello\n"
        val first = DeviceSubtitleStore(root).save(target, text, "srt")
        val restarted = DeviceSubtitleStore(root)
        assertEquals(first, restarted.save(target, text, "srt"))
        assertTrue(restarted.validate(target, first))
        assertFalse(restarted.validate(target.copy(videoId = "tt123:1:2"), first))
        assertFalse(restarted.validate(target.copy(profileId = 2), first))
        File(URI(first)).writeText("corrupted")
        assertFalse(restarted.validate(target, first))
        val restored = restarted.save(target, text, "srt")
        assertTrue(restarted.validate(target, restored))
        File(URI(restored)).delete()
        assertFalse(restarted.validate(target, restored))
        assertTrue(restarted.ownsUrl(target, restored))
        assertFalse(restarted.ownsUrl(target.copy(parentMetaId = "other work"), restored))
        assertFalse(restarted.ownsUrl(target.copy(profileId = 2), restored))
    }

    @Test fun importStartedBeforeProfileDeletionCannotRecreateItsFiles() {
        val store = DeviceSubtitleStore(temp.newFolder())
        val target = LocalSubtitleTarget(1, "work", "episode")
        val generation = store.generation(1)
        store.removeProfile(1)
        kotlin.test.assertFailsWith<IllegalStateException> {
            store.save(target, "stale", "srt", generation)
        }
        assertTrue(store.validate(target, store.save(target, "new", "srt")))
    }

    @Test fun repeatedImportsKeepTheSelectedFileAndBoundAbandonedCopies() {
        val store = DeviceSubtitleStore(temp.newFolder())
        val target = LocalSubtitleTarget(1, "work", "episode")
        val selected = store.save(target, "selected", "srt")
        repeat(24) { store.save(target, "candidate $it", "srt", retainedUrl = selected) }
        assertTrue(store.validate(target, selected))
        assertTrue(File(URI(selected)).parentFile!!.listFiles()!!.size <= 8)
    }

    @Test fun pruningKeepsProtectedWorksAndOtherProfiles() {
        val store = DeviceSubtitleStore(temp.newFolder())
        val old = LocalSubtitleTarget(1, "old", "old")
        val keep = LocalSubtitleTarget(1, "download", "download")
        val other = old.copy(profileId = 2)
        val a = store.save(old, "old subtitle", "srt")
        val b = store.save(keep, "download subtitle", "srt")
        val c = store.save(other, "other subtitle", "srt")
        store.prune(1, setOf("download"))
        assertFalse(store.validate(old, a))
        assertTrue(store.validate(keep, b))
        assertTrue(store.validate(other, c))
    }
}
