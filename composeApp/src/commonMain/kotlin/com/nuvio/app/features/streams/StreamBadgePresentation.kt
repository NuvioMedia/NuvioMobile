package com.nuvio.app.features.streams

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

object StreamBadgePresentation {
    private const val MATCHED_CACHE_LIMIT = 1024

    private val filterCacheLock = SynchronizedObject()
    private var cachedRules: StreamBadgeRules? = null
    private var cachedFilters: List<CompiledStreamBadgeFilter> = emptyList()

    // Badges matched under the cached rules, by match key, so the same streams listed again (a
    // reopened title, the player's sources, a growing group) are not matched twice. The entry used
    // least recently goes first when it is full.
    private val matchedCache = LinkedHashMap<String, List<StreamBadge>>()

    fun apply(groups: List<AddonStreamGroup>, rules: StreamBadgeRules): List<AddonStreamGroup> {
        if (compiledFilters(rules).isEmpty()) return groups
        return groups.map { group ->
            group.copy(
                streams = group.streams.map { stream ->
                    val key = StreamBadgeMatcher.matchKey(stream)
                    withBadges(stream, cachedBadges(key, rules) ?: match(stream, key, rules))
                },
            )
        }
    }

    fun hasFilters(rules: StreamBadgeRules): Boolean = compiledFilters(rules).isNotEmpty()

    /** The badges a stream with [key] matched under [rules], or null when none has been matched yet. */
    internal fun cachedBadges(key: String, rules: StreamBadgeRules): List<StreamBadge>? =
        synchronized(filterCacheLock) {
            if (!adoptIfEqual(rules)) return@synchronized null
            val badges = matchedCache.remove(key) ?: return@synchronized null
            matchedCache[key] = badges
            badges
        }

    /**
     * Matches [stream], whose [StreamBadgeMatcher.matchKey] is [key], and keeps the badges for
     * [cachedBadges]. [ensureActive] runs before each filter, so the match can be stopped part way.
     */
    internal fun match(
        stream: StreamItem,
        key: String,
        rules: StreamBadgeRules,
        ensureActive: () -> Unit = {},
    ): List<StreamBadge> {
        val filters = compiledFilters(rules)
        if (filters.isEmpty()) return emptyList()
        val badges = StreamBadgeMatcher.matchedBadges(
            candidates = StreamBadgeMatcher.badgeMatchCandidates(stream),
            filters = filters,
            ensureActive = ensureActive,
        )
        synchronized(filterCacheLock) {
            // Rules changed while matching: these badges belong to the old ones.
            if (cachedFilters !== filters) return@synchronized
            matchedCache.remove(key)
            matchedCache[key] = badges
            if (matchedCache.size > MATCHED_CACHE_LIMIT) {
                matchedCache.remove(matchedCache.keys.first())
            }
        }
        return badges
    }

    /** Adds [badges] to [stream] after the ones it already has, without repeating any. */
    internal fun withBadges(stream: StreamItem, badges: List<StreamBadge>): StreamItem {
        if (badges.isEmpty()) return stream
        val merged = mergeBadges(stream.badges, badges)
        return if (merged == stream.badges) stream else stream.copy(badges = merged)
    }

    /**
     * Adds the badges in [matchedByKey] to every stream in [groups] whose match key is there. The
     * groups come back as they were when no stream changed.
     */
    internal fun merge(
        groups: List<AddonStreamGroup>,
        matchedByKey: Map<String, List<StreamBadge>>,
    ): List<AddonStreamGroup> {
        if (matchedByKey.isEmpty()) return groups
        var anyChanged = false
        val merged = groups.map { group ->
            var changed = false
            val streams = group.streams.map { stream ->
                val badges = matchedByKey[StreamBadgeMatcher.matchKey(stream)] ?: return@map stream
                withBadges(stream, badges).also { if (it !== stream) changed = true }
            }
            if (changed) {
                anyChanged = true
                group.copy(streams = streams)
            } else {
                group
            }
        }
        return if (anyChanged) merged else groups
    }

    // Each addon group is presented on its own with the same rules, so their regexes are
    // compiled once and reused until the rules change.
    private fun compiledFilters(rules: StreamBadgeRules): List<CompiledStreamBadgeFilter> =
        synchronized(filterCacheLock) {
            if (!adoptIfEqual(rules)) {
                cachedFilters = StreamBadgeMatcher.compile(rules)
                cachedRules = rules
                matchedCache.clear()
            }
            cachedFilters
        }

    // Called under the lock. An equal copy of the cached rules takes their place, so later calls
    // with it are settled by identity instead of comparing every pattern again.
    private fun adoptIfEqual(rules: StreamBadgeRules): Boolean {
        if (cachedRules === rules) return true
        if (cachedRules != rules) return false
        cachedRules = rules
        return true
    }

    private fun mergeBadges(existing: List<StreamBadge>, matched: List<StreamBadge>): List<StreamBadge> {
        if (existing.isEmpty()) return matched
        val seenKeys = existing.mapTo(mutableSetOf()) { it.dedupeKey() }
        return existing + matched.filter { badge -> seenKeys.add(badge.dedupeKey()) }
    }

    private fun StreamBadge.dedupeKey(): String =
        (imageURL.takeIf { it.isNotBlank() } ?: name).lowercase()
}
