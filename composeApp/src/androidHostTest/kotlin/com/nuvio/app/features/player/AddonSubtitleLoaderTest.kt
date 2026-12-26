package com.nuvio.app.features.player

import android.app.Application
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_addon_subtitle_display_format
import org.jetbrains.compose.resources.getString
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AddonSubtitleLoaderTest {
    private val request = SubtitleAddonRequest("https://addon.example/subtitles/series/episode.json", "example.addon", "Example Addon")

    @Test fun keepsTrackLabelSeparateFromLanguageAndAddonName() = runTest {
        val item = parseAddonSubtitles("""{"subtitles":[{"id":"track-1","url":"https://cdn.example/subtitle.srt","lang":"nld","label":"📄 OSv3 ⏳","name":"wrong"}]}""", request).single()
        assertEquals("📄 OSv3 ⏳", item.display)
        assertEquals("📄 OSv3 ⏳", item.label)
        assertEquals("📄 OSv3 ⏳", item.title)
        assertEquals("nl", item.language)
        assertEquals("Example Addon", item.addonName)
        assertEquals("track-1", item.id)
        assertEquals("https://cdn.example/subtitle.srt", item.url)
    }

    @Test fun acceptsOtherAddonsNameAndTitleAliases() = runTest {
        val items = parseAddonSubtitles("""{"subtitles":[{"url":"https://cdn.example/a.srt","lang":"tur","name":"⚡AUTO"},{"url":"https://cdn.example/b.srt","lang":"ara","title":"DL"}]}""", request)
        assertEquals(listOf("⚡AUTO", "DL"), items.map { it.display })
        assertEquals(listOf("⚡AUTO", "DL"), items.map { it.label })
        assertEquals(listOf("⚡AUTO", "DL"), items.map { it.title })
        assertEquals(listOf("tr", "ar"), items.map { it.language })
    }

    @Test fun malformedOptionalLabelDoesNotDiscardValidTracks() = runTest {
        val item = parseAddonSubtitles("""{"subtitles":[{"url":"https://cdn.example/a.srt","lang":"eng","label":{"invalid":true},"name":"Safe label"}]}""", request).single()
        assertEquals("Safe label", item.display)
        assertEquals("Safe label", item.label)
        assertEquals("en", item.language)
    }

    @Test fun retainsExistingIdLabelFallbackWithoutExplicitTrackLabel() = runTest {
        val item = parseAddonSubtitles("""{"subtitles":[{"id":"provider-track","url":"https://cdn.example/a.srt","lang":"eng"}]}""", request).single()
        assertEquals("provider-track", item.label)
        assertEquals("provider-track", item.id)
    }

    @Test fun omittedAndBlankLabelsKeepLocalizedFallback() = runTest {
        val items = parseAddonSubtitles("""{"subtitles":[{"url":"https://cdn.example/a.srt","lang":"eng"},{"url":"https://cdn.example/b.srt","lang":"eng","label":" ","name":"","title":" "}]}""", request)
        val fallback = getString(Res.string.player_addon_subtitle_display_format, getLanguageLabelForCode("eng"), request.addonName)
        items.forEach { item ->
            assertEquals(fallback, item.display)
            assertNull(item.label)
            assertNull(item.title)
            assertEquals("en", item.language)
        }
    }

    @Test fun keepsUsefulVariantsDistinctWithinOneLanguage() = runTest {
        val items = parseAddonSubtitles("""{"subtitles":[{"url":"https://cdn.example/a.srt","lang":"eng","label":"English SDH"},{"url":"https://cdn.example/b.srt","lang":"eng","label":"English Forced"}]}""", request)
        assertEquals(listOf("English SDH", "English Forced"), items.map { it.title })
        assertEquals(listOf("en", "en"), items.map { it.language })
        assertEquals(2, buildSubtitleSelectionOptions("en", emptyList(), items).size)
    }
}
