package com.nuvio.app.features.tmdb

import co.touchlab.kermit.Logger
import com.nuvio.app.features.watchprogress.ContinueWatchingEnrichmentStorage
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Nuvio Plus: card language results kept on the device, so a title seen once opens in the chosen
 * languages on the next launch instead of showing the add-on's data first.
 *
 * - Stored next to the continue-watching enrichment (the same small key/value file), so signing
 *   out clears it with the rest of the account's local data.
 * - Bounded to [MAX_ENTRIES], most recent kept; entries older than [MAX_AGE_MS] are dropped when
 *   read, so TMDB changes reach the card within that time.
 * - Writes are grouped: one write a few seconds after the last new result.
 */
internal object CardLanguageStore {
    private const val STORAGE_KEY = "nuvio_plus_card_languages_v1"
    private const val MAX_ENTRIES = 600
    private const val MAX_AGE_MS = 14L * 24 * 60 * 60 * 1000
    private const val SAVE_DELAY_MS = 3_000L

    private val log = Logger.withTag("CardLanguageStore")
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = SynchronizedObject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loaded = false
    private val entries = LinkedHashMap<String, Entry>()
    private var saveJob: Job? = null

    @Serializable
    private data class Entry(val key: String, val value: CatalogContentLanguages.Localized, val savedAt: Long)

    @Serializable
    private data class Payload(val entries: List<Entry> = emptyList())

    /** Stored results, oldest first, without expired ones. */
    fun entries(): List<Pair<String, CatalogContentLanguages.Localized>> = synchronized(lock) {
        ensureLoaded()
        entries.values.map { it.key to it.value }
    }

    fun put(key: String, value: CatalogContentLanguages.Localized) {
        synchronized(lock) {
            ensureLoaded()
            entries.remove(key)
            entries[key] = Entry(key, value, now())
            while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
            if (saveJob?.isActive == true) return
            saveJob = scope.launch {
                delay(SAVE_DELAY_MS)
                save()
            }
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val raw = runCatching { ContinueWatchingEnrichmentStorage.loadPayload(STORAGE_KEY) }.getOrNull() ?: return
        val payload = runCatching { json.decodeFromString<Payload>(raw) }.getOrElse {
            log.w { "Stored card languages could not be read; starting empty" }
            return
        }
        val oldest = now() - MAX_AGE_MS
        payload.entries
            .filter { it.savedAt >= oldest }
            .takeLast(MAX_ENTRIES)
            .forEach { entries[it.key] = it }
    }

    private fun save() {
        val payload = synchronized(lock) { Payload(entries.values.toList()) }
        runCatching {
            ContinueWatchingEnrichmentStorage.savePayload(STORAGE_KEY, json.encodeToString(Payload.serializer(), payload))
        }.onFailure { log.w { "Card languages could not be saved (${it::class.simpleName})" } }
    }

    private fun now(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()
}
