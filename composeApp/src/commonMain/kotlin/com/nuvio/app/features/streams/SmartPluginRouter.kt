package com.nuvio.app.features.streams

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.plugins.PluginScraper
import com.nuvio.app.features.plugins.isDevSideload
import com.nuvio.app.features.tmdb.TmdbEnrichment
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class PluginRoutingPlan(
    val primary: List<PluginScraper>,
    val fallback: List<PluginScraper>,
)

internal enum class FallbackTriggerReason(val logLabel: String) {
    TIMEOUT_45S("45s-timeout"),
    PRIMARY_EMPTY("primary-empty"),
    PRIMARY_LOW_QUALITY("primary-low-quality"),
    MANUAL("manual"),
}

internal class FallbackTriggerGuard {
    private val mutex = Mutex()
    private var triggered = false

    suspend fun tryAcquire(): Boolean = mutex.withLock {
        if (triggered) return@withLock false
        triggered = true
        true
    }
}

internal object SmartPluginRouter {
    internal const val FALLBACK_TIMEOUT_MS = 45_000L

    private val PRIMARY_ANIME_KEYS = setOf(
        "witanime",
        "animeblkom",
        "animeblkomprovider",
        "animewitcher",
        "ristoanime",
        "ristoanimeprovider",
        "animerift",
        "anime4up",
        "tuktukvip",
        "anime-phoenix",
        "animephoenix",
        "animerco",
        "anime3rb",
        "anim3rb",
        "kickassanime",
        "snoanime",
    )

    private val HIGH_QUALITY_REGEX = Regex(
        "\\b(?:2160p?|4k|uhd|1440p?|1080p?|fhd|720p?)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val LOW_QUALITY_REGEX = Regex(
        "\\b(?:480p?|360p?|240p?|144p?|sd|cam|hdcam|ts|telesync)\\b",
        RegexOption.IGNORE_CASE,
    )

    fun isAnimeContent(
        type: String,
        videoId: String,
        parentMetaId: String?,
        meta: MetaDetails?,
        enrichment: TmdbEnrichment? = null,
    ): Boolean {
        if (type.equals("anime", ignoreCase = true) || meta?.type.equals("anime", ignoreCase = true)) return true
        val ids = listOfNotNull(videoId, parentMetaId)
        if (ids.any {
                it.startsWith("kitsu:", ignoreCase = true) ||
                    it.startsWith("mal:", ignoreCase = true) ||
                    it.startsWith("anilist:", ignoreCase = true)
            }
        ) {
            return true
        }
        val genres = (meta?.genres.orEmpty() + enrichment?.genres.orEmpty())
        val hasAnimeGenre = genres.any {
            it.equals("anime", ignoreCase = true) || it.contains("أنمي")
        }
        if (hasAnimeGenre) return true

        val hasAnimationGenre = genres.any {
            it.equals("animation", ignoreCase = true) || it.contains("رسوم متحركة")
        }
        // Only Hiragana/Katakana uniquely identifies Japanese; CJK Hanzi (\u4E00..\u9FAF)
        // also matches Chinese Donghua titles and must not classify them as Japanese anime.
        val hasJapaneseKana = enrichment?.originalTitle?.any { ch ->
            ch in '\u3040'..'\u30FF'
        } == true
        if (!hasAnimationGenre) return false

        val isJapanese = hasJapaneseKana ||
            meta?.language.equals("ja", ignoreCase = true) ||
            meta?.language.equals("japanese", ignoreCase = true) ||
            enrichment?.language.equals("ja", ignoreCase = true) ||
            meta?.country?.let {
                it.equals("JP", ignoreCase = true) ||
                    it.contains("Japan", ignoreCase = true) ||
                    it.contains("اليابان")
            } == true ||
            enrichment?.countries?.any {
                it.equals("JP", ignoreCase = true) ||
                    it.contains("Japan", ignoreCase = true) ||
                    it.contains("اليابان")
            } == true
        return isJapanese
    }

    fun splitScrapersForContent(
        scrapers: List<PluginScraper>,
        isAnime: Boolean,
    ): PluginRoutingPlan {
        // Non-anime (including Donghua / Arcane / Invincible) keeps ALL enabled providers.
        val activeScrapers = scrapers.filterNot { it.isDevSideload() && !it.enabled }
        if (!isAnime) {
            return PluginRoutingPlan(primary = activeScrapers, fallback = emptyList())
        }

        val primary = activeScrapers.filter { it.isDevSideload() || it.matchesKeySet(PRIMARY_ANIME_KEYS) }
        val otherScrapers = activeScrapers.filterNot { it.isDevSideload() || it.matchesKeySet(PRIMARY_ANIME_KEYS) }
        return PluginRoutingPlan(
            primary = primary,
            fallback = otherScrapers,
        )
    }

    fun hasHighQualityStream(streams: List<StreamItem>): Boolean {
        if (streams.isEmpty()) return false
        return streams.any { stream ->
            val label = (listOfNotNull(stream.name, stream.title, stream.description) +
                stream.badges.map { it.name })
                .joinToString(" ")
            val isExplicitLow = LOW_QUALITY_REGEX.containsMatchIn(label)
            if (HIGH_QUALITY_REGEX.containsMatchIn(label) && !isExplicitLow) return@any true
            if (isExplicitLow) return@any false
            stream.streamType.equals("hls", ignoreCase = true) ||
                stream.url?.contains(".m3u8", ignoreCase = true) == true
        }
    }

    fun completionFallbackReason(primaryStreams: List<StreamItem>): FallbackTriggerReason? = when {
        primaryStreams.isEmpty() -> FallbackTriggerReason.PRIMARY_EMPTY
        !hasHighQualityStream(primaryStreams) -> FallbackTriggerReason.PRIMARY_LOW_QUALITY
        else -> null
    }

    private fun PluginScraper.matchesKeySet(keys: Set<String>): Boolean {
        val cleanName = name.lowercase().trim()
        val cleanFile = filename.lowercase().removeSuffix(".cs3").removeSuffix(".js").trim()
        return cleanName in keys || cleanFile in keys
    }
}
