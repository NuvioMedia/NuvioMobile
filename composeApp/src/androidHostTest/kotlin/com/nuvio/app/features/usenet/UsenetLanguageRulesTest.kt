package com.nuvio.app.features.usenet

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsenetLanguageRulesTest {
    private val english = UsenetRelease("Film.2024.1080p", "en", audioLanguages = setOf("en"))
    private val dutch = english.copy(nzbUrl = "nl", audioLanguages = setOf("nl"), subtitleLanguages = setOf("en"))
    private val both = english.copy(nzbUrl = "both", audioLanguages = setOf("en", "nl"))
    private val unknown = english.copy(nzbUrl = "unknown", audioLanguages = emptySet())

    @Test fun `required matches any selected language and excluded tests every reported language`() {
        val releases = listOf(english, dutch, both, unknown)
        val rules = UsenetFilterRules(required = listOf("nl", "unknown"), excluded = listOf("en"))
        assertEquals(setOf(dutch, both, unknown), NewznabProtocol.arrange(releases,
            UsenetSourceConfiguration(audioLanguageFilters = rules)).toSet())
        val config = UsenetSourceConfiguration(audioLanguageFilters = rules,
            subtitleLanguageFilters = UsenetFilterRules(required = listOf("en")))
        assertEquals(listOf(dutch), NewznabProtocol.arrange(releases, config))
        assertEquals(emptyList<UsenetRelease>(), NewznabProtocol.arrange(listOf(both), config.copy(
            audioLanguageFilters = rules.copy(excluded = listOf("en", "nl")), subtitleLanguageFilters = null)))
    }

    @Test fun `original is an alias for the matching track in audio and subtitle exclusions`() {
        val original = english.copy(audioLanguages = setOf("en-US"), subtitleLanguages = setOf("en-US"), originalLanguage = "en")
        val mixed = original.copy(nzbUrl = "mixed", audioLanguages = setOf("en-US", "nl"), subtitleLanguages = setOf("en-US", "nl"))
        val explicit = original.copy(nzbUrl = "explicit", audioLanguages = setOf("original"), subtitleLanguages = setOf("original"))
        val releases = listOf(original, mixed, explicit)
        for (excluded in listOf("original", "en")) {
            val rules = UsenetFilterRules(excluded = listOf(excluded))
            assertEquals(listOf(mixed), NewznabProtocol.arrange(releases, UsenetSourceConfiguration(audioLanguageFilters = rules)))
            assertEquals(listOf(mixed), NewznabProtocol.arrange(releases, UsenetSourceConfiguration(subtitleLanguageFilters = rules)))
        }
        val rules = UsenetFilterRules(required = listOf("original"))
        assertEquals(releases.toSet(), NewznabProtocol.arrange(releases + unknown, UsenetSourceConfiguration(audioLanguageFilters = rules)).toSet())
    }

    @Test fun `iTunes source tags do not satisfy Italian audio filters`() {
        val itunes = unknown.copy(title = "Film.2024.1080p.iT.WEB-DL")
        val italian = itunes.copy(nzbUrl = "tagged", title = "Film.2024.1080p.iT.WEB-DL.IT")
        val reported = itunes.copy(nzbUrl = "reported", audioLanguages = setOf("it"))
        val rules = UsenetFilterRules(required = listOf("it"))
        assertEquals(setOf(italian, reported), NewznabProtocol.arrange(listOf(itunes, italian, reported),
            UsenetSourceConfiguration(audioLanguageFilters = rules)).toSet())
        assertFalse("it" in itunes.rankingFacts.languages)
        assertTrue("it" in italian.rankingFacts.languages)
    }

    @Test fun `included subtitles bypass advisory filters but password and limit still apply`() {
        val included = dutch.copy(title = "Film.2024.CAM", size = Long.MAX_VALUE)
        val config = UsenetSourceConfiguration(minResolution = 2160, maxSizeGb = 1, maxAgeDays = 1, maxResults = 1,
            audioLanguageFilters = UsenetFilterRules(required = listOf("ja")),
            subtitleLanguageFilters = UsenetFilterRules(included = listOf("en"), excluded = listOf("en")))
        assertEquals(listOf(included), NewznabProtocol.arrange(listOf(english, included,
            included.copy(nzbUrl = "zzz"), included.copy(nzbUrl = "aaa", passworded = true)), config))
    }

    @Test fun `earliest preferred match wins with independent sort switches`() {
        val releases = listOf(english.copy(size = 3), dutch.copy(size = 2), both.copy(size = 1))
        val audio = UsenetFilterRules(preferred = listOf("nl", "en"))
        val subs = UsenetFilterRules(preferred = listOf("en", "unknown"))
        val config = UsenetSourceConfiguration(sort = UsenetSort.LARGEST, audioLanguageFilters = audio, subtitleLanguageFilters = subs)
        fun urls(c: UsenetSourceConfiguration) = NewznabProtocol.arrange(releases, c).map { it.nzbUrl }
        assertEquals(listOf("nl", "both", "en"), urls(config))
        assertEquals(listOf("en", "both", "nl"), urls(config.copy(audioLanguageFilters = audio.copy(preferred = listOf("en", "nl")))))
        assertEquals(listOf("nl", "en", "both"), urls(config.copy(audioLanguageFilters = audio.copy(sortEnabled = false))))
        assertEquals(listOf("en", "nl", "both"), urls(config.copy(audioLanguageFilters = audio.copy(sortEnabled = false),
            subtitleLanguageFilters = subs.copy(sortEnabled = false))))
    }

    @Test fun `audio tags subtitle metadata unknown and original are separate`() {
        val tagged = unknown.copy(title = "Film.2024.MULTi.Dual-Audio.Dubbed.JPN.1080p", originalLanguage = "ja")
        assertEquals(setOf("multi", "dual", "dubbed", "ja"), tagged.audioTags)
        assertEquals(setOf("unknown"), tagged.subtitleTags)
        val multiSubs = unknown.copy(title = "Film.2024.MULTI.SUBS", subtitleLanguages = setOf("fr"), originalLanguage = "fr")
        assertEquals(setOf("unknown"), multiSubs.audioTags)
        assertEquals(setOf("fr", "multi"), multiSubs.subtitleTags)
        assertEquals(setOf("unknown"), unknown.copy(title = "The.French.Dispatch.2021.1080p").audioTags)
        assertEquals(setOf("nl"), dutch.copy(title = "Film.2024.English", originalLanguage = "en").audioTags)
        assertEquals(setOf("dual"), NewznabLanguages.parse(listOf("Dual Audio")))
    }

    @Test fun `language lists round trip without reviving cleared preferences`() {
        val edited = UsenetSourceConfiguration(audioLanguageFilters = UsenetFilterRules(), subtitleLanguageFilters = UsenetFilterRules(
            preferred = listOf("en", "nl"), required = listOf("original", "unknown"), sortEnabled = false))
        val decoded = Json.decodeFromString<UsenetSourceConfiguration>(Json.encodeToString(edited))
        assertEquals(emptyList<String>(), decoded.audioRules.preferred)
        assertEquals(edited.subtitleRules, decoded.subtitleRules)
        // Settings saved before the language rules read as no rules.
        assertEquals(UsenetFilterRules(), Json.decodeFromString<UsenetSourceConfiguration>("""{"sort":"LARGEST"}""").audioRules)
    }
}
