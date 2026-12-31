package com.nuvio.app.features.player

import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import com.nuvio.app.features.streams.StreamSubtitle
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackSubtitleMimeTest {
    @Test
    fun startupConfigurationsSkipRemoteSidecarsAndGuessLocalMimeFromTheUrl() {
        val configs = startupSubtitleConfigurations(
            listOf(
                StreamSubtitle(
                    url = "https://opensubtitles.example/download/12345",
                    language = "en",
                    name = "English",
                ),
                StreamSubtitle(
                    url = "file:///storage/emulated/0/Movie.en.srt",
                    language = "en",
                    name = "English",
                ),
                StreamSubtitle(
                    url = "content://downloads/captions.vtt",
                    language = "en",
                    name = "English",
                ),
            ),
        )

        assertEquals(2, configs.size)
        assertEquals("file:///storage/emulated/0/Movie.en.srt", configs[0].uri.toString())
        assertEquals(MimeTypes.APPLICATION_SUBRIP, configs[0].mimeType)
        assertEquals("content://downloads/captions.vtt", configs[1].uri.toString())
        assertEquals(MimeTypes.TEXT_VTT, configs[1].mimeType)
    }

    @Test
    fun switchingFromDeviceToAnyDownloadedArabicTrackKeepsAllFiveAndDoesNotReloadForSidecars() {
        val files = (1..5).map {
            StreamSubtitle(url = "file:///downloads/E03.ar.$it.srt", language = "ar", name = "Arabic")
        }
        val original = startupSubtitleConfigurations(files)
        original.forEachIndexed { index, config ->
            val track = SubtitleTrack(index, "1:${config.id}", "Arabic", "ar", localFileKey = config.id)
            assertEquals(files[index], track.localSyncFile(files.reversed()))
            assertEquals(null, track.copy(localFileKey = "").localSyncFile(files))
            assertEquals(null, track.copy(localFileKey = null).localSyncFile(files))
            assertEquals(null, track.localSyncFile(files - files[index]))
        }
        val media = MediaItem.Builder().setUri("content://downloads/episode3")
            .setSubtitleConfigurations(original).build()
        // A device SRT was displayed in the sidecar. Returning must reuse the existing media.
        assertTrue(media.withPickerSubtitle(null) === media)
        fun picker(name: String): MediaItem.SubtitleConfiguration {
            val url = "file:///device/$name.ass"
            return MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(url))
                .setId(addonSubtitleTrackId(url)).setMimeType(MimeTypes.TEXT_SSA).build()
        }
        val picked = picker("second")
        val switched = media.withPickerSubtitle(picker("first")).withPickerSubtitle(picked)
        assertEquals(listOf(picked) + original, switched.localConfiguration!!.subtitleConfigurations.toList())
        val restored = switched.withPickerSubtitle(null)
        assertEquals(original, restored.localConfiguration!!.subtitleConfigurations.toList())
        assertTrue(restored.withPickerSubtitle(null) === restored)
    }

    @Test
    fun urlGuessDoesNotRequireANetworkProbe() {
        assertEquals(
            MimeTypes.APPLICATION_SUBRIP,
            PlayerSubtitleUtils.mimeTypeFromUrl("https://opensubtitles.example/download/12345"),
        )
        assertEquals(
            MimeTypes.TEXT_VTT,
            PlayerSubtitleUtils.mimeTypeFromUrl("https://example.com/captions.vtt?token=1"),
        )
        assertEquals(
            MimeTypes.TEXT_SSA,
            PlayerSubtitleUtils.mimeTypeFromUrl("file:///storage/Movie.ass"),
        )
        assertTrue("https://opensubtitles.example/download/12345".isLocalSubtitleUri().not())
        assertTrue("file:///storage/Movie.srt".isLocalSubtitleUri())
    }
}
