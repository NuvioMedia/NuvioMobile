package com.nuvio.app.features.streams

import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.plugins.PluginRuntimeResult
import com.nuvio.app.features.plugins.PluginScraper
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.time.Clock

private const val MAX_EXPIRING_LINKS = 200

/** A link its provider said stops working at [expiresAtMs]; [renew] asks that provider alone for a new one. */
internal class ExpiringLink(
    val url: String,
    val obtainedAtMs: Long,
    val expiresAtMs: Long,
    val renew: suspend () -> ExpiringLink?,
)

/** The links with a known expiry found by the last searches, by URL. */
internal object ExpiringLinks {
    private val lock = SynchronizedObject()
    private val links = LinkedHashMap<String, ExpiringLink>()

    fun register(link: ExpiringLink) = synchronized(lock) {
        links.remove(link.url)
        links[link.url] = link
        while (links.size > MAX_EXPIRING_LINKS) links.remove(links.keys.first())
    }

    fun find(url: String): ExpiringLink? = synchronized(lock) { links[url] }

    /** Remembers which of the [results] of a plugin search expire, and how to run that search again. */
    fun registerPluginResults(
        results: List<PluginRuntimeResult>,
        scraper: PluginScraper,
        contentId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
    ) {
        results.forEachIndexed { index, result ->
            result.toExpiringLink(index) {
                // Local searches are paused while a video plays, which is when a link is renewed.
                PluginRepository.executeScraper(
                    scraper, contentId, mediaType, season, episode, respectSearchPause = false,
                ).getOrNull().orEmpty()
            }?.let(::register)
        }
    }
}

internal fun PluginRuntimeResult.toExpiringLink(
    index: Int,
    now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    search: suspend () -> List<PluginRuntimeResult>,
): ExpiringLink? {
    val expiresAtMs = expiresAtMs ?: return null
    val original = this
    return ExpiringLink(url, now(), expiresAtMs) {
        search().renewalOf(original, index)?.toExpiringLink(index, now, search)
    }
}

/** The same source among the results of a new search: the one in its place, or the only one that looks like it. */
internal fun List<PluginRuntimeResult>.renewalOf(original: PluginRuntimeResult, index: Int): PluginRuntimeResult? {
    fun PluginRuntimeResult.isSameSource() =
        name == original.name && title == original.title && quality == original.quality && language == original.language
    return getOrNull(index)?.takeIf { it.isSameSource() } ?: singleOrNull { it.isSameSource() }
}
